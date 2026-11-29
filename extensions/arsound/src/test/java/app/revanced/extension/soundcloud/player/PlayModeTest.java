package app.revanced.extension.soundcloud.player;

import static org.junit.Assert.assertEquals;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Locale;

public class PlayModeTest {
    private Locale saved;

    @Before
    public void saveLocale() {
        saved = Locale.getDefault();
    }

    @After
    public void restoreLocale() {
        Locale.setDefault(saved);
    }

    @Test
    public void modesGoRoundInTheOrderOfTheButton() {
        assertEquals(PlayMode.REPEAT_ALL, PlayMode.ORDER.next());
        assertEquals(PlayMode.REPEAT_ONE, PlayMode.REPEAT_ALL.next());
        assertEquals(PlayMode.SHUFFLE, PlayMode.REPEAT_ONE.next());
        assertEquals(PlayMode.SHUFFLE_REPEAT_ALL, PlayMode.SHUFFLE.next());
        assertEquals(PlayMode.ORDER, PlayMode.SHUFFLE_REPEAT_ALL.next());
    }

    @Test
    public void shuffledQueueSeparatesRepeatAllFromPlainShuffle() {
        assertEquals(PlayMode.SHUFFLE, PlayMode.of(true, null));
        assertEquals(PlayMode.SHUFFLE, PlayMode.of(true, "REPEAT_NONE"));
        assertEquals(PlayMode.SHUFFLE, PlayMode.of(true, "REPEAT_ONE"));
        assertEquals(PlayMode.SHUFFLE_REPEAT_ALL, PlayMode.of(true, "REPEAT_ALL"));
    }

    @Test
    public void repeatSettingGivesTheMode() {
        assertEquals(PlayMode.REPEAT_ALL, PlayMode.of(false, "REPEAT_ALL"));
        assertEquals(PlayMode.REPEAT_ONE, PlayMode.of(false, "REPEAT_ONE"));
        assertEquals(PlayMode.ORDER, PlayMode.of(false, "REPEAT_NONE"));
        assertEquals(PlayMode.ORDER, PlayMode.of(false, "something new"));
    }

    @Test
    public void titleFollowsTheLanguage() {
        Locale.setDefault(new Locale("ru"));
        assertEquals("Вперемешку", PlayMode.SHUFFLE.title());
        assertEquals("Вперемешку по кругу", PlayMode.SHUFFLE_REPEAT_ALL.title());
        Locale.setDefault(Locale.ENGLISH);
        assertEquals("Repeat track", PlayMode.REPEAT_ONE.title());
        assertEquals("Shuffle & repeat", PlayMode.SHUFFLE_REPEAT_ALL.title());
    }

    @Test
    public void iconNamesAreTheOnesTheResourcesUse() {
        assertEquals("arsound_play_mode_order", PlayMode.ORDER.icon);
        assertEquals("arsound_play_mode_repeat_all", PlayMode.REPEAT_ALL.icon);
        assertEquals("arsound_play_mode_repeat_one", PlayMode.REPEAT_ONE.icon);
        assertEquals("arsound_play_mode_shuffle", PlayMode.SHUFFLE.icon);
        assertEquals("arsound_play_mode_shuffle_repeat_all", PlayMode.SHUFFLE_REPEAT_ALL.icon);
    }
}
