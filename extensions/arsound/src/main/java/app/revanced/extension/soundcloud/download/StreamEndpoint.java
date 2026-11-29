package app.revanced.extension.soundcloud.download;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** The per-track authorization belongs on the transcoding request, not the resulting CDN URL. */
final class StreamEndpoint {
    private StreamEndpoint() {
    }

    static String authorized(String endpoint, String authorization) {
        if (endpoint == null || endpoint.isEmpty() || authorization == null || authorization.isEmpty()
                || "null".equals(authorization)) return endpoint;
        int hash = endpoint.indexOf('#');
        String url = hash < 0 ? endpoint : endpoint.substring(0, hash);
        String fragment = hash < 0 ? "" : endpoint.substring(hash);
        if (url.matches(".*[?&]track_authorization=[^&]*.*")) return endpoint;
        // The String/charset overload is available on all supported Android versions.
        try {
            return url + (url.contains("?") ? "&" : "?") + "track_authorization="
                    + URLEncoder.encode(authorization, StandardCharsets.UTF_8.name()) + fragment;
        } catch (java.io.UnsupportedEncodingException ex) {
            throw new AssertionError(ex);
        }
    }
}
