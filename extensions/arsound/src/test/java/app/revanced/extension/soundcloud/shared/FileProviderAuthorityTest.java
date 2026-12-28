package app.revanced.extension.soundcloud.shared;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class FileProviderAuthorityTest {
    @Test
    public void rewritesHardcodedSoundCloudAuthorityToCurrentPackage() {
        assertEquals(
                "com.arsound.app.fileprovider",
                FileProviderAuthority.resolveForPackage("com.arsound.app", FileProviderAuthority.ORIGINAL_AUTHORITY)
        );
        assertEquals(
                "com.example.player.fileprovider",
                FileProviderAuthority.resolveForPackage("com.example.player", FileProviderAuthority.ORIGINAL_AUTHORITY)
        );
    }

    @Test
    public void leavesOtherAuthoritiesUntouched() {
        assertEquals(
                "com.arsound.app.otherprovider",
                FileProviderAuthority.resolveForPackage("com.arsound.app", "com.arsound.app.otherprovider")
        );
        assertNull(FileProviderAuthority.resolveForPackage("com.arsound.app", null));
    }

    @Test
    public void leavesAuthorityWhenPackageMissing() {
        assertEquals(
                FileProviderAuthority.ORIGINAL_AUTHORITY,
                FileProviderAuthority.resolveForPackage("", FileProviderAuthority.ORIGINAL_AUTHORITY)
        );
        assertEquals(
                FileProviderAuthority.ORIGINAL_AUTHORITY,
                FileProviderAuthority.resolveForPackage(null, FileProviderAuthority.ORIGINAL_AUTHORITY)
        );
    }
}
