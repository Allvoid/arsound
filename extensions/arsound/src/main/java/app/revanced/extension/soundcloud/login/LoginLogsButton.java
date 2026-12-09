package app.revanced.extension.soundcloud.login;

import static app.revanced.extension.soundcloud.shared.Dimens.dpTruncated;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.revanced.extension.soundcloud.debug.LogExport;
import app.revanced.extension.soundcloud.shared.Lang;

/**
 * Two pills in the top corner of the sign-in screens: "Sign-in does not work?" (what to do when SoundCloud sends a
 * different way of signing in, {@link SignInHelp}) and "Save logs". Before the user is signed in the settings of Arsound
 * cannot be reached, and a sign-in that fails is exactly when the developer needs the logs.
 * <p>
 * They sit over the whole sign-in activity, not in its layout: the layout differs between phones and tablets, and the
 * pills need no part of it.
 */
public final class LoginLogsButton {
    private static final String AUTHENTICATION_ACTIVITY = "com.soundcloud.android.onboarding.auth.AuthenticationActivity";
    private static final String TAG = "arsound_login_logs";

    private LoginLogsButton() {
    }

    /** Called when an activity comes to the screen. Only the sign-in activity gets the pills. */
    public static void onActivityResumed(Activity activity) {
        if (!AUTHENTICATION_ACTIVITY.equals(activity.getClass().getName())) return;
        // A refused account is explained over this screen (SignInAccount).
        SignInAccount.onSignInScreen(activity);
        ViewGroup content = activity.findViewById(android.R.id.content);
        // Resuming again (back from the browser) finds the pills already there.
        if (content == null || hasPill(content)) return;

        LinearLayout column = new LinearLayout(activity);
        column.setTag(TAG);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.END);
        // Explicit wrap-content: with the default params the vertical LinearLayout gives both pills the width of
        // the widest one and squeezes this one into two lines, cutting the second line off (ticket #204).
        TextView help = pill(activity, Lang.text("Вход не проходит?", "Sign-in does not work?"),
                v -> SignInHelp.show(activity));
        column.addView(help, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView logs = pill(activity, Lang.text("Сохранить логи", "Save logs"),
                v -> LogExport.save(activity, false));
        LinearLayout.LayoutParams logsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        logsParams.topMargin = dpTruncated(activity, 6);
        column.addView(logs, logsParams);

        int margin = dpTruncated(activity, 12);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        params.setMargins(margin, margin, margin, margin);
        content.addView(column, params);
        // The window can be drawn under the status bar: the pills move below it.
        content.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                moveBelowStatusBar(column, view, margin));
    }

    private static boolean hasPill(ViewGroup content) {
        for (int i = 0; i < content.getChildCount(); i++) {
            if (TAG.equals(content.getChildAt(i).getTag())) return true;
        }
        return false;
    }

    private static TextView pill(Activity activity, String text, View.OnClickListener action) {
        TextView pill = new TextView(activity);
        pill.setText(text);
        // One line: a wrapped second line is cut off by the fixed pill height.
        pill.setSingleLine(true);
        pill.setTextColor(Color.WHITE);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pill.setGravity(Gravity.CENTER);
        pill.setMinHeight(dpTruncated(activity, 40));
        pill.setPadding(dpTruncated(activity, 14), dpTruncated(activity, 8), dpTruncated(activity, 14), dpTruncated(activity, 8));
        // Dark with a light edge: the sign-in screen is dark, but the edge keeps the pill visible on any picture.
        GradientDrawable background = new GradientDrawable();
        background.setColor(0x99000000);
        background.setStroke(dpTruncated(activity, 1), 0x55FFFFFF);
        background.setCornerRadius(dpTruncated(activity, 20));
        pill.setBackground(background);
        // Above the drawer of the sign-in screen, whatever its elevation.
        pill.setElevation(dpTruncated(activity, 8));
        pill.setOnClickListener(action);
        return pill;
    }

    /**
     * Keeps the pills under the status bar: by as much as the bar covers the top of the content. Setting the margin
     * lays out again, but the second time nothing changes, so it stops.
     */
    private static void moveBelowStatusBar(View pill, View content, int margin) {
        WindowInsets insets = content.getRootWindowInsets();
        if (insets == null) return;
        int[] position = new int[2];
        content.getLocationInWindow(position);
        int covered = Math.max(0, insets.getSystemWindowInsetTop() - position[1]);
        ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) pill.getLayoutParams();
        if (params.topMargin == margin + covered) return;
        params.topMargin = margin + covered;
        pill.setLayoutParams(params);
    }
}
