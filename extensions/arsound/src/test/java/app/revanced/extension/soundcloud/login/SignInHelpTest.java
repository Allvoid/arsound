package app.revanced.extension.soundcloud.login;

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
    public void recognizesTokenFetchAndNetworkAuthFailures() {
        assertTrue(SignInHelp.isTokenFetchOrNetworkFailure(": WebAuthError$FailedToFetchToken \"Failed to fetch auth token\""));
        assertTrue(SignInHelp.isTokenFetchOrNetworkFailure(": WebAuthError$NetworkError"));
        assertTrue(SignInHelp.isTokenFetchOrNetworkFailure("NetworkUnavailable"));
        assertFalse(SignInHelp.isTokenFetchOrNetworkFailure(": SignUpError$EmailError$Taken"));
        assertFalse(SignInHelp.isTokenFetchOrNetworkFailure(null));
    }
}
