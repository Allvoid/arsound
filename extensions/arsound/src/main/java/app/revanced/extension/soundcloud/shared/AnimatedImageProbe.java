package app.revanced.extension.soundcloud.shared;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Pure container-header probe for animated images (GIF87a/GIF89a with 2+ frames, animated WebP).
 * Keeps detection fast and avoids decoding full bitmaps or using risky {@code ImageDecoder.setTargetSampleSize}
 * probes that fail on small GIFs.
 */
public final class AnimatedImageProbe {
    /** Cap how far we scan for a second GIF frame so huge malformed files never stall a worker thread. */
    private static final int MAX_SCAN_BYTES = 4 * 1024 * 1024;

    private AnimatedImageProbe() {
    }

    /** True if the file starts with JPEG or PNG magic bytes (definitely not an animated GIF/WebP/HEIF). */
    public static boolean isStillJpegOrPng(File file) {
        if (file == null || !file.isFile()) return false;
        byte[] head = new byte[8];
        try (InputStream in = new FileInputStream(file)) {
            int read = readFully(in, head, head.length);
            return isStillJpegOrPng(head, read);
        } catch (IOException ex) {
            return false;
        }
    }

    static boolean isStillJpegOrPng(byte[] head, int length) {
        if (length >= 3 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xD8 && (head[2] & 0xFF) == 0xFF) {
            return true;
        }
        return length >= 8
                && (head[0] & 0xFF) == 0x89 && head[1] == 'P' && head[2] == 'N' && head[3] == 'G'
                && head[4] == 0x0D && head[5] == 0x0A && head[6] == 0x1A && head[7] == 0x0A;
    }

    /** True when the file's container header indicates an animated GIF (2+ frames) or animated WebP. */
    public static boolean hasAnimatedHeader(File file) {
        if (file == null || !file.isFile()) return false;
        try (InputStream in = new BufferedInputStream(new FileInputStream(file), 16 * 1024)) {
            return hasAnimatedHeader(in);
        } catch (IOException ex) {
            return false;
        }
    }

    public static boolean hasAnimatedHeader(byte[] data) {
        if (data == null || data.length < 12) return false;
        try {
            return hasAnimatedHeader(new ByteArrayInputStream(data));
        } catch (IOException ex) {
            return false;
        }
    }

    private static boolean hasAnimatedHeader(InputStream raw) throws IOException {
        BoundedInput in = new BoundedInput(raw, MAX_SCAN_BYTES);
        byte[] head = new byte[12];
        if (readFully(in, head, 12) < 12) return false;

        if (isGifHeader(head)) {
            return isAnimatedGif(in, head);
        }
        if (isWebpHeader(head)) {
            return isAnimatedWebp(in);
        }
        return false;
    }

    private static boolean isGifHeader(byte[] h) {
        return h[0] == 'G' && h[1] == 'I' && h[2] == 'F' && h[3] == '8'
                && (h[4] == '7' || h[4] == '9') && h[5] == 'a';
    }

    private static boolean isWebpHeader(byte[] h) {
        return h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P';
    }

    /**
     * Walks GIF blocks after the first 12 bytes (6-byte header + 6 bytes of the 7-byte Logical Screen Descriptor).
     * Returns true as soon as a second Image Descriptor (0x2C) is seen.
     */
    private static boolean isAnimatedGif(BoundedInput in, byte[] head) throws IOException {
        // Logical Screen Descriptor bytes 6..12: head[6..11] already read; byte 10 is packed fields; read byte 12 (aspect ratio).
        int packed = head[10] & 0xFF;
        if (in.readByte() < 0) return false;
        if ((packed & 0x80) != 0) {
            int tableBytes = 3 * (1 << ((packed & 0x07) + 1));
            if (!in.skipBytes(tableBytes)) return false;
        }

        int frames = 0;
        while (true) {
            int block = in.readByte();
            if (block < 0 || block == 0x3B) return false; // EOF or trailer
            if (block == 0x2C) {
                frames++;
                if (frames >= 2) return true;
                // Image Descriptor: 9 bytes (left, top, width, height, packed)
                byte[] desc = new byte[9];
                if (readFully(in, desc, 9) < 9) return false;
                int localPacked = desc[8] & 0xFF;
                if ((localPacked & 0x80) != 0) {
                    int localTableBytes = 3 * (1 << ((localPacked & 0x07) + 1));
                    if (!in.skipBytes(localTableBytes)) return false;
                }
                // LZW Minimum Code Size + sub-blocks
                if (in.readByte() < 0) return false;
                if (!skipGifSubBlocks(in)) return false;
            } else if (block == 0x21) {
                // Extension: 1 label byte + sub-blocks
                if (in.readByte() < 0) return false;
                if (!skipGifSubBlocks(in)) return false;
            } else if (block == 0x00) {
                // Stray padding byte seen in some real-world GIFs.
                continue;
            } else {
                return false;
            }
        }
    }

    private static boolean skipGifSubBlocks(BoundedInput in) throws IOException {
        while (true) {
            int size = in.readByte();
            if (size < 0) return false;
            if (size == 0) return true;
            if (!in.skipBytes(size)) return false;
        }
    }

    private static boolean isAnimatedWebp(BoundedInput in) throws IOException {
        byte[] chunkHeader = new byte[8];
        while (readFully(in, chunkHeader, 8) == 8) {
            long size = (chunkHeader[4] & 0xFFL)
                    | ((chunkHeader[5] & 0xFFL) << 8)
                    | ((chunkHeader[6] & 0xFFL) << 16)
                    | ((chunkHeader[7] & 0xFFL) << 24);
            boolean isVp8x = chunkHeader[0] == 'V' && chunkHeader[1] == 'P'
                    && chunkHeader[2] == '8' && chunkHeader[3] == 'X';
            boolean isAnim = chunkHeader[0] == 'A' && chunkHeader[1] == 'N'
                    && chunkHeader[2] == 'I' && chunkHeader[3] == 'M';
            if (isAnim) return true;
            if (isVp8x && size >= 1) {
                int flags = in.readByte();
                if (flags < 0) return false;
                if ((flags & 0x02) != 0) return true;
                long remaining = size - 1 + (size & 1L);
                if (!in.skipBytes(remaining)) return false;
            } else {
                long padded = size + (size & 1L);
                if (!in.skipBytes(padded)) return false;
            }
        }
        return false;
    }

    private static int readFully(InputStream in, byte[] buf, int len) throws IOException {
        int offset = 0;
        while (offset < len) {
            int n = in.read(buf, offset, len - offset);
            if (n < 0) break;
            offset += n;
        }
        return offset;
    }

    private static final class BoundedInput extends InputStream {
        private final InputStream delegate;
        private long remaining;

        BoundedInput(InputStream delegate, long limit) {
            this.delegate = delegate;
            this.remaining = limit;
        }

        int readByte() throws IOException {
            if (remaining <= 0) return -1;
            int value = delegate.read();
            if (value >= 0) remaining--;
            return value;
        }

        boolean skipBytes(long count) throws IOException {
            if (count < 0 || count > remaining) return false;
            byte[] scratch = new byte[(int) Math.min(count, 4096)];
            long left = count;
            while (left > 0) {
                int n = delegate.read(scratch, 0, (int) Math.min(left, scratch.length));
                if (n <= 0) return false;
                left -= n;
                remaining -= n;
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            return readByte();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int capped = (int) Math.min(len, remaining);
            int n = delegate.read(b, off, capped);
            if (n > 0) remaining -= n;
            return n;
        }
    }
}
