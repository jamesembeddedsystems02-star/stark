package com.jamesembedded.stark.core;

import java.util.ArrayList;
import java.util.List;

/** Cuts streamed text into sentences so speech can start before the full reply has arrived. */
public final class SentenceChunker {
    private static final int MAX = 300;
    private final StringBuilder buf = new StringBuilder();

    public List<String> feed(String delta) {
        buf.append(delta);
        List<String> out = new ArrayList<String>();
        int cut;
        while ((cut = nextCut()) > 0) {
            add(out, buf.substring(0, cut));
            buf.delete(0, cut);
        }
        return out;
    }

    public List<String> finish() {
        List<String> out = new ArrayList<String>();
        add(out, buf.toString());
        buf.setLength(0);
        return out;
    }

    private int nextCut() {
        for (int i = 0; i < buf.length(); i++) {
            char c = buf.charAt(i);
            if (c == '\n') return i + 1;
            boolean end = c == '.' || c == '!' || c == '?';
            // Eight characters keeps "Dr. " and "1. " attached to what follows.
            if (end && i >= 8 && i + 1 < buf.length() && Character.isWhitespace(buf.charAt(i + 1))) return i + 1;
        }
        if (buf.length() > MAX) {
            int sp = buf.lastIndexOf(" ", MAX);
            return sp > 0 ? sp : MAX;
        }
        return 0;
    }

    private static void add(List<String> out, String s) {
        String clean = forSpeech(s);
        if (!clean.isEmpty()) out.add(clean);
    }

    /** Drops markdown marks and links that sound wrong when read aloud. */
    public static String forSpeech(String s) {
        String t = s.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                .replaceAll("https?://\\S+", "link")
                .replaceAll("(?m)^\\s*(#+|[-*•])\\s+", "")
                .replaceAll("[*`_#]+", " ")
                .replaceAll("\\s+", " ").trim();
        for (int i = 0; i < t.length(); i++) if (Character.isLetterOrDigit(t.charAt(i))) return t;
        return "";
    }
}
