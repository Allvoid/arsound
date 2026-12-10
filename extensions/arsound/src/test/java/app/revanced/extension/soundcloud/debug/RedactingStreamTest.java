package app.revanced.extension.soundcloud.debug;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

public class RedactingStreamTest {
    private static String write(String text, long maxBytes) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RedactingStream stream = new RedactingStream(out,
                line -> line.replace("secret", "<hidden>"), maxBytes);
        stream.write(text.getBytes(StandardCharsets.UTF_8));
        stream.finish();
        return out.toString("UTF-8");
    }

    @Test
    public void everyLineGoesThroughTheRedactor() throws Exception {
        assertEquals("one <hidden>\nsecond <hidden>\n", write("one secret\nsecond secret", 0));
    }

    @Test
    public void aLineWithoutALineBreakIsWrittenAtTheEnd() throws Exception {
        assertEquals("last <hidden>\n", write("last secret", 0));
    }

    @Test
    public void aLongLineIsKeptWhole() throws Exception {
        StringBuilder longLine = new StringBuilder();
        for (int index = 0; index < 100_000; index++) longLine.append('a');
        String text = write(longLine.toString(), 0);
        assertEquals(100_001, text.length());
        assertEquals('\n', text.charAt(text.length() - 1));
    }

    @Test
    public void theLimitStopsTheTextWithANote() throws Exception {
        StringBuilder many = new StringBuilder();
        for (int index = 0; index < 1000; index++) many.append("a line that is written\n");
        String text = write(many.toString(), 128);
        assertTrue(text, text.contains("[cut: the report is longer than"));
        assertTrue(text.length() < 300);
    }

    @Test
    public void cyrillicSurvives() throws Exception {
        assertEquals("привет, мир\n", write("привет, мир", 0));
    }

    @Test
    public void theRedactorIsNotAskedPastTheLimit() throws Exception {
        int[] asked = {0};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RedactingStream stream = new RedactingStream(out, line -> {
            asked[0]++;
            return line;
        }, 16);
        stream.write("first line is too long\nsecond\n".getBytes(StandardCharsets.UTF_8));
        stream.finish();
        assertEquals(1, asked[0]);
    }
}
