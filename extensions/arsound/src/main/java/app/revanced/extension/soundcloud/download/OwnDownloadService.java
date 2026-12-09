package app.revanced.extension.soundcloud.download;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.shared.Lang;

/** Foreground lifetime and crash recovery for HLS, picked-folder and per-app-VPN downloads. */
public final class OwnDownloadService extends Service {
    private static final String CHANNEL = "arsound_downloads";
    private static final int NOTIFICATION = 0x4152444c;
    private static DownloadQueueStore queue;
    private static final Map<String, TrackSource> hints = new HashMap<>();
    private static volatile OwnDownloadService current;
    // Shared across service instances: a stopped instance may still be unwinding a network read.
    private static final Set<String> active = new HashSet<>();
    private final Set<Thread> threads = new HashSet<>();
    private final java.util.concurrent.atomic.AtomicBoolean announced = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean stopping;
    private volatile int lastStartId;
    private PowerManager.WakeLock wakeLock;

    private static synchronized DownloadQueueStore queue(Context context) {
        if (queue == null) queue = new DownloadQueueStore(new File(context.getFilesDir(), "arsound-download-queue"));
        return queue;
    }

    /** Caller runs off the UI thread: the intention reaches disk before a worker can start. */
    static void enqueue(Context context, DownloadQueueStore.Task task, TrackSource source) throws IOException {
        if (queue(context).put(task)) {
            synchronized (hints) { hints.put(task.id, source); }
        }
        start(context);
    }

    private static void start(Context context) {
        try {
            Intent intent = new Intent(context, OwnDownloadService.class);
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent);
            else context.startService(intent);
        } catch (RuntimeException ex) {
            // Android can refuse a start after the user left the screen. The durable queue waits for the next resume.
            Logger.printException(() -> "Downloads wait for a foreground service", ex);
        }
    }

    public static void onActivityResumed(Activity activity) {
        resume(activity.getApplicationContext());
    }

    static void onAuthorizationAvailable() {
        Context context = Utils.getContext();
        if (context != null) resume(context);
    }

    private static void resume(Context context) {
        Utils.runOnBackgroundThread(() -> {
            try { if (!queue(context).isEmpty()) start(context); }
            catch (IOException ex) { Logger.printException(() -> "Could not restore downloads", ex); }
        });
    }

    private static final java.util.Map<String, Thread> activeThreads = new java.util.HashMap<>();

    static void cancel(Context context, String id) {
        try { queue(context).remove(id); }
        catch (IOException ex) { Logger.printException(() -> "Could not cancel queued download", ex); }
        synchronized (hints) { hints.remove(id); }
        synchronized (active) {
            Thread running = activeThreads.get(id);
            if (running != null) running.interrupt();
            if (!active.contains(id)) DownloadProgress.onAssemblyFinished(id);
        }
        OwnDownloadService service = current;
        if (service != null) service.checkFinished();
    }

    private void enterForeground() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL,
                    Lang.text("Скачивание музыки", "Music downloads"), NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        builder.setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(Lang.text("Скачивание музыки", "Downloading music"))
                .setContentText(Lang.text("Сохраняю треки на устройство", "Saving tracks to the device"))
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false);
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) builder.setContentIntent(PendingIntent.getActivity(this, 0, launch,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTIFICATION, builder.build());
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        try {
            // API 26+ requires startForeground() after startForegroundService() even if the service stops right away.
            enterForeground();
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Could not protect downloads in the background", ex);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (stopping) {
            stopForeground(true);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        current = this;
        try {
            if (wakeLock == null) {
                PowerManager power = getSystemService(PowerManager.class);
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, getPackageName() + ":downloads");
                wakeLock.acquire(6 * 60 * 60_000L);
            }
            Utils.runOnBackgroundThread(this::dispatch);
        } catch (RuntimeException ex) {
            Logger.printException(() -> "Could not start downloads in the background", ex);
            stopForeground(true);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        // A killed process reopens the durable queue; links are resolved anew rather than persisted.
        return START_STICKY;
    }

    private void dispatch() {
        try {
            boolean authorized = DownloadTrackPatch.authorizationAvailable();
            java.util.List<DownloadQueueStore.Task> pending = queue(this).snapshot();
            java.util.List<DownloadQueueStore.Task> dispatchable = new java.util.ArrayList<>();
            for (DownloadQueueStore.Task task : pending) {
                boolean hasHint;
                synchronized (hints) { hasHint = hints.containsKey(task.id); }
                if (!authorized && !hasHint) continue;
                if (queue(this).contains(task)) dispatchable.add(task);
            }
            if (!dispatchable.isEmpty() && announced.compareAndSet(false, true)) {
                java.util.List<String> ids = new java.util.ArrayList<>();
                for (DownloadQueueStore.Task task : dispatchable) ids.add(task.id);
                ProgressPill.onDownloadsQueued(ids);
                synchronized (active) {
                    for (DownloadQueueStore.Task task : dispatchable) {
                        DownloadProgress.tryBeginAssembly(task.id, task.playlist);
                        ProgressPill.onDownloadStarted(task.id, true);
                    }
                }
            }
            for (DownloadQueueStore.Task task : dispatchable) {
                synchronized (active) {
                    if (active.size() >= 2) continue;
                    if (stopping || !queue(this).contains(task) || !active.add(task.id)) continue;
                    DownloadProgress.tryBeginAssembly(task.id, task.playlist);
                    Thread thread = new Thread(() -> run(task), "arsound-download-" + task.id);
                    threads.add(thread);
                    activeThreads.put(task.id, thread);
                    thread.start();
                }
            }
            if (!authorized) Utils.runOnMainThread(() -> {
                synchronized (active) { if (active.isEmpty()) { stopForeground(true); stopSelf(); } }
            });
            else checkFinished();
        } catch (IOException ex) {
            Logger.printException(() -> "Could not read queued downloads", ex);
            stopSelf();
        }
    }

    private void run(DownloadQueueStore.Task task) {
        try {
            if (stopping || !queue(this).contains(task)) return;
            TrackSource hint;
            synchronized (hints) { hint = hints.remove(task.id); }
            // If the process died between saving the file and removing the intention, keep the complete file.
            if (hint == null && DownloadTrackPatch.isDownloaded(task.id)) return;
            DownloadTrackPatch.runOwnDownload(this, task, hint, () -> stopping);
        } catch (Exception ex) {
            Logger.printException(() -> "Queued download failed: " + task.id, ex);
        } finally {
            try {
                if (!stopping) {
                    if (!DownloadTrackPatch.commitDownloadRecords()) throw new IOException("Download records were not committed");
                    queue(this).remove(task);
                }
            } catch (IOException ex) {
                // Keep the intention rather than lose the file's association after a crash; retry on next resume.
                stopping = true;
                stopSelf();
                Logger.printException(() -> "Could not finish queued download", ex);
            }
            DownloadTrackPatch.releaseFileName(task.id);
            synchronized (active) {
                DownloadProgress.onAssemblyFinished(task.id);
                active.remove(task.id);
                activeThreads.remove(task.id);
                threads.remove(Thread.currentThread());
            }
            OwnDownloadService next = current;
            if (next != null && !next.stopping) Utils.runOnBackgroundThread(next::dispatch);
            checkFinished();
        }
    }

    private void checkFinished() {
        final int startId = lastStartId;
        Utils.runOnBackgroundThread(() -> {
            boolean empty;
            synchronized (active) {
                if (stopping || !active.isEmpty()) return;
                try {
                    empty = queue(this).isEmpty();
                } catch (IOException ex) {
                    Logger.printException(() -> "Could not check download queue", ex);
                    return;
                }
            }
            if (!empty) return;
            Utils.runOnMainThread(() -> {
                synchronized (active) {
                    if (!stopping && active.isEmpty() && lastStartId == startId) {
                        DownloadTrackPatch.tellQuietFailures(this);
                        stopForeground(true);
                        stopSelfResult(startId);
                    }
                }
            });
        });
    }

    @SuppressWarnings({"unused", "MissingOverride"})
    public void onTimeout(int startId, int fgsType) {
        // Preserve unfinished intentions and stop promptly when Android's dataSync budget is used up.
        stopping = true;
        synchronized (active) { for (Thread thread : threads) thread.interrupt(); }
        stopForeground(true);
        stopSelf();
    }

    @Override public void onDestroy() {
        stopping = true;
        synchronized (active) { for (Thread thread : threads) thread.interrupt(); }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (current == this) current = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
