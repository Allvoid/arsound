package app.revanced.extension.soundcloud.player;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * The parts of exporting a track version that do not need Android: changing the length and pitch by resampling and
 * writing a 16-bit PCM WAV file.
 */
final class VersionExportFormat {
    private VersionExportFormat() {
    }

    /**
     * Resamples interleaved 16-bit PCM by {@code factor}, as a record played at another speed: the pitch follows the
     * speed. Slowed (0.85) makes the sound longer and lower, sped up makes it shorter and higher.
     */
    static short[] resample(short[] pcm, int channels, float factor) {
        if (channels <= 0 || pcm.length == 0) return new short[0];
        int frames = pcm.length / channels;
        if (frames == 0) return new short[0];
        if (Math.abs(factor - 1f) < 0.0001f) return pcm.clone();
        int outFrames = Math.max(1, Math.round(frames / factor));
        short[] out = new short[outFrames * channels];
        for (int i = 0; i < outFrames; i++) {
            double source = i * (double) factor;
            int from = (int) Math.floor(source);
            double t = source - from;
            int to = Math.min(frames - 1, from + 1);
            if (from >= frames) from = frames - 1;
            for (int c = 0; c < channels; c++) {
                double a = pcm[from * channels + c];
                double b = pcm[to * channels + c];
                double value = a + (b - a) * t;
                int rounded = (int) Math.round(value);
                if (rounded > 32767) rounded = 32767;
                if (rounded < -32768) rounded = -32768;
                out[i * channels + c] = (short) rounded;
            }
        }
        return out;
    }

    /** Writes a standard RIFF/WAVE file with 16-bit PCM samples. */
    static void writeWav(File file, short[] pcm, int sampleRate, int channels) throws IOException {
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(file))) {
            writeWav(out, pcm, sampleRate, channels);
        }
    }

    static void writeWav(OutputStream out, short[] pcm, int sampleRate, int channels) throws IOException {
        int dataBytes = pcm.length * 2;
        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put(new byte[]{'R', 'I', 'F', 'F'});
        header.putInt(36 + dataBytes);
        header.put(new byte[]{'W', 'A', 'V', 'E'});
        header.put(new byte[]{'f', 'm', 't', ' '});
        header.putInt(16);
        header.putShort((short) 1);
        header.putShort((short) channels);
        header.putInt(sampleRate);
        header.putInt(sampleRate * channels * 2);
        header.putShort((short) (channels * 2));
        header.putShort((short) 16);
        header.put(new byte[]{'d', 'a', 't', 'a'});
        header.putInt(dataBytes);
        out.write(header.array());
        ByteBuffer samples = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN);
        for (short sample : pcm) {
            if (samples.remaining() < 2) {
                out.write(samples.array(), 0, samples.position());
                samples.clear();
            }
            samples.putShort(sample);
        }
        if (samples.position() > 0) out.write(samples.array(), 0, samples.position());
    }
}
