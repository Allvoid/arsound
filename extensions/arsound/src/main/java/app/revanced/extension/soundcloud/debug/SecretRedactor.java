package app.revanced.extension.soundcloud.debug;

import java.util.regex.Pattern;

/**
 * Hides what lets someone sign in as the user, before a line goes into the file that is sent to the developer.
 * <p>
 * The sign-in page returns to the app through an address that carries the authorization code
 * ({@code sc://auth?code=...}); tokens show up in request logs as parameters, JSON fields and headers. The same
 * goes for what gives the user's stream to someone else: the signature of an address of the audio servers and the
 * authorization of a track. Everything else in the line is kept: an error without its context is useless.
 */
public final class SecretRedactor {
    static final String MASK = "<redacted>";

    /**
     * Sign-in tokens; the session of an account of another service (YouTube, VK, Yandex); the proof of origin YouTube
     * asks for; the signature of an address of SoundCloud's audio servers ({@code Policy}, {@code Signature},
     * {@code Key-Pair-Id}) and the authorization of a track.
     */
    private static final String SECRET_NAMES =
            "access_token|refresh_token|id_token|oauth_token|auth_token|client_secret|code_verifier|password"
                    + "|session_id|sessionid|sc_session|po_token|pot|token|api_key|api_sig|session_key|sk|secret"
                    + "|track_authorization|Policy|Signature|Key-Pair-Id";

    /** The sign-in callback addresses: everything after the question mark (or the hash) is the code or the token. */
    private static final Pattern AUTH_CALLBACK = Pattern.compile(
            "((?:sc://auth|auth_mobile_callback)[^\\s?#\"'<>]*)[?#][^\\s\"'<>]*", Pattern.CASE_INSENSITIVE);
    /** {@code access_token=abc} in an address or a form. */
    private static final Pattern PARAMETER = Pattern.compile(
            "\\b((?:" + SECRET_NAMES + ")=)[^&\\s\"'<>]+", Pattern.CASE_INSENSITIVE);
    /** {@code "access_token":"abc"} in JSON. */
    private static final Pattern JSON_FIELD = Pattern.compile(
            "(\"(?:" + SECRET_NAMES + ")\"\\s*:\\s*\")[^\"]*", Pattern.CASE_INSENSITIVE);
    /** {@code Authorization: OAuth 2-123...}; a real token has a digit, which keeps ordinary words ("OAuth flow") out. */
    private static final Pattern AUTHORIZATION = Pattern.compile(
            "\\b(Bearer|OAuth)\\s+(?=[A-Za-z0-9._~+/=-]*\\d)[A-Za-z0-9._~+/=-]{8,}", Pattern.CASE_INSENSITIVE);
    /** A token with no digit at all (not every service has one): long enough to be a token, not a word of a sentence. */
    private static final Pattern AUTHORIZATION_LONG = Pattern.compile(
            "\\b(Bearer|OAuth)\\s+([A-Za-z0-9._~+/=-]{20,})", Pattern.CASE_INSENSITIVE);
    /** {@code Cookie: a=b; c=d} and {@code Set-Cookie: ...}: the whole value, to the end of the line. */
    private static final Pattern COOKIE = Pattern.compile(
            "\\b((?:Set-)?Cookie\\s*:\\s*)[^\\r\\n]+", Pattern.CASE_INSENSITIVE);

    private static final Pattern CREDENTIAL_HEADER = Pattern.compile(
            "\\b((?:Proxy-)?Authorization\\s*:\\s*(?:(?:OAuth|Bearer|Basic|Token)\\s+)?)[^\\s,;]+",
            Pattern.CASE_INSENSITIVE);
    /** {@code X-API-Key: abc} (Wallhaven): a key in a header of its own. */
    private static final Pattern API_KEY_HEADER = Pattern.compile(
            "\\b((?:X-)?API-Key\\s*:\\s*)[^\\s,;]+", Pattern.CASE_INSENSITIVE);
    /** {@code \"access_token\":\"abc\"}: JSON inside a JSON string or a log line, where every quote is escaped. */
    private static final Pattern ESCAPED_JSON_FIELD = Pattern.compile(
            "(\\\\\"(?:" + SECRET_NAMES + ")\\\\\"\\s*:\\s*\\\\\")(?:[^\"\\\\]|\\\\.)*?(\\\\\")",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern USER_INFO = Pattern.compile(
            "(\\b[a-z][a-z0-9+.-]*://)[^\\s/?#\"']+@", Pattern.CASE_INSENSITIVE);

    private SecretRedactor() {
    }

    public static String redact(String text) {
        String result = AUTH_CALLBACK.matcher(text).replaceAll("$1?" + MASK);
        result = PARAMETER.matcher(result).replaceAll("$1" + MASK);
        result = JSON_FIELD.matcher(result).replaceAll("$1" + MASK);
        result = ESCAPED_JSON_FIELD.matcher(result).replaceAll("$1" + MASK + "$2");
        result = AUTHORIZATION.matcher(result).replaceAll("$1 " + MASK);
        result = AUTHORIZATION_LONG.matcher(result).replaceAll("$1 " + MASK);
        result = CREDENTIAL_HEADER.matcher(result).replaceAll("$1" + MASK);
        result = API_KEY_HEADER.matcher(result).replaceAll("$1" + MASK);
        result = USER_INFO.matcher(result).replaceAll("$1" + MASK + "@");
        return COOKIE.matcher(result).replaceAll("$1" + MASK);
    }
}
