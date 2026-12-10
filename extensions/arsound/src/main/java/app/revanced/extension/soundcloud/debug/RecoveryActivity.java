package app.revanced.extension.soundcloud.debug;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

import app.revanced.extension.soundcloud.debug.sections.CrashSection;
import app.revanced.extension.soundcloud.debug.sections.HeaderSection;
import app.revanced.extension.soundcloud.debug.sections.LogcatSection;

import static app.revanced.extension.soundcloud.shared.Lang.text;

/** Launcher and manual log export in a process without SoundCloud's application graph or screen hooks. */
public final class RecoveryActivity extends Activity {
    private static final int CREATE_REPORT = 1;
    private LinearLayout layout;
    private TextView status;
    private Button save, share;
    private Uri saved;
    private long exitTimestamp;

    @Override
    public void onCreate(Bundle state) {
        setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        super.onCreate(state);
        exitTimestamp = RecoveryStartup.unacknowledgedExit(this);
        boolean crash = exitTimestamp > 0 || RecoveryStartup.pending(this);
        if (state == null && !crash && !Intent.ACTION_APPLICATION_PREFERENCES.equals(getIntent().getAction())
                && openPlayer()) return;

        layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        int inset = Math.round(24 * getResources().getDisplayMetrics().density);
        layout.setPadding(inset, inset, inset, inset);
        setContentView(layout);
        TextView title = new TextView(this);
        title.setTextSize(24);
        title.setText(text("Диагностика Arsound", "Arsound diagnostics"));
        layout.addView(title);
        status = new TextView(this);
        status.setText(text("Можно сохранить журнал сбоя и отправить его разработчику.",
                "Save the crash log to share it with the developer."));
        layout.addView(status);
        save = button(text("Сохранить журнал", "Save log"), () -> {
            try {
                startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "arsound-logs-" + System.currentTimeMillis() + ".txt"),
                        CREATE_REPORT);
            } catch (RuntimeException ex) {
                status.setText(text("Не удалось открыть выбор файла.", "Could not open the file picker."));
            }
        });
        saved = state == null ? null : state.getParcelable("saved");
        share = button(text("Поделиться журналом", "Share log"), this::shareReport);
        share.setEnabled(saved != null);
        button(text("Открыть Arsound", "Open Arsound"), () -> {
            if (!openPlayer()) status.setText(text("Не удалось открыть Arsound.", "Could not open Arsound."));
        });
        // Once, after the first crash: may error reports be sent? Nothing is queued without it.
        if (state == null && crash && !Intent.ACTION_APPLICATION_PREFERENCES.equals(getIntent().getAction())) {
            ErrorReports.offerConsent(this);
        }
    }

    private Button button(String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> action.run());
        layout.addView(button);
        return button;
    }

    private boolean openPlayer() {
        try {
            RecoveryStartup.launching(this);
            if (exitTimestamp > 0) getSharedPreferences("arsound_recovery", MODE_PRIVATE)
                    .edit().putLong("exit", exitTimestamp).commit();
        } catch (IOException ignored) {
            // A full disk should still allow an attempt to open the player.
        }
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(getPackageName(), "com.soundcloud.android.launcher.LauncherActivity"));
            finish();
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelable("saved", saved);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != CREATE_REPORT || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        save.setEnabled(false);
        status.setText(text("Сохраняем журнал…", "Saving log…"));
        new Thread(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException("No output stream");
                new LogComposer(Arrays.asList(new HeaderSection(), new CrashSection(), new LogcatSection())).write(this, out);
            } catch (Exception ex) {
                runOnUiThread(() -> {
                    save.setEnabled(true);
                    status.setText(text("Не удалось сохранить журнал. Выберите другой файл.",
                            "Could not save the log. Choose another file."));
                });
                return;
            }
            runOnUiThread(() -> {
                saved = uri;
                save.setEnabled(true);
                share.setEnabled(true);
                status.setText(text("Журнал сохранён.", "Log saved."));
            });
        }, "Arsound log export").start();
    }

    private void shareReport() {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, saved)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri("Arsound", saved));
        try {
            startActivity(Intent.createChooser(send, null));
        } catch (RuntimeException ex) {
            status.setText(text("Журнал можно отправить из выбранной папки.", "Share the log from the selected folder."));
        }
    }
}
