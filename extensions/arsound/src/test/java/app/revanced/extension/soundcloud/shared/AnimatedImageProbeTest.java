package app.revanced.extension.soundcloud.shared;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

public class AnimatedImageProbeTest {

    @Test
    public void detectsTwoFrameGifAndRejectsSingleFrameGif() throws Exception {
        byte[] twoFrames = buildGif(2, false);
        byte[] oneFrame = buildGif(1, false);
        byte[] twoFramesWithGct = buildGif(2, true);

        assertTrue(AnimatedImageProbe.hasAnimatedHeader(twoFrames));
        assertTrue(AnimatedImageProbe.hasAnimatedHeader(twoFramesWithGct));
        assertFalse(AnimatedImageProbe.hasAnimatedHeader(oneFrame));

        File temp = Files.createTempFile("arsound-probe", ".gif").toFile();
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(twoFrames);
            }
            assertTrue(AnimatedImageProbe.hasAnimatedHeader(temp));
            assertFalse(AnimatedImageProbe.isStillJpegOrPng(temp));
        } finally {
            temp.delete();
        }
    }

    @Test
    public void detectsAnimatedWebpViaVp8xFlagOrAnimChunk() {
        byte[] vp8xAnimated = new byte[]{
                'R', 'I', 'F', 'F', 22, 0, 0, 0, 'W', 'E', 'B', 'P',
                'V', 'P', '8', 'X', 10, 0, 0, 0,
                0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0
        };
        byte[] vp8xStill = new byte[]{
                'R', 'I', 'F', 'F', 22, 0, 0, 0, 'W', 'E', 'B', 'P',
                'V', 'P', '8', 'X', 10, 0, 0, 0,
                0x10, 0, 0, 0, 0, 0, 0, 0, 0, 0
        };
        byte[] animChunk = new byte[]{
                'R', 'I', 'F', 'F', 18, 0, 0, 0, 'W', 'E', 'B', 'P',
                'A', 'N', 'I', 'M', 6, 0, 0, 0,
                0, 0, 0, 0, 0, 0
        };

        assertTrue(AnimatedImageProbe.hasAnimatedHeader(vp8xAnimated));
        assertFalse(AnimatedImageProbe.hasAnimatedHeader(vp8xStill));
        assertTrue(AnimatedImageProbe.hasAnimatedHeader(animChunk));
    }

    @Test
    public void identifiesStillJpegAndPngHeaders() {
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0, 0, 0, 0, 0, 0, 0};
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};

        assertTrue(AnimatedImageProbe.isStillJpegOrPng(jpeg, jpeg.length));
        assertTrue(AnimatedImageProbe.isStillJpegOrPng(png, png.length));
        assertFalse(AnimatedImageProbe.hasAnimatedHeader(jpeg));
        assertFalse(AnimatedImageProbe.hasAnimatedHeader(png));
    }

    private static byte[] buildGif(int frames, boolean globalColorTable) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("GIF89a".getBytes(StandardCharsets.US_ASCII));
        // Width = 4, Height = 4
        out.write(4); out.write(0);
        out.write(4); out.write(0);
        // Packed byte: GCT flag + 2-entry table (size=0 -> 2 colors -> 6 bytes)
        out.write(globalColorTable ? 0x80 : 0x00);
        out.write(0); // bg color
        out.write(0); // aspect ratio
        if (globalColorTable) {
            for (int i = 0; i < 6; i++) out.write(0);
        }
        // Graphic Control Extension
        out.write(0x21);
        out.write(0xF9);
        out.write(4);
        out.write(0); out.write(10); out.write(0); out.write(0);
        out.write(0); // terminator

        for (int f = 0; f < frames; f++) {
            out.write(0x2C); // Image Descriptor
            for (int i = 0; i < 9; i++) out.write(0);
            out.write(2); // LZW min code size
            out.write(2); out.write(0x4C); out.write(0x01); // 1 sub-block
            out.write(0); // block terminator
        }
        out.write(0x3B); // Trailer
        return out.toByteArray();
    }
}
