package app.revanced.extension.soundcloud.network;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.webkit.WebView;

import java.util.WeakHashMap;

import app.arsound.shaded.webkit.ProxyConfig;
import app.arsound.shaded.webkit.ProxyController;
import app.arsound.shaded.webkit.WebViewFeature;
import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.Utils;

/** Serializes WebKit changes and gates network-enabled extension WebViews on their completion. */
public final class WebViewProxy {
    private static final WeakHashMap<WebView, Boolean> pages = new WeakHashMap<>();
    private static final WebViewRoute route = new WebViewRoute(new WebViewRoute.Driver() {
        @Override
        public void start(int port, Runnable done) {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                throw new UnsupportedOperationException();
            }
            ProxyController controller = ProxyController.getInstance();
            if (port == WebViewRoute.DIRECT) {
                controller.clearProxyOverride(Utils::runOnMainThread, done);
            } else {
                ProxyConfig config = new ProxyConfig.Builder().addProxyRule("http://127.0.0.1:" + port)
                        .removeImplicitRules().build();
                controller.setProxyOverride(config, Utils::runOnMainThread, done);
            }
        }

        @Override
        public void warn() {
            Logger.printInfo(() -> "WebView proxy unavailable, blocking embedded pages");
            Utils.showToastLong(text("Не удалось настроить прокси WebView. Встроенные страницы заблокированы.",
                    "WebView proxy setup failed. Embedded pages are blocked."));
        }

        @Override
        public void timeout(Runnable check) {
            Utils.runOnMainThreadDelayed(check, 10000);
        }
    });

    private WebViewProxy() {}

    static void refresh() {
        Utils.runOnMainThreadNowOrLater(() -> {
            int port = ProxyRuntime.webViewPort();
            route.request(port, () -> {
                for (WebView page : pages.keySet()) page.getSettings().setBlockNetworkLoads(false);
            }, () -> {});
            if (!route.ready()) {
                for (WebView page : pages.keySet()) {
                    page.getSettings().setBlockNetworkLoads(true);
                    page.stopLoading();
                }
            }
        });
    }

    /** Called on the UI thread. A dismissed page is removed before its WebView is destroyed. */
    public static void load(WebView page, Runnable load, Runnable blocked) {
        pages.put(page, true);
        page.getSettings().setBlockNetworkLoads(true);
        route.request(ProxyRuntime.webViewPort(), () -> {
            if (!pages.containsKey(page)) return;
            page.getSettings().setBlockNetworkLoads(false);
            load.run();
        }, () -> {
            if (pages.containsKey(page)) blocked.run();
        });
    }

    public static void forget(WebView page) {
        pages.remove(page);
    }
}
