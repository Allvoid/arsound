package app.revanced.extension.soundcloud.local;

import java.io.File;

import app.revanced.extension.shared.Logger;

/**
 * SoundCloud's {@code Urn} objects: finding and making them by name, as the classes are shrunk but their names
 * and methods that are named here stay.
 */
final class Urns {
    private static final String URN_CLASS = "com.soundcloud.android.foundation.domain.Urn";
    private static final String LOCAL_TRACK_URN_CLASS = "com.soundcloud.android.foundation.domain.LocalTrackUrn";
    private static final String LOCAL_TRACK_URN_SUFFIX = ".LocalTrackUrn";

    private Urns() {
    }

    /** The urn of an item such as a playlist or a track item ({@code getUrn()}), as SoundCloud's object. */
    static Object of(Object item) throws Exception {
        return app.revanced.extension.soundcloud.shared.Getters.get(item, "getUrn");
    }

    /** The urn of an item as text, e.g. {@code soundcloud:playlists:123}. */
    static String textOf(Object item) throws Exception {
        return String.valueOf(of(item));
    }

    /** The same, or null if the item has no readable urn. */
    static String textOrNull(Object item) {
        try {
            return textOf(item);
        } catch (Exception ex) {
            return null;
        }
    }

    static Class<?> urnClass(ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(URN_CLASS, false, loader);
    }

    /** The factories of urns, looked up once: a list of a thousand files made a lookup per file. */
    private static volatile java.lang.reflect.Method forTrackMethod, fromFileMethod;
    private static volatile Object localUrnCompanion;

    static Object forTrack(ClassLoader loader, String id) throws Exception {
        java.lang.reflect.Method method = forTrackMethod;
        if (method == null) forTrackMethod = method = urnClass(loader).getMethod("forTrack", String.class);
        return method.invoke(null, id);
    }

    static Object forPlaylist(ClassLoader loader, String id) throws Exception {
        return urnClass(loader).getMethod("forPlaylist", String.class).invoke(null, id);
    }

    /** The urn of an imported file, which SoundCloud's player resolves with metadata read from the file. */
    static Object forFile(ClassLoader loader, File file) throws Exception {
        java.lang.reflect.Method method = fromFileMethod;
        Object companion = localUrnCompanion;
        if (method == null || companion == null) {
            Class<?> localUrn = Class.forName(LOCAL_TRACK_URN_CLASS, false, loader);
            companion = localUrn.getField("Companion").get(null);
            method = companion.getClass().getMethod("fromFile", File.class);
            localUrnCompanion = companion;
            fromFileMethod = method;
        }
        return method.invoke(companion, file);
    }

    /** True for a runtime {@code LocalTrackUrn} instance backed by an imported file. */
    static boolean isLocalTrackUrn(Object urn) {
        return urn != null && urn.getClass().getName().endsWith(LOCAL_TRACK_URN_SUFFIX);
    }

    /**
     * True for the urn text of an imported file, e.g. {@code sc-local:tracks:local_<base64>}.
     * Also recognizes {@code soundcloud:tracks:local_<base64>} left behind when stock
     * {@code UrnKt.toTrack()} previously stripped the {@code sc-local} namespace on PlayQueue restore.
     */
    static boolean isLocalFileUrnText(String urn) {
        if (urn == null) return false;
        int marker = urn.indexOf(":local_");
        if (marker < 0 || marker + ":local_".length() >= urn.length()) return false;
        return urn.startsWith("sc-local:") || urn.startsWith("soundcloud:");
    }

    /** True for the urn of an imported file (either {@code LocalTrackUrn} or plain {@code sc-local:} urn). */
    static boolean isLocalFile(Object urn) {
        return urn != null && (isLocalTrackUrn(urn) || isLocalFileUrnText(String.valueOf(urn)));
    }

    /**
     * Canonical cache key for a local track urn so {@code sc-local:tracks:local_...} and any legacy
     * {@code soundcloud:tracks:local_...} point to the same cache slot.
     */
    static String cacheKey(Object urn) {
        String text = String.valueOf(urn);
        if (text.startsWith("soundcloud:") && text.contains(":local_")) {
            return "sc-local:" + text.substring("soundcloud:".length());
        }
        return text;
    }

    /** The imported file of a local file urn, or null if it cannot be resolved. */
    static File fileOf(Object localFileUrn) throws Exception {
        if (localFileUrn == null) return null;
        if (isLocalTrackUrn(localFileUrn)) {
            return (File) localFileUrn.getClass().getMethod("getFile").invoke(localFileUrn);
        }
        return menuFileOf(localFileUrn);
    }

    /** Decodes a {@code sc-local:...:local_<base64>} urn text into its {@link File}, or null if malformed. */
    static File decodeLocalFileUrn(String urn) {
        if (!isLocalFileUrnText(urn)) return null;
        int start = urn.indexOf(":local_");
        String encoded = urn.substring(start + ":local_".length()).replace('+', '-').replace('/', '_');
        try {
            byte[] path = java.util.Base64.getUrlDecoder().decode(encoded);
            if (path.length == 0) return null;
            return new File(new String(path, java.nio.charset.StandardCharsets.UTF_8));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * The track menu gets an imported file as a plain urn, "sc-local:tracks:local_" and the path in Base64.
     *
     * @return The file of an imported track, or null for any other urn.
     */
    static File menuFileOf(Object trackUrn) {
        if (trackUrn == null) return null;
        if (isLocalTrackUrn(trackUrn)) {
            try {
                File file = (File) trackUrn.getClass().getMethod("getFile").invoke(trackUrn);
                if (file != null) return file;
            } catch (Exception ignored) {
            }
        }
        String urn = String.valueOf(trackUrn);
        if (!isLocalFileUrnText(urn)) return null;
        File decoded = decodeLocalFileUrn(urn);
        if (decoded == null) Logger.printInfo(() -> "Not a local track urn: " + urn);
        return decoded;
    }

    /** The id after the last colon of an urn text: {@code soundcloud:playlists:123} gives {@code 123}. */
    static String idOf(String urnText) {
        return urnText.substring(urnText.lastIndexOf(':') + 1);
    }
}
