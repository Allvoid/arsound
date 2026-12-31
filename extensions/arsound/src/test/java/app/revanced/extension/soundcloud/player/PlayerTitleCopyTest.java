package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PlayerTitleCopyTest {
    @Test
    public void formatsArtistAndTitleTogether() {
        assertEquals("Кино — Группа крови", PlayerTitleCopy.formatTrackText("Кино", "Группа крови"));
        assertEquals(
                "ASinelessDemon — Конец Солнечных Дней - Рассвет",
                PlayerTitleCopy.formatTrackText("ASinelessDemon", "Конец Солнечных Дней - Рассвет")
        );
    }

    @Test
    public void avoidsDuplicatingArtistWhenAlreadyPrefixOfTitle() {
        assertEquals("Кино - Группа крови", PlayerTitleCopy.formatTrackText("Кино", "Кино - Группа крови"));
        assertEquals("Кино — Группа крови", PlayerTitleCopy.formatTrackText("кино", "Кино — Группа крови"));
    }

    @Test
    public void handlesMissingOrWhitespaceFields() {
        assertEquals("Solo Title", PlayerTitleCopy.formatTrackText(null, "  Solo\n\tTitle  "));
        assertEquals("Only Artist", PlayerTitleCopy.formatTrackText("  Only   Artist ", "   "));
        assertNull(PlayerTitleCopy.formatTrackText(null, null));
        assertNull(PlayerTitleCopy.formatTrackText("  ", "\n"));
    }
}
