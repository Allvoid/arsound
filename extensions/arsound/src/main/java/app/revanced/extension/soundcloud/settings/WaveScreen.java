package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.content.Context;
import android.content.Intent;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import app.revanced.extension.soundcloud.recommendations.MyWave;
import app.revanced.extension.soundcloud.recommendations.WaveArtistRules;
import app.revanced.extension.soundcloud.recommendations.WaveFilterDialog;
import app.revanced.extension.soundcloud.recommendations.WaveFilters;
import app.revanced.extension.soundcloud.recommendations.WaveMemory;
import app.revanced.extension.soundcloud.recommendations.WaveSource;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;
import app.revanced.extension.soundcloud.theme.ArsoundTheme;

/**
 * The settings of "My Wave": whether its tab stands in the bottom bar, where the tracks come from and what the wave
 * remembers. Starting the wave and its tracks are on the tab itself ({@code recommendations.WavePage}); this screen is
 * opened by the gear there and from the settings.
 */
final class WaveScreen extends SectionScreen {
    static final String ID = "wave";

    WaveScreen(SettingsUi ui) {
        super(ui);
    }

    /** The intent that opens this screen from anywhere in the app. */
    public static Intent intent(Context context) {
        return new Intent(context, ReVancedSettingsActivity.class).putExtra(ReVancedSettingsActivity.EXTRA_SCREEN, ID);
    }

    @Override
    String id() {
        return ID;
    }

    @Override
    String title() {
        return text("Моя волна", "My Wave");
    }

    @Override
    String description() {
        return text("Вкладка внизу экрана, откуда брать треки, память волны",
                "The tab of the bottom bar, where the tracks come from, what the wave remembers");
    }

    @Override
    String iconKey() {
        return "recs";
    }

    @Override
    String keywords() {
        return text("волна вкладка рекомендации бесконечно лайки last.fm deezer похожие радио фильтры жанр настроение язык энергия исполнители",
                "wave tab recommendations endless likes last.fm deezer related radio filters genre mood language energy artists");
    }

    @Override
    String summary() {
        return BoolSettings.HIDE_TAB_WAVE.get() ? text("Вкладка выключена", "Tab off") : text("Вкладка включена", "Tab on");
    }

    @Override
    void fill(LinearLayout list) {
        list.addView(ui.createSubHeading(text("Вкладка", "Tab")));
        list.addView(ui.createToggleRow(
                text("Вкладка «Моя волна»", "\"My Wave\" tab"),
                text("Отдельная вкладка внизу экрана, сразу после «Главной». На ней волна включается одной кнопкой, "
                                + "там же источники и треки волны. Эта же галочка стоит в «Нижней панели». "
                                + "После переключения приложение перезапустится.",
                        "A tab of its own in the bottom bar, right after Home. There the wave starts with one button, "
                                + "and the sources and the wave's tracks are there too. The same tick is on the \"Bottom "
                                + "bar\" screen. The app restarts after a switch."),
                !BoolSettings.HIDE_TAB_WAVE.get(),
                (button, checked) -> {
                    BoolSettings.HIDE_TAB_WAVE.set(!checked);
                    ArsoundTheme.restartApp(activity);
                }
        ).icon("recs").brief(text("Вкладка внизу, после «Главной».", "A tab in the bottom bar, after Home.")));

        list.addView(ui.createSubHeading(text("Откуда брать треки", "Where the tracks come from")));
        String[] icons = {"recs", "stats", "music"};
        for (WaveSource source : WaveSource.values()) {
            ToggleRow[] row = new ToggleRow[1];
            row[0] = ui.createToggleRow(source.label(), source.note(), source.isOn(), (button, checked) -> {
                if (!checked && WaveSource.onCount() <= 1) {
                    row[0].setChecked(true);
                    Toast.makeText(activity, text("Хотя бы один источник остаётся включённым",
                            "At least one source stays on"), Toast.LENGTH_SHORT).show();
                    return;
                }
                source.set(checked);
            });
            row[0].icon(icons[source.ordinal() % icons.length]);
            list.addView(row[0]);
        }

        list.addView(ui.createSubHeading(text("Фильтры треков", "Track filters")));
        ActionRow[] filterSummary = new ActionRow[1];
        Runnable refreshSummary = () -> {
            if (filterSummary[0] != null) filterSummary[0].description().setText(WaveFilters.summary());
        };
        filterSummary[0] = ui.createActionRow(text("Фильтры и похожесть", "Filters and similarity"),
                WaveFilters.summary(),
                v -> WaveFilterDialog.show(activity, refreshSummary));
        filterSummary[0].icon("recs");
        list.addView(filterSummary[0]);

        ActionRow[] genreRow = new ActionRow[1];
        genreRow[0] = ui.createActionRow(text("Жанр", "Genre"), genreDescription(),
                v -> editFilterText(text("Жанр", "Genre"), text("Например, house, rap или lo-fi", "For example house, rap or lo-fi"),
                        WaveFilters.genre(), value -> {
                            WaveFilters.setGenre(value);
                            genreRow[0].description().setText(genreDescription());
                            refreshSummary.run();
                        }));
        genreRow[0].icon("music");
        list.addView(genreRow[0]);

        ActionRow[] languageRow = new ActionRow[1];
        languageRow[0] = ui.createActionRow(text("Язык", "Language"), languageDescription(),
                v -> editFilterText(text("Язык", "Language"), text("ru, en, es…", "ru, en, es…"),
                        WaveFilters.language(), value -> {
                            WaveFilters.setLanguage(value);
                            languageRow[0].description().setText(languageDescription());
                            refreshSummary.run();
                        }));
        languageRow[0].icon("network");
        list.addView(languageRow[0]);

        Runnable onFilterChanged = () -> {
            MyWave.onFiltersChanged();
            refreshSummary.run();
        };
        list.addView(ui.createChoiceRow(text("Настроение", "Mood"),
                text("Оставлять треки только с этим настроением", "Keep only tracks with this mood"),
                WaveFilters.KEY_MOOD, WaveFilters.MOOD_DEFAULT, WaveFilters.MOOD_VALUES, WaveFilters.moodLabels(),
                onFilterChanged));
        list.addView(ui.createChoiceRow(text("Энергия", "Energy"),
                text("Оставлять треки с низкой, средней или высокой энергией", "Keep tracks of low, medium or high energy"),
                WaveFilters.KEY_ENERGY, WaveFilters.ENERGY_DEFAULT, WaveFilters.ENERGY_VALUES, WaveFilters.energyLabels(),
                onFilterChanged));
        list.addView(ui.createChoiceRow(text("Похожесть волны", "Wave similarity"),
                text("«Больше похожих» держится ближе к вашему вкусу и выбранным трекам — меньше новых исполнителей. "
                                + "«Меньше похожих» ищет дальше от привычного.",
                        "\"More similar\" stays closer to your taste and seeds, with fewer new artists. \"Less similar\" "
                                + "looks further from what you usually hear."),
                WaveFilters.KEY_SIMILARITY, WaveFilters.SIMILARITY_DEFAULT, WaveFilters.SIMILARITY_VALUES,
                WaveFilters.similarityLabels(), onFilterChanged));

        list.addView(ui.createSubHeading(text("Исполнители", "Artists")));
        ActionRow[] bannedRow = new ActionRow[1];
        bannedRow[0] = ui.createActionRow(text("Забаненные исполнители", "Banned artists"),
                bannedDescription(),
                v -> showArtistRules(bannedRow[0], true, refreshSummary));
        bannedRow[0].icon("trash");
        list.addView(bannedRow[0]);

        ActionRow[] boostedRow = new ActionRow[1];
        boostedRow[0] = ui.createActionRow(text("Повышенные исполнители", "Boosted artists"),
                boostedDescription(),
                v -> showArtistRules(boostedRow[0], false, refreshSummary));
        boostedRow[0].icon("recs");
        list.addView(boostedRow[0]);

        list.addView(ui.createSubHeading(text("Память волны", "What the wave remembers")));
        ActionRow[] forget = new ActionRow[1];
        forget[0] = ui.createActionRow(text("Забыть пропущенные и дослушанные", "Forget skipped and heard tracks"),
                remembered(),
                v -> {
                    WaveMemory.forget();
                    forget[0].description().setText(SettingText.split(remembered()).summary);
                    Toast.makeText(activity, text("Волна начнёт с чистого листа", "The wave starts afresh"),
                            Toast.LENGTH_SHORT).show();
                });
        forget[0].icon("trash");
        list.addView(forget[0]);
    }

    private static String genreDescription() {
        String value = WaveFilters.genre();
        return value.isEmpty() ? text("Любой жанр. Нажмите, чтобы задать.", "Any genre. Tap to set.")
                : text("Только жанр: ", "Only genre: ") + value;
    }

    private static String languageDescription() {
        String value = WaveFilters.language();
        return value.isEmpty() ? text("Любой язык. Нажмите, чтобы задать код языка.", "Any language. Tap to set a language code.")
                : text("Только язык: ", "Only language: ") + value;
    }

    private static String bannedDescription() {
        int count = WaveArtistRules.bannedCount();
        return count == 0 ? text("Никто не забанен. Исполнителя можно забанить из меню трека.",
                        "No one is banned. Ban an artist from a track's menu.")
                : text("Забанено: ", "Banned: ") + count + text(". Нажмите, чтобы убрать.", ". Tap to remove one.");
    }

    private static String boostedDescription() {
        int count = WaveArtistRules.boostedCount();
        return count == 0 ? text("Никто не повышен. Исполнителя можно повысить из меню трека.",
                        "No one is boosted. Boost an artist from a track's menu.")
                : text("Повышено: ", "Boosted: ") + count + text(". Нажмите, чтобы убрать.", ". Tap to remove one.");
    }

    private void editFilterText(String title, String hint, String current, java.util.function.Consumer<String> onSaved) {
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setHint(hint);
        if (current != null && !current.isEmpty()) input.setText(current);
        LinearLayout box = ui.createColumn();
        box.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0);
        box.addView(input);
        new ArsoundDialog(activity)
                .setTitle(title)
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(text("Сохранить", "Save"), (dialog, which) -> onSaved.accept(input.getText().toString()))
                .show();
    }

    private void showArtistRules(ActionRow row, boolean banned, Runnable refresh) {
        Map<String, String> rules = banned ? WaveArtistRules.banned() : WaveArtistRules.boosted();
        if (rules.isEmpty()) {
            Toast.makeText(activity, banned
                            ? text("Забаненных исполнителей нет", "No banned artists")
                            : text("Повышенных исполнителей нет", "No boosted artists"),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        List<Map.Entry<String, String>> entries = new ArrayList<>(rules.entrySet());
        CharSequence[] labels = new CharSequence[entries.size()];
        for (int i = 0; i < entries.size(); i++) labels[i] = entries.get(i).getValue();
        new ArsoundDialog(activity)
                .setTitle(banned ? text("Забаненные исполнители", "Banned artists")
                        : text("Повышенные исполнители", "Boosted artists"))
                .setItems(labels, (dialog, which) -> {
                    String key = entries.get(which).getKey();
                    if (banned) {
                        WaveArtistRules.unban(key);
                        row.description().setText(bannedDescription());
                    } else {
                        WaveArtistRules.unboost(key);
                        row.description().setText(boostedDescription());
                    }
                    dialog.dismiss();
                    refresh.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** What the wave remembers now, for the row that forgets it. */
    private static String remembered() {
        return text("Запомнено: пропущенных " + WaveMemory.skippedCount() + ", дослушанных " + WaveMemory.heardCount()
                        + ". Образцы волны — ваши лайки и треки, дослушанные хотя бы 45 секунд; трек, пропущенный в первые "
                        + "15 секунд, отдыхает три дня, «Не нравится» не предлагается никогда. Сброс начнёт с чистого листа, лайки и "
                        + "«Не нравится» не меняются.",
                "Remembered: " + WaveMemory.skippedCount() + " skipped, " + WaveMemory.heardCount()
                        + " heard. The wave's seeds are your likes and the tracks heard at least 45 seconds; a track skipped "
                        + "in the first 15 seconds rests three days, \"Not for me\" never comes again. Forgetting starts afresh; "
                        + "likes and \"Not for me\" stay as they are.");
    }
}
