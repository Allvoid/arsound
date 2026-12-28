package app.revanced.extension.soundcloud.transfer;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import app.revanced.extension.soundcloud.network.WebViewProxy;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * Opens SoundCloud's built-in MusicAPI playlist transfer authentication inside Arsound's own process using an
 * in-app WebView instead of handing off to an external browser via TwaLauncher.
 *
 * <p>Two reasons this fixes the "app.musicapi.com unexpectedly closed the connection" error:
 * <ol>
 *   <li>With per-app / split-tunneling VPN enabled for Arsound, an external browser (e.g. Samsung Internet) runs
 *       outside Arsound's VPN tunnel and gets its TLS connection to Cloudflare/musicapi.com reset by DPI.</li>
 *   <li>On completion, {@code soundcloud://musicapi/auth} is delivered explicitly to Arsound's own package so it
 *       cannot be hijacked by an installed copy of the original SoundCloud app.</li>
 * </ol>
 */
@SuppressWarnings("unused")
public final class MusicApiAuthWebView {
    private static final String BASE_URL = "https://app.musicapi.com/soundcloud/";
    private static final String RETURN_SUFFIX = "/auth?returnUrl=soundcloud://musicapi/auth";

    private MusicApiAuthWebView() {
    }

    /**
     * Injection point in {@code PlaylistImportActivity.E(String)}.
     *
     * @return {@code true} if handled in-app; {@code false} to fall back to SoundCloud's TwaLauncher.
     */
    public static boolean open(Activity activity, String provider) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || TextUtils.isEmpty(provider)) {
            return false;
        }
        String url = BASE_URL + Uri.encode(provider) + RETURN_SUFFIX;
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            try {
                showDialog(activity, provider, url);
            } catch (RuntimeException | LinkageError ex) {
                Logger.printException(() -> "In-app MusicAPI WebView failed", ex);
                if (app.revanced.extension.soundcloud.settings.Settings.isProxyEnabled()) {
                    android.widget.Toast.makeText(activity, text("Встроенная страница недоступна",
                            "Embedded page unavailable"), android.widget.Toast.LENGTH_LONG).show();
                } else openInBrowser(activity, url);
            }
        });
        return true;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private static void showDialog(Activity activity, String provider, String startUrl) {
        final float dp = activity.getResources().getDisplayMetrics().density;
        final int bg = 0xFF121216;
        final int barBg = 0xFF1A1A20;
        final int primaryText = 0xFFF2F2F7;
        final int secondaryText = 0xFFA0A0AE;
        final int accent = resolveAccent(activity);

        Dialog dialog = new Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(barBg);
            window.setNavigationBarColor(bg);
        }

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bg);

        // Top toolbar
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(barBg);
        int padH = Math.round(8 * dp);
        bar.setPadding(padH, Math.round(6 * dp), padH, Math.round(6 * dp));

        TextView closeBtn = toolbarButton(activity, "✕", primaryText, dp);
        closeBtn.setContentDescription(text("Закрыть", "Close"));
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        bar.addView(closeBtn);

        TextView titleView = new TextView(activity);
        titleView.setText(providerTitle(provider) + " · MusicAPI");
        titleView.setTextColor(primaryText);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setPadding(Math.round(8 * dp), 0, Math.round(8 * dp), 0);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(titleView, titleLp);

        final WebView[] webRef = new WebView[1];
        final String[] currentUrl = {startUrl};

        TextView reloadBtn = toolbarButton(activity, "↻", secondaryText, dp);
        reloadBtn.setContentDescription(text("Обновить", "Reload"));
        bar.addView(reloadBtn);

        TextView browserBtn = toolbarButton(activity, "↗", secondaryText, dp);
        browserBtn.setContentDescription(text("Открыть в браузере", "Open in browser"));
        browserBtn.setOnClickListener(v -> {
            dialog.dismiss();
            openInBrowser(activity, currentUrl[0]);
        });
        bar.addView(browserBtn);

        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(52 * dp)));

        // Thin loading bar
        ProgressBar progressBar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(accent));
        progressBar.setVisibility(View.VISIBLE);
        root.addView(progressBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.round(3 * dp)));

        // Content container: WebView + error overlay
        FrameLayout content = new FrameLayout(activity);
        WebView web = new WebView(activity);
        webRef[0] = web;
        web.setBackgroundColor(bg);
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        // Strip the "; wv" token so OAuth providers treat this as a standard mobile browser.
        String ua = settings.getUserAgentString();
        if (ua != null && ua.contains("; wv")) {
            settings.setUserAgentString(ua.replace("; wv", ""));
        }

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, true);

        // Error overlay (hidden by default)
        LinearLayout errorOverlay = new LinearLayout(activity);
        errorOverlay.setOrientation(LinearLayout.VERTICAL);
        errorOverlay.setGravity(Gravity.CENTER);
        errorOverlay.setBackgroundColor(bg);
        int errPad = Math.round(28 * dp);
        errorOverlay.setPadding(errPad, errPad, errPad, errPad);
        errorOverlay.setVisibility(View.GONE);

        TextView errTitle = new TextView(activity);
        errTitle.setText(text("Не удалось открыть страницу переноса", "Could not open transfer page"));
        errTitle.setTextColor(primaryText);
        errTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        errTitle.setTypeface(Typeface.DEFAULT_BOLD);
        errTitle.setGravity(Gravity.CENTER);
        errorOverlay.addView(errTitle);

        TextView errDetail = new TextView(activity);
        errDetail.setTextColor(secondaryText);
        errDetail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        errDetail.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailLp.topMargin = Math.round(10 * dp);
        detailLp.bottomMargin = Math.round(20 * dp);
        errorOverlay.addView(errDetail, detailLp);

        TextView retryBtn = pillButton(activity, text("Повторить", "Retry"), accent, 0xFFFFFFFF, dp);
        retryBtn.setOnClickListener(v -> {
            errorOverlay.setVisibility(View.GONE);
            web.setVisibility(View.VISIBLE);
            WebViewProxy.load(web, () -> web.loadUrl(currentUrl[0]), dialog::dismiss);
        });
        errorOverlay.addView(retryBtn);

        TextView openExtBtn = pillButton(activity, text("Открыть в браузере", "Open in browser"), 0xFF282832, primaryText, dp);
        LinearLayout.LayoutParams extLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        extLp.topMargin = Math.round(10 * dp);
        openExtBtn.setOnClickListener(v -> {
            dialog.dismiss();
            openInBrowser(activity, currentUrl[0]);
        });
        errorOverlay.addView(openExtBtn, extLp);

        reloadBtn.setOnClickListener(v -> {
            errorOverlay.setVisibility(View.GONE);
            web.setVisibility(View.VISIBLE);
            WebViewProxy.load(web, () -> web.reload(), dialog::dismiss);
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setProgress(newProgress);
                progressBar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            }
        });

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request == null ? null : request.getUrl();
                return handleUri(activity, dialog, uri);
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUri(activity, dialog, url == null ? null : Uri.parse(url));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    currentUrl[0] = url;
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request == null || !request.isForMainFrame()) return;
                CharSequence desc = Build.VERSION.SDK_INT >= 23 && error != null ? error.getDescription() : "";
                String host = request.getUrl() != null ? request.getUrl().getHost() : "app.musicapi.com";
                Logger.printDebug(() -> "MusicAPI WebView error on " + host + ": " + desc);
                errDetail.setText(text(
                        "Сайт " + host + " недоступен (" + desc + ").\nПроверьте VPN или попробуйте открыть в браузере.",
                        "Could not reach " + host + " (" + desc + ").\nCheck your VPN or try opening in a browser."));
                web.setVisibility(View.INVISIBLE);
                errorOverlay.setVisibility(View.VISIBLE);
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                Logger.printInfo(() -> "MusicAPI WebView render process gone");
                destroyWebView(webRef);
                dialog.dismiss();
                Toast.makeText(activity,
                        text("Страница переноса закрылась, попробуйте ещё раз", "Transfer page closed, try again"),
                        Toast.LENGTH_SHORT).show();
                return true;
            }
        });

        content.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(errorOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root);
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                WebView w = webRef[0];
                if (w != null && w.canGoBack()) {
                    errorOverlay.setVisibility(View.GONE);
                    w.setVisibility(View.VISIBLE);
                    w.goBack();
                    return true;
                }
            }
            return false;
        });
        // The dialog is built from the activity's context: a rotation or another finish of the activity would leak the
        // window and keep the WebView (and the activity) alive. The watcher takes it down with the activity.
        final LifecycleWatcher watcher = new LifecycleWatcher(activity, dialog);
        activity.getApplication().registerActivityLifecycleCallbacks(watcher);
        dialog.setOnDismissListener(d -> {
            watcher.stop();
            destroyWebView(webRef);
        });
        dialog.show();
        WebViewProxy.load(web, () -> web.loadUrl(startUrl), dialog::dismiss);
    }

    /** Takes an open auth dialog down with its activity; the WebView itself is destroyed by the dismiss listener. */
    private static final class LifecycleWatcher implements android.app.Application.ActivityLifecycleCallbacks {
        private final android.app.Activity activity;
        private final Dialog dialog;
        private boolean stopped;

        LifecycleWatcher(android.app.Activity activity, Dialog dialog) {
            this.activity = activity;
            this.dialog = dialog;
        }

        void stop() {
            if (stopped) return;
            stopped = true;
            try {
                activity.getApplication().unregisterActivityLifecycleCallbacks(this);
            } catch (Exception ex) {
                Logger.printInfo(() -> "MusicAPI: could not stop watching the activity: " + ex);
            }
        }

        @Override
        public void onActivityDestroyed(android.app.Activity destroyed) {
            if (destroyed != activity) return;
            stop();
            try {
                if (dialog.isShowing()) dialog.dismiss();
            } catch (Exception ex) {
                Logger.printInfo(() -> "MusicAPI: the auth dialog was already gone: " + ex);
            }
        }

        @Override
        public void onActivityCreated(android.app.Activity created, android.os.Bundle savedInstanceState) {
        }

        @Override
        public void onActivityStarted(android.app.Activity started) {
        }

        @Override
        public void onActivityResumed(android.app.Activity resumed) {
        }

        @Override
        public void onActivityPaused(android.app.Activity paused) {
        }

        @Override
        public void onActivityStopped(android.app.Activity stopped) {
        }

        @Override
        public void onActivitySaveInstanceState(android.app.Activity saved, android.os.Bundle outState) {
        }
    }

    private static boolean handleUri(Activity activity, Dialog dialog, Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            return false;
        }
        if ("soundcloud".equalsIgnoreCase(scheme)) {
            try {
                CookieManager.getInstance().flush();
            } catch (RuntimeException ignored) {
            }
            dialog.dismiss();
            try {
                Intent callback = new Intent(Intent.ACTION_VIEW, uri);
                callback.setPackage(activity.getPackageName());
                callback.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                activity.startActivity(callback);
            } catch (Exception ex) {
                Logger.printException(() -> "Could not deliver MusicAPI auth callback to Arsound", ex);
            }
            return true;
        }
        // Ignore unknown custom schemes safely instead of failing inside WebView.
        return true;
    }

    private static void openInBrowser(Activity activity, String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            activity.startActivity(intent);
        } catch (Exception ex) {
            Logger.printException(() -> "Could not open MusicAPI URL in browser", ex);
            Toast.makeText(activity,
                    text("Не удалось открыть браузер", "Could not open browser"),
                    Toast.LENGTH_SHORT).show();
        }
    }

    private static void destroyWebView(WebView[] webRef) {
        WebView w = webRef[0];
        if (w == null) return;
        webRef[0] = null;
        try {
            if (w.getParent() instanceof ViewGroup) ((ViewGroup) w.getParent()).removeView(w);
            w.stopLoading();
            WebViewProxy.forget(w);
            w.destroy();
        } catch (RuntimeException ignored) {
        }
    }

    private static int resolveAccent(Activity activity) {
        try {
            int color = ArsoundTheme.palette(activity, "special");
            if ((color & 0x00FFFFFF) != 0) return color;
        } catch (RuntimeException ignored) {
        }
        return 0xFFFF5500;
    }

    private static String providerTitle(String provider) {
        if ("spotify".equalsIgnoreCase(provider)) return "Spotify";
        if ("appleMusic".equalsIgnoreCase(provider)) return "Apple Music";
        if ("youtube".equalsIgnoreCase(provider)) return "YouTube Music";
        if ("deezer".equalsIgnoreCase(provider)) return "Deezer";
        if ("tidal".equalsIgnoreCase(provider)) return "TIDAL";
        if ("amazonMusic".equalsIgnoreCase(provider)) return "Amazon Music";
        return provider;
    }

    private static TextView toolbarButton(Activity activity, String label, int color, float dp) {
        TextView btn = new TextView(activity);
        btn.setText(label);
        btn.setTextColor(color);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        btn.setGravity(Gravity.CENTER);
        int size = Math.round(40 * dp);
        btn.setMinWidth(size);
        btn.setMinHeight(size);
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }

    private static TextView pillButton(Activity activity, String label, int bgColor, int textColor, float dp) {
        TextView btn = new TextView(activity);
        btn.setText(label);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Math.round(22 * dp), Math.round(11 * dp), Math.round(22 * dp), Math.round(11 * dp));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(100 * dp);
        btn.setBackground(bg);
        btn.setClickable(true);
        btn.setFocusable(true);
        return btn;
    }
}
