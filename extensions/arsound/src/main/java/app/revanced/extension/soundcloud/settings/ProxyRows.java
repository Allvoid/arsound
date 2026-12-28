package app.revanced.extension.soundcloud.settings;

import static app.revanced.extension.soundcloud.shared.Lang.text;

import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import app.revanced.extension.shared.Utils;
import app.revanced.extension.soundcloud.network.ProxyRuntime;
import app.revanced.extension.soundcloud.network.proxy.ProxyConfig;
import app.revanced.extension.soundcloud.network.proxy.ProxyTester;
import app.revanced.extension.soundcloud.network.proxy.ProxyType;
import app.revanced.extension.soundcloud.shared.ArsoundDialog;

/**
 * The manual proxy rows of the network screen: the switch, the protocol, the server with an optional login and
 * password, and the button that checks the entered proxy. The settings are stored by {@link Settings}; the routing
 * is {@link ProxyRuntime}'s and the check is {@link ProxyTester}'s.
 */
final class ProxyRows {
    private final ReVancedSettingsActivity activity;
    private final SettingsUi ui;
    private ToggleRow toggleRow;
    private ActionRow typeRow;
    private ActionRow serverRow;
    private TextView testDescription;
    private boolean checking;
    private int generation;
    /** Guards the switch while the listener reverts it after a refused toggle-on with an empty server. */
    private boolean reverting;

    ProxyRows(SettingsUi ui) {
        this.ui = ui;
        this.activity = ui.activity;
    }

    void addTo(LinearLayout list) {
        ProxyConfig saved = ProxyRuntime.loadConfig();
        toggleRow = ui.createToggleRow(
                text("Свой прокси", "Custom proxy"),
                text("Запросы Arsound и встроенные страницы используют прокси. Внешний браузер использует свои настройки. "
                                + "Поддерживаются HTTP, HTTPS, SOCKS4 и SOCKS5. Настройки можно проверить кнопкой ниже.",
                        "Arsound requests and embedded pages use the proxy. External browsers use their own settings. "
                                + "HTTP, HTTPS, SOCKS4 and SOCKS5 are supported. Use the button below to test the settings."),
                saved.enabled,
                this::onToggle);
        toggleRow.icon("network")
                .brief(text("Запросы Arsound и встроенные страницы используют прокси. Внешний браузер использует свои настройки.",
                        "Arsound requests and embedded pages use the proxy. External browsers use their own settings."))
                .keywords(text("прокси http https socks4 socks5 авторизация логин пароль",
                        "proxy http https socks4 socks5 authentication login password"));
        list.addView(toggleRow);

        SubRows options = ui.createSubRows();
        typeRow = ui.createActionRow(text("Тип прокси", "Proxy type"), typeExplanation(saved.type), v -> chooseType());
        typeRow.value(saved.type.label());
        typeRow.keywords(text("http https socks4 socks5 тип протокол", "http https socks4 socks5 type protocol"));
        options.addView(typeRow);

        serverRow = ui.createActionRow(text("Сервер и авторизация", "Server and authentication"),
                serverDescription(saved), v -> editServer(ProxyRuntime.loadConfig(), false));
        serverRow.keywords(text("адрес хост порт логин пароль прокси", "address host port login password proxy"));
        options.addView(serverRow);

        ActionRow testRow = ui.createActionRow(text("Проверить прокси", "Check the proxy"), "", v -> checkProxy());
        testRow.icon("check");
        testRow.keywords(text("проверка прокси тест соединение авторизация", "proxy check test connection authentication"));
        testDescription = testRow.description();
        testDescription.setText(text("Нажмите, чтобы проверить указанный прокси", "Tap to check the configured proxy"));
        options.addView(testRow);
        list.addView(options);
    }

    private void onToggle(CompoundButton button, boolean checked) {
        if (reverting) return;
        if (checked) {
            ProxyConfig config = ProxyRuntime.loadConfig();
            if (!config.isValid()) {
                // Do not switch on a proxy that cannot be dialled: it would block every request until filled in.
                reverting = true;
                button.setChecked(false);
                reverting = false;
                editServer(config, true);
                return;
            }
        }
        Settings.setProxyEnabled(checked);
        ProxyRuntime.onSettingsChanged();
        refreshDescriptions(ProxyRuntime.loadConfig());
    }

    private void chooseType() {
        ProxyConfig current = ProxyRuntime.loadConfig();
        ProxyType[] types = ProxyType.values();
        String[] labels = new String[types.length];
        int selected = 0;
        for (int i = 0; i < types.length; i++) {
            labels[i] = types[i].label();
            if (types[i] == current.type) selected = i;
        }
        new ArsoundDialog(activity)
                .setTitle(text("Тип прокси", "Proxy type"))
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    ProxyType chosen = types[which];
                    ProxyConfig candidate = new ProxyConfig(current.enabled, chosen, current.host, current.port,
                            current.username, current.password);
                    if (current.enabled && candidate.error() != null) {
                        Toast.makeText(activity, problemText(candidate.error()), Toast.LENGTH_LONG).show();
                        dialog.dismiss();
                        return;
                    }
                    Settings.putString(Settings.PROXY_TYPE, chosen.stored());
                    ProxyRuntime.onSettingsChanged();
                    refreshDescriptions(ProxyRuntime.loadConfig());
                    dialog.dismiss();
                })
                .show();
    }

    /** Opens the editor. {@code enableAfterSave} is set when the switch tried to turn on without a server. */
    private void editServer(ProxyConfig current, boolean enableAfterSave) {
        LinearLayout form = ui.createColumn();
        form.setPadding(ui.dimen("spacing_m"), 0, ui.dimen("spacing_m"), 0);

        form.addView(label(text("Сервер (имя или IP)", "Server (host name or IP)")));
        EditText host = new EditText(activity);
        host.setSingleLine(true);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        host.setHint("proxy.example.com");
        host.setText(current.host);
        form.addView(host);

        form.addView(label(text("Порт", "Port")));
        EditText port = new EditText(activity);
        port.setSingleLine(true);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        port.setHint(String.valueOf(current.type.defaultPort()));
        port.setText(current.port >= 1 && current.port <= 65535
                ? String.valueOf(current.port) : String.valueOf(current.type.defaultPort()));
        form.addView(port);

        form.addView(label(text("Логин (если нужен)", "Username (if required)")));
        EditText username = new EditText(activity);
        username.setSingleLine(true);
        username.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        username.setHint(text("необязательно", "optional"));
        username.setText(current.username);
        form.addView(username);

        form.addView(label(text("Пароль (если нужен)", "Password (if required)")));
        EditText password = new EditText(activity);
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setHint(text("необязательно", "optional"));
        password.setSelectAllOnFocus(true);
        password.setText(current.password);
        form.addView(password);

        TextView preview = label("");
        form.addView(preview);
        class Editor implements TextWatcher {
            boolean passwordEdited;
            boolean masked;

            ProxyConfig entered() {
                return current.fromEditor(host.getText().toString(), port.getText().toString(),
                        username.getText().toString(), password.getText().toString(), passwordEdited);
            }

            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                // Appending to the pre-filled value must not forward any of the old secret to another server.
                if (s == password.getText() && start == 0 && count == s.length()) passwordEdited = true;
            }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable s) {
                boolean inline = host.getText().toString().contains("@");
                if (inline != masked) {
                    masked = inline;
                    host.setTransformationMethod(inline ? PasswordTransformationMethod.getInstance() : null);
                }
                ProxyConfig config = entered();
                preview.setText(config == null || config.error() != null ? ""
                        : config.type.label() + " · " + serverSummary(config));
            }
        }
        Editor editor = new Editor();
        for (EditText field : new EditText[]{host, port, username, password}) field.addTextChangedListener(editor);
        editor.afterTextChanged(host.getText());

        TextView note = ui.createText("Body.Secondary", text(
                "Логин и пароль из ссылки заменяют оба поля. При смене сервера введите пароль заново. Примеры: http://host:8080, https://host:443, socks4://host:1080 или "
                        + "socks5://логин:пароль@host:1080. Для SOCKS4 используется только логин (user ID). Пароль "
                        + "хранится только на этом телефоне и не попадает в резервную копию настроек.",
                "Credentials in the URL override both fields. Re-enter the password for a different server. Examples: http://host:8080, https://host:443, socks4://host:1080 or "
                        + "socks5://user:password@host:1080. SOCKS4 uses the username only (user ID). The password "
                        + "stays on this phone and is never written to a settings backup."));
        note.setPadding(0, ui.dp(10), 0, 0);
        form.addView(note);

        new ArsoundDialog(activity)
                .setTitle(text("Прокси-сервер", "Proxy server"))
                .setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButtonKeepingOpen(activity.getString(android.R.string.ok), (dialog, which) -> {
                    ProxyConfig entered = editor.entered();
                    if (entered == null) {
                        Toast.makeText(activity, problemText("host"), Toast.LENGTH_LONG).show();
                        return;
                    }
                    String problem = entered.error();
                    if (problem != null) {
                        Toast.makeText(activity, problemText(problem), Toast.LENGTH_LONG).show();
                        return;
                    }
                    boolean enabled = enableAfterSave || current.enabled;
                    ProxyConfig saved = entered.withEnabled(enabled);
                    Settings.putProxy(saved.enabled, saved.type.stored(), saved.host, saved.port, saved.username, saved.password);
                    ProxyRuntime.onSettingsChanged();
                    refreshDescriptions(ProxyRuntime.loadConfig());
                    if (enableAfterSave) {
                        reverting = true;
                        toggleRow.setChecked(true);
                        reverting = false;
                    }
                    dialog.dismiss();
                })
                .show();
    }

    private TextView label(String value) {
        TextView label = ui.createText("Body.Secondary", value);
        label.setPadding(0, ui.dp(8), 0, 0);
        return label;
    }

    private String problemText(String problem) {
        if ("host".equals(problem)) {
            return text("Укажите сервер: имя или IP-адрес без пробелов и пути",
                    "Enter a server: a host name or IP address without spaces or a path");
        }
        if ("port".equals(problem)) {
            return text("Порт — число от 1 до 65535", "Port must be a number from 1 to 65535");
        }
        return text("Неверный логин или пароль: для HTTP-прокси логин не может содержать «:», для SOCKS длина логина и пароля — не больше 255 байт",
                "Bad username or password: an HTTP proxy login cannot contain a colon, and SOCKS logins and passwords may be at most 255 bytes");
    }

    private void refreshDescriptions(ProxyConfig config) {
        if (checking) {
            // The settings changed under a check that is still running: its answer is for the old proxy.
            generation++;
            checking = false;
        }
        if (typeRow != null) {
            typeRow.description().setText(typeExplanation(config.type));
            typeRow.value(config.type.label());
        }
        if (serverRow != null) serverRow.description().setText(serverDescription(config));
        if (testDescription != null) {
            testDescription.setText(text("Нажмите, чтобы проверить указанный прокси", "Tap to check the configured proxy"));
        }
    }

    private String serverDescription(ProxyConfig config) {
        if (config.host.isEmpty()) {
            return text("Не указан: нажмите, чтобы ввести сервер, порт и логин с паролем",
                    "Not set: tap to enter the server, port and login with password");
        }
        return serverSummary(config) + text(" (нажмите, чтобы изменить)", " (tap to change)");
    }

    private String serverSummary(ProxyConfig config) {
        String auth;
        if (!config.hasCredentials()) {
            auth = text("без авторизации", "no authentication");
        } else if (config.password.isEmpty()) {
            auth = text("логин: ", "username: ") + config.username;
        } else {
            auth = text("логин: ", "username: ") + config.username + text(", пароль задан", ", password set");
        }
        return config.authority() + " · " + auth;
    }

    private static String typeExplanation(ProxyType type) {
        switch (type) {
            case HTTPS:
                return text("HTTPS-прокси: соединение с самим прокси шифруется TLS, сайты открываются через CONNECT.",
                        "HTTPS proxy: the connection to the proxy itself is TLS, sites are opened through CONNECT.");
            case SOCKS4:
                return text("SOCKS4 / SOCKS4a: имена сайтов разрешает прокси; авторизация по имени пользователя (user ID).",
                        "SOCKS4 / SOCKS4a: the proxy resolves site names; authentication is by username (user ID).");
            case SOCKS5:
                return text("SOCKS5: имена сайтов разрешает прокси; поддерживаются логин и пароль.",
                        "SOCKS5: the proxy resolves site names; username and password are supported.");
            case HTTP:
            default:
                return text("HTTP-прокси: обычные запросы идут в нём, HTTPS-сайты открываются через CONNECT.",
                        "HTTP proxy: plain requests go through it, HTTPS sites are opened through CONNECT.");
        }
    }

    private void checkProxy() {
        if (checking) {
            Toast.makeText(activity, text("Проверка прокси уже идёт", "A proxy check is already running"), Toast.LENGTH_SHORT).show();
            return;
        }
        ProxyConfig config = ProxyRuntime.loadConfig();
        String problem = config.error();
        if (problem != null) {
            Toast.makeText(activity, text("Сначала укажите сервер и порт", "Enter the server and port first"), Toast.LENGTH_LONG).show();
            return;
        }
        checking = true;
        int mine = ++generation;
        testDescription.setText(text("Проверяю прокси…", "Checking the proxy…"));
        Utils.runOnBackgroundThread(() -> {
            ProxyTester.Result result = ProxyTester.check(config);
            Utils.runOnMainThread(() -> {
                if (mine != generation) return;
                checking = false;
                if (activity.isFinishing() || activity.isDestroyed()) return;
                testDescription.setText(formatResult(result));
            });
        });
    }

    private static String formatResult(ProxyTester.Result result) {
        StringBuilder out = new StringBuilder();
        switch (result.stage) {
            case OK:
                out.append(text("Прокси работает · ", "Proxy works · ")).append(result.elapsedMs).append(text(" мс", " ms"));
                if (!result.exitIp.isEmpty()) out.append(text(" · IP: ", " · IP: ")).append(result.exitIp);
                if (!result.country.isEmpty()) out.append(" (").append(result.country).append(")");
                return out.toString();
            case PROXY_AUTH:
                out.append(text("Прокси отклонил логин или пароль", "The proxy rejected the login or password"));
                break;
            case PROXY_UNREACHABLE:
                out.append(text("Прокси недоступен", "The proxy is unreachable"));
                break;
            case TARGET_ERROR:
                out.append(text("Прокси подключился, но проверочный сайт не ответил", "The proxy connected, but the check site did not answer"));
                break;
            case PROXY_ERROR:
            default:
                out.append(text("Ошибка прокси", "Proxy error"));
                break;
        }
        if (!result.detail.isEmpty()) out.append(": ").append(result.detail);
        return out.toString();
    }
}
