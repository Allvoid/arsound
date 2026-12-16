package app.revanced.extension.soundcloud.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class ApiBodyTest {
    @Test
    public void utf8CharacterCanSpanBlocks() throws Exception {
        String text = new String(new char[16383]).replace('\0', 'x') + "\u20ac\n\u0434";
        assertEquals(text, DownloadTrackPatch.readApiBody(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    public void aSingleLineIsLimitedInBytesBeforeDecoding() throws Exception {
        int limit = 32 * 1024 * 1024;
        byte[] bytes = new byte[limit + 1];
        for (int i = 0; i < limit; i += 2) {
            bytes[i] = (byte) 0xc3;
            bytes[i + 1] = (byte) 0xa9;
        }
        bytes[limit] = 'x';
        try {
            DownloadTrackPatch.readApiBody(new ByteArrayInputStream(bytes));
            fail("Accepted more than 32 MiB");
        } catch (IOException expected) {
            assertEquals("The API answer is too big", expected.getMessage());
        }
    }
}
