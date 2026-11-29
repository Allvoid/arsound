package app.revanced.extension.soundcloud.download;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import app.revanced.extension.soundcloud.shared.AtomicFiles;

/** Durable intentions, never signed URLs or tokens. In-flight work is replayed with a fresh source after a restart. */
final class DownloadQueueStore {
    static final class Task {
        final String id, location, playlist, token;
        final boolean notify;
        final long seq;

        Task(String id, String location, String playlist, boolean notify) {
            this(id, location, playlist, notify, java.util.UUID.randomUUID().toString(), 0L);
        }

        private Task(String id, String location, String playlist, boolean notify, String token, long seq) {
            if (id == null || !id.matches("[0-9]+")) throw new IllegalArgumentException("Invalid track id");
            this.id = id;
            this.location = location;
            this.playlist = playlist;
            this.notify = notify;
            this.token = token;
            this.seq = seq;
        }
    }

    private final File directory;
    private Map<String, Task> tasks;
    private long nextSeq;

    DownloadQueueStore(File directory) { this.directory = directory; }

    synchronized boolean put(Task task) throws IOException {
        load();
        if (tasks.containsKey(task.id)) return false;
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create download queue");
        long seq = ++nextSeq;
        Task stored = new Task(task.id, task.location, task.playlist, task.notify, task.token, seq);
        try {
            JSONObject json = new JSONObject().put("id", stored.id).put("token", stored.token).put("location", stored.location)
                    .put("notify", stored.notify).put("seq", stored.seq)
                    .put("playlist", stored.playlist == null ? JSONObject.NULL : stored.playlist);
            AtomicFiles.write(new File(directory, stored.id + ".part"), file(stored.id),
                    json.toString().getBytes(StandardCharsets.UTF_8));
            tasks.put(stored.id, stored);
            return true;
        } catch (org.json.JSONException ex) { throw new IOException(ex); }
    }

    synchronized void remove(String id) throws IOException {
        load();
        if (!tasks.containsKey(id)) return;
        File file = file(id);
        if (file.exists() && !file.delete()) throw new IOException("Cannot remove queued download " + id);
        tasks.remove(id);
    }

    synchronized List<Task> snapshot() throws IOException { load(); return new ArrayList<>(tasks.values()); }
    synchronized boolean contains(String id) throws IOException { load(); return tasks.containsKey(id); }
    synchronized boolean contains(Task task) throws IOException {
        load();
        Task saved = tasks.get(task.id);
        return saved != null && saved.token.equals(task.token);
    }
    synchronized void remove(Task task) throws IOException { if (contains(task)) remove(task.id); }
    synchronized boolean isEmpty() throws IOException { load(); return tasks.isEmpty(); }

    private File file(String id) { return new File(directory, id + ".json"); }

    private void load() throws IOException {
        if (tasks != null) return;
        Map<String, Task> found = new LinkedHashMap<>();
        File[] files = directory.listFiles((dir, name) -> name.matches("[0-9]+\\.json"));
        if (files == null && directory.exists()) throw new IOException("Cannot read download queue");
        if (files != null) {
            java.util.Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified).thenComparing(File::getName));
            List<Task> loaded = new ArrayList<>();
            long maxSeq = 0L;
            for (File file : files) {
                try {
                    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                    try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
                        byte[] buffer = new byte[1024];
                        for (int count; (count = input.read(buffer)) != -1;) bytes.write(buffer, 0, count);
                    }
                    String text = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                    JSONObject json = new JSONObject(text);
                    long seq = json.optLong("seq", 0L);
                    Task task = new Task(json.getString("id"), json.getString("location"),
                            json.isNull("playlist") ? null : json.getString("playlist"), json.optBoolean("notify"),
                            json.getString("token"), seq);
                    if (!file.getName().equals(task.id + ".json")) throw new IOException("Mismatched queued track");
                    if (seq > maxSeq) maxSeq = seq;
                    loaded.add(task);
                } catch (IOException | org.json.JSONException | IllegalArgumentException ex) {
                    // A single damaged queue file must not permanently brick all future downloads.
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
            }
            loaded.sort(java.util.Comparator.comparingLong(t -> t.seq));
            for (Task task : loaded) found.put(task.id, task);
            nextSeq = maxSeq;
        }
        tasks = found;
    }
}
