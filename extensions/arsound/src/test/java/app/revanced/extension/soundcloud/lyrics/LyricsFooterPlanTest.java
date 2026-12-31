package app.revanced.extension.soundcloud.lyrics;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LyricsFooterPlanTest {

    @Test
    public void siteLyricsOfferRecognisePasteAndFileImport() {
        Lyrics.Source[] siteSources = {
                Lyrics.Source.LRCLIB, Lyrics.Source.NETEASE, Lyrics.Source.KUGOU, Lyrics.Source.OVH
        };
        for (Lyrics.Source source : siteSources) {
            LyricsFooterPlan withAi = LyricsFooterPlan.forLyrics(source, true);
            assertFalse(withAi.pastedHeader);
            assertTrue(withAi.showRecognise);
            assertFalse(withAi.redoLanguage);
            assertTrue(withAi.showPaste);
            assertTrue(withAi.showImportFile);
            assertFalse(withAi.showRemove);
            assertNotNull(withAi.recogniseLabel());
            assertTrue(withAi.recogniseLabel().contains("Не тот текст") || withAi.recogniseLabel().contains("Wrong lyrics"));

            LyricsFooterPlan withoutAi = LyricsFooterPlan.forLyrics(source, false);
            assertFalse(withoutAi.showRecognise);
            assertNull(withoutAi.recogniseLabel());
            assertTrue(withoutAi.showPaste);
            assertTrue(withoutAi.showImportFile);
        }
    }

    @Test
    public void neuralLyricsKeepWrongLanguageRedoAndPasteAndFileImport() {
        LyricsFooterPlan plan = LyricsFooterPlan.forLyrics(Lyrics.Source.NEURAL, true);
        assertFalse(plan.pastedHeader);
        assertTrue(plan.showRecognise);
        assertTrue(plan.redoLanguage);
        assertTrue(plan.showPaste);
        assertTrue(plan.showImportFile);
        assertFalse(plan.showRemove);
        assertTrue(plan.recogniseLabel().contains("Не тот язык") || plan.recogniseLabel().contains("Wrong language"));
    }

    @Test
    public void pastedLyricsKeepHeaderWithEditImportAndRemove() {
        for (Lyrics.Source source : new Lyrics.Source[]{Lyrics.Source.PASTED, Lyrics.Source.PASTED_APPROX}) {
            LyricsFooterPlan plan = LyricsFooterPlan.forLyrics(source, true);
            assertTrue(plan.pastedHeader);
            assertFalse(plan.showRecognise);
            assertTrue(plan.showPaste);
            assertTrue(plan.showImportFile);
            assertTrue(plan.showRemove);
        }
    }
}
