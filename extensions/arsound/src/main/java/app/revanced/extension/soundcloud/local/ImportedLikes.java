package app.revanced.extension.soundcloud.local;

import android.content.Context;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.settings.BoolSettings;
import app.revanced.extension.soundcloud.settings.Settings;
import app.revanced.extension.soundcloud.shared.Rx;

/**
 * Imported files among "Your likes", as if the user liked them. On this phone only: nothing is written to the
 * SoundCloud database and nothing is sent to the server. Which files are liked is decided by {@link LikeChoices}: a
 * file is liked when it was imported while "like what I import" was on, or when the user liked it, and stops being
 * liked when the user takes the like away.
 * <p>
 * The likes screen reads the database with a join on the tracks table, which has no row for a file. So the lists
 * are read as usual and the files are added to what comes out of {@code RoomLikesReadStorage}: to the first
 * page of the list, to the play queue of tap, shuffle and play all, and to the number in the header. The methods
 * that sync with the server, make offline copies or count for other screens are left alone, so a file can never
 * reach them.
 * <p>
 * The methods of the first group are hooks: they take SoundCloud's objects as Object and return null to let the
 * original method run.
 */
@SuppressWarnings("unused")
public final class ImportedLikes {
    private static final String PAGED_LIKES = "pagedLiveLoadTrackLikes";
    private static final String PLAY_ITEMS = "loadLikedTrackPlayItems";

    private static final Object LOCK = new Object();
    private static final LikeChoices CHOICES = new LikeChoices(new LikeChoicesPreferences());
    private static final LikesPaging PAGING = new LikesPaging();
    /** Known creation timestamps of database likes seen on paged loads, used to place imported items in playItems. */
    private static final Map<String, Long> LIKED_AT = new ConcurrentHashMap<>();
    private static final int MAX_LIKED_AT = 5000;
    /** Last detected sort mode per sort key, so playItems matches pagedLikes even if the sort enum is obfuscated. */
    private static final Map<String, LikeDateOrder.Mode> SORT_MODES = new ConcurrentHashMap<>();
    /** Set while the original method runs for a hook, so the hook in it lets that call through. */
    private static final ThreadLocal<Boolean> CALLING_ORIGINAL = new ThreadLocal<>();
    private static final Map<String, Method> ORIGINALS = new ConcurrentHashMap<>();

    /** Cleared by {@link #refresh}. */
    private static LikedFiles liked;
    private static volatile LikeObjects objects;
    private static volatile Object trackRepository;

    private ImportedLikes() {
    }

    // region Hooks

    /**
     * {@code RoomLikesReadStorage.pagedLiveLoadTrackLikes(sort, query, offset, limit)}: a page of the likes.
     * Imported files are merged at their chronological position instead of always being pinned on top;
     * later pages shift their database offset back by the number of imported files placed on earlier pages.
     */
    public static Object pagedLikes(Object storage, Object sort, String query, int offset, int limit) {
        if (!isActive() || isCallingOriginal()) return null;
        try {
            String sortKey = String.valueOf(sort);
            String list = sortKey + "|" + query;
            int importedBefore = PAGING.importedBefore(list, offset);
            int databaseOffset = PAGING.databaseOffset(list, offset);
            if (offset > 0 && likedFiles().size() <= importedBefore) {
                return databaseOffset == offset
                        ? null : callOriginal(storage, PAGED_LIKES, sort, query, databaseOffset, limit);
            }

            LikeObjects objects = objects(storage.getClass().getClassLoader());
            LikesFeed feed = new LikesFeed(
                    storage.getClass().getClassLoader(),
                    stored -> {
                        rememberTimestamps(objects, stored);
                        // A last page with 0-1 rows cannot tell the order: keep the mode found on earlier pages.
                        LikeDateOrder.Mode mode = LikeDateOrder.detectMode(sort, stored,
                                SORT_MODES.getOrDefault(sortKey, LikeDateOrder.Mode.NEWEST_FIRST),
                                objects::likeCreatedAt);
                        SORT_MODES.put(sortKey, mode);
                        List<Object> files = isActive() ? shownLikes(objects, query) : Collections.emptyList();
                        boolean isLastPage = stored.size() < limit;
                        return LikeDateOrder.placePage(files, importedBefore, stored, isLastPage, mode, objects::likeCreatedAt);
                    },
                    (dbCount, importedCount) -> PAGING.page(list, offset, dbCount, importedCount));
            LikesFeeds.add(feed);
            return feed.attach(callOriginal(storage, PAGED_LIKES, sort, query, databaseOffset, limit));
        } catch (Exception ex) {
            Logger.printException(() -> "Could not add imported files to the likes", ex);
            return null;
        }
    }

    /**
     * {@code RoomLikesReadStorage.loadLikedTrackPlayItems(sort)}: the play queue of tap, shuffle and play all,
     * in the order of the screen.
     */
    public static Object playItems(Object storage, Object sort) {
        if (!isActive() || isCallingOriginal() || likedFiles().size() == 0) return null;
        try {
            String sortKey = String.valueOf(sort);
            LikeObjects objects = objects(storage.getClass().getClassLoader());
            return Rx.mapSingle(callOriginal(storage, PLAY_ITEMS, sort), rows -> {
                try {
                    // All files, not only the loaded ones: the queue plays them from the file.
                    List<Object> files = new ArrayList<>();
                    List<Long> fileTimes = new ArrayList<>();
                    for (File file : likedFiles().all()) {
                        Object urn = objects.urn(file);
                        if (urn != null) {
                            files.add(objects.playItem(urn));
                            fileTimes.add(file.lastModified());
                        }
                    }
                    List<Object> stored = new ArrayList<>((List<?>) rows);
                    List<Long> storedTimes = new ArrayList<>(stored.size());
                    for (Object item : stored) {
                        String urn = objects.playItemUrn(item);
                        storedTimes.add(urn == null ? null : LIKED_AT.get(urn));
                    }
                    LikeDateOrder.Mode mode = SORT_MODES.get(sortKey);
                    if (mode == null) {
                        LikeDateOrder.Mode fromName = LikeDateOrder.modeFromSortName(sort);
                        mode = fromName != null ? fromName : LikeDateOrder.Mode.NEWEST_FIRST;
                    }
                    return LikeDateOrder.placePlayItems(files, fileTimes, stored, storedTimes, mode);
                } catch (Exception ex) {
                    Logger.printException(() -> "Could not queue imported files", ex);
                    return rows;
                }
            });
        } catch (Exception ex) {
            Logger.printException(() -> "Could not queue imported files", ex);
            return null;
        }
    }

    private static void rememberTimestamps(LikeObjects objects, List<Object> stored) {
        if (stored.isEmpty()) return;
        if (LIKED_AT.size() > MAX_LIKED_AT) LIKED_AT.clear();
        for (Object like : stored) {
            String urn = objects.likeUrn(like);
            long at = objects.likeCreatedAt(like);
            if (urn != null && at > 0) LIKED_AT.put(urn, at);
        }
    }

    /** The number of likes in the header of the screen, in {@code TrackLikesPresenter}: counts the files shown. */
    public static Object withImportedCount(Object count) {
        try {
            LikeObjects objects = objects(count.getClass().getClassLoader());
            return Rx.mapObservable(count, total -> {
                if (!isActive()) return total;
                return (Integer) total + shownCount(objects);
            });
        } catch (Exception ex) {
            Logger.printException(() -> "Could not count imported files in the likes", ex);
            return count;
        }
    }

    /**
     * The tracks whose "liked by" users are asked from the server, in {@code RelatedLikersService}: the list without
     * imported files, which SoundCloud does not know. Always, whether the option is on or not.
     */
    public static List<?> withoutLocalTracks(List<?> urns) {
        boolean anyLocal = false;
        for (Object urn : urns) anyLocal |= LikeObjects.isLocal(urn);
        if (!anyLocal) return urns;

        List<Object> remote = new ArrayList<>(urns.size());
        for (Object urn : urns) {
            if (!LikeObjects.isLocal(urn)) remote.add(urn);
        }
        return remote;
    }

    /** Called from the constructor of {@code LocalFileAwareTrackRepository}: it loads the tracks of the files. */
    public static void setTrackRepository(Object repository) {
        trackRepository = repository;
    }

    // endregion

    /** True while the option "Imported tracks in Your likes" is on. */
    static boolean isActive() {
        return Settings.isImportedInLikesEnabled();
    }

    /** The imported files that are among the likes now. */
    static LikedFiles likedFiles() {
        synchronized (LOCK) {
            if (liked == null) {
                Context context = Utils.getContext();
                // Not kept while the app has no context yet.
                if (context == null) return new LikedFiles(Collections.emptyList(), file -> false);
                List<File> files = LocalMusic.getFiles(context);
                // New files get the import's like here, if it is on: every way a file arrives comes through this list.
                CHOICES.sync(files, BoolSettings.LIKE_ON_IMPORT.get());
                liked = new LikedFiles(files, file -> !CHOICES.isLiked(file));
            }
            return liked;
        }
    }

    /**
     * The user liked or un-liked an imported file.
     *
     * @return True if that changed the likes.
     */
    static boolean setLiked(File file, boolean like) {
        // The choices are read once before they are changed: a heart can be tapped before any list was drawn.
        likedFiles();
        boolean changed = like ? CHOICES.like(file) : CHOICES.unlike(file);
        if (changed) refresh();
        return changed;
    }

    /** Whether the imported file is liked now. */
    static boolean isLiked(File file) {
        return likedFiles().contains(file);
    }

    /**
     * For the Arsound search: a downloaded result is liked or un-liked from its row, the same way as from the menu
     * of the file. Local only, nothing goes to SoundCloud.
     *
     * @return True if that changed the likes.
     */
    public static boolean likeFile(File file, boolean like) {
        boolean changed = setLiked(file, like);
        if (changed) HeartRefresh.emitAgain();
        return changed;
    }

    /** For the Arsound search: whether the downloaded file is among the likes now. */
    public static boolean isFileLiked(File file) {
        return file != null && isLiked(file);
    }

    /** The imported files nobody decided about: imported while the like on import was off, not liked since. */
    public static int undecidedCount() {
        Context context = Utils.getContext();
        if (context == null) return 0;
        likedFiles();
        return CHOICES.undecidedCount(LocalMusic.getFiles(context));
    }

    /**
     * Likes the imported files nobody decided about, for the settings screen, after the user agreed; the files the
     * user took the like away from stay as they are.
     *
     * @return How many files were liked.
     */
    public static int likeUndecided() {
        Context context = Utils.getContext();
        if (context == null) return 0;
        likedFiles();
        int count = CHOICES.likeUndecided(LocalMusic.getFiles(context));
        if (count > 0) refresh();
        return count;
    }

    /** Files were imported, deleted or finished loading, or the option changed: the lists on screen are redrawn. */
    public static void refresh() {
        synchronized (LOCK) {
            liked = null;
        }
        LikesFeeds.redrawSoon();
    }

    /** An imported file was deleted. */
    public static void onFileDeleted(File file) {
        // Forgotten, so a new file that gets the same name is a new file and not one the user decided about.
        likedFiles();
        CHOICES.forget(file);
        refresh();
    }

    /**
     * The likes of the imported files that can be drawn right now. A file whose track is not loaded yet would be
     * dropped by the list, so it is left out here, and loaded in the background: the list is redrawn once it is
     * ready. That keeps the number of rows the first page shows equal to the number counted for paging.
     */
    private static List<Object> shownLikes(LikeObjects objects, String query) {
        List<Object> likes = new ArrayList<>();
        List<Object> waiting = new ArrayList<>();
        for (File file : likedFiles().matching(query)) {
            Object urn = objects.urn(file);
            if (urn == null) continue;
            if (!LocalTrackLoader.isLoaded(urn)) {
                waiting.add(urn);
                continue;
            }
            try {
                likes.add(objects.like(urn, file));
            } catch (ReflectiveOperationException ex) {
                Logger.printException(() -> "Could not make a like of " + file, ex);
            }
        }
        Object repository = trackRepository;
        if (!waiting.isEmpty() && repository != null) LocalTrackLoader.queueAll(repository, waiting);
        return likes;
    }

    /**
     * The number of rows {@link #shownLikes} would give, without making the like objects or asking for loads: the
     * number in the header is counted on every change of the likes.
     */
    private static int shownCount(LikeObjects objects) {
        int count = 0;
        for (File file : likedFiles().matching("")) {
            Object urn = objects.urn(file);
            if (urn != null && LocalTrackLoader.isLoaded(urn)) count++;
        }
        return count;
    }

    private static LikeObjects objects(ClassLoader loader) throws ReflectiveOperationException {
        LikeObjects current = objects;
        if (current == null) objects = current = new LikeObjects(loader);
        return current;
    }

    private static boolean isCallingOriginal() {
        return CALLING_ORIGINAL.get() != null;
    }

    /** Runs the method that a hook replaced; the hook in it lets this call through. */
    private static Object callOriginal(Object storage, String name, Object... arguments) throws Exception {
        Method method = ORIGINALS.get(name);
        if (method == null) {
            for (Method candidate : storage.getClass().getMethods()) {
                if (candidate.getName().equals(name) && candidate.getParameterTypes().length == arguments.length) {
                    method = candidate;
                    ORIGINALS.put(name, method);
                    break;
                }
            }
            if (method == null) throw new NoSuchMethodException(name);
        }
        CALLING_ORIGINAL.set(true);
        try {
            return method.invoke(storage, arguments);
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            throw cause instanceof Exception ? (Exception) cause : ex;
        } finally {
            CALLING_ORIGINAL.remove();
        }
    }
}
