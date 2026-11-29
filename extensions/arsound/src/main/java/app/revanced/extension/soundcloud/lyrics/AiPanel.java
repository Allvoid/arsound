package app.revanced.extension.soundcloud.lyrics;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.revanced.extension.soundcloud.shared.Colors;
import app.revanced.extension.soundcloud.shared.Dimens;

/**
 * What the lyrics page shows for a song without lyrics when the neural network can help: a message, and under it a
 * pill-shaped button, and, when there is advice, a quiet underlined line under them. Only the text, the button and
 * that line take taps. The panel itself is as big as they are and does not
 * take taps, so a tap anywhere else on the page still reaches the cover and pauses or plays: the full-page message
 * of {@link LyricsLayer} stays unclickable for the same reason.
 * <p>
 * Driven by {@link LyricsAi}, which says what each state reads and does.
 */
final class AiPanel extends LinearLayout {
    private static final float BUTTON_WIDTH_DP = 264f;

    private final TextView message;
    private final TextView pill;
    /** Horizontal row holding the secondary actions ("Paste text" and "Load .yaml") side by side. */
    private final LinearLayout secondaryRow;
    /** A second button under the first, for pasting the words by hand; empty while nothing is offered. */
    private final TextView pasteButton;
    /** A third button beside the paste button, for the words from a file (a Lyricsfile with its own times). */
    private final TextView fileButton;
    private final TextView suggestion;

    AiPanel(Context context, int accent) {
        super(context);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setClickable(false);
        setVisibility(GONE);

        int buttonWidth = Math.round(dp(BUTTON_WIDTH_DP));

        message = new TextView(context);
        message.setGravity(Gravity.CENTER);
        message.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        message.setTextColor(0xCCFFFFFF);
        message.setShadowLayer(dp(8), 0, dp(1.5f), 0x99000000);
        message.setLineSpacing(dp(2.5f), 1f);
        message.setMinHeight(Math.round(dp(36)));
        message.setPadding(Math.round(dp(24)), Math.round(dp(6)), Math.round(dp(24)), Math.round(dp(8)));
        addView(message, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        pill = new TextView(context);
        pill.setGravity(Gravity.CENTER);
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setTextColor(0xFFFFFFFF);
        pill.setSingleLine(true);
        pill.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pill.setMinHeight(Math.round(dp(44)));
        pill.setPadding(Math.round(dp(18)), Math.round(dp(10)), Math.round(dp(18)), Math.round(dp(10)));
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(14));
        shape.setColor(Colors.withAlpha(accent, 0x38));
        shape.setStroke(Math.round(dp(1.5f)), Colors.withAlpha(accent, 0xCC));
        pill.setBackground(new RippleDrawable(ColorStateList.valueOf(Colors.withAlpha(accent, 0x55)), shape, null));
        pill.setVisibility(GONE);
        LayoutParams pillParams = new LayoutParams(buttonWidth, LayoutParams.WRAP_CONTENT);
        pillParams.topMargin = Math.round(dp(4));
        addView(pill, pillParams);

        secondaryRow = new LinearLayout(context);
        secondaryRow.setOrientation(HORIZONTAL);
        secondaryRow.setGravity(Gravity.CENTER);
        secondaryRow.setVisibility(GONE);
        LayoutParams rowParams = new LayoutParams(buttonWidth, LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = Math.round(dp(8));
        addView(secondaryRow, rowParams);

        pasteButton = secondaryActionButton(context);
        LayoutParams pasteParams = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        secondaryRow.addView(pasteButton, pasteParams);

        fileButton = secondaryActionButton(context);
        LayoutParams fileParams = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        secondaryRow.addView(fileButton, fileParams);

        suggestion = new TextView(context);
        suggestion.setGravity(Gravity.CENTER);
        suggestion.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        suggestion.setTextColor(accent);
        suggestion.setPaintFlags(suggestion.getPaintFlags() | Paint.UNDERLINE_TEXT_FLAG);
        suggestion.setShadowLayer(dp(8), 0, dp(1.5f), 0x99000000);
        suggestion.setMinHeight(Math.round(dp(36)));
        suggestion.setPadding(Math.round(dp(24)), Math.round(dp(8)), Math.round(dp(24)), Math.round(dp(4)));
        suggestion.setVisibility(GONE);
        addView(suggestion, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
    }

    private TextView secondaryActionButton(Context context) {
        TextView button = new TextView(context);
        button.setGravity(Gravity.CENTER);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        button.setTextColor(0xE6FFFFFF);
        button.setSingleLine(true);
        button.setEllipsize(android.text.TextUtils.TruncateAt.END);
        button.setMinHeight(Math.round(dp(40)));
        button.setPadding(Math.round(dp(12)), Math.round(dp(8)), Math.round(dp(12)), Math.round(dp(8)));
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(12));
        shape.setColor(0x1EFFFFFF);
        shape.setStroke(Math.round(dp(1)), 0x38FFFFFF);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), shape, null));
        button.setVisibility(GONE);
        return button;
    }

    private void updateSecondaryRow() {
        boolean hasPaste = pasteButton.getVisibility() == VISIBLE;
        boolean hasFile = fileButton.getVisibility() == VISIBLE;
        secondaryRow.setVisibility(hasPaste || hasFile ? VISIBLE : GONE);
        LayoutParams fileParams = (LayoutParams) fileButton.getLayoutParams();
        int gap = hasPaste && hasFile ? Math.round(dp(8)) : 0;
        if (fileParams.leftMargin != gap) {
            fileParams.leftMargin = gap;
            fileButton.setLayoutParams(fileParams);
        }
    }

    private float dp(float value) {
        return Dimens.dpExact(getContext(), value);
    }

    /** A message that taps open something, with a button that does the same or something near it. */
    void show(CharSequence text, Runnable onText, CharSequence buttonLabel, Runnable onButton) {
        message.setText(text);
        setTap(message, onText);
        if (buttonLabel == null) {
            pill.setVisibility(GONE);
            setTap(pill, null);
        } else {
            pill.setText(buttonLabel);
            pill.setVisibility(VISIBLE);
            setTap(pill, onButton);
        }
        suggestion.setVisibility(GONE);
        setTap(suggestion, null);
        pasteButton.setVisibility(GONE);
        setTap(pasteButton, null);
        fileButton.setVisibility(GONE);
        setTap(fileButton, null);
        updateSecondaryRow();
        setContentDescription(text);
    }

    /** Under the button, a quieter one: "paste the words"; the next {@link #show} removes it. */
    void offerPaste(CharSequence label, Runnable action) {
        pasteButton.setText(label);
        pasteButton.setVisibility(VISIBLE);
        setTap(pasteButton, action);
        updateSecondaryRow();
    }

    /** Beside the paste button, one more: the same words from a file; the next {@link #show} removes it. */
    void offerFile(CharSequence label, Runnable action) {
        fileButton.setText(label);
        fileButton.setVisibility(VISIBLE);
        setTap(fileButton, action);
        updateSecondaryRow();
    }

    /** Under the button, a line of advice that taps into a better choice; the next {@link #show} removes it. */
    void suggest(CharSequence text, Runnable action) {
        suggestion.setText(text);
        suggestion.setVisibility(VISIBLE);
        setTap(suggestion, action);
    }

    /** A message alone, that takes no taps. */
    void showNote(CharSequence text) {
        show(text, null, null, null);
    }

    /** Only the progress line; the tap on it is the cancel. */
    void showProgress(CharSequence text, Runnable onCancel) {
        show(text, onCancel, null, null);
    }

    /** Sets a tap handler; the listener first and the flag last, as {@link LyricsLayer#showMessage} explains. */
    private static void setTap(View view, final Runnable action) {
        view.setOnClickListener(action == null ? null : new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        view.setClickable(action != null);
    }
}
