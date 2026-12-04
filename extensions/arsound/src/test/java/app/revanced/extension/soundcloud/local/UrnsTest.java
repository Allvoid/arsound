package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

public class UrnsTest {
    private static String localUrn(String path) {
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(path.getBytes(StandardCharsets.UTF_8));
        return "sc-local:tracks:local_" + encoded;
    }

    @Test
    public void detectsPlainLocalFileUrns() {
        assertTrue(Urns.isLocalFileUrnText("sc-local:tracks:local_abc"));
        assertTrue(Urns.isLocalFile(localUrn("/storage/emulated/0/Music/Arsound/test.mp3")));
        assertFalse(Urns.isLocalFile("soundcloud:tracks:123456"));
        assertFalse(Urns.isLocalFile(null));
        assertFalse(Urns.isLocalFileUrnText("sc-local:playlists:900000000000001"));
    }

    @Test
    public void resolvesFileFromPlainLocalUrnIncludingUnicode() throws Exception {
        String path = "/storage/emulated/0/Music/Arsound/frederic - かなしいうれしい.mp3";
        String urn = localUrn(path);
        File resolved = Urns.fileOf(urn);
        assertEquals(new File(path), resolved);
        assertEquals(new File(path), Urns.menuFileOf(urn));
    }

    @Test
    public void returnsNullForNonLocalOrBrokenUrns() throws Exception {
        assertNull(Urns.fileOf("soundcloud:tracks:42"));
        assertNull(Urns.menuFileOf(null));
        assertNull(Urns.decodeLocalFileUrn("sc-local:tracks:local_%%%"));
    }
}
