package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.widget.LinearLayout;

import app.revanced.extension.soundcloud.debug.UptimeLogs;

/** Battery saving and telemetry. */
final class PrivacyScreen extends SectionScreen {
    static final String ID = "privacy";

    PrivacyScreen(SettingsUi ui) {
        super(ui);
    }

    @Override
    String id() {
        return ID;
    }

    @Override
    String title() {
        return text("Батарея и конфиденциальность", "Battery and privacy");
    }

    @Override
    String description() {
        return text("Экономия батареи, телеметрия", "Battery saving, telemetry");
    }

    @Override
    String summary() {
        return text("Экономия батареи: ", "Battery saving: ") + onOff(BoolSettings.POWER_SAVING.get())
                + text(" · телеметрия: ", " · telemetry: ") + onOff(BoolSettings.TELEMETRY_ENABLED.get())
                + text(" · логи активности: ", " · activity logs: ") + onOff(BoolSettings.UPTIME_LOGS.get());
    }

    @Override
    String iconKey() {
        return "privacy";
    }

    private static String onOff(boolean on) {
        return on ? text("вкл", "on") : text("выкл", "off");
    }

    @Override
    void fill(LinearLayout list) {
        list.addView(ui.createSubHeading(text("Батарея", "Battery")));
        list.addView(ui.createToggleRow(
                text("Экономия батареи", "Battery saving"),
                text("Приложение реже выходит в сеть в фоне: новые сообщения проверяются раз в 5 минут вместо "
                                + "каждых 30 секунд, встроенные сервисы аналитики не отправляют отчёты. "
                                + "Применится после перезапуска.",
                        "The app goes online less in the background: new messages are checked every 5 minutes "
                                + "instead of every 30 seconds, built-in analytics services send no reports. Applies after a restart."),
                BoolSettings.POWER_SAVING
        ).icon("battery").brief(text("Реже выходит в сеть в фоне и не шлёт отчёты аналитики.",
                "Goes online less in the background and sends no analytics.")));

        list.addView(ui.createSubHeading(text("Приватность", "Privacy")));
        list.addView(ui.createToggleRow(
                text("Телеметрия", "Telemetry"),
                text("Отправка статистики использования в SoundCloud (учёт прослушиваний для истории и топа фанатов "
                                + "работает всегда).",
                        "Sends usage statistics to SoundCloud (play counts for history and Fan Leaderboard are always kept)."),
                BoolSettings.TELEMETRY_ENABLED
        ).icon("privacy"));
        list.addView(ui.createToggleRow(
                text("Отправлять журналы работы", "Send activity logs"),
                text("По умолчанию журнал работы и воспроизведения отправляется раз в 48 часов при наличии интернета "
                                + "на arapplications.ru. В нём могут быть треки и сведения о сети. Секреты скрываются. "
                                + "Архивы хранятся до 7 дней на устройстве и до 7 дней на сервере. Выключение очищает очередь.",
                        "By default, playback and Arsound logs are sent to arapplications.ru every 48 hours while online. "
                                + "They may include tracks and network details. Secrets are masked. Archives are kept "
                                + "for up to 7 days on the device and up to 7 days on the server. Turning this off clears pending logs."),
                BoolSettings.UPTIME_LOGS,
                (button, checked) -> UptimeLogs.configure(activity)).icon("log"));
    }
}
