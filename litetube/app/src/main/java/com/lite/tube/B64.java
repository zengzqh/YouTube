package com.lite.tube;

/** 极简 Base64（标准 + URL-safe，容错解码）。纯 Java，兼容 Android 6。 */
public final class B64 {
    private static final String T = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

    private B64() {
    }

    public static String encode(byte[] data) {
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xff;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xff : -1;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xff : -1;
            sb.append(T.charAt(b0 >> 2));
            sb.append(T.charAt(((b0 & 3) << 4) | (b1 < 0 ? 0 : b1 >> 4)));
            sb.append(b1 < 0 ? '=' : T.charAt(((b1 & 15) << 2) | (b2 < 0 ? 0 : b2 >> 6)));
            sb.append(b2 < 0 ? '=' : T.charAt(b2 & 63));
        }
        return sb.toString();
    }

    /** 解码标准或 URL-safe Base64；失败返回 null。 */
    public static byte[] decode(String s) {
        try {
            if (s == null) return null;
            s = s.trim().replace("\r", "").replace("\n", "").replace(" ", "");
            s = s.replace('-', '+').replace('_', '/');
            while (s.length() % 4 != 0) s += "=";
            if (s.length() % 4 != 0) return null;
            int pad = 0;
            if (s.endsWith("==")) pad = 2;
            else if (s.endsWith("=")) pad = 1;
            byte[] out = new byte[s.length() / 4 * 3 - pad];
            int o = 0;
            for (int i = 0; i < s.length(); i += 4) {
                int c0 = val(s.charAt(i)), c1 = val(s.charAt(i + 1));
                int c2 = s.charAt(i + 2) == '=' ? -2 : val(s.charAt(i + 2));
                int c3 = s.charAt(i + 3) == '=' ? -2 : val(s.charAt(i + 3));
                if (c0 < 0 || c1 < 0 || c2 == -1 || c3 == -1) return null;
                out[o++] = (byte) ((c0 << 2) | (c1 >> 4));
                if (c2 >= 0) out[o++] = (byte) (((c1 & 15) << 4) | (c2 >> 2));
                if (c3 >= 0) out[o++] = (byte) (((c2 & 3) << 6) | c3);
            }
            return o == out.length ? out : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static int val(char c) {
        if (c >= 'A' && c <= 'Z') return c - 'A';
        if (c >= 'a' && c <= 'z') return c - 'a' + 26;
        if (c >= '0' && c <= '9') return c - '0' + 52;
        if (c == '+') return 62;
        if (c == '/') return 63;
        return -1;
    }
}
