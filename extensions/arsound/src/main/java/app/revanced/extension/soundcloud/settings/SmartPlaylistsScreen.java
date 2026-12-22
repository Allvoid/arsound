package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.text.InputType;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

import java.util.List;

import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.local.SmartPlaylistRule;
import app.revanced.extension.soundcloud.local.SmartPlaylists;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;

/**
 * Smart playlists: the four built-in rules and the user's own rules. Every smart playlist is a local playlist whose
 * tracks are calculated when it is opened, from the imported files' tags and the listening history.
 */
final class SmartPlaylistsScreen extends SectionScreen {
    static final String ID = "smart";

    SmartPlaylistsScreen(SettingsUi ui) {
        super(ui);
    }

    @Override
    String id() {
        return ID;
    }

    @Override
    String title() {
        return text("Умные плейлисты", "Smart playlists");
    }

    @Override
    String description() {
        return text("Плейлисты по правилам: жанр, год, битрейт, новинки, прослушивания",
                "Rule-based playlists: genre, year, bit rate, recent additions, plays");
    }

    @Override
    String iconKey() {
        return "music";
    }

    @Override
    String summary() {
        return text("Плейлисты, которые собираются по правилам из вашей музыки",
                "Playlists built by rules from your music");
    }

    @Override
    void fill(LinearLayout list) {
        list.addView(ui.createSubHeading(text("Правила", "Rules")));
        LinearLayout rules = ui.createColumn();
        list.addView(rules);
        list.addView(ui.createActionRow(text("Создать умный плейлист", "Create a smart playlist"),
                text("Выберите жанр, годы, битрейт, формат и другие условия.",
                        "Choose genre, years, bit rate, format and other conditions."),
                v -> createDialog(rules)));
        rebuild(rules);
    }

    private void rebuild(LinearLayout rules) {
        rules.removeAllViews();
        List<SmartPlaylists.Definition> definitions = SmartPlaylists.definitions();
        SettingsGroup card = new SettingsGroup(ui).withoutDividers();
        card.setLayoutParams(SettingsGroup.pageParams(ui));
        for (SmartPlaylists.Definition definition : definitions) {
            ActionRow row = ui.createActionRow(definition.rule.title, describe(definition.rule), v -> { });
            if (definition.builtin) {
                if (definition.rule.noPlaysDays > 0) {
                    row.value(text(definition.rule.noPlaysDays + " дн.", definition.rule.noPlaysDays + " days"));
                } else if (definition.rule.addedWithinDays > 0) {
                    row.value(text("за " + definition.rule.addedWithinDays + " дн.",
                            "last " + definition.rule.addedWithinDays + " days"));
                } else if (definition.rule.mostPlayed) {
                    row.value(text("по прослушиваниям", "by plays"));
                } else if (definition.rule.losslessOnly) {
                    row.value(text("без потерь", "lossless"));
                }
            } else {
                row.value(text("Удалить", "Delete"));
                row.setOnClickListener(v -> new ArsoundDialog(activity)
                        .setTitle(text("Удалить умный плейлист?", "Delete smart playlist?"))
                        .setMessage(definition.rule.title)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(text("Удалить", "Delete"), (dialog, which) -> {
                            SmartPlaylists.removeCustom(definition.urn);
                            rebuild(rules);
                        })
                        .show());
            }
            card.addView(row);
        }
        rules.addView(card);
    }

    private static String describe(SmartPlaylistRule rule) {
        StringBuilder parts = new StringBuilder();
        if (!rule.genre.isEmpty()) append(parts, text("жанр: " + rule.genre, "genre: " + rule.genre));
        if (rule.yearFrom > 0 || rule.yearTo > 0) {
            String years = rule.yearTo > 0 ? rule.yearFrom + "–" + rule.yearTo : "≥ " + rule.yearFrom;
            append(parts, text("годы: " + years, "years: " + years));
        }
        if (rule.minBitrate > 0) append(parts, text("битрейт ≥ " + rule.minBitrate / 1000 + " кбит/с",
                "bit rate ≥ " + rule.minBitrate / 1000 + " kbps"));
        if (rule.losslessOnly) append(parts, text("только без потерь", "lossless only"));
        if (rule.addedWithinDays > 0) append(parts, text("добавлены за " + rule.addedWithinDays + " дн.",
                "added in the last " + rule.addedWithinDays + " days"));
        if (rule.mostPlayed) append(parts, text("есть прослушивания", "has plays"));
        if (rule.noPlaysDays > 0) append(parts, text("не слушали " + rule.noPlaysDays + " дн.",
                "not played for " + rule.noPlaysDays + " days"));
        if (rule.limit > 0) append(parts, text("до " + rule.limit + " треков", "up to " + rule.limit + " tracks"));
        return parts.length() == 0 ? text("Все импортированные треки", "All imported tracks") : parts.toString();
    }

    private static void append(StringBuilder builder, String part) {
        if (builder.length() > 0) builder.append(" · ");
        builder.append(part);
    }

    private void createDialog(LinearLayout rules) {
        LinearLayout form = ui.createColumn();
        form.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0);
        EditText title = field(InputType.TYPE_CLASS_TEXT, "");
        EditText genre = field(InputType.TYPE_CLASS_TEXT, "");
        EditText yearFrom = field(InputType.TYPE_CLASS_NUMBER, "");
        EditText yearTo = field(InputType.TYPE_CLASS_NUMBER, "");
        EditText bitrate = field(InputType.TYPE_CLASS_NUMBER, "");
        EditText addedDays = field(InputType.TYPE_CLASS_NUMBER, "");
        EditText noPlaysDays = field(InputType.TYPE_CLASS_NUMBER, "");
        EditText limit = field(InputType.TYPE_CLASS_NUMBER, "100");
        CheckBox lossless = new CheckBox(activity);
        lossless.setText(text("Только без потерь (FLAC, WAV, ALAC)", "Lossless only (FLAC, WAV, ALAC)"));
        CheckBox mostPlayed = new CheckBox(activity);
        mostPlayed.setText(text("Только прослушанные треки", "Only tracks with plays"));

        form.addView(label("Название", "Name"));
        form.addView(title);
        form.addView(label("Жанр (пусто — любой)", "Genre (empty for any)"));
        form.addView(genre);
        form.addView(label("Годы: с (пусто — без ограничения)", "Years: from (empty for any)"));
        form.addView(yearFrom);
        form.addView(label("Годы: по", "Years: to"));
        form.addView(yearTo);
        form.addView(label("Минимальный битрейт, кбит/с", "Minimum bit rate, kbps"));
        form.addView(bitrate);
        form.addView(label("Добавлены за последние N дней", "Added in the last N days"));
        form.addView(addedDays);
        form.addView(label("Не слушали N дней", "Not played for N days"));
        form.addView(noPlaysDays);
        form.addView(label("Сколько треков (0 — все)", "How many tracks (0 for all)"));
        form.addView(limit);
        form.addView(lossless);
        form.addView(mostPlayed);

        new ArsoundDialog(activity)
                .setTitle(text("Новый умный плейлист", "New smart playlist"))
                .setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(text("Создать", "Create"), (dialog, which) -> {
                    String name = title.getText().toString().trim();
                    if (name.isEmpty()) name = text("Мой умный плейлист", "My smart playlist");
                    int fromYear = number(yearFrom.getText().toString());
                    int toYear = number(yearTo.getText().toString());
                    if (fromYear > 0 && toYear > 0 && fromYear > toYear) {
                        int swap = fromYear;
                        fromYear = toYear;
                        toYear = swap;
                    }
                    int added = number(addedDays.getText().toString());
                    int forgotten = number(noPlaysDays.getText().toString());
                    boolean played = mostPlayed.isChecked();
                    SmartPlaylistRule.Sort sort = played ? SmartPlaylistRule.Sort.PLAYS
                            : added > 0 ? SmartPlaylistRule.Sort.ADDED
                            : forgotten > 0 ? SmartPlaylistRule.Sort.LAST_PLAYED : SmartPlaylistRule.Sort.TITLE;
                    SmartPlaylistRule rule = new SmartPlaylistRule(name, genre.getText().toString(),
                            fromYear, toYear, number(bitrate.getText().toString()) * 1000,
                            lossless.isChecked(), added, played, forgotten,
                            number(limit.getText().toString()), sort);
                    String urn = SmartPlaylists.addCustom(rule);
                    if (urn == null) {
                        Toast.makeText(activity, text("Слишком много умных плейлистов", "Too many smart playlists"),
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Toast.makeText(activity, text("Плейлист появится в библиотеке", "The playlist will appear in the library"),
                            Toast.LENGTH_SHORT).show();
                    Utils.runOnMainThread(() -> rebuild(rules));
                })
                .show();
    }

    private EditText field(int inputType, String value) {
        EditText edit = new EditText(activity);
        edit.setInputType(inputType);
        edit.setSingleLine(true);
        edit.setText(value);
        return edit;
    }

    private android.widget.TextView label(String ru, String en) {
        android.widget.TextView view = ui.createText("Body.Secondary", text(ru, en));
        view.setPadding(0, ui.dp(8), 0, 0);
        return view;
    }

    private static int number(String text) {
        if (text == null) return 0;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return 0;
        try {
            return Math.max(0, Integer.parseInt(trimmed));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
