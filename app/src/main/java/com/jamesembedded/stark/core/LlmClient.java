package com.jamesembedded.stark.core;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/** Streams chat completions from any OpenAI-compatible server, in the cloud or on the local network. */
public final class LlmClient {
    public interface TextSink { void onText(String delta); }

    public static final class Reply {
        public final String text;
        public final JSONArray toolCalls;
        /** Some models, such as Kimi K3, require their reasoning back with the rest of the message. */
        final String reasoning;
        Reply(String text, JSONArray toolCalls, String reasoning) {
            this.text = text;
            this.toolCalls = toolCalls;
            this.reasoning = reasoning;
        }
    }

    public static final class ApiException extends IOException {
        public final int status;
        public ApiException(int status, String message) { super(message); this.status = status; }
    }

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private volatile boolean cancelled;
    private volatile HttpURLConnection active;
    private boolean toolsUnsupported;

    public LlmClient(String baseUrl, String apiKey, String model) {
        this.baseUrl = UrlPolicy.normalise(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null ? "" : model.trim();
    }

    /** Call this off the main thread, because closing a TLS socket is network work. */
    public void cancel() {
        cancelled = true;
        HttpURLConnection c = active;
        if (c != null) c.disconnect();
    }

    String identity() { return baseUrl + " " + model; }

    public boolean isCancelled() { return cancelled; }

    public Reply chat(JSONArray messages, JSONArray tools, TextSink sink) throws IOException {
        if (model.isEmpty()) throw new IOException("Choose a model in Settings first.");
        boolean withTools = tools != null && tools.length() > 0 && !toolsUnsupported;
        try {
            return stream(messages, withTools ? tools : null, sink);
        } catch (ApiException e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (withTools && e.status == 400 && m.contains("does not support tools")) {
                toolsUnsupported = true;
                return stream(messages, null, sink);
            }
            throw e;
        }
    }

    private Reply stream(JSONArray messages, JSONArray tools, TextSink sink) throws IOException {
        HttpURLConnection c = null;
        try {
            JSONObject body = new JSONObject();
            body.put("model", model);
            body.put("messages", messages);
            body.put("stream", true);
            if (tools != null) body.put("tools", tools);
            // Kimi K3 thinks at its maximum by default, which is too slow for a spoken reply.
            if (model.startsWith("kimi-k3")) body.put("reasoning_effort", "low");
            byte[] data = body.toString().getBytes("UTF-8");

            c = open("/chat/completions");
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "text/event-stream");
            c.setFixedLengthStreamingMode(data.length);
            OutputStream os = c.getOutputStream();
            os.write(data);
            os.close();
            requireOk(c);
            return readEvents(c.getInputStream(), sink);
        } catch (JSONException e) {
            throw new IOException("The server sent a reply Stark could not read.");
        } catch (IOException e) {
            throw friendly(e);
        } finally {
            active = null;
            if (c != null) c.disconnect();
        }
    }

    private Reply readEvents(InputStream in, TextSink sink) throws IOException, JSONException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        ThinkFilter think = new ThinkFilter();
        ToolCallAssembler calls = new ToolCallAssembler();
        boolean finished = false;
        String line;
        while ((line = r.readLine()) != null) {
            if (cancelled) throw new IOException("Stopped.");
            if (!line.startsWith("data:")) continue;
            String payload = line.substring(5).trim();
            if (payload.equals("[DONE]")) { finished = true; break; }
            if (payload.isEmpty()) continue;
            JSONObject chunk = new JSONObject(payload);
            if (chunk.has("error") && !chunk.isNull("error")) throw new IOException(errorText(payload));
            JSONArray choices = chunk.optJSONArray("choices");
            JSONObject choice = choices == null ? null : choices.optJSONObject(0);
            if (choice == null) continue;
            if (!str(choice, "finish_reason").isEmpty()) finished = true;
            JSONObject delta = choice.optJSONObject("delta");
            if (delta == null) continue;
            reasoning.append(str(delta, "reasoning_content"));
            emit(think.feed(str(delta, "content")), text, sink);
            JSONArray tc = delta.optJSONArray("tool_calls");
            for (int i = 0; tc != null && i < tc.length(); i++) calls.add(tc.getJSONObject(i));
        }
        if (cancelled) throw new IOException("Stopped.");
        if (!finished) throw new IOException("The connection dropped before the reply was complete.");
        emit(think.finish(), text, sink);
        return new Reply(text.toString().trim(), calls.result(), reasoning.toString());
    }

    private static void emit(String s, StringBuilder text, TextSink sink) {
        if (s.isEmpty()) return;
        text.append(s);
        sink.onText(s);
    }

    public List<String> listModels() throws IOException {
        HttpURLConnection c = null;
        try {
            c = open("/models");
            requireOk(c);
            JSONArray data = new JSONObject(readAll(c.getInputStream())).optJSONArray("data");
            List<String> out = new ArrayList<String>();
            for (int i = 0; data != null && i < data.length(); i++) out.add(str(data.getJSONObject(i), "id"));
            Collections.sort(out);
            return out;
        } catch (JSONException e) {
            throw new IOException("The server sent a model list Stark could not read.");
        } catch (IOException e) {
            throw friendly(e);
        } finally {
            active = null;
            if (c != null) c.disconnect();
        }
    }

    private HttpURLConnection open(String path) throws IOException {
        if (cancelled) throw new IOException("Stopped.");
        HttpURLConnection c = (HttpURLConnection) new URL(baseUrl + path).openConnection();
        active = c;
        c.setInstanceFollowRedirects(false); // never carry the key to another host
        c.setConnectTimeout(10000);
        c.setReadTimeout(180000); // a local model can take a while to load
        if (!apiKey.isEmpty()) {
            c.setRequestProperty("Authorization", "Bearer " + apiKey);
            if (UrlPolicy.hostOf(baseUrl).equals("api.anthropic.com")) {
                c.setRequestProperty("x-api-key", apiKey);
                c.setRequestProperty("anthropic-version", "2023-06-01");
            }
        }
        return c;
    }

    private static void requireOk(HttpURLConnection c) throws IOException {
        int code = c.getResponseCode();
        if (code == 200) return;
        InputStream es = c.getErrorStream();
        String detail = errorText(es == null ? "" : readAll(es));
        String lead;
        if (code == 401 || code == 403) lead = "The server rejected the API key.";
        else if (code == 404) lead = "Model or address not found. Check Settings.";
        else if (code == 429) lead = "Rate limit or quota reached.";
        else lead = "Server error " + code + ".";
        throw new ApiException(code, detail.isEmpty() ? lead : lead + " " + detail);
    }

    private static String errorText(String raw) {
        String s = raw.trim();
        try {
            if (s.startsWith("[")) s = new JSONArray(s).getJSONObject(0).toString();
            JSONObject o = new JSONObject(s);
            JSONObject e = o.optJSONObject("error");
            s = e != null ? str(e, "message") : str(o, "error");
        } catch (JSONException ignored) {
            if (s.startsWith("<")) s = "";
        }
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    private IOException friendly(IOException e) {
        if (cancelled) return new IOException("Stopped.");
        if (e instanceof ApiException) return e;
        if (e instanceof UnknownHostException) return new IOException("Can't find the server. Check the internet connection and address.");
        if (e instanceof ConnectException) return new IOException("Can't connect to " + UrlPolicy.hostOf(baseUrl) + ". Is the server running and on the same network?");
        if (e instanceof SocketTimeoutException) return new IOException("The server took too long to answer.");
        return e;
    }

    static String readAll(InputStream in) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] b = new char[4096];
        int n;
        while ((n = r.read(b)) > 0 && sb.length() < 4000000) sb.append(b, 0, n);
        return sb.toString();
    }

    /** Android's optString turns JSON null into the word "null", so check first. */
    public static String str(JSONObject o, String key) {
        return o.isNull(key) ? "" : o.optString(key, "");
    }

    /** Joins streamed tool-call pieces. Tolerates servers that omit the index or reuse 0 for every call. */
    static final class ToolCallAssembler {
        private final List<JSONObject> calls = new ArrayList<JSONObject>();
        private final List<StringBuilder> args = new ArrayList<StringBuilder>();
        private final List<Integer> indexes = new ArrayList<Integer>();

        void add(JSONObject d) throws JSONException {
            String id = str(d, "id");
            int index = d.optInt("index", -1);
            int slot = -1;
            for (int i = calls.size() - 1; i >= 0 && slot < 0; i--) {
                if (index < 0 || indexes.get(i) == index) slot = i;
            }
            JSONObject fn = d.optJSONObject("function");
            String name = fn == null ? "" : str(fn, "name");
            boolean differentId = slot >= 0 && !id.isEmpty() && !id.equals(str(calls.get(slot), "id"));
            if (slot < 0 || differentId) {
                JSONObject call = new JSONObject();
                call.put("id", id.isEmpty() ? "call_" + calls.size() + "_" + System.nanoTime() : id);
                call.put("type", "function");
                call.put("function", new JSONObject().put("name", ""));
                calls.add(call);
                args.add(new StringBuilder());
                indexes.add(index);
                slot = calls.size() - 1;
            }
            JSONObject call = calls.get(slot);
            // Keep vendor fields: Gemini requires its thought signature to be sent back unchanged.
            Iterator<String> keys = d.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (!k.equals("id") && !k.equals("index") && !k.equals("type") && !k.equals("function")) call.put(k, d.get(k));
            }
            if (!name.isEmpty()) call.getJSONObject("function").put("name", name);
            if (fn != null && !fn.isNull("arguments")) args.get(slot).append(fn.get("arguments").toString());
        }

        JSONArray result() throws JSONException {
            JSONArray out = new JSONArray();
            for (int i = 0; i < calls.size(); i++) {
                String a = args.get(i).toString().trim();
                calls.get(i).getJSONObject("function").put("arguments", a.isEmpty() ? "{}" : a);
                out.put(calls.get(i));
            }
            return out;
        }
    }
}
