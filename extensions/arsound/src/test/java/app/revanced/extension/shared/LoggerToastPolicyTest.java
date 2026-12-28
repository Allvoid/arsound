package app.revanced.extension.shared;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.net.URL;
import java.net.URLClassLoader;

public class LoggerToastPolicyTest {

    @Test
    public void firstExceptionBeforeContextDoesNotInitializeSettings() throws Exception {
        URL[] classes = { Logger.class.getProtectionDomain().getCodeSource().getLocation(),
                getClass().getProtectionDomain().getCodeSource().getLocation() };
        try (URLClassLoader isolated = new URLClassLoader(classes, getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("app.revanced.extension.shared.")) {
                    if (name.endsWith(".BaseSettings")) throw new AssertionError("Premature settings access");
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) loaded = findClass(name);
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }
                return super.loadClass(name, resolve);
            }
        }) {
            isolated.loadClass(getClass().getName()).getMethod("coldStart").invoke(null);
        }
    }

    public static void coldStart() {
        try {
            Logger.printException(() -> "cold start", new IllegalStateException("before context"));
        } catch (RuntimeException stub) {
            // The local android.jar throws only once the error actually reaches Log.e.
            if (!stub.getMessage().contains("Method e in android.util.Log not mocked")) throw stub;
        }
    }

    @Test
    public void errorToastRequiresContextDebugAndToastSetting() {
        assertFalse(Logger.shouldShowErrorToast(false, true, true));
        assertFalse(Logger.shouldShowErrorToast(true, false, true));
        assertFalse(Logger.shouldShowErrorToast(true, true, false));
        assertFalse(Logger.shouldShowErrorToast(true, false, false));
        assertTrue(Logger.shouldShowErrorToast(true, true, true));
    }
}
