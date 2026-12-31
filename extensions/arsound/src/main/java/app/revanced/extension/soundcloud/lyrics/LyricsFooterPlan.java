package app.revanced.extension.soundcloud.lyrics;

import app.revanced.extension.soundcloud.shared.Lang;

/**
 * Pure decision table for which action buttons appear for a displayed {@link Lyrics} source.
 * Keeps neural, pasted, and site-matched lyrics consistent and unit-testable without Android views.
 */
final class LyricsFooterPlan {
    final boolean pastedHeader;
    final boolean showRecognise;
    final boolean redoLanguage;
    final boolean showPaste;
    final boolean showImportFile;
    final boolean showRemove;

    private LyricsFooterPlan(boolean pastedHeader, boolean showRecognise, boolean redoLanguage,
                             boolean showPaste, boolean showImportFile, boolean showRemove) {
        this.pastedHeader = pastedHeader;
        this.showRecognise = showRecognise;
        this.redoLanguage = redoLanguage;
        this.showPaste = showPaste;
        this.showImportFile = showImportFile;
        this.showRemove = showRemove;
    }

    static LyricsFooterPlan forLyrics(Lyrics.Source source, boolean canOfferAi) {
        if (source == Lyrics.Source.PASTED || source == Lyrics.Source.PASTED_APPROX) {
            return new LyricsFooterPlan(true, false, false, true, true, true);
        }
        if (source == Lyrics.Source.NEURAL) {
            return new LyricsFooterPlan(false, true, true, true, true, false);
        }
        // Lyrics fetched from an online database (LRCLIB, NetEase, Kugou, lyrics.ovh):
        // always allow replacing wrong matches via AI recognition (when supported), pasting, or importing .yaml/.lrc.
        return new LyricsFooterPlan(false, canOfferAi, false, true, true, false);
    }

    String recogniseLabel() {
        if (!showRecognise) return null;
        return redoLanguage
                ? Lang.text("↻  Не тот язык? Распознать заново", "↻  Wrong language? Recognise again")
                : Lang.text("↻  Не тот текст? Распознать", "↻  Wrong lyrics? Recognise");
    }

    String pasteLabel() {
        return pastedHeader
                ? Lang.text("Изменить текст", "Edit the text")
                : Lang.text("Вставить свой текст", "Paste your own text");
    }

    String importLabel() {
        return Lang.text("Загрузить .yaml или .lrc", "Load .yaml or .lrc");
    }
}
