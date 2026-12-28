package app.revanced.extension.shared;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LoggerToastPolicyTest {

    @Test
    public void errorToastRequiresContextDebugAndToastSetting() {
        assertFalse(Logger.shouldShowErrorToast(false, true, true));
        assertFalse(Logger.shouldShowErrorToast(true, false, true));
        assertFalse(Logger.shouldShowErrorToast(true, true, false));
        assertFalse(Logger.shouldShowErrorToast(true, false, false));
        assertTrue(Logger.shouldShowErrorToast(true, true, true));
    }
}
