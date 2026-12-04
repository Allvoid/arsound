package app.revanced.extension.soundcloud.widget;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

import org.junit.Test;

public class CoverFilesTest {
    @Test
    public void trimDeletesOldestBeyondLimit() throws Exception {
        File dir = Files.createTempDirectory("arsound-coverfiles").toFile();
        try {
            long base = System.currentTimeMillis() - 100_000L;
            for (int i = 0; i < 65; i++) {
                File f = new File(dir, String.format("c%02d.img", i));
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(1);
                }
                assertTrue(f.setLastModified(base + i * 1000L));
            }
            CoverFiles.trim(dir);
            File[] left = dir.listFiles();
            assertEquals(60, left == null ? 0 : left.length);
            for (int i = 0; i < 5; i++) {
                assertFalse(new File(dir, String.format("c%02d.img", i)).exists());
            }
            assertTrue(new File(dir, "c05.img").exists());
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }
}
