package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.Test;

public class VersionExportFormatTest {
    @Test
    public void slowedVersionIsLongerAndSpedUpIsShorter() {
        short[] stereo = new short[200]; // 100 frames
        for (int i = 0; i < 100; i++) {
            stereo[i * 2] = (short) i;
            stereo[i * 2 + 1] = (short) -i;
        }
        short[] slowed = VersionExportFormat.resample(stereo, 2, 0.8f);
        assertEquals(125 * 2, slowed.length);
        short[] sped = VersionExportFormat.resample(stereo, 2, 1.25f);
        assertEquals(80 * 2, sped.length);
        assertArrayEquals(stereo, VersionExportFormat.resample(stereo, 2, 1f));
    }

    @Test
    public void resampleKeepsTheChannelsAndInterpolates() {
        short[] mono = {0, 1000, 2000, 3000};
        short[] half = VersionExportFormat.resample(mono, 1, 0.5f);
        assertEquals(8, half.length);
        assertEquals(0, half[0]);
        assertEquals(500, half[1]);
        assertEquals(1000, half[2]);
        assertEquals(0, VersionExportFormat.resample(new short[0], 2, 0.8f).length);
    }

    @Test
    public void wavHeaderDescribesThePcm() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        short[] pcm = {1, -2, 3, -4};
        VersionExportFormat.writeWav(out, pcm, 44100, 2);
        byte[] bytes = out.toByteArray();
        assertEquals(44 + pcm.length * 2, bytes.length);
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals('R', buffer.get(0));
        assertEquals('I', buffer.get(1));
        assertEquals('F', buffer.get(2));
        assertEquals('F', buffer.get(3));
        assertEquals(36 + pcm.length * 2, buffer.getInt(4));
        assertEquals(1, buffer.getShort(20)); // PCM
        assertEquals(2, buffer.getShort(22)); // channels
        assertEquals(44100, buffer.getInt(24));
        assertEquals(44100 * 4, buffer.getInt(28));
        assertEquals(16, buffer.getShort(34));
        assertEquals(pcm.length * 2, buffer.getInt(40));
        assertEquals(1, buffer.getShort(44));
        assertEquals(-2, buffer.getShort(46));
        assertTrue(bytes.length > 44);
    }
}
