package app.revanced.extension.soundcloud.widget;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WidgetDiagnosticsTest {

    @Test
    public void skipsBroadcastWithMissingIntentOrDeferredAction() {
        assertTrue(WidgetDiagnostics.shouldSkipTap(false, null));
        assertTrue(WidgetDiagnostics.shouldSkipTap(true, null));
        assertFalse(WidgetDiagnostics.shouldSkipTap(true, "PLAY_PAUSE"));
    }
}
