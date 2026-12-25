package app.revanced.extension.soundcloud.local;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.shared.Rx;

/**
 * SoundCloud's track repository drops the urns of imported files from track lists. This puts the tracks of the
 * files back at their positions, using {@link LocalTrackLoader} for the files whose tags are not read yet.
 */
final class LocalFileTracks {
    private static final String RESPONSE_PREFIX = "com.soundcloud.android.foundation.domain.repository.ListResponse$Success$";

    private LocalFileTracks() {
    }

    /**
     * Called at the start of {@code LocalFileAwareTrackRepository.tracks()}: if the list has local files, it requests
     * the other tracks as usual and inserts the tracks of the files at their positions.
     *
     * @param repository The {@code LocalFileAwareTrackRepository}.
     * @param urns       The requested {@code Iterable<TrackUrn>}.
     * @param strategy   The {@code LoadStrategy}.
     * @return The {@code Observable<ListResponse<Track>>}, or null to run the original method.
     */
    static Object withLocalFiles(Object repository, Object urns, Object strategy) {
        try {
            ClassLoader loader = repository.getClass().getClassLoader();
            List<Object> requested = new ArrayList<>();
            List<Object> remote = new ArrayList<>();
            for (Object urn : (Iterable<?>) urns) {
                if (Urns.isLocalFile(urn)) {
                    if (!Urns.isLocalTrackUrn(urn)) {
                        java.io.File file = null;
                        try {
                            file = Urns.fileOf(urn);
                        } catch (Exception ignored) {
                        }
                        if (file != null && file.isFile()) {
                            Object upgraded = Urns.forFile(loader, file);
                            if (upgraded != null) requested.add(upgraded);
                        }
                    } else {
                        requested.add(urn);
                    }
                } else {
                    requested.add(urn);
                    remote.add(urn);
                }
            }
            if (remote.size() == requested.size()) return null;
            Logger.printInfo(() -> "Adding " + (requested.size() - remote.size()) + " local file tracks to a track list");

            Method track = LocalTrackLoader.trackMethod(repository);
            Method tracks = repository.getClass().getMethod("tracks", Iterable.class, LocalTrackLoader.strategyClass(loader));
            Object response = tracks.invoke(repository, remote, strategy);

            return Rx.mapObservable(response, value -> {
                try {
                    return merge(loader, value, requested, urn -> {
                        Object cached = LocalTrackLoader.cachedForList(urn);
                        if (cached == null) LocalTrackLoader.queue(repository, track, urn, strategy);
                        return cached;
                    });
                } catch (Exception ex) {
                    Logger.printException(() -> "Could not merge local file tracks", ex);
                    return value;
                }
            });
        } catch (Exception ex) {
            Logger.printException(() -> "Could not add local file tracks", ex);
            return null;
        }
    }

    /** Rebuilds a {@code ListResponse} with the tracks of the requested urns in the requested order. */
    private static Object merge(ClassLoader loader, Object response, List<Object> requested,
                                Function<Object, Object> loadLocal) throws Exception {
        Class<?> total = Class.forName(RESPONSE_PREFIX + "Total", false, loader);
        Class<?> partial = Class.forName(RESPONSE_PREFIX + "Partial", false, loader);

        List<?> found;
        if (total.isInstance(response)) found = (List<?>) total.getMethod("getItems").invoke(response);
        else if (partial.isInstance(response)) found = (List<?>) partial.getMethod("getFound").invoke(response);
        else return response;

        Map<String, Object> byUrn = new HashMap<>();
        for (Object item : found) {
            byUrn.put(String.valueOf(app.revanced.extension.soundcloud.shared.Getters.get(item, "getTrackUrn")), item);
        }

        List<Object> merged = new ArrayList<>();
        for (Object urn : requested) {
            Object item = byUrn.get(String.valueOf(urn));
            if (item == null && Urns.isLocalFile(urn)) item = loadLocal.apply(urn);
            if (item != null) merged.add(item);
        }

        if (total.isInstance(response)) return total.getConstructor(List.class).newInstance(merged);
        Object missing = partial.getMethod("getMissing").invoke(response);
        Object exception = partial.getMethod("getException").invoke(response);
        return partial.getConstructors()[0].getParameterTypes().length == 3
                ? partial.getConstructor(List.class, List.class,
                        Class.forName("com.soundcloud.android.foundation.domain.repository.RepositoryException", false, loader))
                .newInstance(merged, missing, exception)
                : response;
    }
}
