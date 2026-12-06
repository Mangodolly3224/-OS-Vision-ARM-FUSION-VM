package com.osvision.arm;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.regex.Pattern;

/** Retains complete, timestamped lines and bounds memory and clipboard payload size. */
final class TerminalLog {
    private static final int MAX_CHARS = 96_000;
    private static final int MAX_LINE = 4_000;
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT);
    private static final Pattern ANSI = Pattern.compile("\\x1b\\[[0-?]*[ -/]*[@-~]");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");
    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private int chars;
    private long revision;
    private boolean truncated;

    synchronized void append(String level, String source, String message) {
        String prefix = LocalTime.now().format(TIME) + " [" + level + "] " + source + "  ";
        String clean = ANSI.matcher(message).replaceAll("");
        clean = CONTROL.matcher(clean).replaceAll("").trim();
        if (clean.isEmpty()) return;
        for (String part : clean.split("\\n")) {
            String text = part.length() > MAX_LINE ? part.substring(0, MAX_LINE) + " …" : part;
            String line = prefix + text + "\n";
            lines.addLast(line);
            chars += line.length();
            while (chars > MAX_CHARS) {
                chars -= lines.removeFirst().length();
                truncated = true;
            }
        }
        revision++;
    }

    synchronized long revision() {
        return revision;
    }

    synchronized String copy() {
        StringBuilder snapshot = new StringBuilder(chars + 64);
        if (truncated) snapshot.append("[Earlier entries trimmed]\n");
        for (String line : lines) snapshot.append(line);
        return snapshot.toString();
    }
}
