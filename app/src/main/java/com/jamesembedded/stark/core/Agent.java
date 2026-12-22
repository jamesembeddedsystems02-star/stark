package com.jamesembedded.stark.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** The agent loop: ask the model, run the tools it picks, hand back results, repeat until it answers. */
public final class Agent {
    public interface Tools {
        JSONArray specs() throws JSONException;
        String run(String name, JSONObject args);
    }

    public interface Listener extends LlmClient.TextSink {
        void onTool(String name);
    }

    static final int MAX_STEPS = 6;
    static final int MAX_HISTORY = 40;

    private final Tools tools;
    private final List<JSONObject> history = new ArrayList<JSONObject>();

    private String lastModel = "";

    public Agent(Tools tools) { this.tools = tools; }

    public synchronized JSONArray exportHistory() {
        JSONArray a = new JSONArray();
        for (JSONObject m : history) a.put(m);
        return a;
    }

    public synchronized void importHistory(JSONArray a) {
        history.clear();
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject m = a.optJSONObject(i);
            if (m != null) history.add(m);
        }
    }

    public synchronized void clear() { history.clear(); }

    public synchronized String send(LlmClient client, String system, String user, Listener ui) throws IOException {
        if (!client.identity().equals(lastModel)) dropToolRecords();
        lastModel = client.identity();
        trim();
        int start = history.size();
        try {
            history.add(message("user", user));
            JSONArray specs = tools.specs();
            for (int step = 0; step < MAX_STEPS; step++) {
                LlmClient.Reply r = client.chat(withSystem(system), specs, ui);
                if (r.toolCalls.length() == 0) {
                    if (r.text.isEmpty()) throw new IOException("The model sent an empty reply. Try again or pick another model.");
                    history.add(withReasoning(message("assistant", r.text), r));
                    return r.text;
                }
                runTools(client, r, ui);
            }
            throw new IOException("Stopped after " + MAX_STEPS + " steps without a final answer.");
        } catch (JSONException e) {
            closeTurn(start);
            throw new IOException("Internal error while preparing the request.");
        } catch (IOException e) {
            closeTurn(start);
            throw e;
        }
    }

    private void runTools(LlmClient client, LlmClient.Reply r, Listener ui) throws JSONException {
        JSONObject m = new JSONObject();
        m.put("role", "assistant");
        m.put("content", r.text.isEmpty() ? JSONObject.NULL : r.text);
        m.put("tool_calls", r.toolCalls);
        history.add(withReasoning(m, r));
        for (int i = 0; i < r.toolCalls.length(); i++) {
            JSONObject call = r.toolCalls.getJSONObject(i);
            JSONObject fn = call.getJSONObject("function");
            String name = LlmClient.str(fn, "name");
            String result;
            if (client.isCancelled()) {
                result = error("The user stopped this before it ran.");
            } else {
                ui.onTool(name);
                try {
                    result = tools.run(name, new JSONObject(LlmClient.str(fn, "arguments")));
                } catch (JSONException e) {
                    result = error("The arguments were not valid JSON.");
                } catch (RuntimeException e) {
                    result = error(String.valueOf(e.getMessage()));
                }
            }
            JSONObject t = new JSONObject();
            t.put("role", "tool");
            t.put("tool_call_id", call.getString("id"));
            t.put("content", result);
            history.add(t);
        }
    }

    /** After a failure, drop an unanswered question, but keep the record of any action that already ran. */
    private void closeTurn(int start) {
        if (history.size() <= start) return;
        if (history.size() == start + 1) history.remove(start);
        else try {
            history.add(message("assistant", "(This reply was interrupted.)"));
        } catch (JSONException ignored) { }
    }

    /** Tool-call records hold vendor-specific fields that another model may reject, so keep only the plain text. */
    private void dropToolRecords() {
        for (int i = history.size() - 1; i >= 0; i--) {
            JSONObject m = history.get(i);
            if (m.has("tool_calls") || "tool".equals(LlmClient.str(m, "role"))) history.remove(i);
            else m.remove("reasoning_content");
        }
    }

    /** Cuts only where a user message starts, so a tool result never loses the call it belongs to. */
    private void trim() {
        while (history.size() > MAX_HISTORY) {
            int next = 1;
            while (next < history.size() && !"user".equals(LlmClient.str(history.get(next), "role"))) next++;
            history.subList(0, next).clear();
        }
    }

    private JSONArray withSystem(String system) throws JSONException {
        JSONArray a = new JSONArray();
        a.put(message("system", system));
        for (JSONObject m : history) a.put(m);
        return a;
    }

    private static JSONObject withReasoning(JSONObject m, LlmClient.Reply r) throws JSONException {
        return r.reasoning.isEmpty() ? m : m.put("reasoning_content", r.reasoning);
    }

    private static JSONObject message(String role, String content) throws JSONException {
        return new JSONObject().put("role", role).put("content", content);
    }

    public static String error(String why) {
        try {
            return new JSONObject().put("error", why).toString();
        } catch (JSONException e) {
            return "{\"error\":\"failed\"}";
        }
    }
}
