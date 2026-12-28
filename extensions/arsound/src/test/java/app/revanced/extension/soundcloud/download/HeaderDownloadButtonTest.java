package app.revanced.extension.soundcloud.download;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HeaderDownloadButtonTest {

    @Test
    public void hidesButtonForMissingAndLocalOnlyPlaylists() {
        assertFalse(HeaderDownloadButton.shouldShowForPlaylist(null));
        assertFalse(HeaderDownloadButton.shouldShowForPlaylist(""));
        assertFalse(HeaderDownloadButton.shouldShowForPlaylist("900000000000001"));
        assertFalse(HeaderDownloadButton.shouldShowForPlaylist("900000000000002"));
        assertFalse(HeaderDownloadButton.shouldShowForPlaylist("900000000000003"));
        assertTrue(HeaderDownloadButton.shouldShowForPlaylist("2369486090"));
    }
}
