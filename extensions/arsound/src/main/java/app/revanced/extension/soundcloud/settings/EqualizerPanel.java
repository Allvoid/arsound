package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import app.revanced.extension.soundcloud.player.AudioEqualizer;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.shared.Lang;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/** A drop-down of presets over a curve of the bands that can be dragged; the user's own presets in the same list. */
final class EqualizerPanel {
    private final AudioEqualizer.Info info;
    private final LinearLayout options;
    private final int bands;
    private final ReVancedSettingsActivity activity;
    private final SettingsUi ui;
    private final int accent;
    private final int primary;
    private final int card;
    private short[] levels;
    private LinearLayout header, list;
    private ImageView chevron;
    private EqualizerGraph graph;
    /** What the header row says now, to tell a drag step (only the curve moves) from a new choice. */
    private String shownTitle, shownNote;

    EqualizerPanel(SettingsUi ui, AudioEqualizer.Info info, LinearLayout options) {
        this.ui = ui;
        this.activity = ui.activity;
        this.accent = ArsoundTheme.palette(activity, "special");
        this.primary = ui.themeColor("themeColorPrimary");
        this.card = ArsoundTheme.palette(activity, "highlight");
        this.info = info;
        this.options = options;
        this.bands = info.centerFrequenciesHz.length;
    }

    private EqualizerChoice choice() {
        return EqualizerChoice.parse(Settings.getString(AudioEqualizer.CHOICE, ""));
    }

    void build() {
        // A preset of the phone chosen in an older version becomes the user's own band levels.
        long legacy = Settings.getLong(AudioEqualizer.PRESET,
                AudioEqualizer.CUSTOM);
        if (legacy >= 0 && legacy < info.presetLevels.length) {
            AudioEqualizer.setLevels(info.presetLevels[(int) legacy], "");
        }
        levels = AudioEqualizer.levels(bands);

        // The card: the chosen preset on top, the list of presets unfolds under it.
        LinearLayout dropdown = ui.createColumn();
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(card);
        shape.setCornerRadius(ui.dp(18));
        shape.setStroke(ui.dp(1), (accent & 0x00FFFFFF) | 0x40000000);
        dropdown.setBackground(shape);
        dropdown.setClipToOutline(true);
        LinearLayout.LayoutParams dropdownParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dropdownParams.leftMargin = dropdownParams.rightMargin = ui.dimen("spacing_m");
        dropdownParams.topMargin = ui.dimen("spacing_s");
        dropdownParams.bottomMargin = ui.dimen("spacing_m");
        header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        dropdown.addView(header);
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setVisibility(View.GONE);
        dropdown.addView(list);
        chevron = new ImageView(activity);
        chevron.setImageDrawable(ui.lineIcon(new float[]{.22f, .4f, .5f, .64f, .78f, .4f}, primary));
        header.setOnClickListener(v -> {
            boolean open = list.getVisibility() != View.VISIBLE;
            if (open) fillList();
            ui.foldOptions(list, chevron, open);
        });
        options.addView(dropdown, dropdownParams);

        graph = new EqualizerGraph(activity, info.centerFrequenciesHz, info.minLevel, info.maxLevel,
                accent, primary, card);
        graph.setLevels(levels, false);
        graph.setListener((band, level) -> {
            levels[band] = level;
            AudioEqualizer.setLevel(band, level, bands);
            showHeader();
            updateSelectedBandGainBadge();
        });
        graph.setSelectListener(this::onGraphBandTouched);
        LinearLayout.LayoutParams graphParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        graphParams.leftMargin = graphParams.rightMargin = ui.dimen("spacing_m");
        options.addView(graph, graphParams);
        addAdvanced(options);
        TextView hint = ui.createText("Body.Secondary", text(
                "Тяните точки вверх и вниз, чтобы подстроить звук. Свою настройку можно сохранить под своим именем — "
                        + "она появится в списке пресетов; удерживайте её там, чтобы переименовать или удалить.",
                "Drag the points up and down to tune the sound. Your tuning can be saved under a name and shows up in "
                        + "the preset list; hold it there to rename or delete it."));
        hint.setPadding(ui.dimen("spacing_m"), ui.dp(10), ui.dimen("spacing_m"), ui.dp(10));
        options.addView(hint);

        TextView save = ui.createText("H4.Primary", text("+ Сохранить как свой пресет", "+ Save as my preset"));
        save.setTextColor(accent);
        save.setGravity(Gravity.CENTER);
        save.setMinHeight(ui.dp(44));
        save.setPadding(ui.dp(18), ui.dp(8), ui.dp(18), ui.dp(8));
        GradientDrawable dashed = new GradientDrawable();
        dashed.setCornerRadius(ui.dp(100));
        dashed.setStroke(Math.max(1, ui.dp(1)), accent, ui.dp(5), ui.dp(4));
        save.setBackground(new RippleDrawable(
                ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x40000000), dashed, null));
        save.setOnClickListener(v -> askName(null));
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        saveParams.leftMargin = ui.dimen("spacing_m");
        saveParams.bottomMargin = ui.dimen("spacing_m");
        options.addView(save, saveParams);
        showHeader();
    }

    // region The extended equalizer (support ticket #116)

    /** Target index for the low shelf tab inside the inline extended equalizer card. */
    private static final int TARGET_SHELF = -1;
    /** The expanded editor inside the extended equalizer card; hidden while extended mode is off. */
    private LinearLayout advancedBody;
    private HorizontalScrollView chipScroll;
    private LinearLayout chipStrip;
    private LinearLayout editorArea;
    private TextView shelfChipView;
    private TextView[] bandChipViews;
    private TextView editorGainBadge;
    private TextView resetShapeBtn;
    /** Currently selected target in extended mode: 0..bands-1 for a band, or TARGET_SHELF (-1) for low shelf. */
    private int selectedTarget = 0;
    /** The frequency sliders: fine enough that the classic 1 kHz comes back as 1 kHz, not as 987 Hz. */
    private static final int FREQUENCY_STEPS = 4000;
    /** The shelf's corner: the same, between 40 and 400 Hz. */
    private static final int SHELF_STEPS = 1500;
    /** The width: tenths of an octave from 0.3 to 3.0. */
    private static final int WIDTH_STEPS = 27;
    /** The shelf's gain: half-decibels from -12 to +12 dB. */
    private static final int SHELF_GAIN_STEPS = 48;

    /**
     * Compact inline card right under the equalizer curve: a toggle at the top, and when enabled, a scrollable
     * strip of band/shelf chips plus live sliders directly inside the card so the curve stays visible while tuning.
     */
    private void addAdvanced(LinearLayout options) {
        LinearLayout cardBox = ui.createColumn();
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(card);
        cardBg.setCornerRadius(ui.dp(18));
        cardBg.setStroke(Math.max(1, ui.dp(1)), (accent & 0x00FFFFFF) | 0x40000000);
        cardBox.setBackground(cardBg);
        cardBox.setClipToOutline(true);

        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.leftMargin = cardParams.rightMargin = ui.dimen("spacing_m");
        cardParams.topMargin = ui.dp(12);

        // Header row: title + brief subtitle on the left, switch on the right.
        LinearLayout headerRow = new LinearLayout(activity);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(ui.dp(16), ui.dp(14), ui.dp(14), ui.dp(14));

        LinearLayout titles = ui.createColumn();
        TextView title = ui.createText("H4.Primary", text("Расширенный режим", "Extended mode"));
        TextView sub = ui.createText("Body.Secondary", text(
                "Частота и ширина полос, низкая полка",
                "Band frequency, width and low shelf"));
        sub.setPadding(0, ui.dp(2), 0, 0);
        titles.addView(title);
        titles.addView(sub);
        headerRow.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(activity);
        sw.setChecked(AudioEqualizer.isAdvanced());
        sw.setSaveEnabled(false);
        ColorStateList thumbTint = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{0xFFFFFFFF, (primary & 0x00FFFFFF) | 0xCC000000});
        ColorStateList trackTint = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{accent, (primary & 0x00FFFFFF) | 0x33000000});
        sw.setThumbTintList(thumbTint);
        sw.setTrackTintList(trackTint);
        sw.setOnCheckedChangeListener((button, checked) -> {
            AudioEqualizer.setAdvanced(checked);
            afterShapeChanged();
        });
        headerRow.setOnClickListener(v -> sw.toggle());
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.leftMargin = ui.dp(10);
        headerRow.addView(sw, swLp);
        cardBox.addView(headerRow);

        // Expandable body inside the same card.
        advancedBody = ui.createColumn();

        View divider = new View(activity);
        divider.setBackgroundColor((primary & 0x00FFFFFF) | 0x1A000000);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1)));
        divLp.leftMargin = divLp.rightMargin = ui.dp(14);
        advancedBody.addView(divider, divLp);

        chipScroll = new HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chipStrip = new LinearLayout(activity);
        chipStrip.setOrientation(LinearLayout.HORIZONTAL);
        chipStrip.setGravity(Gravity.CENTER_VERTICAL);
        chipStrip.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(4));
        chipScroll.addView(chipStrip);
        advancedBody.addView(chipScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        editorArea = ui.createColumn();
        editorArea.setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(14));
        advancedBody.addView(editorArea);

        cardBox.addView(advancedBody);
        options.addView(cardBox, cardParams);
        fillAdvanced();
    }

    /** When a band handle is touched on the graph above, select that band in the inline card. */
    private void onGraphBandTouched(int band) {
        if (!AudioEqualizer.isAdvanced()) return;
        if (selectedTarget == band) return;
        selectTarget(band, true);
    }

    /** Rebuilds the chip strip and inline controls whenever extended mode is toggled or reset. */
    private void fillAdvanced() {
        if (!AudioEqualizer.isAdvanced()) {
            advancedBody.setVisibility(View.GONE);
            graph.setSelectedBand(-1);
            return;
        }
        advancedBody.setVisibility(View.VISIBLE);
        if (selectedTarget >= bands) selectedTarget = 0;

        chipStrip.removeAllViews();
        int[] hz = AudioEqualizer.bandFrequenciesHz();
        bandChipViews = new TextView[hz.length];

        // Low shelf chip first
        shelfChipView = makeChip(shelfChipLabel(), selectedTarget == TARGET_SHELF);
        shelfChipView.setOnClickListener(v -> selectTarget(TARGET_SHELF, false));
        chipStrip.addView(shelfChipView, chipParams(false));

        // Band chips
        for (int i = 0; i < hz.length; i++) {
            final int band = i;
            TextView chip = makeChip(frequency(hz[i]), selectedTarget == band);
            chip.setOnClickListener(v -> selectTarget(band, false));
            bandChipViews[i] = chip;
            chipStrip.addView(chip, chipParams(true));
        }

        graph.setSelectedBand(selectedTarget);
        renderEditor();
    }

    private void selectTarget(int target, boolean scrollChipIntoView) {
        selectedTarget = target;
        updateChipStyles();
        graph.setSelectedBand(selectedTarget);
        renderEditor();
        if (scrollChipIntoView) {
            View chip = target == TARGET_SHELF
                    ? shelfChipView
                    : (bandChipViews != null && target >= 0 && target < bandChipViews.length ? bandChipViews[target] : null);
            if (chip != null) {
                chipScroll.post(() -> {
                    int center = chip.getLeft() - (chipScroll.getWidth() - chip.getWidth()) / 2;
                    chipScroll.smoothScrollTo(Math.max(0, center), 0);
                });
            }
        }
    }

    private void updateChipStyles() {
        if (shelfChipView != null) {
            shelfChipView.setText(shelfChipLabel());
            styleChip(shelfChipView, selectedTarget == TARGET_SHELF);
        }
        if (bandChipViews != null) {
            for (int i = 0; i < bandChipViews.length; i++) {
                styleChip(bandChipViews[i], selectedTarget == i);
            }
        }
    }

    private String shelfChipLabel() {
        int gain = AudioEqualizer.shelfMillibels();
        String base = text("Полка", "Shelf");
        return gain == 0 ? base : base + " " + decibels(gain);
    }

    private TextView makeChip(String label, boolean active) {
        TextView chip = new TextView(activity);
        chip.setText(label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setPadding(ui.dp(12), ui.dp(7), ui.dp(12), ui.dp(7));
        chip.setMinHeight(ui.dp(34));
        styleChip(chip, active);
        return chip;
    }

    private void styleChip(TextView chip, boolean active) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(ui.dp(100));
        if (active) {
            bg.setColor((accent & 0x00FFFFFF) | 0x33000000);
            bg.setStroke(Math.max(1, ui.dp(1)), accent);
            chip.setTextColor(accent);
            chip.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            bg.setColor((primary & 0x00FFFFFF) | 0x12000000);
            bg.setStroke(Math.max(1, ui.dp(1)), (primary & 0x00FFFFFF) | 0x1A000000);
            chip.setTextColor((primary & 0x00FFFFFF) | 0xCC000000);
            chip.setTypeface(Typeface.DEFAULT);
        }
        chip.setBackground(new RippleDrawable(
                ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x33000000), bg, null));
    }

    private LinearLayout.LayoutParams chipParams(boolean withLeftGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (withLeftGap) lp.leftMargin = ui.dp(6);
        return lp;
    }

    /** Renders the inline controls (title + live sliders) for the currently selected band or low shelf. */
    private void renderEditor() {
        editorArea.removeAllViews();
        editorGainBadge = null;

        // Top row of the editor: selected item title + gain badge on the left, Reset pill on the right.
        LinearLayout topRow = new LinearLayout(activity);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView itemTitle = new TextView(activity);
        itemTitle.setTextColor(primary);
        itemTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        itemTitle.setTypeface(Typeface.DEFAULT_BOLD);
        itemTitle.setSingleLine(true);
        itemTitle.setEllipsize(TextUtils.TruncateAt.END);
        if (selectedTarget == TARGET_SHELF) {
            itemTitle.setText(text("Низкая полка", "Low shelf"));
        } else {
            itemTitle.setText(text("Полоса ", "Band ") + (selectedTarget + 1));
        }
        topRow.addView(itemTitle);

        editorGainBadge = new TextView(activity);
        editorGainBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        editorGainBadge.setTextColor((primary & 0x00FFFFFF) | 0x99000000);
        editorGainBadge.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        updateSelectedBandGainBadge();
        topRow.addView(editorGainBadge, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        resetShapeBtn = new TextView(activity);
        resetShapeBtn.setText(text("Сбросить", "Reset"));
        resetShapeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        resetShapeBtn.setTextColor(accent);
        resetShapeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        resetShapeBtn.setPadding(ui.dp(10), ui.dp(5), ui.dp(10), ui.dp(5));
        GradientDrawable resetBg = new GradientDrawable();
        resetBg.setCornerRadius(ui.dp(100));
        resetBg.setColor((accent & 0x00FFFFFF) | 0x1F000000);
        resetShapeBtn.setBackground(new RippleDrawable(
                ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x33000000), resetBg, null));
        resetShapeBtn.setOnClickListener(v -> {
            AudioEqualizer.resetShape();
            afterShapeChanged();
        });
        updateResetVisibility();
        topRow.addView(resetShapeBtn);
        editorArea.addView(topRow);

        if (selectedTarget == TARGET_SHELF) {
            addShelfControls();
        } else {
            addBandControls(selectedTarget);
        }
    }

    private void updateSelectedBandGainBadge() {
        if (editorGainBadge == null) return;
        if (selectedTarget == TARGET_SHELF) {
            int mb = AudioEqualizer.shelfMillibels();
            editorGainBadge.setText(mb == 0 ? text("выключена", "off") : decibels(mb));
        } else if (levels != null && selectedTarget >= 0 && selectedTarget < levels.length) {
            editorGainBadge.setText(decibels(levels[selectedTarget]));
        }
    }

    private void updateResetVisibility() {
        if (resetShapeBtn != null) {
            resetShapeBtn.setVisibility(AudioEqualizer.shapeIsClassic() ? View.GONE : View.VISIBLE);
        }
    }

    private void addBandControls(int band) {
        final double[] now = {AudioEqualizer.bandHz(band), AudioEqualizer.bandWidthOctaves(band)};
        final IntConsumer[] moveHz = new IntConsumer[1];

        editorArea.addView(createInlineSlider(
                text("Частота", "Frequency"),
                FREQUENCY_STEPS, frequencyProgress(now[0]),
                progress -> frequency((int) Math.round(bandFrequency(progress))),
                progress -> {
                    now[0] = bandFrequency(progress);
                    AudioEqualizer.setBand(band, now[0], now[1]);
                    double kept = AudioEqualizer.bandHz(band);
                    if (Math.abs(kept - now[0]) > 0.5) {
                        now[0] = kept;
                        if (moveHz[0] != null) moveHz[0].accept(frequencyProgress(kept));
                    }
                    syncBandFrequencyUi(band, (int) Math.round(now[0]));
                    updateResetVisibility();
                },
                moveHz));

        editorArea.addView(createInlineSlider(
                text("Ширина", "Width"),
                WIDTH_STEPS, widthProgress(now[1]),
                progress -> width(bandWidth(progress)),
                progress -> {
                    now[1] = bandWidth(progress);
                    AudioEqualizer.setBand(band, now[0], now[1]);
                    updateResetVisibility();
                },
                null));
    }

    private void addShelfControls() {
        final double[] now = {AudioEqualizer.shelfHz(), AudioEqualizer.shelfMillibels()};

        editorArea.addView(createInlineSlider(
                text("Частота полки", "Shelf corner"),
                SHELF_STEPS, shelfProgress(now[0]),
                progress -> frequency((int) Math.round(shelfFrequency(progress))),
                progress -> {
                    now[0] = shelfFrequency(progress);
                    AudioEqualizer.setShelf(now[0], (int) now[1]);
                    updateResetVisibility();
                },
                null));

        editorArea.addView(createInlineSlider(
                text("Усиление", "Gain"),
                SHELF_GAIN_STEPS, shelfGainProgress((int) now[1]),
                progress -> {
                    int mb = shelfGain(progress);
                    return mb == 0 ? text("Выкл", "Off") : decibels(mb);
                },
                progress -> {
                    now[1] = shelfGain(progress);
                    AudioEqualizer.setShelf(now[0], (int) now[1]);
                    if (shelfChipView != null) shelfChipView.setText(shelfChipLabel());
                    updateSelectedBandGainBadge();
                    updateResetVisibility();
                },
                null));
    }

    /** Updates the graph labels and active chip text live while dragging a band's frequency slider. */
    private void syncBandFrequencyUi(int band, int hz) {
        info.centerFrequenciesHz = AudioEqualizer.bandFrequenciesHz();
        graph.setFrequencies(info.centerFrequenciesHz);
        if (bandChipViews != null && band >= 0 && band < bandChipViews.length) {
            bandChipViews[band].setText(frequency(hz));
        }
    }

    /** Compact slider block: label on the left, bold accent readout on the right, SeekBar underneath. */
    private View createInlineSlider(String title, int max, int initialProgress,
                                    IntFunction<String> formatter, IntConsumer onChange,
                                    IntConsumer[] externalSet) {
        LinearLayout block = ui.createColumn();
        block.setPadding(0, ui.dp(10), 0, 0);

        LinearLayout labelRow = new LinearLayout(activity);
        labelRow.setOrientation(LinearLayout.HORIZONTAL);
        labelRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView label = new TextView(activity);
        label.setText(title);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        label.setTextColor((primary & 0x00FFFFFF) | 0xCC000000);
        labelRow.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView value = new TextView(activity);
        value.setText(formatter.apply(initialProgress));
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        value.setTextColor(accent);
        value.setTypeface(Typeface.DEFAULT_BOLD);
        labelRow.addView(value);
        block.addView(labelRow);

        SeekBar slider = new SeekBar(activity);
        slider.setMax(max);
        slider.setProgress(initialProgress);
        slider.setProgressTintList(ColorStateList.valueOf(accent));
        slider.setThumbTintList(ColorStateList.valueOf(accent));
        slider.setSaveEnabled(false);
        slider.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(2));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser) return;
                value.setText(formatter.apply(progress));
                onChange.accept(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
            }
        });
        block.addView(slider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (externalSet != null) {
            externalSet[0] = newValue -> {
                slider.setProgress(newValue);
                value.setText(formatter.apply(newValue));
            };
        }
        return block;
    }

    /** A band moved, the shelf changed or the mode turned: the curve, the preset mapping and the card follow. */
    private void afterShapeChanged() {
        info.centerFrequenciesHz = AudioEqualizer.bandFrequenciesHz();
        graph.setFrequencies(info.centerFrequenciesHz);
        fillAdvanced();
    }

    /** Hertz on the sliders' scale: the same share of the octaves between the lowest and the highest. */
    static double bandFrequency(int progress) {
        return onScale(progress, FREQUENCY_STEPS, AudioEqualizer.BAND_MIN_HZ, AudioEqualizer.BAND_MAX_HZ);
    }

    static int frequencyProgress(double hz) {
        return onScaleProgress(hz, FREQUENCY_STEPS, AudioEqualizer.BAND_MIN_HZ, AudioEqualizer.BAND_MAX_HZ);
    }

    static double shelfFrequency(int progress) {
        return onScale(progress, SHELF_STEPS, AudioEqualizer.SHELF_MIN_HZ, AudioEqualizer.SHELF_MAX_HZ);
    }

    static int shelfProgress(double hz) {
        return onScaleProgress(hz, SHELF_STEPS, AudioEqualizer.SHELF_MIN_HZ, AudioEqualizer.SHELF_MAX_HZ);
    }

    /** The width in octaves at a step of the slider: tenths, from 0.3 to 3.0. */
    static double bandWidth(int progress) {
        return AudioEqualizer.BAND_MIN_WIDTH + 0.1 * Math.max(0, Math.min(WIDTH_STEPS, progress));
    }

    static int widthProgress(double width) {
        return (int) Math.round((Math.max(AudioEqualizer.BAND_MIN_WIDTH,
                Math.min(AudioEqualizer.BAND_MAX_WIDTH, width)) - AudioEqualizer.BAND_MIN_WIDTH) / 0.1);
    }

    /** The shelf's gain in millibels at a step: half-decibels from -12 to +12 dB. */
    static int shelfGain(int progress) {
        return AudioEqualizer.SHELF_MIN_MB + 50 * Math.max(0, Math.min(SHELF_GAIN_STEPS, progress));
    }

    static int shelfGainProgress(int millibels) {
        return (int) Math.round((Math.max(AudioEqualizer.SHELF_MIN_MB,
                Math.min(AudioEqualizer.SHELF_MAX_MB, millibels)) - AudioEqualizer.SHELF_MIN_MB) / 50.0);
    }

    /** The frequency at a step of a slider that runs over the octaves between two hertz. */
    private static double onScale(int progress, int steps, double low, double high) {
        int step = Math.max(0, Math.min(steps, progress));
        return low * Math.pow(high / low, step / (double) steps);
    }

    private static int onScaleProgress(double hz, int steps, double low, double high) {
        double value = Math.max(low, Math.min(high, hz));
        return (int) Math.round(steps * Math.log(value / low) / Math.log(high / low));
    }

    /** A frequency as the settings screen writes them: "250 Гц", "1 кГц", "16 кГц". */
    private static String frequency(int hz) {
        boolean russian = Lang.russian();
        if (hz < 1000) return hz + (russian ? " Гц" : " Hz");
        String khz = hz % 1000 == 0 || hz >= 10_000
                ? String.valueOf(Math.round(hz / 1000f))
                : String.format(Locale.US, "%.1f", hz / 1000f);
        return khz + (russian ? " кГц" : " kHz");
    }

    /** A width in octaves: "1.0 окт.". */
    private static String width(double octaves) {
        return String.format(Locale.US, "%.1f", octaves) + text(" окт.", " oct.");
    }

    /** A gain: "+3.0 дБ". */
    private static String decibels(int millibels) {
        String value = String.format(Locale.US, "%+.1f", millibels / 100f);
        return (millibels == 0 ? "0" : value.replace('.', Lang.russian() ? ',' : '.'))
                + text(" дБ", " dB");
    }

    // endregion

    /** Name, note and curve of what is chosen now, in the closed drop-down. */
    private void showHeader() {        EqualizerChoice choice = choice();
        String title, note;
        short[] shape = levels;
        AudioEqualizer.Preset preset = choice.isBuiltIn() ? AudioEqualizer.preset(choice.value()) : null;
        if (preset != null) {
            title = preset.name();
            note = preset.note();
        } else if (choice.isUser()) {
            title = choice.value();
            note = text("Ваш пресет", "Your preset");
        } else {
            title = text("Своя настройка", "Custom");
            note = text("Не сохранена", "Not saved");
        }
        // Every step of a drag lands here: while the words stay the same, only the small curve is redrawn.
        View thumbnail = header.findViewWithTag("curve");
        if (thumbnail != null && title.equals(shownTitle) && note.equals(shownNote)) {
            thumbnail.setBackground(curveThumbnail(shape));
            return;
        }
        shownTitle = title;
        shownNote = note;
        TextView old = header.getChildCount() > 0 ? (TextView) header.findViewWithTag("name") : null;
        boolean changed = old == null || !title.equals(old.getText().toString());
        header.removeAllViews();
        View row = presetRow(title, note, shape, false);
        // The row's views move into the header, which keeps its own click and the arrow.
        ViewGroup source = (ViewGroup) row;
        while (source.getChildCount() > 0) {
            View child = source.getChildAt(0);
            source.removeViewAt(0);
            header.addView(child);
        }
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(row.getPaddingLeft(), row.getPaddingTop(), row.getPaddingRight(), row.getPaddingBottom());
        header.setBackgroundResource(ui.themeAttribute(android.R.attr.selectableItemBackground));
        if (chevron.getParent() != null) ((ViewGroup) chevron.getParent()).removeView(chevron);
        header.addView(chevron, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
        header.setContentDescription(text("Пресет: ", "Preset: ") + title);
        if (changed) {
            View name = header.findViewWithTag("name");
            name.setAlpha(0f);
            name.setTranslationY(ui.dp(6));
            name.animate().alpha(1f).translationY(0).setDuration(220).start();
        }
    }

    /** The unfolding list: built-in presets, then the user's. */
    private void fillList() {
        list.removeAllViews();
        EqualizerChoice choice = choice();
        View divider = new View(activity);
        divider.setBackgroundColor((primary & 0x00FFFFFF) | 0x1A000000);
        list.addView(divider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, ui.dp(1) / 2)));
        for (AudioEqualizer.Preset preset : AudioEqualizer.PRESETS) {
            short[] shape = preset.levels(info);
            EqualizerChoice builtIn = EqualizerChoice.builtIn(preset.id);
            View row = presetRow(preset.name(), preset.note(), shape, builtIn.equals(choice));
            row.setOnClickListener(v -> choose(shape, builtIn));
            list.addView(row);
        }
        List<AudioEqualizer.UserPreset> mine = AudioEqualizer.userPresets(bands);
        if (mine.isEmpty()) return;
        TextView heading = ui.createText("H4.Secondary", text("Мои пресеты", "My presets"));
        heading.setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(4));
        list.addView(heading);
        for (AudioEqualizer.UserPreset preset : mine) {
            EqualizerChoice own = EqualizerChoice.user(preset.name);
            View row = presetRow(preset.name, text("Ваш пресет · удерживайте, чтобы изменить", "Your preset · hold to edit"),
                    preset.levels, own.equals(choice));
            row.setOnClickListener(v -> choose(preset.levels, own));
            row.setOnLongClickListener(v -> {
                editUserPreset(preset.name);
                return true;
            });
            list.addView(row);
        }
    }

    /** A narrower scale than the big curve (±10 dB), so gentle presets still show their shape. */
    private CurveThumbnail curveThumbnail(short[] shape) {
        return new CurveThumbnail(shape, (short) -1000, (short) 1000, accent,
                (primary & 0x00FFFFFF) | 0x14000000, ui.dp(1));
    }

    /** A preset row: a small picture of its curve, the name and the note, a tick when chosen. */
    private View presetRow(String title, String note, short[] shape, boolean selected) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(ui.themeAttribute(android.R.attr.selectableItemBackground));
        row.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(10));

        View curve = new View(activity);
        curve.setTag("curve");
        curve.setBackground(curveThumbnail(shape));
        LinearLayout.LayoutParams curveParams = new LinearLayout.LayoutParams(ui.dp(56), ui.dp(36));
        curveParams.rightMargin = ui.dp(14);
        row.addView(curve, curveParams);

        LinearLayout texts = ui.createColumn();
        TextView name = ui.createText("H4.Primary", title);
        name.setTag("name");
        if (selected) name.setTextColor(accent);
        texts.addView(name);
        texts.addView(ui.createText("Body.Secondary", note));
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (selected) {
            ImageView tick = new ImageView(activity);
            tick.setImageDrawable(ui.lineIcon(new float[]{.2f, .52f, .42f, .72f, .82f, .3f}, accent));
            row.addView(tick, new LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)));
        }
        return row;
    }

    private void choose(short[] chosen, EqualizerChoice choice) {
        levels = chosen.clone();
        AudioEqualizer.setLevels(levels, choice.toStored());
        ui.foldOptions(list, chevron, false);
        graph.setLevels(levels, true);
        showHeader();
    }

    /** After saving, renaming or deleting: the header, and the list if it is open. */
    private void refresh() {
        showHeader();
        if (list.getVisibility() == View.VISIBLE) fillList();
    }

    /** Asks for a name: to save the current curve, or to rename the given preset. */
    private void askName(String renaming) {
        EditText input = new EditText(activity);
        input.setSingleLine(true);
        input.setText(renaming != null ? renaming
                : text("Мой пресет ", "My preset ") + (AudioEqualizer.userPresets(bands).size() + 1));
        input.selectAll();
        FrameLayout box = new FrameLayout(activity);
        box.setPadding(ui.dimen("spacing_m"), ui.dp(8), ui.dimen("spacing_m"), 0);
        box.addView(input);
        new ArsoundDialog(activity)
                .setTitle(renaming != null ? text("Новое имя", "New name") : text("Сохранить пресет", "Save preset"))
                .setView(box)
                .setPositiveButton(text("Готово", "Done"), (dialog, which) -> {
                    String value = input.getText().toString().trim();
                    if (value.isEmpty()) return;
                    if (renaming != null) {
                        AudioEqualizer.renameUserPreset(renaming, value, bands);
                    } else {
                        AudioEqualizer.saveUserPreset(value, levels);
                    }
                    refresh();
                })
                .setNegativeButton(text("Отмена", "Cancel"), null)
                .show();
        input.requestFocus();
    }

    private void editUserPreset(String presetName) {
        new ArsoundDialog(activity)
                .setTitle(presetName)
                .setItems(new String[]{text("Переименовать", "Rename"), text("Удалить", "Delete")}, (dialog, which) -> {
                    if (which == 0) {
                        askName(presetName);
                    } else {
                        AudioEqualizer.deleteUserPreset(presetName, bands);
                        refresh();
                    }
                })
                .show();
    }
}
