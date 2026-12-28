package app.revanced.extension.soundcloud.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.FileNotFoundException;

public class OpenChecksTest {
    @Test
    public void classifiesSecurityExceptionSeparatelyFromMissingFile() {
        int denied = OpenChecks.stateForFailure(new SecurityException("Permission Denial"));
        int missing = OpenChecks.stateForFailure(new FileNotFoundException("gone"));
        assertTrue(OpenChecks.ttlFor(denied) > OpenChecks.ttlFor(missing));
        assertTrue(OpenChecks.ttlFor(missing) > OpenChecks.GOOD_FOR_MS);
    }

    @Test
    public void cachesFailedAndDeniedRowsLongerThanOkRows() {
        int ok = 1;
        int missing = OpenChecks.stateForFailure(new FileNotFoundException("gone"));
        int denied = OpenChecks.stateForFailure(new SecurityException("denied"));

        assertFalse(OpenChecks.isFresh(OpenChecks.GOOD_FOR_MS, 0, ok));
        assertTrue(OpenChecks.isFresh(OpenChecks.GOOD_FOR_MS, 0, missing));
        assertFalse(OpenChecks.isFresh(OpenChecks.MISSING_GOOD_FOR_MS, 0, missing));
        assertTrue(OpenChecks.isFresh(OpenChecks.MISSING_GOOD_FOR_MS, 0, denied));
        assertFalse(OpenChecks.isFresh(OpenChecks.DENIED_GOOD_FOR_MS, 0, denied));
        assertEquals(OpenChecks.GOOD_FOR_MS, OpenChecks.ttlFor(ok));
    }
}
