package app.revanced.extension.soundcloud.recommendations;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.network.RegionGuard;

/**
 * The small covers of the tracks the wave played, for {@link WavePage}: SoundCloud's own 100-pixel picture of each, read
 * from its picture server and kept in memory while the app runs. Two at a time, so a long list does not hold the
 * network up. The image view remembers which cover it waits for, so a row given another track does not get the old one.
 */
final class WaveCovers {
    /** SoundCloud's name of its 100 by 100 pixel cover, put in place of {@code {size}} in the address template. */
    private static final String SIZE = "large";

    private static final int MAX_DECODE_DIM = 256;
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final LruCache<String, Bitmap> cache = new LruCache<>(48);
    private static final ExecutorService loaders = Executors.newFixedThreadPool(2);
    private static final Map<String, List<WeakReference<ImageView>>> inFlight = new ConcurrentHashMap<>();

    private WaveCovers() {
    }

    /**
     * The address of a track's small cover from SoundCloud's template (the database's, with {@code {size}} in it) or
     * from a ready address (the API's, already in the small size); null without either.
     */
    static String address(String template) {
        if (template == null || template.isEmpty() || !template.startsWith("https://")) return null;
        return template.replace("{size}", SIZE);
    }

    /** Shows the cover at {@code address} in the view, at once when it was loaded before. */
    static void show(ImageView view, String address) {
        view.setTag(address);
        view.setImageDrawable(null);
        if (address == null) return;
        Bitmap known = cache.get(address);
        if (known != null) {
            view.setImageBitmap(known);
            return;
        }
        boolean start = false;
        synchronized (inFlight) {
            List<WeakReference<ImageView>> waiters = inFlight.get(address);
            if (waiters == null) {
                waiters = new ArrayList<>();
                inFlight.put(address, waiters);
                start = true;
            }
            waiters.add(new WeakReference<>(view));
        }
        if (!start) return;
        loaders.execute(() -> {
            Bitmap bitmap = load(address);
            List<WeakReference<ImageView>> waiters;
            synchronized (inFlight) {
                waiters = inFlight.remove(address);
            }
            if (bitmap == null) return;
            cache.put(address, bitmap);
            Utils.runOnMainThread(() -> {
                if (waiters == null) return;
                for (WeakReference<ImageView> ref : waiters) {
                    ImageView target = ref.get();
                    if (target != null && address.equals(target.getTag())) target.setImageBitmap(bitmap);
                }
            });
        });
    }

    private static Bitmap load(String address) {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(address);
            RegionGuard.throwIfBlocked(url.getHost());
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(8000);
            if (connection.getResponseCode() != 200) return null;
            byte[] bytes;
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[16 * 1024];
                int read;
                int total = 0;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > MAX_BYTES) return null;
                    out.write(buffer, 0, read);
                }
                bytes = out.toByteArray();
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            while ((bounds.outWidth / sample) > MAX_DECODE_DIM * 2 || (bounds.outHeight / sample) > MAX_DECODE_DIM * 2) {
                sample *= 2;
            }
            BitmapFactory.Options decode = new BitmapFactory.Options();
            decode.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, decode);
        } catch (Exception ex) {
            Logger.printDebug(() -> "My Wave: cover not loaded: " + ex);
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
