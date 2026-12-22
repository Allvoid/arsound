package app.revanced.extension.soundcloud.recommendations;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Colors;
import app.revanced.extension.soundcloud.shared.Dimens;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * The compact filters dialog of the "My Wave" tab: genre and language fields, and rows that cycle mood, energy and
 * how similar the wave stays to the taste. The same filters live on the wave's settings screen ({@code WaveScreen}).
 */
public final class WaveFilterDialog {
    private WaveFilterDialog() {
    }

    public static void show(Context context, Runnable onChanged) {
        int primary = ArsoundTheme.palette(context, "primary");
        int secondary = ArsoundTheme.palette(context, "secondary");
        int accent = ArsoundTheme.palette(context, "special");

        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(Dimens.dp(context, 20), Dimens.dp(context, 4), Dimens.dp(context, 20), Dimens.dp(context, 4));
        form.setTag(ArsoundDialog.KEEP_COLORS);

        form.addView(caption(context, secondary, text("Жанр (например, house или rap)", "Genre (for example house or rap)")));
        EditText genre = field(context, text("Любой жанр", "Any genre"), WaveFilters.genre());
        form.addView(genre);

        form.addView(caption(context, secondary, text("Язык (ru, en, es…)", "Language (ru, en, es…)")));
        EditText language = field(context, text("Любой язык", "Any language"), WaveFilters.language());
        form.addView(language);

        String[] moodLabels = WaveFilters.moodLabels();
        Selector mood = selector(context, primary, secondary, text("Настроение", "Mood"), moodLabels, (int) WaveFilters.moodIndex());
        form.addView(mood.view);

        String[] energyLabels = WaveFilters.energyLabels();
        Selector energy = selector(context, primary, secondary, text("Энергия", "Energy"), energyLabels, (int) WaveFilters.energyIndex());
        form.addView(energy.view);

        String[] similarityLabels = WaveFilters.similarityLabels();
        Selector similarity = selector(context, primary, secondary, text("Похожесть", "Similarity"), similarityLabels,
                (int) WaveFilters.similarityIndex());
        form.addView(similarity.view);

        TextView note = new TextView(context);
        note.setText(text("Активные фильтры сужают новые треки волны; «Похожесть» меняет, насколько близко к вашему вкусу "
                        + "волна подбирает следующие треки.",
                "Active filters narrow the new tracks of the wave; \"Similarity\" changes how close to your taste the "
                        + "wave picks the next tracks."));
        note.setTextColor(secondary);
        note.setTextSize(12.5f);
        note.setPadding(0, Dimens.dp(context, 10), 0, Dimens.dp(context, 2));
        form.addView(note);

        new ArsoundDialog(context)
                .setTitle(text("Фильтры волны", "Wave filters"))
                .setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(text("Сбросить", "Reset"), (dialog, which) -> {
                    WaveFilters.clear();
                    if (onChanged != null) onChanged.run();
                })
                .setPositiveButton(text("Сохранить", "Save"), (dialog, which) -> {
                    WaveFilters.setGenre(genre.getText().toString());
                    WaveFilters.setLanguage(language.getText().toString());
                    WaveFilters.setMoodIndex(mood.index);
                    WaveFilters.setEnergyIndex(energy.index);
                    WaveFilters.setSimilarityIndex(similarity.index);
                    if (onChanged != null) onChanged.run();
                })
                .show();
    }

    private static TextView caption(Context context, int color, String value) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(13f);
        view.setPadding(0, Dimens.dp(context, 10), 0, Dimens.dp(context, 2));
        return view;
    }

    private static EditText field(Context context, String hint, String value) {
        EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setTextSize(15f);
        input.setHint(hint);
        if (value != null && !value.isEmpty()) input.setText(value);
        return input;
    }

    private static Selector selector(Context context, int primary, int secondary, String title, String[] labels, int initial) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(Dimens.dp(context, 48));
        row.setPadding(0, Dimens.dp(context, 8), 0, Dimens.dp(context, 8));
        GradientDrawable divider = new GradientDrawable();
        divider.setColor(Colors.withAlpha(primary, 0x14));
        row.setBackground(divider);
        row.setClickable(true);
        row.setFocusable(true);

        TextView label = new TextView(context);
        label.setText(title);
        label.setTextColor(primary);
        label.setTextSize(15f);
        row.addView(label, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView value = new TextView(context);
        value.setTextColor(secondary);
        value.setTextSize(14f);
        value.setGravity(Gravity.END);
        row.addView(value);

        Selector selector = new Selector(row, value, labels, Math.max(0, Math.min(initial, labels.length - 1)));
        selector.render();
        row.setOnClickListener(v -> {
            selector.index = (selector.index + 1) % labels.length;
            selector.render();
        });
        return selector;
    }

    private static final class Selector {
        final LinearLayout view;
        final TextView value;
        final String[] labels;
        int index;

        Selector(LinearLayout view, TextView value, String[] labels, int index) {
            this.view = view;
            this.value = value;
            this.labels = labels;
            this.index = index;
        }

        void render() {
            value.setText(labels[index]);
        }
    }
}
