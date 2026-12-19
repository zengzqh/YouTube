package com.lite.tube;

import android.content.Context;
import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;

public final class AdBlock {
    private static final String[] HOSTS = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "2mdn.net", "moatads.com", "googletagservices.com"
    };

    private AdBlock() {
    }

    public static String script(Context c) {
        try {
            InputStream in = c.getAssets().open("ads.js");
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return bo.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean blocked(Uri u) {
        String h = u.getHost();
        if (h == null) return false;
        for (String d : HOSTS) {
            if (h.equals(d) || h.endsWith("." + d)) return true;
        }
        if (h.endsWith("youtube.com") || h.endsWith("youtube-nocookie.com")) {
            String p = u.getPath() == null ? "" : u.getPath();
            return p.startsWith("/pagead/") || p.startsWith("/api/stats/ads")
                    || p.startsWith("/ptracking") || p.contains("/get_midroll_");
        }
        return false;
    }

    public static WebResourceResponse empty() {
        return new WebResourceResponse("text/plain", "utf-8", 204, "No Content",
                new HashMap<String, String>(), new ByteArrayInputStream(new byte[0]));
    }
}
