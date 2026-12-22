package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;

import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.player.ListeningStats;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;

/**
 * The recent lines of the listening history: each can be removed or have its played time corrected.
 * The statistics of the same file are rebuilt from the corrected history.
 */
final class ListeningHistoryScreen extends SectionScreen {
    static final String ID = "history";
    private static final int LIMIT = 200;

    ListeningHistoryScreen(SettingsUi ui) {
        super(ui);
    }

    @Override
    String id() {
        return ID;
    }

    @Override
    String title() {
        return text("История прослушиваний", "Listening history");
    }

    @Override
    String description() {
        return text("Последние прослушивания: можно удалить запись или исправить время",
                "Recent listens: remove an entry or correct its time");
    }

    @Override
    String iconKey() {
        return "clock";
    }

    @Override
    boolean searched() {
        return false;
    }

    @Override
    void fill(LinearLayout list) {
        LinearLayout content = ui.createColumn();
        list.addView(ui.createSubHeading(text("Последние прослушивания", "Recent listens")));
        list.addView(content);
        reload(content);
    }

    private void reload(LinearLayout content) {
        content.removeAllViews();
        TextView waiting = ui.createText("Body.Secondary", text("Загрузка…", "Loading…"));
        waiting.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12));
        content.addView(waiting);
        Utils.runOnBackgroundThread(() -> {
            List<ListeningStats.HistoryItem> items = ListeningStats.recentHistory(LIMIT);
            Utils.runOnMainThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                content.removeAllViews();
                if (items.isEmpty()) {
                    TextView empty = ui.createText("Body.Secondary",
                            text("Записей пока нет. Они появляются после прослушивания треков.",
                                    "No entries yet. They appear after you listen to tracks."));
                    empty.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12));
                    content.addView(empty);
                    return;
                }
                SettingsGroup card = new SettingsGroup(ui).withoutDividers();
                card.setLayoutParams(SettingsGroup.pageParams(ui));
                for (ListeningStats.HistoryItem item : items) card.addView(createRow(item, content));
                content.addView(card);
            });
        });
    }

    private View createRow(ListeningStats.HistoryItem item, LinearLayout content) {
        LinearLayout outer = ui.createColumn();
        outer.setPadding(ui.dp(16), ui.dp(10), ui.dp(12), ui.dp(10));

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout texts = ui.createColumn();
        TextView title = oneLine(ui.createText("Body.Primary", item.title));
        texts.addView(title);
        String artist = item.artist.isEmpty() ? "" : item.artist;
        if (!artist.isEmpty()) texts.addView(oneLine(ui.createText("Body.Secondary", artist)));
        String when = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(new Date(item.start));
        texts.addView(oneLine(ui.createText("Body.Secondary",
                when + "  ·  " + StatsScreen.duration(item.playedMs))));
        top.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        View edit = ui.createPillButton(text("Изменить", "Edit"), false, v -> edit(item, content));
        top.addView(edit);
        View delete = ui.createPillButton(text("Удалить", "Delete"), false, v -> confirmDelete(item, content));
        top.addView(delete);
        outer.addView(top);
        return outer;
    }

    private static TextView oneLine(TextView view) {
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    private void edit(ListeningStats.HistoryItem item, LinearLayout content) {
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setText(clock(item.playedMs));
        input.setSelection(input.getText().length());
        LinearLayout box = ui.createColumn();
        box.setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0);
        box.addView(ui.createText("Body.Secondary",
                text("Сколько трек играл: секунды или мм:сс", "Time played: seconds or m:ss")));
        box.addView(input);
        new ArsoundDialog(activity)
                .setTitle(text("Время прослушивания", "Time played"))
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(text("Сохранить", "Save"), (dialog, which) -> {
                    long ms = parseTime(input.getText().toString());
                    if (ms < 1000 || ms > 24L * 60 * 60 * 1000) {
                        Toast.makeText(activity, text("Введите время от 1 секунды до 24 часов",
                                "Enter a time from 1 second to 24 hours"), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Utils.runOnBackgroundThread(() -> {
                        boolean changed = ListeningStats.editHistoryPlayed(item.start, item.urn, item.playedMs, ms);
                        Utils.runOnMainThread(() -> {
                            if (activity.isFinishing() || activity.isDestroyed()) return;
                            Toast.makeText(activity, changed ? text("Время изменено", "Time updated")
                                    : text("Запись не найдена", "Entry not found"), Toast.LENGTH_SHORT).show();
                            reload(content);
                        });
                    });
                })
                .show();
    }

    private void confirmDelete(ListeningStats.HistoryItem item, LinearLayout content) {
        new ArsoundDialog(activity)
                .setTitle(text("Удалить запись?", "Delete entry?"))
                .setMessage(item.title)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(text("Удалить", "Delete"), (dialog, which) ->
                        Utils.runOnBackgroundThread(() -> {
                            boolean removed = ListeningStats.deleteHistory(item.start, item.urn, item.playedMs);
                            Utils.runOnMainThread(() -> {
                                if (activity.isFinishing() || activity.isDestroyed()) return;
                                if (!removed) {
                                    Toast.makeText(activity, text("Запись не найдена", "Entry not found"),
                                            Toast.LENGTH_SHORT).show();
                                }
                                reload(content);
                            });
                        }))
                .show();
    }

    /** Same clock parse as the history editor; kept here without exposing the pure class to the UI. */
    private static long parseTime(String text) {
        if (text == null) return -1;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return -1;
        String[] parts = trimmed.split(":");
        if (parts.length > 3) return -1;
        try {
            long seconds = 0;
            for (int i = 0; i < parts.length; i++) {
                String part = parts[i].trim();
                if (part.isEmpty()) return -1;
                long value = Long.parseLong(part);
                if (value < 0 || (i > 0 && value >= 60)) return -1;
                seconds = seconds * 60 + value;
            }
            return seconds * 1000;
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static String clock(long ms) {
        long total = Math.max(0, ms) / 1000;
        long hours = total / 3600;
        long minutes = (total % 3600) / 60;
        long seconds = total % 60;
        if (hours > 0) return hours + ":" + (minutes < 10 ? "0" : "") + minutes + ":" + (seconds < 10 ? "0" : "") + seconds;
        return minutes + ":" + (seconds < 10 ? "0" : "") + seconds;
    }
}
