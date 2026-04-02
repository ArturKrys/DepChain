package depchain.util;

import java.io.PrintStream;
import java.util.Locale;

public final class Log {
    private static final int CLASS_SPACING = 40;
    private static final int METHOD_SPACING = 25;
    private static volatile boolean debugEnabled = false;
    private boolean classDebug = false;
    private static volatile boolean useColors = detectColorSupport();

    private final String tag;

    private Log(String tag) {
        this.tag = tag == null ? "?" : tag;
    }

    public Log(Class<?> clazz, boolean debug) {
        this.tag = clazz == null ? "?" : clazz.getSimpleName();
        this.classDebug = debug;
    }

    private static boolean detectColorSupport() {
        String term = System.getenv("TERM");
        if (term == null) return false;
        if ("dumb".equals(term)) return false;
        if (System.console() != null) return true;
        return term.toLowerCase(Locale.ROOT).contains("color") || term.equals("xterm");
    }

    public void setDebug(boolean debug) {
        debugEnabled = debug;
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
        if (debugEnabled || classDebug) {
            t.printStackTrace(System.err);
        }
    }

    public void debug(String message) {
        if (!debugEnabled && !classDebug) return;
        log(Level.DEBUG, message, false);
    }

    public void debug(String format, Object... args) {
        if (!debugEnabled && !classDebug) return;
        log(Level.DEBUG, format(format, args), false);
    }

    public void info(int node, String message) {
        log(Level.INFO, "Node " + node + ": " + message, false);
    }

    public void info(int node, String format, Object... args) {
        String message = "Node " + node + ": " + format(format, args);
        log(Level.INFO, message, false);
    }

    public void warn(int node, String message) {
        log(Level.WARN, "Node " + node + ": " + message, false);
    }

    public void warn(int node, String format, Object... args) {
        String message = "Node " + node + ": " + format(format, args);
        log(Level.WARN, message, false);
    }

    public void error(int node, String message) {
        log(Level.ERROR, "Node " + node + ": " + message, true);
    }

    public void error(int node, String format, Object... args) {
        String message = "Node " + node + ": " + format(format, args);
        log(Level.ERROR, message, true);
    }

    public void error(int node, String message, Throwable t) {
        log(Level.ERROR, message + " — " + t.getClass().getSimpleName() + ": " + nullToEmpty(t.getMessage()), true);
        if (debugEnabled || classDebug) {
            t.printStackTrace(System.err);
        }
    }

    public void debug(int node, String message) {
        if (!debugEnabled && !classDebug) return;
        log(Level.DEBUG, "Node " + node + ": " + message, false);
    }

    public void debug(int node, String format, Object... args) {
        if (!debugEnabled && !classDebug) return;
        String message = "Node " + node + ": " + format(format, args);
        log(Level.DEBUG, message, false);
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
        String levelStr = "[" + level.label.trim() + "]";
        String classStr = "[" + tag + "]";
        classStr = String.format("%-" + (CLASS_SPACING + 2) + "s", classStr);
        String method = getCallerMethod();
        String paddedMethod = String.format("%-" + METHOD_SPACING + "s", method);

        // apply color ONLY to level
        if (useColors && !level.color.isEmpty()) {
            levelStr = level.color + levelStr + Ansi.RESET;
        }

        String line = String.format("%s %s%s %s -> %s",
                levelStr,
                levelStr.length() > 15 ? "" : " ",
                classStr,
                paddedMethod,
                message
        );

        PrintStream stream = toError ? System.err : System.out;
        stream.println(line);
    }

    private String getCallerMethod() {
        StackTraceElement[] stack = Thread.currentThread().getStackTrace();

        for (StackTraceElement e : stack) {
            if (!e.getClassName().equals(Log.class.getName()) && !e.getClassName().startsWith("java.lang.Thread")) {
                return e.getMethodName();
            }
        }
        return "?";
    }

    private enum Level {
        INFO("INFO ", "\033[34m"),  // blue
        WARN("WARN ", "\033[33m"),  // yellow
        DEBUG("DEBUG", "\033[32m"),  // green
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
