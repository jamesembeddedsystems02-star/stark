package com.jamesembedded.stark.core;

import java.net.URI;

/** Cleans server addresses and refuses plain http outside the user's own network. */
public final class UrlPolicy {
    private UrlPolicy() {}

    public static String normalise(String raw) {
        String s = raw == null ? "" : raw.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.endsWith("/chat/completions")) s = s.substring(0, s.length() - "/chat/completions".length());
        URI u;
        try {
            u = new URI(s);
        } catch (Exception e) {
            throw new IllegalArgumentException("That server address is not valid.");
        }
        String scheme = u.getScheme();
        String host = u.getHost();
        if (scheme == null || host == null || u.getUserInfo() != null) {
            throw new IllegalArgumentException("Enter a full server address, such as http://192.168.1.10:11434/v1");
        }
        if (scheme.equalsIgnoreCase("https")) return s;
        if (scheme.equalsIgnoreCase("http") && isPrivateHost(host)) return s;
        throw new IllegalArgumentException("Use https:// for servers outside your own network.");
    }

    public static String hostOf(String url) {
        try {
            String h = new URI(url.trim()).getHost();
            return h == null ? "" : h.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception e) {
            return "";
        }
    }

    static boolean isPrivateHost(String host) {
        String h = host.toLowerCase(java.util.Locale.ROOT);
        if (h.equals("localhost") || h.endsWith(".local")) return true;
        if (!h.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
        String[] p = h.split("\\.");
        int a = Integer.parseInt(p[0]);
        int b = Integer.parseInt(p[1]);
        return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b >= 16 && b <= 31)
                || (a == 100 && b >= 64 && b <= 127); // 100.64/10 is used by Tailscale
    }
}
