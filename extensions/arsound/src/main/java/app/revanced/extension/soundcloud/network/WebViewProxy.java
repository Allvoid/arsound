package app.revanced.extension.soundcloud.network;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.Executor;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;

/**
 * Points the app's WebViews (the sign-in pages and the hidden player script WebViews) at the loopback relay.
 * <p>
 * WebView ignores {@code ProxySelector}, so this uses AndroidX WebKit's {@code ProxyController} through reflection:
 * it is present only when SoundCloud ships that library, and no compile-time dependency is added for it. Without
 * the library, or on a WebView that does not support proxy override, this does nothing and the rest of the app
 * still uses the manual proxy.
 */
final class WebViewProxy {
    private static boolean applied;

    private WebViewProxy() {
    }

    /** Makes every WebView request go to {@code 127.0.0.1:port}. May be called from any thread. */
    static void apply(int port) {
        Utils.runOnMainThread(() -> set(true, port));
    }

    /** Removes the override this class set, if any. May be called from any thread. */
    static void clear() {
        Utils.runOnMainThread(() -> set(false, -1));
    }

    private static void set(boolean enable, int port) {
        if (!enable && !applied) return;
        try {
            Class<?> controllerClass = Class.forName("androidx.webkit.ProxyController");
            Method getInstance = controllerClass.getMethod("getInstance");
            Object controller = getInstance.invoke(null);
            if (controller == null) return;
            Executor direct = command -> command.run();
            Runnable done = () -> {
            };
            if (enable) {
                Class<?> configClass = Class.forName("androidx.webkit.ProxyConfig");
                Class<?> builderClass = Class.forName("androidx.webkit.ProxyConfig$Builder");
                Object builder = builderClass.getConstructor().newInstance();
                builderClass.getMethod("addProxyRule", String.class)
                        .invoke(builder, "http://127.0.0.1:" + port);
                // Do not let WebView send local addresses or simple host names around the proxy.
                // Older AndroidX WebKit versions do not have this builder method; the rule still applies then.
                try {
                    builderClass.getMethod("removeImplicitRules").invoke(builder);
                } catch (NoSuchMethodException ignored) {
                    // The older builder has only the explicit rules, which is enough for the common sites.
                }
                Object config = builderClass.getMethod("build").invoke(builder);
                controllerClass.getMethod("setProxyOverride", configClass, Executor.class, Runnable.class)
                        .invoke(controller, config, direct, done);
                applied = true;
            } else {
                controllerClass.getMethod("clearProxyOverride", Executor.class, Runnable.class)
                        .invoke(controller, direct, done);
                applied = false;
            }
        } catch (ClassNotFoundException ex) {
            Logger.printDebug(() -> "Manual proxy: AndroidX WebKit is not in the app, WebView uses its own route");
            applied = false;
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
            Logger.printInfo(() -> "Manual proxy: WebView proxy override failed: " + cause);
            if (!enable) applied = false;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            Logger.printInfo(() -> "Manual proxy: WebView proxy override is not available: " + ex);
            if (!enable) applied = false;
        }
    }
}
