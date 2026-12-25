package app.revanced.extension.soundcloud.login;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SignInHelpTest {

    @Test
    public void detectsSplitTunnelVpnOnlyWhenActiveRouteLacksVpn() {
        assertTrue(SignInHelp.isSplitTunnelVpn(false, true));
        assertFalse(SignInHelp.isSplitTunnelVpn(true, true));
        assertFalse(SignInHelp.isSplitTunnelVpn(false, false));
        assertFalse(SignInHelp.isSplitTunnelVpn(true, false));
    }

    @Test
    public void noConnectionBeforeOpeningBrowserHasItsOwnHint() {
        assertEquals(SignInHelp.FailureHint.OFFLINE, SignInHelp.failureHint("NetworkUnavailable"));
    }

    @Test
    public void onlyTokenFetchFailureGetsTokenAdvice() {
        assertEquals(SignInHelp.FailureHint.TOKEN, SignInHelp.failureHint("WebAuthError$FailedToFetchToken"));
        assertEquals(SignInHelp.FailureHint.NETWORK, SignInHelp.failureHint("WebAuthError$NetworkError"));
        assertEquals(SignInHelp.FailureHint.NONE, SignInHelp.failureHint("SignUpError$EmailError$Taken"));
        assertEquals(SignInHelp.FailureHint.NONE, SignInHelp.failureHint(null));
    }
}
