package com.jamesembedded.stark.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/** Runs the real client and agent loop against a small scripted server. */
public class CoreTest {
    private ServerSocket server;
    private final BlockingQueue<String> replies = new LinkedBlockingQueue<String>();
    private final List<String> requests = Collections.synchronizedList(new ArrayList<String>());
    private final List<String> ran = new ArrayList<String>();
    private final StringBuilder shown = new StringBuilder();

    private final Agent agent = new Agent(new Agent.Tools() {
        @Override public JSONArray specs() { try { return ToolSpecs.all(); } catch (Exception e) { throw new RuntimeException(e); } }
        @Override public String run(String name, JSONObject args) { ran.add(name + args); return "{\"ok\":true}"; }
    });
    private final Agent.Listener ui = new Agent.Listener() {
        @Override public void onText(String d) { shown.append(d); }
        @Override public void onTool(String n) { shown.append("[" + n + "]"); }
    };

    @Before public void start() throws Exception {
        server = new ServerSocket(0);
        Thread t = new Thread() {
            @Override public void run() {
                try {
                    while (true) {
                        Socket s = server.accept();
                        requests.add(readRequest(s.getInputStream()));
                        OutputStream o = s.getOutputStream();
                        o.write(replies.take().getBytes("UTF-8"));
                        o.flush();
                        s.close();
                    }
                } catch (Exception done) { }
            }
        };
        t.setDaemon(true);
        t.start();
    }

    @After public void stop() throws Exception { server.close(); }

    private static String readRequest(InputStream in) throws IOException {
        StringBuilder head = new StringBuilder();
        while (head.indexOf("\r\n\r\n") < 0) head.append((char) in.read());
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)content-length: (\\d+)").matcher(head);
        int n = m.find() ? Integer.parseInt(m.group(1)) : 0;
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) off += in.read(b, off, n - off);
        return head + new String(b, "UTF-8");
    }

    private LlmClient client() { return new LlmClient("http://127.0.0.1:" + server.getLocalPort() + "/v1/", "k", "m"); }

    private void http(int code, String body) { replies.add("HTTP/1.1 " + code + " X\r\nConnection: close\r\n\r\n" + body); }

    private void sse(String... deltas) {
        StringBuilder sb = new StringBuilder();
        for (String d : deltas) sb.append("data: {\"choices\":[{\"delta\":").append(d).append("}]}\n\n");
        http(200, sb + "data: [DONE]\n\n");
    }

    private JSONArray sentMessages(int i) throws Exception {
        String r = requests.get(i);
        return new JSONObject(r.substring(r.indexOf("\r\n\r\n") + 4)).getJSONArray("messages");
    }

    @Test public void streamsTextAndSendsKey() throws Exception {
        sse("{\"role\":\"assistant\",\"content\":null}", "{\"content\":\"Hel\"}", "{\"content\":\"lo ₹\"}");
        assertEquals("Hello ₹", agent.send(client(), "sys", "hi", ui));
        assertEquals("Hello ₹", shown.toString());
        assertTrue(requests.get(0).contains("POST /v1/chat/completions"));
        assertTrue(requests.get(0).contains("Authorization: Bearer k"));
    }

    @Test public void runsToolThenAnswers() throws Exception {
        sse("{\"tool_calls\":[{\"index\":0,\"id\":\"a\",\"extra_content\":{\"google\":{\"thought_signature\":\"sig\"}},\"function\":{\"name\":\"set_alarm\",\"arguments\":\"{\\\"hour\\\":7,\"}}]}",
                "{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"\\\"minute\\\":0}\"}}]}");
        sse("{\"content\":\"Done.\"}");
        assertEquals("Done.", agent.send(client(), "sys", "wake me at 7", ui));
        assertEquals(1, ran.size());
        assertTrue(ran.get(0).contains("\"hour\":7") && ran.get(0).contains("\"minute\":0"));
        JSONArray m = sentMessages(1);
        assertEquals(4, m.length());
        assertEquals("sig", m.getJSONObject(2).getJSONArray("tool_calls").getJSONObject(0)
                .getJSONObject("extra_content").getJSONObject("google").getString("thought_signature"));
        assertEquals("a", m.getJSONObject(3).getString("tool_call_id"));
    }

    @Test public void changingModelDropsVendorToolRecords() throws Exception {
        sse("{\"tool_calls\":[{\"id\":\"a\",\"extra_content\":{},\"function\":{\"name\":\"get_battery\",\"arguments\":\"{}\"}}]}");
        sse("{\"content\":\"80 percent\"}");
        agent.send(client(), "sys", "battery?", ui);
        sse("{\"content\":\"ok\"}");
        agent.send(new LlmClient("http://127.0.0.1:" + server.getLocalPort() + "/v1", "k", "other"), "sys", "thanks", ui);
        JSONArray m = sentMessages(2);
        assertEquals(4, m.length());
        assertFalse(m.toString().contains("tool_calls"));
        assertTrue(m.toString().contains("80 percent"));
    }

    @Test public void kimiGetsItsReasoningBackAndLowEffort() throws Exception {
        LlmClient kimi = new LlmClient("http://127.0.0.1:" + server.getLocalPort() + "/v1", "k", "kimi-k3.1-pro");
        sse("{\"reasoning_content\":\"need \"}", "{\"reasoning_content\":\"battery\"}",
                "{\"tool_calls\":[{\"index\":0,\"id\":\"a\",\"function\":{\"name\":\"get_battery\",\"arguments\":\"{}\"}}]}");
        sse("{\"reasoning_content\":\"easy\"}", "{\"content\":\"80 percent\"}");
        agent.send(kimi, "sys", "battery?", ui);
        assertEquals("[get_battery]80 percent", shown.toString());
        assertTrue(requests.get(0).contains("\"reasoning_effort\":\"low\""));
        assertEquals("need battery", sentMessages(1).getJSONObject(2).getString("reasoning_content"));
        sse("{\"content\":\"ok\"}");
        agent.send(kimi, "sys", "thanks", ui);
        assertEquals("easy", sentMessages(2).getJSONObject(4).getString("reasoning_content"));
        sse("{\"content\":\"ok\"}");
        agent.send(client(), "sys", "bye", ui);
        assertFalse(requests.get(3).contains("reasoning"));
    }

    @Test public void separatesParallelCallsThatShareAnIndex() throws Exception {
        sse("{\"tool_calls\":[{\"index\":0,\"id\":\"a\",\"function\":{\"name\":\"get_battery\",\"arguments\":\"{}\"}}]}",
                "{\"tool_calls\":[{\"index\":0,\"id\":\"b\",\"function\":{\"name\":\"list_notes\",\"arguments\":\"\"}}]}");
        sse("{\"content\":\"ok\"}");
        agent.send(client(), "sys", "x", ui);
        assertEquals("[get_battery{}, list_notes{}]", ran.toString());
    }

    @Test public void badToolArgumentsGoBackToModel() throws Exception {
        sse("{\"tool_calls\":[{\"id\":\"a\",\"function\":{\"name\":\"dial\",\"arguments\":\"{oops\"}}]}");
        sse("{\"content\":\"sorry\"}");
        agent.send(client(), "sys", "x", ui);
        assertTrue(ran.isEmpty());
        assertTrue(sentMessages(1).getJSONObject(3).getString("content").contains("error"));
    }

    @Test public void retriesWithoutToolsWhenModelHasNone() throws Exception {
        http(400, "{\"error\":{\"message\":\"gemma does not support tools\"}}");
        sse("{\"content\":\"hi\"}");
        assertEquals("hi", agent.send(client(), "sys", "x", ui));
        assertTrue(requests.get(0).contains("\"tools\""));
        assertFalse(requests.get(1).contains("\"tools\""));
    }

    @Test public void failedQuestionLeavesNoTrace() throws Exception {
        http(401, "{\"error\":{\"message\":\"bad key\"}}");
        try { agent.send(client(), "sys", "x", ui); fail(); }
        catch (IOException e) { assertTrue(e.getMessage().contains("rejected the API key")); }
        assertEquals(0, agent.exportHistory().length());
    }

    @Test public void actionIsRememberedWhenFollowUpFails() throws Exception {
        sse("{\"tool_calls\":[{\"id\":\"a\",\"function\":{\"name\":\"set_timer\",\"arguments\":\"{}\"}}]}");
        http(500, "");
        try { agent.send(client(), "sys", "x", ui); fail(); } catch (IOException expected) { }
        assertEquals(4, agent.exportHistory().length());
    }

    @Test public void droppedStreamIsAnError() throws Exception {
        http(200, "data: {\"choices\":[{\"delta\":{\"content\":\"half\"}}]}\n\n");
        try { agent.send(client(), "sys", "x", ui); fail(); } catch (IOException e) { assertTrue(e.getMessage().contains("dropped")); }
    }

    @Test public void endlessToolLoopStops() throws Exception {
        for (int i = 0; i < Agent.MAX_STEPS; i++) sse("{\"tool_calls\":[{\"id\":\"a" + i + "\",\"function\":{\"name\":\"get_battery\",\"arguments\":\"{}\"}}]}");
        try { agent.send(client(), "sys", "x", ui); fail(); } catch (IOException e) { assertTrue(e.getMessage().contains("steps")); }
        assertEquals(Agent.MAX_STEPS, ran.size());
    }

    @Test public void cancelInterruptsAWaitingRequest() throws Exception {
        final LlmClient c = client();
        new Thread() { @Override public void run() { try { Thread.sleep(300); } catch (Exception e) { } c.cancel(); } }.start();
        long t = System.nanoTime();
        try { agent.send(c, "sys", "x", ui); fail(); } catch (IOException e) { assertEquals("Stopped.", e.getMessage()); }
        assertTrue((System.nanoTime() - t) / 1000000 < 3000);
    }

    @Test public void longHistoryStartsAtAUserMessage() throws Exception {
        for (int i = 0; i < 30; i++) { sse("{\"content\":\"r\"}"); agent.send(client(), "sys", "q" + i, ui); }
        JSONArray h = agent.exportHistory();
        assertTrue(h.length() <= Agent.MAX_HISTORY + 2);
        assertEquals("user", h.getJSONObject(0).getString("role"));
    }

    @Test public void listsModels() throws Exception {
        http(200, "{\"data\":[{\"id\":\"b\"},{\"id\":\"a\"}]}");
        assertEquals("[a, b]", client().listModels().toString());
    }

    @Test public void urlRules() {
        assertEquals("https://x.com/v1", UrlPolicy.normalise(" https://x.com/v1/chat/completions/ "));
        UrlPolicy.normalise("http://192.168.1.5:11434/v1");
        for (String bad : new String[]{"http://x.com/v1", "http://10.evil.com", "ftp://x", "x.com", "http://192.168.1.5@evil.com", ""}) {
            try { UrlPolicy.normalise(bad); fail(bad); } catch (IllegalArgumentException ok) { }
        }
    }

    @Test public void thinkingIsHiddenAcrossSplitTags() {
        ThinkFilter f = new ThinkFilter();
        String out = f.feed("a<th") + f.feed("ink>secret</thi") + f.feed("nk>b <") + f.feed(" c") + f.finish();
        assertEquals("ab < c", out);
    }

    @Test public void sentencesForSpeech() {
        SentenceChunker c = new SentenceChunker();
        List<String> out = new ArrayList<String>(c.feed("It is 3.5 degrees **now**. Take"));
        out.addAll(c.feed(" a coat!\n- See [this](http://x.y)"));
        out.addAll(c.finish());
        assertEquals("[It is 3.5 degrees now ., Take a coat!, See this]", out.toString());
    }
}
