package app.revanced.extension.soundcloud.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

import org.junit.Test;

public class LocalCoversTest {
    @Test
    public void coverFileForUrlAcceptsStoredCoverAndRejectsEverythingElse() throws Exception {
        File filesDir = Files.createTempDirectory("arsound-local-covers").toFile();
        File coversDir = new File(filesDir, "arsound/covers");
        File subDir = new File(coversDir, "sub");
        File cover = new File(coversDir, "0123456789abcdef.jpg");
        File tmp = new File(coversDir, "0123456789abcdef.tmp");
        File nested = new File(subDir, "nested.jpg");
        File outside = new File(filesDir, "outside.jpg");
        try {
            subDir.mkdirs();
            writeByte(cover);
            writeByte(tmp);
            writeByte(nested);
            writeByte(outside);

            File canonicalCover = cover.getCanonicalFile();
            String coverUri = cover.toURI().toString();
            String coverPath = coverUri.replaceFirst("^file:/+", "/");

            assertEquals(canonicalCover, LocalCovers.coverFileForUrl(filesDir, coverUri));
            assertEquals(canonicalCover, LocalCovers.coverFileForUrl(filesDir, "file://" + coverPath));
            // UriToUrlMapperKt.d can emit "file://null/..." when the source file: URI has no host.
            assertEquals(canonicalCover, LocalCovers.coverFileForUrl(filesDir, "file://null" + coverPath));
            assertEquals(canonicalCover, LocalCovers.coverFileForUrl(filesDir, coverUri + "?_HOST_=&_PROTOCOL_=file"));

            assertNull(LocalCovers.coverFileForUrl(null, coverUri));
            assertNull(LocalCovers.coverFileForUrl(filesDir, null));
            assertNull(LocalCovers.coverFileForUrl(filesDir, ""));
            assertNull(LocalCovers.coverFileForUrl(filesDir, "https://i1.sndcdn.com/artworks-abc-t500x500.jpg"));
            assertNull(LocalCovers.coverFileForUrl(filesDir, "file://evil.com" + coverPath));
            assertNull(LocalCovers.coverFileForUrl(filesDir, tmp.toURI().toString()));
            assertNull(LocalCovers.coverFileForUrl(filesDir, nested.toURI().toString()));
            assertNull(LocalCovers.coverFileForUrl(filesDir, outside.toURI().toString()));
            assertNull(LocalCovers.coverFileForUrl(filesDir, new File(coversDir, "missing.jpg").toURI().toString()));
            assertNull(LocalCovers.coverFileForUrl(filesDir, coversDir.toURI().toString() + "/../../outside.jpg"));
            assertNull(LocalCovers.coverFileForUrl(filesDir, "file://[invalid"));
        } finally {
            outside.delete();
            nested.delete();
            subDir.delete();
            tmp.delete();
            cover.delete();
            coversDir.delete();
            new File(filesDir, "arsound").delete();
            filesDir.delete();
        }
    }

    @Test
    public void coverImagesRecognizesAnimatedExtensionsAndStreamsHash() throws Exception {
        File temp = Files.createTempFile("arsound-vid-cover", ".vid").toFile();
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write("animated-cover-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            org.junit.Assert.assertTrue(CoverImages.isAnimatedCoverFile(temp));
            org.junit.Assert.assertTrue(CoverImages.isVideoFileName("abc.vid"));
            org.junit.Assert.assertFalse(CoverImages.isVideoFileName("abc.anim"));
            org.junit.Assert.assertTrue(CoverImages.isAnimatedCoverFile(new File("abc.anim")));
            org.junit.Assert.assertFalse(CoverImages.isAnimatedCoverFile(new File("abc.jpg")));
            String expected = CoverImages.hash("animated-cover-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(expected, CoverImages.hashFile(temp));
        } finally {
            temp.delete();
        }
    }

    private static void writeByte(File file) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(1);
        }
    }
}
