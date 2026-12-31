package app.revanced.extension.soundcloud.transfer;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.download.ClientProfiles;
import app.revanced.extension.soundcloud.local.DailyLikeQueue;
import app.revanced.extension.soundcloud.local.SoundCloudLikes;
import app.revanced.extension.soundcloud.shared.ForegroundWork;

/**
 * One transfer at a time, from a collection of a {@link TransferSource} (Yandex Music, VK, YouTube Music) to private
 * SoundCloud playlists: the tracks are read, each
 * is looked up on SoundCloud (a few at once, remembered in {@link TransferStore}), and the ones found become the
 * playlist in the same order; when the user asked for it, they are liked too. It runs on while the settings are
 * closed, in a foreground service with a notification ({@link ForegroundWork}), so a phone that ends apps in the
 * background does not end it; the screen follows it through a listener. A transfer the app was closed in the middle
 * of is remembered and can be gone on with.
 */
public final class TransferJob {
    public interface Listener {
        /** Called on the main thread whenever the state below changes. */
        void onChanged();
    }

    public enum Phase {IDLE, READING, SEARCHING, CREATING, LIKING, DONE, FAILED}

    private static final int SEARCH_THREADS = 3;
    /** The screen is told of the progress at most this often: a list with known matches goes by in a moment. */
    private static final long CHANGED_MS = 150;
    private static final AtomicBoolean changePosted = new AtomicBoolean();

    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static volatile Phase phase = Phase.IDLE;
    private static volatile String title = "";
    /** The source of the transfer under way or last run. */
    private static volatile TransferSource source = YandexSource.INSTANCE;
    private static volatile int total;
    private static volatile int checked;
    private static volatile int found;
    /** How many likes one transfer gives at most (SoundCloud limits the likes of an account). */
    public static final int LIKE_LIMIT = SoundCloudSide.LIKE_LIMIT;
    private static volatile int liked;
    /** What went wrong, for the user; null unless the phase is FAILED. */
    private static volatile String failure;
    private static volatile TransferRecord result;
    private static volatile Thread worker;

    private TransferJob() {
    }

    public static Phase phase() {
        return phase;
    }

    public static boolean isRunning() {
        Phase current = phase;
        return current == Phase.READING || current == Phase.SEARCHING || current == Phase.CREATING
                || current == Phase.LIKING;
    }

    /** One line about the transfer in progress or just finished. */
    public static String status() {
        switch (phase) {
            case READING:
                return text("Читаю список ", "Reading the list ") + source.fromName() + "…";
            case SEARCHING:
                return text("Ищу в SoundCloud: ", "Searching SoundCloud: ") + checked + text(" из ", " of ") + total
                        + text(", найдено ", ", found ") + found;
            case CREATING:
                return text("Создаю плейлист в SoundCloud…", "Making the SoundCloud playlist…");
            case LIKING:
                return text("Лайкаю треки: ", "Liking the tracks: ") + liked + text(" из ", " of ") + found;
            case DONE:
                TransferRecord entry = result;
                String queue = DailyLikeQueue.progressLine();
                return entry == null ? "" : summary(entry) + (queue == null ? "" : ". " + queue);
            case FAILED:
                return failure == null ? "" : failure;
            default:
                return "";
        }
    }

    /** "Found 312 of 340: «Title»". */
    public static String summary(TransferRecord entry) {
        return text("Перенесено ", "Transferred ") + entry.found + text(" из ", " of ") + entry.total
                + text(" в «", " to \"") + entry.title + text("»", "\"")
                + (entry.playlists.size() > 1 ? text(" (плейлистов: ", " (playlists: ") + entry.playlists.size() + ")" : "")
                + (entry.liked == TransferRecord.LIKES_NOT_ASKED ? "" : text(", в лайках: ", ", in likes: ") + entry.liked + text(" из ", " of ") + entry.found);
    }

    /** The collection being transferred, empty before it is read. */
    public static String title() {
        return title;
    }

    public static void addListener(Listener listener) {
        LISTENERS.add(listener);
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }

    /**
     * @param like  Whether the tracks found are also liked.
     * @param daily With {@code like}: the likes are given fifty a day from a queue ({@link DailyLikeQueue}) instead of
     *              fifty at once.
     * @return False if a transfer is already running.
     */
    public static synchronized boolean start(TransferLink link, boolean like, boolean daily) {
        if (isRunning()) return false;
        source = link.source();
        title = "";
        total = 0;
        checked = 0;
        found = 0;
        liked = 0;
        failure = null;
        result = null;
        phase = Phase.READING;
        changed();
        Context context = Utils.getContext();
        if (context != null) {
            ForegroundWork.begin(context, text("Перенос ", "Transfer ") + source.fromName(), status());
        }
        Thread thread = new Thread(() -> run(link, like, like && daily), "Arsound transfer");
        worker = thread;
        thread.start();
        return true;
    }

    /**
     * A transfer that the app was closed in the middle of, to give to {@link #resume}: its collection, its title and
     * "true" or "false" for its likes and for its likes by fifty a day. Null if there is none; not one that runs now.
     */
    public static String[] interrupted() {
        if (isRunning()) return null;
        String[] marked = TransferStore.interrupted();
        return marked == null || TransferSource.linkOfKey(marked[0]) == null ? null : marked;
    }

    /**
     * Goes on with a transfer the app was closed in the middle of.
     *
     * @param marked What {@link #interrupted} gave.
     * @return False if it cannot.
     */
    public static boolean resume(String[] marked) {
        TransferLink link = TransferSource.linkOfKey(marked[0]);
        return link != null && start(link, Boolean.parseBoolean(marked[2]),
                marked.length > 3 && Boolean.parseBoolean(marked[3]));
    }

    /** Forgets a transfer the app was closed in the middle of: the user does not want to go on with it. */
    public static void forgetInterrupted() {
        if (!isRunning()) TransferStore.clearRunning();
    }

    /** Stops the transfer; the tracks looked up so far are kept, so starting it again goes quicker. */
    public static void cancel() {
        Thread thread = worker;
        if (thread != null) thread.interrupt();
    }

    private static void run(TransferLink link, boolean like, boolean daily) {
        // Its own source, not the static one: a new transfer may start while this one still tells of its end.
        TransferSource from = link.source();
        try {
            // Remembered first: a transfer the app is closed in the middle of can be gone on with.
            TransferStore.markRunning(link.key(), "", like, daily);
            // Told before the long search, not after it.
            if (like && !SoundCloudLikes.isReady()) throw new SoundCloudSide.NotReadyException();
            SourceCollection collection = link.source().load(link);
            title = collection.title;
            total = collection.tracks.size();
            TransferStore.markRunning(link.key(), collection.title, like, daily);
            phase = Phase.SEARCHING;
            changed();
            List<String> missing = new ArrayList<>();
            List<MissingCandidate> candidates = new ArrayList<>();
            List<String> urns = search(collection.tracks, missing, candidates);
            if (urns.isEmpty()) {
                fail(from, text("Ни один трек не нашёлся в SoundCloud", "None of the tracks was found on SoundCloud"));
                return;
            }
            phase = Phase.CREATING;
            changed();
            List<String> playlists = SoundCloudSide.createPlaylists(link.key(), collection.title, urns);
            int likes = TransferRecord.LIKES_NOT_ASKED;
            if (like) {
                phase = Phase.LIKING;
                changed();
                likes = daily ? SoundCloudSide.likeDaily(urns, count -> {
                    liked = count;
                    changed();
                }) : SoundCloudSide.like(urns, count -> {
                    liked = count;
                    changed();
                });
            }
            TransferRecord entry = new TransferRecord(link.key(), collection.title, System.currentTimeMillis(),
                    total, urns.size(), playlists, missing, likes, candidates);
            TransferStore.addToHistory(entry);
            TransferStore.clearRunning();
            result = entry;
            phase = Phase.DONE;
            Logger.printInfo(() -> "Transfer done: " + entry.found + " of " + entry.total + " from " + link);
            changed();
            if (LISTENERS.isEmpty()) toast(from, summary(entry));
        } catch (InterruptedException | java.io.InterruptedIOException ex) {
            fail(from, text("Перенос остановлен. Найденное запомнено, повтор пойдёт быстрее.",
                    "Transfer stopped. What was found is kept, a new try goes quicker."));
        } catch (TransferSource.SignInExpiredException ex) {
            fail(from, text("Вход устарел: войдите ещё раз на экране переноса (", "The sign-in expired: sign in again on the "
                    + "transfer screen (") + link.source().name() + ")");
        } catch (TransferSource.SignInRequiredException ex) {
            // Nothing was read: there is nothing to go on with, unless a try before made playlists of it.
            forgetUnlessMade(link);
            fail(from, text("Сначала войдите на экране переноса: ", "Sign in first on the transfer screen: ")
                    + link.source().name());
        } catch (TransferSource.NotAvailableException ex) {
            Logger.printInfo(() -> "Transfer: not available: " + ex.getMessage());
            // The list is closed or gone: going on with it would fail the same way each time the screen offers it.
            forgetUnlessMade(link);
            fail(from, link.source().notAvailable(link));
        } catch (TransferSource.IncompleteReadException ex) {
            Logger.printInfo(() -> "Transfer: " + ex.getMessage());
            fail(from, text("Источник отдал неполный список. Перенос остановлен.",
                    "The source gave an incomplete list. The transfer stopped."));
        } catch (SoundCloudSide.NotReadyException ex) {
            fail(from, text("SoundCloud ещё не готов: откройте библиотеку и попробуйте снова",
                    "SoundCloud is not ready yet: open the library and try again"));
        } catch (SoundCloudSide.PartlyMadeException ex) {
            Logger.printException(() -> "Transfer: playlists made in part", ex);
            fail(from, text("Создано плейлистов: " + ex.made + " из " + ex.parts + ", дальше не вышло. Они в вашей библиотеке; "
                            + "повтор продолжит с того же места и не создаст их снова.",
                    "Playlists made: " + ex.made + " of " + ex.parts + ", then it failed. They are in your library; "
                            + "a new try goes on from there and does not make them again."));
        } catch (SoundCloudSide.LikesStoppedException ex) {
            Logger.printException(() -> "Transfer: the likes stopped", ex);
            fail(from, text("Плейлист создан, но SoundCloud перестал принимать лайки: поставлено " + ex.liked + " из " + ex.total
                            + ". Перенесите этот список снова с галочкой позже: плейлист не создастся второй раз, "
                            + "лайки продолжатся с того же места.",
                    "The playlist is made, but SoundCloud stopped taking likes: " + ex.liked + " of " + ex.total
                            + " given. Transfer this list again with the tick later: the playlist is not made a second "
                            + "time and the likes go on from there."));
        } catch (SoundCloudSide.UnknownOutcomeException ex) {
            fail(from, text("SoundCloud не ответил, создан ли плейлист «" + ex.name + "». Посмотрите библиотеку, прежде чем повторять.",
                    "SoundCloud did not say whether it made the playlist \"" + ex.name + "\". Look at your library before trying again."));
        } catch (Exception ex) {
            Logger.printException(() -> "Transfer failed", ex);
            fail(from, ex instanceof IOException
                    ? text("Нет связи: проверьте интернет и попробуйте снова", "No connection: check the internet and try again")
                    : text("Перенос не удался: ", "The transfer failed: ") + ex);
        } finally {
            synchronized (TransferJob.class) {
                // A new transfer may have started in the moment since the phase was set: its thread stays known.
                if (worker == Thread.currentThread()) worker = null;
            }
            Context context = Utils.getContext();
            if (context != null && !isRunning()) ForegroundWork.end(context);
        }
    }

    /**
     * Forgets the transfer under way, so the screen does not offer to go on with it; kept if a try before made some of
     * its playlists, which going on reuses instead of making them again.
     */
    private static void forgetUnlessMade(TransferLink link) {
        if (TransferStore.madePlaylists(link.key()).isEmpty()) TransferStore.clearRunning();
    }

    /** The transfers done, the newest first. */
    public static List<TransferRecord> history() {
        return TransferStore.history();
    }

    public static void forget(TransferRecord record) {
        TransferStore.removeFromHistory(record.time);
    }

    /** The record of the transfer that just finished, or null unless the phase is DONE. */
    public static TransferRecord lastDone() {
        return phase == Phase.DONE ? result : null;
    }

    /**
     * Adds user-confirmed missing track candidates to the transfer's SoundCloud playlist, optionally likes them,
     * remembers their matches for future transfers, and updates the history record. Blocks: call off the main thread.
     */
    public static TransferRecord confirmMissing(TransferRecord record, List<MissingCandidate> accepted, boolean alsoLike)
            throws Exception {
        List<String> trackUrns = new ArrayList<>();
        java.util.Set<String> acceptedLabels = new java.util.HashSet<>();
        java.util.Map<String, String> confirmedMatches = new java.util.LinkedHashMap<>();
        for (MissingCandidate item : accepted) {
            if (item == null || !item.hasCandidate()) continue;
            trackUrns.add(item.urn);
            acceptedLabels.add(item.sourceLabel);
            if (!item.sourceId.isEmpty()) confirmedMatches.put(item.sourceId, item.urn);
        }
        if (trackUrns.isEmpty()) return record;

        List<String> updatedPlaylists = SoundCloudSide.addTracksToPlaylists(record.title, record.playlists, trackUrns);
        int extraLikes = alsoLike ? SoundCloudSide.likeBestEffort(trackUrns) : 0;
        TransferStore.rememberMatches(confirmedMatches);

        List<String> remainingMissing = new ArrayList<>();
        for (String label : record.missing) {
            if (!acceptedLabels.contains(label)) remainingMissing.add(label);
        }
        List<MissingCandidate> remainingCandidates = new ArrayList<>();
        for (MissingCandidate candidate : record.candidates) {
            if (candidate != null && !acceptedLabels.contains(candidate.sourceLabel)) {
                remainingCandidates.add(candidate);
            }
        }
        int newFound = Math.min(record.total > 0 ? record.total : record.found + acceptedLabels.size(),
                record.found + acceptedLabels.size());
        int newLiked = record.liked == TransferRecord.LIKES_NOT_ASKED
                ? (alsoLike && extraLikes > 0 ? extraLikes : TransferRecord.LIKES_NOT_ASKED)
                : Math.min(newFound, record.liked + extraLikes);
        TransferRecord updated = new TransferRecord(record.key, record.title, record.time, record.total,
                newFound, updatedPlaylists, remainingMissing, newLiked, remainingCandidates);
        TransferStore.updateHistoryRecord(updated);
        if (result != null && result.time == updated.time) result = updated;
        return updated;
    }

    /** Saves resolved on-demand candidates into the history record so reopening the dialog does not re-search them. */
    public static void saveResolvedCandidates(TransferRecord record, List<MissingCandidate> resolved) {
        if (record == null || resolved == null || resolved.isEmpty()) return;
        try {
            TransferRecord updated = new TransferRecord(record.key, record.title, record.time, record.total,
                    record.found, record.playlists, record.missing, record.liked, resolved);
            TransferStore.updateHistoryRecord(updated);
            if (result != null && result.time == updated.time) result = updated;
        } catch (Exception ex) {
            Logger.printInfo(() -> "Transfer: could not save resolved candidates: " + ex);
        }
    }

    /** The urns found, in the order of the collection, each once; the labels of the tracks not found go to missing. */
    private static List<String> search(List<SourceTrack> tracks, List<String> missing,
                                       List<MissingCandidate> candidatesOut) throws Exception {
        TrackSearch search = new TrackSearch(SEARCH_THREADS,
                text(" (не проверен: ошибка сети)", " (not checked: network error)"));
        java.util.Map<String, ClientProfiles.FoundTrack> topByTrackId = new java.util.concurrent.ConcurrentHashMap<>();
        java.util.Set<String> freshlySearchedIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
        List<String> urns = search.run(tracks, TransferStore.loadMatches(), track -> {
            try {
                SoundCloudSide.LookupOutcome outcome = SoundCloudSide.findWithCandidate(track);
                if (outcome.exact != null) return "soundcloud:tracks:" + outcome.exact.id;
                try {
                    if (track.id != null && !track.id.isEmpty()) {
                        freshlySearchedIds.add(track.id);
                        if (outcome.candidate != null) topByTrackId.put(track.id, outcome.candidate);
                    }
                } catch (RuntimeException ignored) {
                    // Capturing candidates must never break the main transfer.
                }
                return "";
            } catch (Exception ex) {
                Logger.printInfo(() -> "Transfer: search failed for " + track.label() + ": " + ex);
                throw ex;
            }
        }, missing, new TrackSearch.Progress() {
            @Override
            public void onTrack(int checkedSoFar, int foundSoFar) {
                checked = checkedSoFar;
                found = foundSoFar;
                changed();
            }

            @Override
            public void save(JSONObject matches) {
                TransferStore.saveMatches(matches);
            }
        });
        // Build candidate list safely for all missing tracks; any unexpected error leaves it empty without failing transfer.
        try {
            java.util.Map<String, SourceTrack> byLabel = new java.util.HashMap<>();
            for (SourceTrack track : tracks) {
                if (track != null) byLabel.putIfAbsent(track.label(), track);
            }
            for (String missingLabel : missing) {
                String clean = MissingCandidate.cleanLabel(missingLabel);
                SourceTrack src = byLabel.get(clean);
                if (src != null) {
                    boolean searched = src.id != null && freshlySearchedIds.contains(src.id);
                    ClientProfiles.FoundTrack hit = src.id == null ? null : topByTrackId.get(src.id);
                    candidatesOut.add(MissingCandidate.fromSource(src, missingLabel, hit, searched));
                } else {
                    candidatesOut.add(MissingCandidate.fromLabel(missingLabel));
                }
            }
        } catch (RuntimeException ex) {
            Logger.printInfo(() -> "Transfer: could not build candidate list: " + ex);
            candidatesOut.clear();
        }
        return urns;
    }

    private static void fail(TransferSource from, String message) {
        failure = message;
        phase = Phase.FAILED;
        changed();
        if (LISTENERS.isEmpty()) toast(from, message);
    }

    /** Tells the screen and the notification, at most once per {@link #CHANGED_MS}; the last state always arrives. */
    private static void changed() {
        if (!changePosted.compareAndSet(false, true)) return;
        Utils.runOnMainThreadDelayed(() -> {
            changePosted.set(false);
            Context context = Utils.getContext();
            if (context != null && isRunning()) ForegroundWork.update(context, status());
            for (Listener listener : LISTENERS) listener.onChanged();
        }, CHANGED_MS);
    }

    private static void toast(TransferSource from, String message) {
        Context context = Utils.getContext();
        if (context == null) return;
        String prefix = text("Перенос ", "Transfer ") + from.fromName() + ": ";
        Utils.runOnMainThread(() -> Toast.makeText(context, prefix + message, Toast.LENGTH_LONG).show());
    }
}
