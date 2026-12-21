package app.revanced.extension.soundcloud.network.proxy;

/**
 * Standard Base64 (RFC 4648) with padding, written out here because {@code java.util.Base64} exists only from
 * Android 8 and {@code android.util.Base64} is not on the JVM the pure tests run on. Used only for the
 * {@code Proxy-Authorization: Basic} header.
 */
final class Base64Encoder {
    private static final char[] ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    private Base64Encoder() {
    }

    static String encode(byte[] data) {
        if (data == null || data.length == 0) return "";
        StringBuilder out = new StringBuilder(((data.length + 2) / 3) * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xFF;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xFF : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xFF : 0;
            out.append(ALPHABET[b0 >>> 2]);
            out.append(ALPHABET[((b0 & 0x03) << 4) | (b1 >>> 4)]);
            out.append(i + 1 < data.length ? ALPHABET[((b1 & 0x0F) << 2) | (b2 >>> 6)] : '=');
            out.append(i + 2 < data.length ? ALPHABET[b2 & 0x3F] : '=');
        }
        return out.toString();
    }
}
