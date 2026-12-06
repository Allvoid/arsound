package app.revanced.extension.soundcloud.debug;

import java.util.regex.Pattern;

/** Bounded fallback when Android omits or cannot format the full crash trace. */
final class CrashShare {
    private static final int MAX_CAUSES = 5;
    private static final int MAX_FRAMES = 48;
    private static final Pattern VIEW_ERROR = Pattern.compile("Missing required view with ID: [a-zA-Z0-9._]+:id/[a-zA-Z0-9_]+");

    private CrashShare() {
    }

    /** Free-form exception messages and logcat may carry account data or signed URLs. */
    static String stack(Throwable error) {
        StringBuilder text = new StringBuilder();
        for (int cause = 0; error != null && cause < MAX_CAUSES; cause++, error = error.getCause()) {
            if (cause > 0) text.append("Caused by: ");
            text.append(error.getClass().getName());
            String message = error.getMessage();
            if (message != null && message.length() < 200 && VIEW_ERROR.matcher(message).matches()) {
                text.append(": ").append(message);
            }
            text.append('\n');
            StackTraceElement[] frames = error.getStackTrace();
            for (int index = 0; index < Math.min(frames.length, MAX_FRAMES); index++) {
                StackTraceElement frame = frames[index];
                text.append("  at ").append(frame.getClassName()).append('.').append(frame.getMethodName());
                if (frame.getLineNumber() >= 0) text.append(':').append(frame.getLineNumber());
                text.append('\n');
            }
        }
        return text.toString();
    }
}
