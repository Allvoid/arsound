package app.revanced.extension.soundcloud.scrobble;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/** Durable FIFO queues for both services. Only the head of a queue needs to be in memory. */
final class ListenQueue extends SQLiteOpenHelper {
    static final String LISTENBRAINZ = "lb";
    static final String LASTFM = "lf";
    private static final String LEGACY_MARK = "counted_listen";
    private static final String TABLE = "listens";
    private static final String CHANNEL = "channel = ?";
    private static final String[] HEAD = {"id", "owner", "artist", "title", "listened_at", "duration_ms"};

    private final SharedPreferences preferences;

    ListenQueue(Context context, SharedPreferences preferences) {
        super(context, new File(context.getDir("arsound_scrobble", Context.MODE_PRIVATE), "queue.db").getPath(),
                null, 1);
        this.preferences = preferences;
    }

    void open() {
        // SQLiteOpenHelper commits onCreate before returning. After a crash here, reopening the database
        // skips onCreate, so an already migrated listen cannot be imported a second time.
        getWritableDatabase();
        preferences.edit().remove(LISTENBRAINZ + "_queue").remove(LASTFM + "_queue").remove(LEGACY_MARK).apply();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE listens (id INTEGER PRIMARY KEY AUTOINCREMENT, channel TEXT NOT NULL,"
                + " owner TEXT NOT NULL, artist TEXT NOT NULL, title TEXT NOT NULL,"
                + " listened_at INTEGER NOT NULL, duration_ms INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX listens_by_channel ON listens (channel, id)");
        db.execSQL("CREATE INDEX listens_by_age ON listens (channel, listened_at)");
        db.execSQL("CREATE TABLE last_counted (id INTEGER PRIMARY KEY, mark TEXT NOT NULL)");
        migrate(db, LISTENBRAINZ);
        migrate(db, LASTFM);
        String mark = preferences.getString(LEGACY_MARK, null);
        if (mark != null) writeMark(db, mark);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("No scrobble queue migration from version " + oldVersion);
    }

    static final class Pending {
        final long id;
        final ScrobbleListen listen;

        Pending(long id, ScrobbleListen listen) {
            this.id = id;
            this.listen = listen;
        }
    }

    int size(String channel) {
        return (int) DatabaseUtils.queryNumEntries(getReadableDatabase(), TABLE, CHANNEL, new String[]{channel});
    }

    /** Saves the mark and both services' entries in one transaction. Each channel belongs to one account. */
    void add(ScrobbleListen listen, String mark, Map<String, String> owners) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (Map.Entry<String, String> entry : owners.entrySet()) {
                String channel = entry.getKey();
                String owner = entry.getValue();
                String[] args = {channel};
                try (Cursor head = db.query(TABLE, new String[]{"owner"}, CHANNEL, args, null, null, "id", "1")) {
                    if (head.moveToFirst() && !owner.equals(head.getString(0))) db.delete(TABLE, CHANNEL, args);
                }
                insert(db, channel, owner, listen);
            }
            writeMark(db, mark);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    String countedMark() {
        try (Cursor row = getReadableDatabase().rawQuery("SELECT mark FROM last_counted WHERE id = 1", null)) {
            return row.moveToFirst() ? row.getString(0) : null;
        }
    }

    Pending peek(String channel, String owner) {
        SQLiteDatabase db = getWritableDatabase();
        String[] args = {channel};
        try (Cursor row = db.query(TABLE, HEAD, CHANNEL, args, null, null, "id", "1")) {
            if (!row.moveToFirst()) return null;
            if (owner.equals(row.getString(1))) {
                return new Pending(row.getLong(0), new ScrobbleListen(row.getString(2), row.getString(3),
                        row.getLong(4), row.getLong(5)));
            }
        }
        clear(channel);
        return null;
    }

    /** Removes the exact row sent, even if the queue was cleared and refilled while it was in flight. */
    void remove(String channel, long id) {
        getWritableDatabase().delete(TABLE, CHANNEL + " AND id = ?", new String[]{channel, Long.toString(id)});
    }

    void dropOlderThan(String channel, long oldestSeconds) {
        getWritableDatabase().delete(TABLE, CHANNEL + " AND listened_at < ?",
                new String[]{channel, Long.toString(oldestSeconds)});
    }

    void clear(String channel) {
        getWritableDatabase().delete(TABLE, CHANNEL, new String[]{channel});
    }

    private static void writeMark(SQLiteDatabase db, String mark) {
        db.execSQL("INSERT OR REPLACE INTO last_counted (id, mark) VALUES (1, ?)", new Object[]{mark});
    }

    private static void insert(SQLiteDatabase db, String channel, String owner, ScrobbleListen listen) {
        db.execSQL("INSERT INTO listens (channel, owner, artist, title, listened_at, duration_ms)"
                        + " VALUES (?, ?, ?, ?, ?, ?)",
                new Object[]{channel, owner, listen.artist, listen.title, listen.listenedAt, listen.durationMs});
    }

    /** Imports the old JSON one listen at a time inside SQLiteOpenHelper's creation transaction. */
    private void migrate(SQLiteDatabase db, String channel) {
        String text = preferences.getString(channel + "_queue", "");
        if (text.isEmpty()) return;
        String owner = "";
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if ("o".equals(name)) {
                    owner = readText(reader);
                } else if ("l".equals(name) && reader.peek() == JsonToken.BEGIN_ARRAY) {
                    reader.beginArray();
                    while (reader.hasNext()) {
                        ScrobbleListen listen = readListen(reader);
                        if (listen != null) insert(db, channel, "", listen);
                    }
                    reader.endArray();
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing queue data");
        } catch (IOException | IllegalStateException ex) {
            // The former reader treated malformed JSON as an empty queue.
            db.delete(TABLE, CHANNEL, new String[]{channel});
            return;
        }
        if (!owner.isEmpty()) {
            ContentValues values = new ContentValues(1);
            values.put("owner", owner);
            db.update(TABLE, values, CHANNEL, new String[]{channel});
        }
    }

    private static ScrobbleListen readListen(JsonReader reader) throws IOException {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return null;
        }
        String artist = "", title = "";
        long start = 0, duration = 0;
        reader.beginObject();
        while (reader.hasNext()) {
            switch (reader.nextName()) {
                case "a": artist = readText(reader); break;
                case "t": title = readText(reader); break;
                case "at": start = readLong(reader); break;
                case "d": duration = readLong(reader); break;
                default: reader.skipValue();
            }
        }
        reader.endObject();
        if (artist.isEmpty() || title.isEmpty() || start <= 0) return null;
        return new ScrobbleListen(artist, title, start, Math.max(0, duration));
    }

    private static long readLong(JsonReader reader) throws IOException {
        String text = readText(reader);
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static String readText(JsonReader reader) throws IOException {
        JsonToken token = reader.peek();
        if (token == JsonToken.STRING || token == JsonToken.NUMBER) return reader.nextString();
        if (token == JsonToken.BOOLEAN) return Boolean.toString(reader.nextBoolean());
        reader.skipValue();
        return "";
    }

    /** Keeps credentials out of queue storage. The digest also matches queues written by older versions. */
    static String ownerOf(String credential) {
        if (credential == null || credential.isEmpty()) return "";
        return Md5.hex("arsound-scrobble:" + credential);
    }

    /** MD5 as lower-case hex, the form Last.fm signatures and the owner digest use. */
    static final class Md5 {
        private Md5() {
        }

        static String hex(String text) {
            try {
                byte[] digest = MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8));
                StringBuilder out = new StringBuilder(32);
                for (byte b : digest) {
                    out.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
                }
                return out.toString();
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }
}
