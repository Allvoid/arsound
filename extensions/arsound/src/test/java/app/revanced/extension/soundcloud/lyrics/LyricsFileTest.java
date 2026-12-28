package app.revanced.extension.soundcloud.lyrics;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

/**
 * The reader of LRCLIB's Lyricsfile: the shapes it takes (the one LRCLIB publishes and the same written by hand) and the
 * ones it refuses, each with the reason the page shows. The samples are cut from records LRCLIB really returns.
 */
public class LyricsFileTest {
    @Test
    public void pickerAcceptsLrcAndChecksRecordingLength() throws Exception {
        String text = "[ar:test]\n[00:04.20] a\n[00:09.00] b";
        LyricsFile.Result parsed = LyricsFile.parseImport(text, 10000);
        assertArrayEquals(new long[]{4200, 9000}, parsed.times);
        assertArrayEquals(new String[]{"a", "b"}, parsed.lines);
        try {
            LyricsFile.parseImport(text, 1000);
            fail();
        } catch (LyricsFile.Refused ex) {
            assertEquals(LyricsFile.Failure.OTHER_VERSION, ex.reason);
        }
    }

    /** A lyricsfile as LRCLIB writes it, with word timings: the words themselves are what a line shows. */
    private static final String WITH_WORDS = "version: '1.0'\n"
            + "metadata:\n"
            + "  title: Still Alive\n"
            + "  artist: Portal OST\n"
            + "  album: Portal OST\n"
            + "  duration_ms: 176487\n"
            + "  instrumental: false\n"
            + "  language: en\n"
            + "lines:\n"
            + "- text: This was a triumph.\n"
            + "  start_ms: 70\n"
            + "  end_ms: 1070\n"
            + "  words:\n"
            + "  - text: 'This '\n"
            + "    start_ms: 70\n"
            + "  - text: 'was '\n"
            + "    start_ms: 355\n"
            + "  - text: triumph.\n"
            + "    start_ms: 927\n"
            + "- text: 'I''m making a note here:'\n"
            + "  start_ms: 3030\n"
            + "  end_ms: 5345\n"
            + "  words:\n"
            + "  - text: 'I''m '\n"
            + "    start_ms: 3030\n"
            + "- text: HUGE SUCCESS.\n"
            + "  start_ms: 6000\n"
            + "  end_ms: 7000\n"
            + "plain: |-\n"
            + "  This was a triumph.\n"
            + "  I'm making a note here:\n"
            + "  HUGE SUCCESS.\n";

    @Test
    public void aFileWithWordTimingsIsReadByItsLines() throws Exception {
        LyricsFile.Result result = LyricsFile.parse(WITH_WORDS, 176_000);
        assertArrayEquals(new String[]{"This was a triumph.", "I'm making a note here:", "HUGE SUCCESS."}, result.lines);
        assertArrayEquals(new long[]{70, 3030, 6000}, result.times);
        assertEquals("Still Alive", result.title);
        assertEquals("Portal OST", result.artist);
        assertTrue("the file has timings for single words, for the log", result.wordLevel);
        assertEquals("I'm making a note here:", result.lines[1]);
    }

    @Test
    public void theWordsBlockBecomesTheTextThatCanBeEdited() throws Exception {
        LyricsFile.Result result = LyricsFile.parse(WITH_WORDS, 176_000);
        assertEquals("This was a triumph.\nI'm making a note here:\nHUGE SUCCESS.", result.plain);
    }

    @Test
    public void withoutThePlainBlockTheLinesMakeTheText() throws Exception {
        LyricsFile.Result result = LyricsFile.parse(WITH_WORDS.substring(0, WITH_WORDS.indexOf("plain:")), 176_000);
        assertEquals("This was a triumph.\nI'm making a note here:\nHUGE SUCCESS.", result.plain);
    }

    @Test
    public void aPauseIsKeptWhereItStands() throws Exception {
        String file = "version: '1.0'\n"
                + "metadata:\n"
                + "  duration_ms: 30000\n"
                + "lines:\n"
                + "- text: one\n"
                + "  start_ms: 1000\n"
                + "- text: ''\n"
                + "  start_ms: 2000\n"
                + "- text: two\n"
                + "  start_ms: 3000\n";
        LyricsFile.Result result = LyricsFile.parse(file, 30_000);
        assertArrayEquals(new String[]{"one", "", "two"}, result.lines);
        assertArrayEquals(new long[]{1000, 2000, 3000}, result.times);
    }

    @Test
    public void windowsLineEndingsAndAByteOrderMarkAreTaken() throws Exception {
        String file = "\uFEFFversion: '1.0'\r\nmetadata:\r\n  duration_ms: 60000\r\nlines:\r\n"
                + "- text: одна строка\r\n  start_ms: 500\r\n- text: вторая\r\n  start_ms: 2500\r\n";
        LyricsFile.Result result = LyricsFile.parse(file, 60_000);
        assertArrayEquals(new String[]{"одна строка", "вторая"}, result.lines);
        assertArrayEquals(new long[]{500, 2500}, result.times);
    }

    @Test
    public void aHandWrittenFileWithIndentedItemsIsRead() throws Exception {
        String file = "version: \"1.0\"\n"
                + "lines:\n"
                + "  - text: 'first: with a colon'\n"
                + "    start_ms: 100\n"
                + "  - text: second\n"
                + "    start_ms: '250'\n";
        LyricsFile.Result result = LyricsFile.parse(file, 0);
        assertArrayEquals(new String[]{"first: with a colon", "second"}, result.lines);
        assertArrayEquals(new long[]{100, 250}, result.times);
    }

    @Test
    public void doubleQuotedTextUnescapesWhatYamlEscapes() throws Exception {
        String file = "lines:\n- text: \"say \\\"hi\\\"\\tdear\"\n  start_ms: 10\n";
        LyricsFile.Result result = LyricsFile.parse(file, 0);
        assertEquals("say \"hi\"\tdear", result.lines[0]);
    }

    @Test
    public void anotherRecordingOfTheSongIsRefused() throws Exception {
        assertRefused(LyricsFile.Failure.OTHER_VERSION, WITH_WORDS, 60_000);
    }

    @Test
    public void aLengthThatDoesNotFitIsRefusedEvenWithoutTimesBeyondTheEnd() throws Exception {
        String file = "metadata:\n  duration_ms: 200000\nlines:\n- text: one\n  start_ms: 1000\n";
        assertRefused(LyricsFile.Failure.OTHER_VERSION, file, 60_000);
    }

    @Test
    public void aLengthThatIsCloseEnoughIsTaken() throws Exception {
        String file = "metadata:\n  duration_ms: 176487\nlines:\n- text: one\n  start_ms: 1000\n";
        assertEquals(1, LyricsFile.parse(file, 170_000).lines.length);
    }

    @Test
    public void timesGoingBackAreRefused() throws Exception {
        String file = "lines:\n- text: one\n  start_ms: 5000\n- text: two\n  start_ms: 1000\n";
        assertRefused(LyricsFile.Failure.BAD_TIMES, file, 0);
    }

    @Test
    public void aLineWithoutAStartIsRefused() throws Exception {
        String file = "lines:\n- text: one\n  start_ms: 5000\n- text: two\n";
        assertRefused(LyricsFile.Failure.BAD_TIMES, file, 0);
    }

    @Test
    public void aStartThatIsNotANumberIsRefused() throws Exception {
        assertRefused(LyricsFile.Failure.BAD_TIMES, "lines:\n- text: one\n  start_ms: soon\n", 0);
    }

    @Test
    public void aPlainTextFileIsNotALyricsfile() throws Exception {
        assertRefused(LyricsFile.Failure.NOT_LYRICSFILE, "just some words\nand more of them\n", 0);
    }

    @Test
    public void anLrcFileIsNotALyricsfile() throws Exception {
        assertRefused(LyricsFile.Failure.NOT_LYRICSFILE, "[00:12.34] I feel your breath\n[00:20.41] A soft caress\n", 0);
    }

    @Test
    public void aFileWithoutLinesIsRefused() throws Exception {
        assertRefused(LyricsFile.Failure.NO_LINES, "version: '1.0'\nmetadata:\n  title: x\nlines:\n", 0);
    }

    @Test
    public void linesWithNoWordsAtAllAreRefused() throws Exception {
        assertRefused(LyricsFile.Failure.NO_LINES, "lines:\n- text: ''\n  start_ms: 100\n", 0);
    }

    @Test
    public void anInstrumentalFileIsRefused() throws Exception {
        assertRefused(LyricsFile.Failure.INSTRUMENTAL,
                "metadata:\n  instrumental: true\nlines:\n- text: one\n  start_ms: 1\n", 0);
    }

    @Test
    public void aVersionThisReaderDoesNotKnowIsRefused() throws Exception {
        assertRefused(LyricsFile.Failure.UNSUPPORTED_VERSION,
                "version: '2.0'\nlines:\n- text: one\n  start_ms: 1\n", 0);
    }

    @Test
    public void anEmptyFileIsRefused() throws Exception {
        assertRefused(LyricsFile.Failure.EMPTY, "", 0);
    }

    @Test
    public void aFileOverTheLimitIsRefusedBeforeItIsRead() throws Exception {
        StringBuilder big = new StringBuilder(LyricsFile.MAX_CHARS + 1);
        while (big.length() < LyricsFile.MAX_CHARS + 1) big.append("x\n");
        assertRefused(LyricsFile.Failure.TOO_LARGE, big.toString(), 0);
    }

    @Test
    public void aFileWithMoreThanTwoThousandLinesIsKept() throws Exception {
        StringBuilder file = new StringBuilder("lines:\n");
        for (int i = 0; i <= 2000; i++) {
            file.append("- text: line ").append(i).append("\n  start_ms: ").append(i * 10).append("\n");
        }
        assertEquals(2001, LyricsFile.parse(file.toString(), 0).lines.length);
    }

    @Test
    public void factsOfTheSongThatMatterToNothingElseAreIgnored() throws Exception {
        String file = "version: '1.0'\n"
                + "metadata:\n"
                + "  title: x\n"
                + "  artist: y\n"
                + "  album: z\n"
                + "  language: ru\n"
                + "  offset_ms: 500\n"
                + "source: soundcloud\n"
                + "lines:\n"
                + "- text: one\n"
                + "  start_ms: 10\n"
                + "  end_ms: 20\n"
                + "  confidence: 0.9\n";
        LyricsFile.Result result = LyricsFile.parse(file, 0);
        assertEquals("one", result.lines[0]);
        assertFalse(result.wordLevel);
    }

    @Test
    public void flowStyleAndBlockScalarsFollowYaml() throws Exception {
        LyricsFile.Result result = LyricsFile.parse(
                "lines: [{text: '001', start_ms: 10.9}, {text: 'yes', start_ms: '20'}]\nplain: >-\n  a\n  b\n", 0);
        assertArrayEquals(new String[]{"001", "yes"}, result.lines);
        assertArrayEquals(new long[]{10, 20}, result.times);
        assertEquals("a b", result.plain);
    }

    private static void assertRefused(LyricsFile.Failure reason, String file, long durationMs) {
        try {
            LyricsFile.parse(file, durationMs);
            fail("the file was taken, although it should be refused: " + reason);
        } catch (LyricsFile.Refused refused) {
            assertEquals(reason, refused.reason);
        }
    }
}
