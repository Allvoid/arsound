package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import app.revanced.extension.shared.Logger;
import app.revanced.extension.shared.ResourceType;
import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.shared.Reflect;
import app.revanced.extension.soundcloud.shared.Dimens;
import app.revanced.extension.soundcloud.shared.HelpBadge;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * Adds a "?" ({@link HelpBadge}) to the Streaming Quality settings screen when the account does not have
 * SoundCloud Go+ high-quality audio enabled, explaining why the "High quality" option is greyed out and
 * cannot be selected.
 */
@SuppressWarnings("unused")
public final class StreamingQualityHelp {
    private static final String BADGE_TAG = "arsound_hq_help_badge";

    private StreamingQualityHelp() {
    }

    /**
     * Injection point after the quality picker is populated in {@code StreamingQualitySettingsFragment.w0(LiveAndDie)}.
     *
     * @param fragment  {@code StreamingQualitySettingsFragment}
     * @param presenter {@code StreamingQualitySettingsPresenter}
     */
    public static void attach(Object fragment, Object presenter) {
        if (fragment == null || presenter == null) return;
        try {
            if (isHighQualityEnabled(presenter)) return;
            Method getView = fragment.getClass().getMethod("getView");
            Object viewObj = getView.invoke(fragment);
            if (!(viewObj instanceof View)) return;
            View root = (View) viewObj;

            int pickerId = Utils.getResourceIdentifier(ResourceType.ID, "settingsPicker");
            View pickerView = pickerId != 0 ? root.findViewById(pickerId) : null;
            if (!(pickerView instanceof ViewGroup)) {
                attachToAppBar(root);
                return;
            }
            ViewGroup picker = (ViewGroup) pickerView;
            Runnable place = () -> {
                if (!attachToBestRow(picker)) attachToAppBar(root);
            };
            picker.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> place.run());
            picker.post(place);
        } catch (Throwable ex) {
            Logger.printException(() -> "StreamingQualityHelp: could not attach help badge", ex);
        }
    }

    private static boolean isHighQualityEnabled(Object presenter) {
        try {
            Field opsField = Reflect.field(presenter.getClass(),
                    Reflect.typeNamed("com.soundcloud.android.configuration.plans.FeatureOperations"));
            if (opsField == null) return false;
            Object ops = opsField.get(presenter);
            if (ops == null) return false;
            Method enabled = ops.getClass().getMethod("isHighQualityAudioEnabled");
            Object result = enabled.invoke(ops);
            return result instanceof Boolean && (Boolean) result;
        } catch (Throwable ex) {
            Logger.printException(() -> "StreamingQualityHelp: could not check HQ capability", ex);
            return false;
        }
    }

    /** Finds the "High quality" row in the picker and appends the "?" badge to it. */
    private static boolean attachToBestRow(ViewGroup picker) {
        Context context = picker.getContext();
        int bestStrId = Utils.getResourceIdentifier(ResourceType.STRING, "streaming_quality_best");
        String bestLabel = bestStrId != 0 ? context.getString(bestStrId) : null;

        boolean attached = false;
        for (int i = 0; i < picker.getChildCount(); i++) {
            View child = picker.getChildAt(i);
            if (!(child instanceof ViewGroup)) continue;
            TextView label = findLabel((ViewGroup) child);
            if (label == null) continue;
            CharSequence cs = label.getText();
            if (cs == null) continue;
            String text = cs.toString().trim();
            boolean isBest = (bestLabel != null && text.equalsIgnoreCase(bestLabel.trim()))
                    || text.toLowerCase(java.util.Locale.ROOT).contains("высок")
                    || text.toLowerCase(java.util.Locale.ROOT).contains("high");
            if (!isBest) continue;

            ViewGroup row = (ViewGroup) child;
            if (row.findViewWithTag(BADGE_TAG) != null) return true;
            if (insertBadgeIntoRow(row, label)) attached = true;
        }
        return attached;
    }

    private static boolean insertBadgeIntoRow(ViewGroup row, TextView label) {
        Context context = row.getContext();
        View badgeHolder = createBadgeHolder(context);

        if (row instanceof LinearLayout && ((LinearLayout) row).getOrientation() == LinearLayout.HORIZONTAL) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Dimens.dp(context, 40), Dimens.dp(context, 40));
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.rightMargin = Dimens.dp(context, 8);
            row.addView(badgeHolder, lp);
            return true;
        }
        if (row instanceof RelativeLayout) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                    Dimens.dp(context, 40), Dimens.dp(context, 40));
            lp.addRule(RelativeLayout.ALIGN_PARENT_END);
            lp.addRule(RelativeLayout.CENTER_VERTICAL);
            lp.setMarginEnd(Dimens.dp(context, 44));
            row.addView(badgeHolder, lp);
            return true;
        }
        if (row instanceof FrameLayout) {
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    Dimens.dp(context, 40), Dimens.dp(context, 40), Gravity.END | Gravity.CENTER_VERTICAL);
            lp.setMarginEnd(Dimens.dp(context, 44));
            row.addView(badgeHolder, lp);
            return true;
        }
        // Fallback for ConstraintLayout or other containers: place badge right next to the label if its parent is horizontal.
        if (label.getParent() instanceof LinearLayout && ((LinearLayout) label.getParent()).getOrientation() == LinearLayout.HORIZONTAL) {
            LinearLayout parent = (LinearLayout) label.getParent();
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Dimens.dp(context, 40), Dimens.dp(context, 40));
            lp.gravity = Gravity.CENTER_VERTICAL;
            parent.addView(badgeHolder, parent.indexOfChild(label) + 1, lp);
            return true;
        }
        return false;
    }

    /** Fallback: attaches the "?" badge to the right side of the screen's app bar. */
    private static void attachToAppBar(View root) {
        if (root.findViewWithTag(BADGE_TAG) != null) return;
        int appBarId = Utils.getResourceIdentifier(ResourceType.ID, "appbar_id");
        View appBar = appBarId != 0 ? root.findViewById(appBarId) : null;
        if (!(appBar instanceof ViewGroup)) return;
        ViewGroup toolbar = findToolbar((ViewGroup) appBar);
        if (toolbar == null) return;
        Context context = toolbar.getContext();
        View badgeHolder = createBadgeHolder(context);
        ViewGroup.LayoutParams lp;
        try {
            Class<?> toolbarLpClass = Class.forName("androidx.appcompat.widget.Toolbar$LayoutParams");
            Object tlp = toolbarLpClass.getConstructor(int.class, int.class, int.class)
                    .newInstance(Dimens.dp(context, 44), Dimens.dp(context, 44), Gravity.END | Gravity.CENTER_VERTICAL);
            ((ViewGroup.MarginLayoutParams) tlp).setMarginEnd(Dimens.dp(context, 8));
            lp = (ViewGroup.LayoutParams) tlp;
        } catch (Throwable ignored) {
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                    Dimens.dp(context, 44), Dimens.dp(context, 44), Gravity.END | Gravity.CENTER_VERTICAL);
            flp.setMarginEnd(Dimens.dp(context, 8));
            lp = flp;
        }
        toolbar.addView(badgeHolder, lp);
    }

    private static ViewGroup findToolbar(ViewGroup group) {
        if (group.getClass().getName().endsWith("Toolbar")) return group;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof ViewGroup) {
                ViewGroup found = findToolbar((ViewGroup) child);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View createBadgeHolder(Context context) {
        int color = ArsoundTheme.palette(context, "secondary");
        TextView badge = HelpBadge.create(
                context,
                color,
                text("Почему недоступно высокое качество", "Why high quality is unavailable"),
                text("Высокое качество звука (SoundCloud Go+)", "High quality audio (SoundCloud Go+)"),
                text("Высокое качество потоковой передачи (256 кбит/с AAC) доступно только с активной подпиской SoundCloud Go+.",
                        "High quality streaming (256 kbps AAC) is only available with an active SoundCloud Go+ subscription."),
                text("Серверы SoundCloud проверяют наличие подписки на своей стороне и выдают поток повышенного качества только аккаунтам с Go+. Без подписки этот пункт остаётся неактивным, а музыка воспроизводится в стандартном качестве.",
                        "SoundCloud verifies the subscription server-side and only delivers high-bitrate streams to Go+ accounts. Without a subscription, this option remains unavailable and audio plays in standard quality.")
        );
        badge.setClickable(false);

        FrameLayout holder = new FrameLayout(context);
        holder.setTag(BADGE_TAG);
        holder.setClickable(true);
        holder.setFocusable(true);
        holder.setContentDescription(text("Почему недоступно высокое качество", "Why high quality is unavailable"));
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(
                Dimens.dp(context, 20), Dimens.dp(context, 20), Gravity.CENTER);
        holder.addView(badge, badgeParams);
        holder.setOnClickListener(v -> badge.performClick());
        return holder;
    }

    private static TextView findLabel(ViewGroup group) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView && !BADGE_TAG.equals(child.getTag())) {
                CharSequence t = ((TextView) child).getText();
                if (t != null && t.length() > 0) return (TextView) child;
            }
            if (child instanceof ViewGroup) {
                TextView nested = findLabel((ViewGroup) child);
                if (nested != null) return nested;
            }
        }
        return null;
    }
}
