package app.revanced.extension.soundcloud.download;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Looper;
import android.os.SystemClock;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;

/**
 * Whether the player can open the row of a file: a row of a file that is gone, or of an app that did not share it,
 * cannot. The answers are remembered for a short while, because playback asks again and again while a queue loads.
 */
final class OpenChecks {
    /** How long a successful open answer stays good. */
    static final long GOOD_FOR_MS = 10_000;
    /** How long a missing/unopenable row stays cached before trying again. */
    static final long MISSING_GOOD_FOR_MS = 5 * 60_000L;
    /** How long a permission-denied row (e.g. another app's DownloadProvider URI) stays cached. */
    static final long DENIED_GOOD_FOR_MS = 30 * 60_000L;

    private static final int STATE_OK = 1;
    private static final int STATE_FAILED = 0;
    private static final int STATE_DENIED = -1;

    /** When each row was last tried and what came of it: {time, STATE_*}. */
    private static final Map<String, long[]> openChecks = new ConcurrentHashMap<>();
    /** The rows that are being opened in the background right now, so a list that asks again does not queue the same check. */
    private static final Set<String> openChecking = ConcurrentHashMap.newKeySet();
    /** The rows of a location the listing could not reach, noted as unopenable until the location lists again. */
    private static final Set<String> unreachableRows = ConcurrentHashMap.newKeySet();

    private OpenChecks() {
    }

    /**
     * Whether the player can open the row. The main thread is never made to wait for the system: a row not asked about
     * before is taken for good there, and opened in the background to find out. A bad one is then found at the next try,
     * and the lists and the player go on streaming the track. Once the answer is there it holds on the main thread also
     * when it is old, until the background has a newer one: a file found missing does not become "yes" again only
     * because time has passed.
     */
    static boolean canOpen(Context context, Uri uri) {
        if (context == null) return false;
        String key = uri.toString();
        long now = SystemClock.elapsedRealtime();
        long[] known = openChecks.get(key);
        if (known != null && isFresh(now, known[0], (int) known[1])) return known[1] == STATE_OK;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            // Before the check starts: the check must not be overwritten by the guess when it is quick.
            if (known == null) {
                if (openChecks.size() > 4096) {
                    // An answer past its TTL is not read any more: it is dropped instead of kept for the process's life.
                    openChecks.entrySet().removeIf(entry -> !isFresh(now, entry.getValue()[0], (int) entry.getValue()[1]));
                }
                openChecks.put(key, new long[]{now, STATE_OK});
            }
            if (openChecking.add(key)) {
                Utils.runOnBackgroundThread(() -> {
                    try {
                        opens(context, uri);
                    } finally {
                        openChecking.remove(key);
                    }
                });
            }
            return known == null || known[1] == STATE_OK;
        }
        return opens(context, uri);
    }

    static boolean isFresh(long now, long checkedAt, int state) {
        return now >= checkedAt && now - checkedAt < ttlFor(state);
    }

    static long ttlFor(int state) {
        if (state == STATE_OK) return GOOD_FOR_MS;
        if (state == STATE_DENIED) return DENIED_GOOD_FOR_MS;
        return MISSING_GOOD_FOR_MS;
    }

    static int stateForFailure(Throwable ex) {
        return ex instanceof SecurityException ? STATE_DENIED : STATE_FAILED;
    }

    private static boolean opens(Context context, Uri uri) {
        String key = uri.toString();
        long[] previous = openChecks.get(key);
        boolean wasOk = previous == null || previous[1] == STATE_OK;
        int state;
        try (AssetFileDescriptor descriptor = context.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            state = descriptor != null ? STATE_OK : STATE_FAILED;
        } catch (Exception ex) {
            state = stateForFailure(ex);
            if (wasOk) {
                Logger.printInfo(() -> "Download index: cannot open " + uri + ": " + ex);
            }
            // The listing may be out of date: the file can have been removed in a file manager. Not more often than a
            // listing is made anyway: each failed file of a list asked for a full listing of the folder.
            // A SecurityException on another app's DownloadProvider URI will not be fixed by re-listing.
            if (state != STATE_DENIED) {
                DownloadIndex.refreshAsyncIfStale();
            }
        }
        openChecks.put(key, new long[]{SystemClock.elapsedRealtime(), state});
        return state == STATE_OK;
    }

    /** The files cannot be reached (a card that is out): the first tap on one of them already streams the track. */
    static void noteUnreachable(String uri, long now) {
        unreachableRows.add(uri);
        openChecks.put(uri, new long[]{now, 0});
    }

    /** The location is back: a file that was taken for unreachable is asked about again. */
    static void noteReachable(String uri) {
        if (!unreachableRows.isEmpty() && unreachableRows.remove(uri)) {
            openChecks.remove(uri);
        }
    }
}
