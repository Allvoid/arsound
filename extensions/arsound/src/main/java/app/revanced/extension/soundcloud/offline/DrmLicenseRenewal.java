package app.revanced.extension.soundcloud.offline;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.network.RegionGuard;
import app.revanced.extension.soundcloud.settings.Settings;
import app.revanced.extension.soundcloud.shared.Reflect;

/**
 * Gently renews SoundCloud's persistable offline DRM licenses whenever the app has an allowed internet connection.
 * <p>
 * SoundCloud's own {@code DrmLicensePeriodicWorker} only fires on its daily schedule; if the device happened to be
 * offline or behind a blocked IP at that time, expiring licenses (for {@code ctr-encrypted-hls} tracks) are left
 * unrenewed and fail offline with {@code ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED}.
 * <p>
 * To keep battery overhead negligible:
 * <ul>
 *     <li>No polling, timers, foreground service, or wake locks are added.</li>
 *     <li>Checks run only reactively when the app opens/resumes or {@link RegionGuard} confirms an allowed country.</li>
 *     <li>At most one {@code DrmLicenseBatchWorker} run is queued per {@link #COOLDOWN_MS} (12 hours), with a short
 *     initial delay and {@code NetworkType.CONNECTED} constraint.</li>
 *     <li>If the route switches to a blocked country shortly after queueing, the pending unique work is cancelled so
 *     retries do not burn radio/CPU against {@link RegionGuard}.</li>
 * </ul>
 */
public final class DrmLicenseRenewal {
    private static final String PREFERENCES = "arsound_drm_renewal";
    private static final String KEY_LAST_ENQUEUED_AT = "last_enqueued_at";
    private static final String UNIQUE_WORK_NAME = "arsound_drm_license_renewal";

    private static final String WORK_MANAGER = "androidx.work.WorkManager";
    private static final String WORK_REQUEST = "androidx.work.WorkRequest";
    private static final String WORK_REQUEST_BUILDER = "androidx.work.WorkRequest$Builder";
    private static final String ONE_TIME_WORK_REQUEST = "androidx.work.OneTimeWorkRequest";
    private static final String ONE_TIME_WORK_REQUEST_BUILDER = "androidx.work.OneTimeWorkRequest$Builder";
    private static final String EXISTING_WORK_POLICY = "androidx.work.ExistingWorkPolicy";
    private static final String BATCH_WORKER_COMPANION =
            "com.soundcloud.android.periodic.drm.DrmLicenseBatchWorker$Companion";

    /** SoundCloud renews licenses expiring within 7 days, so checking twice a day is plenty. */
    static final long COOLDOWN_MS = 12L * 60 * 60 * 1000;
    /** Delays the worker slightly so it does not compete with startup or brief VPN reconnects. */
    private static final long INITIAL_DELAY_SECONDS = 15L;
    /** A pending run cancelled right after queueing due to a blocked IP may retry after this gap. */
    static final long CANCEL_WINDOW_MS = 2L * 60 * 1000;

    private static final Object LOCK = new Object();
    private static final AtomicBoolean taskQueued = new AtomicBoolean();
    private static volatile Context appContext;
    /** Fast in-memory gate so frequent callbacks cost a single comparison and zero I/O. */
    private static volatile long nextEligibleAt;
    /** In-memory timestamp of the last enqueue in this run (0 if none yet); avoids prefs reads on blocked checks. */
    private static volatile long lastEnqueuedInRun;
    private static volatile boolean prefsLoaded;

    private DrmLicenseRenewal() {
    }

    /** Called once from application startup. Never throws or blocks on disk/network. */
    public static void onAppStart(Context context) {
        if (context == null) return;
        appContext = context.getApplicationContext();
        // When RegionGuard is active, wait for it to confirm an allowed country before queueing.
        if (!isRegionGuardActive()) {
            scheduleCheck(null, false);
        }
    }

    /** Called when an activity resumes; cheap no-op unless the cooldown has elapsed and RegionGuard is off. */
    public static void onActivityResumed() {
        if (isRegionGuardActive()) return;
        if (System.currentTimeMillis() < nextEligibleAt) return;
        scheduleCheck(null, false);
    }

    /**
     * Called by {@link RegionGuard} after a country check completes (outside RegionGuard's locks).
     *
     * @param country Non-null ISO country code, or null when the check failed.
     * @param blocked Whether {@link RegionGuard} blocks requests for {@code country}.
     */
    public static void onCountryChecked(String country, boolean blocked) {
        if (country == null) return;
        if (blocked) {
            long enqueuedAt = lastEnqueuedInRun;
            if (shouldCancelOnBlocked(System.currentTimeMillis(), enqueuedAt)) {
                scheduleCancel();
            }
            return;
        }
        if (System.currentTimeMillis() < nextEligibleAt) return;
        scheduleCheck(country, false);
    }

    static boolean shouldEnqueue(long nowMs, long lastEnqueuedMs, boolean hasNetwork,
                                 boolean regionGuardActive, String country, boolean blocked) {
        if (!hasNetwork) return false;
        if (regionGuardActive && (country == null || blocked)) return false;
        if (lastEnqueuedMs > 0 && nowMs >= lastEnqueuedMs && nowMs - lastEnqueuedMs < COOLDOWN_MS) {
            return false;
        }
        return true;
    }

    static boolean shouldCancelOnBlocked(long nowMs, long lastEnqueuedMs) {
        return lastEnqueuedMs > 0 && nowMs >= lastEnqueuedMs && nowMs - lastEnqueuedMs < CANCEL_WINDOW_MS;
    }

    /**
     * SoundCloud initializes WorkManager later during startup, so an early {@link #onAppStart} check can see
     * {@code IllegalStateException: WorkManager is not initialized properly}. That is benign: clear eligibility
     * so {@link #onActivityResumed} retries right away instead of logging an error or backing off for 2 minutes (#257).
     */
    static boolean isWorkManagerUninitialized(Throwable ex) {
        for (Throwable cur = ex; cur != null; cur = nextCause(cur)) {
            if (cur instanceof IllegalStateException) {
                String message = cur.getMessage();
                if (message != null && message.contains("WorkManager is not initialized")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Throwable nextCause(Throwable ex) {
        if (ex instanceof java.lang.reflect.InvocationTargetException) {
            Throwable target = ((java.lang.reflect.InvocationTargetException) ex).getTargetException();
            if (target != null && target != ex) return target;
        }
        Throwable cause = ex.getCause();
        return cause == ex ? null : cause;
    }

    private static boolean isRegionGuardActive() {
        return Settings.isRegionGuardEnabled() && !Settings.getRegionGuardCountries().isEmpty();
    }

    private static void scheduleCheck(String checkedCountry, boolean blocked) {
        Context context = appContext;
        if (context == null) return;
        if (!taskQueued.compareAndSet(false, true)) return;
        Utils.runOnBackgroundThread(() -> {
            try {
                checkAndEnqueue(context, checkedCountry, blocked);
            } catch (Throwable ex) {
                Logger.printException(() -> "DRM license renewal check failed", ex);
            } finally {
                taskQueued.set(false);
            }
        });
    }

    private static void scheduleCancel() {
        Context context = appContext;
        if (context == null) return;
        Utils.runOnBackgroundThread(() -> {
            long now = System.currentTimeMillis();
            synchronized (LOCK) {
                if (!shouldCancelOnBlocked(now, lastEnqueuedInRun)) return;
                lastEnqueuedInRun = 0;
                // Wait briefly before re-enqueueing so flapping VPN tunnels cannot spin WorkManager.
                nextEligibleAt = now + CANCEL_WINDOW_MS;
                preferences(context).edit().remove(KEY_LAST_ENQUEUED_AT).apply();
            }
            try {
                cancelUniqueWork(context);
                Logger.printInfo(() -> "Cancelled pending DRM license renewal after switching to a blocked IP");
            } catch (Throwable ex) {
                if (isWorkManagerUninitialized(ex)) {
                    Logger.printInfo(() -> "Skipped cancelling DRM license renewal: WorkManager is not initialized yet");
                } else {
                    Logger.printException(() -> "Could not cancel pending DRM license renewal", ex);
                }
            }
        });
    }

    private static void checkAndEnqueue(Context context, String checkedCountry, boolean blocked) throws Exception {
        long now = System.currentTimeMillis();
        boolean regionGuardActive = isRegionGuardActive();
        String country = checkedCountry != null ? checkedCountry : RegionGuard.lastCountry();
        boolean isBlocked = checkedCountry != null ? blocked : RegionGuard.blocksLastCountry();
        boolean hasNetwork = hasInternet(context);

        synchronized (LOCK) {
            long lastEnqueued = loadLastEnqueued(context);
            if (lastEnqueued > 0 && now >= lastEnqueued && now - lastEnqueued < COOLDOWN_MS) {
                nextEligibleAt = lastEnqueued + COOLDOWN_MS;
                return;
            }
            if (!shouldEnqueue(now, lastEnqueued, hasNetwork, regionGuardActive, country, isBlocked)) {
                return;
            }
            // Persist before enqueueing so a process exit or concurrent callback cannot enqueue twice.
            lastEnqueuedInRun = now;
            nextEligibleAt = now + COOLDOWN_MS;
            preferences(context).edit().putLong(KEY_LAST_ENQUEUED_AT, now).apply();
        }

        try {
            enqueueBatchWorker(context);
            Logger.printInfo(() -> "Queued DRM license renewal (country "
                    + (country != null ? country : "unchecked") + ", delay " + INITIAL_DELAY_SECONDS + "s)");
        } catch (Throwable ex) {
            boolean notReady = isWorkManagerUninitialized(ex);
            synchronized (LOCK) {
                lastEnqueuedInRun = 0;
                nextEligibleAt = notReady ? 0 : now + CANCEL_WINDOW_MS;
                preferences(context).edit().remove(KEY_LAST_ENQUEUED_AT).apply();
            }
            if (notReady) {
                Logger.printInfo(() -> "DRM license renewal deferred: WorkManager is not initialized yet");
                return;
            }
            throw ex;
        }
    }

    private static long loadLastEnqueued(Context context) {
        if (prefsLoaded) return lastEnqueuedInRun;
        long saved = preferences(context).getLong(KEY_LAST_ENQUEUED_AT, 0);
        lastEnqueuedInRun = saved;
        prefsLoaded = true;
        return saved;
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    private static boolean hasInternet(Context context) {
        try {
            ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (manager == null) return false;
            Network network = manager.getActiveNetwork();
            if (network == null) return false;
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable ex) {
            return false;
        }
    }

    private static Object workManager(Context context) throws Exception {
        ClassLoader loader = context.getClassLoader();
        Class<?> wmClass = Reflect.type(loader, WORK_MANAGER);
        Field companionField = Reflect.field(wmClass, candidate ->
                Modifier.isStatic(candidate.getModifiers()) && candidate.getType().getSimpleName().equals("Companion"));
        if (companionField != null) {
            Object companion = companionField.get(null);
            if (companion != null) {
                for (Method m : companion.getClass().getDeclaredMethods()) {
                    if (m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == Context.class
                            && wmClass.isAssignableFrom(m.getReturnType())) {
                        m.setAccessible(true);
                        return m.invoke(Modifier.isStatic(m.getModifiers()) ? null : companion, context);
                    }
                }
            }
        }
        for (Method m : wmClass.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == Context.class
                    && wmClass.isAssignableFrom(m.getReturnType())) {
                return m.invoke(null, context);
            }
        }
        throw new IllegalStateException("WorkManager.getInstance not found");
    }

    private static void enqueueBatchWorker(Context context) throws Exception {
        ClassLoader loader = context.getClassLoader();
        Object manager = workManager(context);
        Class<?> wmClass = Reflect.type(loader, WORK_MANAGER);
        Class<?> companionClass = Reflect.type(loader, BATCH_WORKER_COMPANION);
        Class<?> oneTimeBuilderClass = Reflect.type(loader, ONE_TIME_WORK_REQUEST_BUILDER);
        Class<?> oneTimeClass = Reflect.type(loader, ONE_TIME_WORK_REQUEST);
        Class<?> workRequestClass = Reflect.type(loader, WORK_REQUEST);
        Class<?> workRequestBuilderClass = Reflect.type(loader, WORK_REQUEST_BUILDER);
        Class<?> policyClass = Reflect.type(loader, EXISTING_WORK_POLICY);

        // DrmLicenseBatchWorker.Companion.b() creates a OneTimeWorkRequest.Builder with CONNECTED + backoff + tag.
        Method builderFactory = null;
        for (Method m : companionClass.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && m.getParameterCount() == 0
                    && m.getReturnType() == oneTimeBuilderClass) {
                builderFactory = m;
                break;
            }
        }
        if (builderFactory == null) {
            throw new IllegalStateException("DrmLicenseBatchWorker.Companion builder factory not found");
        }
        builderFactory.setAccessible(true);
        Object builder = builderFactory.invoke(null);

        // Delay briefly so startup/playback and flapping VPNs settle before the worker runs.
        for (Method m : workRequestBuilderClass.getDeclaredMethods()) {
            if (Modifier.isFinal(m.getModifiers())
                    && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == Duration.class
                    && m.getReturnType() == workRequestBuilderClass) {
                m.setAccessible(true);
                m.invoke(builder, Duration.ofSeconds(INITIAL_DELAY_SECONDS));
                break;
            }
        }

        // WorkRequest.Builder.build() is the unique public final 0-arg method returning WorkRequest.
        Method buildMethod = null;
        for (Method m : workRequestBuilderClass.getDeclaredMethods()) {
            if (Modifier.isPublic(m.getModifiers())
                    && Modifier.isFinal(m.getModifiers())
                    && m.getParameterCount() == 0
                    && m.getReturnType() == workRequestClass) {
                buildMethod = m;
                break;
            }
        }
        if (buildMethod == null) {
            throw new IllegalStateException("WorkRequest.Builder.build not found");
        }
        Object request = buildMethod.invoke(builder);

        @SuppressWarnings({"unchecked", "rawtypes"})
        Object policy = Enum.valueOf((Class<Enum>) policyClass, "REPLACE");

        // WorkManager.enqueueUniqueWork(String, ExistingWorkPolicy, OneTimeWorkRequest).
        Method enqueueUnique = null;
        for (Method m : wmClass.getMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 3
                    && params[0] == String.class
                    && params[1] == policyClass
                    && params[2] == oneTimeClass) {
                enqueueUnique = m;
                break;
            }
        }
        if (enqueueUnique == null) {
            throw new IllegalStateException("WorkManager.enqueueUniqueWork not found");
        }
        enqueueUnique.invoke(manager, UNIQUE_WORK_NAME, policy, request);
    }

    private static void cancelUniqueWork(Context context) throws Exception {
        ClassLoader loader = context.getClassLoader();
        Object manager = workManager(context);
        Class<?> wmClass = Reflect.type(loader, WORK_MANAGER);
        // Verified against 2026.12.03 WorkManagerImpl: b(String) is CancelWorkByName_ (cancelUniqueWork).
        Method cancel = wmClass.getMethod("b", String.class);
        cancel.invoke(manager, UNIQUE_WORK_NAME);
    }
}
