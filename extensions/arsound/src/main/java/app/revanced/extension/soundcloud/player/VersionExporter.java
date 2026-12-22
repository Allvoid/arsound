package app.revanced.extension.soundcloud.player;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.download.DownloadTrackPatch;
import app.revanced.extension.soundcloud.local.LocalAdditions;
import app.revanced.extension.soundcloud.player.dsp.EffectParams;
import app.revanced.extension.soundcloud.player.dsp.SoftEffects;

/**
 * Renders the currently selected version of a track (speed, reverb, bass boost) into a WAV file on this phone.
 * Only local files and downloaded tracks can be exported: a stream is not downloaded here.
 */
public final class VersionExporter {
    private VersionExporter() {
    }

    /** Where the current track's bytes are, or null when it is neither an imported file nor a download. */
    static String sourceOf(String urn) {
        if (urn == null) return null;
        try {
            File imported = LocalAdditions.importedFileOf(urn);
            if (imported != null && imported.isFile()) return imported.getPath();
            String trackId = DownloadTrackPatch.parseTrackId(urn);
            if (trackId == null) return null;
            return DownloadTrackPatch.playableSource(trackId);
        } catch (Exception ex) {
            Logger.printException(() -> "Version export: could not find the track's file", ex);
            return null;
        }
    }

    /**
     * Decodes the current track, shapes it with the chosen version and saves it as WAV at {@code destination}.
     * Blocks: call off the main thread.
     *
     * @return True on success.
     */
    public static boolean exportToUri(Context context, Uri destination) {
        String urn = SlowedPlayback.currentUrn();
        if (urn == null) return false;
        String source = sourceOf(urn);
        if (source == null) return false;
        File temp = new File(context.getCacheDir(), "arsound-version-export.wav");
        try {
            EffectParams params = new EffectParams(new float[EffectParams.BANDS], 0f,
                    TrackVersions.bass().bassShelfDb(), TrackVersions.reverb().ordinal());
            int[] format = render(context, source, temp, TrackVersions.speedFactor(), params);
            if (format == null) return false;
            try (InputStream in = new FileInputStream(temp);
                 OutputStream out = context.getContentResolver().openOutputStream(destination)) {
                if (out == null) return false;
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            }
            Logger.printInfo(() -> "Version export: saved " + temp.length() + " bytes of " + urn);
            return true;
        } catch (Exception ex) {
            Logger.printException(() -> "Version export: could not write the file", ex);
            return false;
        } finally {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
        }
    }

    /** Decodes and writes the WAV; returns {sampleRate, channels} or null when the source has no audio. */
    static int[] render(Context context, String source, File out, float speedFactor, EffectParams params)
            throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            openSource(context, extractor, source);
            int track = -1;
            MediaFormat inputFormat = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    inputFormat = format;
                    break;
                }
            }
            if (track < 0 || inputFormat == null) return null;
            extractor.selectTrack(track);
            String mime = inputFormat.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(inputFormat, null, null, 0);
            codec.start();

            int sampleRate = inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                    ? inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                    ? inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            SoftEffects effects = new SoftEffects();
            effects.setParams(params);
            int effectsEncoding = SoftEffects.ENCODING_PCM_16BIT;
            boolean configured = false;
            boolean floats = false;
            ShortList samples = new ShortList();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            while (!outputDone) {
                if (!inputDone) {
                    int inputIndex = codec.dequeueInputBuffer(10_000);
                    if (inputIndex >= 0) {
                        ByteBuffer input = codec.getInputBuffer(inputIndex);
                        int size = input == null ? -1 : extractor.readSampleData(input, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int outputIndex = codec.dequeueOutputBuffer(info, 10_000);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outputFormat = codec.getOutputFormat();
                    if (outputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    }
                    if (outputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    int pcm = outputFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            ? outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
                    floats = pcm == AudioFormat.ENCODING_PCM_FLOAT;
                    effectsEncoding = floats ? SoftEffects.ENCODING_PCM_FLOAT : SoftEffects.ENCODING_PCM_16BIT;
                    effects.configure(sampleRate, channels, effectsEncoding);
                    configured = false;
                } else if (outputIndex >= 0) {
                    if (info.size > 0) {
                        ByteBuffer output = codec.getOutputBuffer(outputIndex);
                        if (output != null) {
                            if (!configured) {
                                effects.configure(sampleRate, channels, effectsEncoding);
                                configured = true;
                            }
                            byte[] bytes = new byte[info.size];
                            output.position(info.offset);
                            output.get(bytes);
                            ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
                            ByteBuffer shaped = ByteBuffer.allocate(bytes.length).order(ByteOrder.LITTLE_ENDIAN);
                            effects.process(in, shaped);
                            shaped.flip();
                            if (floats) {
                                while (shaped.remaining() >= 4) {
                                    float value = shaped.getFloat();
                                    int sample = (int) Math.round(Math.max(-1f, Math.min(1f, value)) * 32767f);
                                    samples.add((short) sample);
                                }
                            } else {
                                while (shaped.remaining() >= 2) samples.add(shaped.getShort());
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outputIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                }
            }
            short[] pcm = VersionExportFormat.resample(samples.toArray(), channels, speedFactor);
            VersionExportFormat.writeWav(out, pcm, sampleRate, channels);
            return new int[]{sampleRate, channels};
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                    codec.release();
                } catch (Exception ignored) {
                }
            }
            try {
                extractor.release();
            } catch (Exception ignored) {
            }
        }
    }

    private static void openSource(Context context, MediaExtractor extractor, String source) throws Exception {
        Uri uri = Uri.parse(source);
        if (source.startsWith("/")) {
            extractor.setDataSource(source);
        } else if ("file".equals(uri.getScheme()) && uri.getPath() != null) {
            extractor.setDataSource(uri.getPath());
        } else {
            extractor.setDataSource(context, uri, null);
        }
    }

    /** A growable array of shorts, to keep the decoded PCM without boxing. */
    private static final class ShortList {
        private short[] data = new short[64 * 1024];
        private int size;

        void add(short value) {
            if (size == data.length) data = Arrays.copyOf(data, data.length * 2);
            data[size++] = value;
        }

        short[] toArray() {
            return Arrays.copyOf(data, size);
        }
    }
}
