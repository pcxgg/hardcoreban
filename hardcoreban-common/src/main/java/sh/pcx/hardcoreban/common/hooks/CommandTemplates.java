package sh.pcx.hardcoreban.common.hooks;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fills console command templates such as {@code lp user {player} parent add dead}. A value
 * can never add a command, a line, a selector or formatting: everything but letters, digits,
 * spaces and {@code _ . - , : ! ?} is removed from it, and it is cut to
 * {@link #MAX_VALUE_LENGTH} characters. Player names (also Bedrock names with Floodgate's
 * prefix), UUIDs and durations pass unchanged.
 */
public final class CommandTemplates {

    public static final int MAX_VALUE_LENGTH = 100;
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-z_]+)}");

    private CommandTemplates() {
    }

    /**
     * The command to run: placeholders replaced by sanitised values (unknown ones stay as
     * written), a leading slash dropped. Null when nothing is left to run.
     */
    public static String fill(String template, Map<String, String> values) {
        String command = template.strip();
        while (command.startsWith("/")) {
            command = command.substring(1);
        }
        Matcher matcher = PLACEHOLDER.matcher(command);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String value = values.get(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? matcher.group() : sanitize(value)));
        }
        matcher.appendTail(out);
        String filled = out.toString().strip();
        return filled.isEmpty() ? null : filled;
    }

    /** Keeps letters, digits, single spaces and {@code _ . - , : ! ?}. */
    public static String sanitize(String value) {
        StringBuilder out = new StringBuilder(Math.min(value.length(), MAX_VALUE_LENGTH));
        boolean space = false;
        for (int i = 0; i < value.length() && out.length() < MAX_VALUE_LENGTH; ) {
            int c = value.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                space = out.length() > 0;
                continue;
            }
            if (!Character.isLetterOrDigit(c) && "_.-,:!?".indexOf(c) < 0) {
                continue;
            }
            if (space) {
                out.append(' ');
                space = false;
            }
            out.appendCodePoint(c);
        }
        return out.length() > MAX_VALUE_LENGTH ? out.substring(0, MAX_VALUE_LENGTH) : out.toString();
    }
}
