package depchain.util;

import java.io.PrintStream;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class Log {

    private static final DateTimeFormatter TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
                    .withZone(ZoneId.systemDefault());

    private static final int LEVEL_WIDTH = 5;

    private static volatile boolean debugEnabled = false;
    private static volatile boolean useColors = detectColorSupport();

    private final String tag;

    private Log(String tag) {
        this.tag = tag == null ? "?" : tag;
    }

    private static boolean detectColorSupport() {
        String term = System.getenv("TERM");
        if (term == null) return false;
        if ("dumb".equals(term)) return false;
        if (System.console() != null) return true;
        return term.toLowerCase(Locale.ROOT).contains("color") || term.equals("xterm");
    }

    public static void setDebugEnabled(boolean enabled) {
        debugEnabled = enabled;
    }

    public static boolean isDebugEnabled() {
        return debugEnabled;
    }

    public static void setUseColors(boolean useColors) {
        Log.useColors = useColors;
    }

    public static boolean isUseColors() {
        return useColors;
    }

    public static Log forClass(Class<?> clazz) {
        return new Log(clazz == null ? "?" : clazz.getSimpleName());
    }

    public static Log forTag(String tag) {
        return new Log(tag);
    }

    // --- Level methods (no format) ---

    public void info(String message) {
        log(Level.INFO, message, false);
    }

    public void info(String format, Object... args) {
        log(Level.INFO, format(format, args), false);
    }

    public void warn(String message) {
        log(Level.WARN, message, false);
    }

    public void warn(String format, Object... args) {
        log(Level.WARN, format(format, args), false);
    }

    public void error(String message) {
        log(Level.ERROR, message, true);
    }

    public void error(String format, Object... args) {
        log(Level.ERROR, format(format, args), true);
    }

    public void error(String message, Throwable t) {
        log(Level.ERROR, message + " — " + t.getClass().getSimpleName() + ": " + nullToEmpty(t.getMessage()), true);
        if (debugEnabled) {
            t.printStackTrace(System.err);
        }
    }

    public void debug(String message) {
        if (!debugEnabled) return;
        log(Level.DEBUG, message, false);
    }

    public void debug(String format, Object... args) {
        if (!debugEnabled) return;
        log(Level.DEBUG, format(format, args), false);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String format(String format, Object[] args) {
        if (args == null || args.length == 0) return format;
        String out = format;
        for (Object arg : args) {
            out = out.replaceFirst("\\{\\}", String.valueOf(arg));
        }
        return out;
    }

    private void log(Level level, String message, boolean toError) {
        String timestamp = TIMESTAMP_FORMAT.format(Instant.now());
        String levelStr = padLevel(level.label);
        String threadName = Thread.currentThread().getName();
        if (threadName == null || threadName.isEmpty()) threadName = "main";

        String line = String.format("%s %s [%s] %s — %s",
                timestamp,
                levelStr,
                tag,
                threadName,
                message);

        PrintStream stream = toError ? System.err : System.out;
        if (useColors && (stream == System.out || stream == System.err)) {
            line = level.color + line + Ansi.RESET;
        }
        stream.println(line);
    }

    private static String padLevel(String level) {
        if (level.length() >= LEVEL_WIDTH) return level;
        return level + " ".repeat(LEVEL_WIDTH - level.length());
    }

    private enum Level {
        INFO("INFO ", "\033[32m"),  // green
        WARN("WARN ", "\033[33m"),  // yellow
        DEBUG("DEBUG", "\033[2m"),  // dim
        ERROR("ERROR", "\033[31m"); // red

        final String label;
        final String color;

        Level(String label, String color) {
            this.label = label;
            this.color = color;
        }
    }

    private static final class Ansi {
        static final String RESET = "\033[0m";
    }
}
