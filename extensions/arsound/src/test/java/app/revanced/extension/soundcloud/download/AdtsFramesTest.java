package app.revanced.extension.soundcloud.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import org.junit.Test;

public class AdtsFramesTest {
    @Test
    public void walksEveryFrameInOneTransportSampleIncludingCrc() throws Exception {
        byte[] sample = {(byte) 0xff, (byte) 0xf1, 0x60, 0x40, 1, 0, 0, 42,
                (byte) 0xff, (byte) 0xf0, 0x60, 0x40, 1, 0x40, 0, 0, 0, 43};
        ByteBuffer data = ByteBuffer.wrap(sample);
        int next = HlsDownloader.adtsFrameLength(data, 0, sample.length);
        assertEquals(8, next);
        assertEquals(sample.length, next + HlsDownloader.adtsFrameLength(data, next, sample.length));
        assertThrows(IOException.class, () -> HlsDownloader.adtsFrameLength(data, next, sample.length - 1));
        assertThrows(IOException.class, () -> HlsDownloader.adtsFrameLength(data, 1, sample.length));
        sample[6] = 1;
        assertThrows(IOException.class, () -> HlsDownloader.adtsFrameLength(data, 0, sample.length));
    }
}
