package app.revanced.extension.soundcloud.debug;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class MasksTest {
    @Test
    public void theLongestWordIsHiddenFirst() {
        assertEquals("signed in as <account>",
                Masks.mask("signed in as nickname-123", Arrays.asList("nickname", "nickname-123"), "<account>"));
    }

    @Test
    public void theCaseDoesNotMatter() {
        assertEquals("<account>@Example.com", Masks.mask("NickName@Example.com",
                Collections.singletonList("nickname"), "<account>"));
        assertEquals("привет, <account>!", Masks.mask("привет, МАША!", Collections.singletonList("Маша"), "<account>"));
    }

    @Test
    public void aShortWordIsKept() {
        assertEquals("ab and abc", Masks.mask("ab and abc", Collections.singletonList("ab"), "<x>"));
    }

    @Test
    public void theReplacementIsTakenLiterally() {
        assertEquals("$1 $1", Masks.mask("secret secret", Collections.singletonList("secret"), "$1"));
    }

    @Test
    public void everyWordIsHidden() {
        assertEquals("<email> / <account>",
                Masks.mask("me@example.com / nickname", Arrays.asList("me@example.com", "nickname"), "<x>")
                        .replace("<x> / <x>", "<email> / <account>"));
    }

    @Test
    public void noWordsLeaveTheTextAsItIs() {
        assertEquals("nothing", Masks.mask("nothing", Collections.emptyList(), "<x>"));
    }
}
