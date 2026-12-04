package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

/**
 * The words the user reads while exporting and importing settings: the question before an import, what went wrong, what
 * was done. Kept apart from the screen code (no Android here) so the texts, and the numbers in them, can be tested.
 */
final class TransferTexts {
    private TransferTexts() {
    }

    /** "1 значение", "3 значения", "5 значений"; "1 value", "5 values". */
    static String values(long count) {
        return text(count + " " + Numerals.russianForm(count, "значение", "значения", "значений"),
                count + (count == 1 ? " value" : " values"));
    }

    /** What the question before an import says: how much, from which version and day, and what it replaces. */
    static String confirmation(TransferBackup backup) {
        StringBuilder origin = new StringBuilder();
        if (!backup.appVersion.isEmpty()) origin.append("Arsound ").append(backup.appVersion);
        if (!backup.date.isEmpty()) origin.append(origin.length() > 0 ? ", " : "").append(backup.date);
        String from = origin.length() > 0 ? " (" + origin + ")" : "";

        String message = text(
                "Из файла" + from + " будет взято: " + values(backup.valueCount()) + ". Они заменят на этом телефоне текущие "
                        + "настройки, список «Не нравится», память «Моей волны» и свой порядок треков в плейлистах, после этого "
                        + "приложение перезапустится.\n\nВход в аккаунты и скачанные треки не меняются. "
                        + "Импортируйте только тот файл, который сохранили сами.",
                "From the file" + from + " this takes " + values(backup.valueCount()) + ". They replace on this phone the "
                        + "current settings, the \"Not for me\" list, what My Wave learned and your own track orders in "
                        + "playlists, then the app restarts.\n\nSign-ins and downloaded tracks do not change. "
                        + "Import only a file you saved yourself.");
        int playlists = playlistsWithAdditions(backup);
        if (playlists > 0) {
            message += text("\n\nТреки SoundCloud, добавленные только на телефоне, заменят свои в "
                            + playlists + " " + Numerals.russianForm(playlists, "плейлисте", "плейлистах", "плейлистах")
                            + "; импортированные файлы в них останутся.",
                    "\n\nThe SoundCloud tracks added on the phone only replace their own in " + playlists
                            + (playlists == 1 ? " playlist" : " playlists") + "; the imported files in them stay.");
        }
        int covers = playlistCovers(backup);
        if (covers > 0) {
            message += text("\n\nСвои обложки плейлистов (" + covers + ") заменят обложки этих же плейлистов; остальные "
                            + "обложки на телефоне останутся.",
                    "\n\nThe playlist covers you set (" + covers + ") replace the covers of the same playlists; the other "
                            + "covers on the phone stay.");
        }
        int left = backup.ignored + backup.wrongType;
        if (left > 0) {
            message += text("\n\nПропущено: " + values(left) + " — они не переносятся или не подходят этой версии.",
                    "\n\nLeft out: " + values(left) + " — not carried over, or not fitting this version.");
        }
        return message;
    }

    /** How many playlist covers the file brings. */
    static int playlistCovers(TransferBackup backup) {
        java.util.Map<String, Object> local = backup.files.get("arsound_local_covers");
        java.util.Map<String, String> covers = local == null ? null : PlaylistCoversMerge.read(local.get(PlaylistCoversMerge.KEY));
        return covers == null ? 0 : covers.size();
    }

    /** How many playlists get tracks added on the phone from the file. */
    static int playlistsWithAdditions(TransferBackup backup) {
        java.util.Map<String, Object> local = backup.files.get("arsound_local_additions");
        java.util.Map<String, java.util.List<String>> additions = local == null ? null : AdditionsMerge.read(local.get("additions"));
        if (additions == null) return 0;
        int count = 0;
        for (java.util.List<String> entries : additions.values()) {
            for (String entry : entries) {
                if (!entry.startsWith("file:")) {
                    count++;
                    break;
                }
            }
        }
        return count;
    }

    /** Why a file was refused. */
    static String failure(TransferException.Reason reason) {
        switch (reason) {
            case NOT_SETTINGS:
                return text("Это не файл настроек Arsound. Выберите файл, сохранённый через «Экспорт настроек».",
                        "This is not an Arsound settings file. Pick a file saved with \"Export settings\".");
            case NEWER_FORMAT:
                return text("Файл сделан более новой версией Arsound. Обновите приложение и попробуйте снова.",
                        "This file was made by a newer Arsound. Update the app and try again.");
            case NOTHING_TO_IMPORT:
                return text("В файле нет настроек, которые можно применить.",
                        "The file has no settings that can be applied.");
            case COVERS_TOO_BIG:
                return text("Обложки плейлистов превышают лимит резервной копии. Экспорт прерван.",
                        "Playlist covers exceed the backup size limit. The export stopped.");
            case TOO_BIG:
                return text("Файл слишком большой для файла настроек.",
                        "The file is too big to be a settings file.");
            case NOT_JSON:
            default:
                return text("Не удалось прочитать файл: он повреждён или это не файл настроек.",
                        "Could not read the file: it is damaged or not a settings file.");
        }
    }

    /** After a successful export. */
    static String exported(TransferExport export) {
        return text("Настройки сохранены в файл: " + values(export.valueCount) + ".",
                "Settings saved to the file: " + values(export.valueCount) + ".");
    }

    /** After a successful import, just before the restart. */
    static String imported(TransferChanges changes) {
        String done = text("Настройки применены: " + values(changes.writeCount()) + ". Перезапускаю приложение…",
                "Settings applied: " + values(changes.writeCount()) + ". Restarting the app…");
        if (changes.typeConflicts > 0) {
            done += text(" Пропущено: " + values(changes.typeConflicts) + ", они не подходят этой версии.",
                    " Left out: " + values(changes.typeConflicts) + ", not fitting this version.");
        }
        return done;
    }
}
