package com.jamesembedded.stark.core;

/** Removes &lt;think&gt;...&lt;/think&gt; sections that some local models stream, even when a tag is split. */
public final class ThinkFilter {
    private static final String OPEN = "<think>";
    private static final String CLOSE = "</think>";
    private final StringBuilder buf = new StringBuilder();
    private boolean inside;

    public String feed(String delta) {
        buf.append(delta);
        StringBuilder out = new StringBuilder();
        while (true) {
            String tag = inside ? CLOSE : OPEN;
            int i = buf.indexOf(tag);
            if (i >= 0) {
                if (!inside) out.append(buf, 0, i);
                buf.delete(0, i + tag.length());
                inside = !inside;
                continue;
            }
            int keep = partialTail(tag);
            int cut = buf.length() - keep;
            if (!inside) out.append(buf, 0, cut);
            buf.delete(0, cut);
            return out.toString();
        }
    }

    public String finish() {
        String rest = inside ? "" : buf.toString();
        buf.setLength(0);
        return rest;
    }

    private int partialTail(String tag) {
        for (int n = Math.min(tag.length() - 1, buf.length()); n > 0; n--) {
            if (buf.substring(buf.length() - n).equals(tag.substring(0, n))) return n;
        }
        return 0;
    }
}
