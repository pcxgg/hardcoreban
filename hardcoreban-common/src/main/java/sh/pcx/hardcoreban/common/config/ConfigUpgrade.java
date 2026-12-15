package sh.pcx.hardcoreban.common.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rewrites an old config file in the 2.0 layout: the file is first copied to a backup that is
 * never overwritten, then the bundled 2.0 template is written with the migrated values put in
 * place. Filling the template (rather than dumping a YAML tree) keeps every comment of the
 * new file.
 *
 * <p>The template filler understands the subset of YAML the bundled templates use: nested
 * {@code key: value} sections indented with spaces, block or flow lists, comments on their own
 * lines. Inline comments after a replaced value are dropped.
 */
public final class ConfigUpgrade {

    private static final Pattern KEY_LINE = Pattern.compile("^( *)([A-Za-z0-9_.-]+|\"[^\"]*\"|'[^']*'):(?: (.*))?$");

    private ConfigUpgrade() {
    }

    /**
     * @param backup   where the old file was copied
     * @param unplaced migrated paths the template has no key for (reported to the admin)
     */
    public record Result(Path backup, List<String> unplaced) {
    }

    /**
     * Backs up {@code file} and replaces it with {@code template} filled with {@code values}.
     * The new file is written to a temporary sibling and moved into place, so a crash leaves
     * either the old file (plus its backup) or the complete new one.
     *
     * @param backupTag inserted into the backup name, e.g. {@code 1.1.x} gives
     *                  {@code config.1.1.x-backup.yml}
     */
    public static Result upgrade(Path file, String template, Map<String, Object> values, String backupTag)
            throws IOException {
        Path backup = backup(file, backupTag);
        List<String> unplaced = new ArrayList<>();
        String text = fill(template, values, unplaced);
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, text, StandardCharsets.UTF_8);
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        return new Result(backup, List.copyOf(unplaced));
    }

    /** Copies {@code file} next to itself under a name that does not exist yet. */
    public static Path backup(Path file, String tag) throws IOException {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        Path target = file.resolveSibling(base + "." + tag + "-backup" + extension);
        for (int i = 1; Files.exists(target); i++) {
            target = file.resolveSibling(base + "." + tag + "-backup-" + i + extension);
        }
        Files.copy(file, target, StandardCopyOption.COPY_ATTRIBUTES);
        return target;
    }

    /**
     * Adds the top-level section {@code key} of {@code template}, with the comment lines right
     * above it, to {@code text}: before the top-level key that follows it in the template when
     * {@code text} has that key, otherwise at the end. Everything already in {@code text} is
     * kept byte for byte. {@code text} unchanged when it already has {@code key} or the
     * template does not.
     */
    public static String addSection(String text, String template, String key) {
        String[] own = text.split("\n", -1);
        if (topLevelLine(own, key) >= 0) {
            return text;
        }
        String[] lines = template.split("\n", -1);
        int at = topLevelLine(lines, key);
        if (at < 0) {
            return text;
        }
        int start = at;
        while (start > 0 && lines[start - 1].startsWith("#")) {
            start--;
        }
        int end = at + 1;
        while (end < lines.length && (lines[end].isEmpty() || lines[end].startsWith(" ")
                || lines[end].startsWith("#") && !nextTopLevelKeyFollows(lines, end))) {
            end++;
        }
        // The section without the blank lines after it, and the key it comes before.
        int last = end;
        while (last > at + 1 && lines[last - 1].isBlank()) {
            last--;
        }
        String section = String.join("\n", java.util.Arrays.copyOfRange(lines, start, last));
        String following = null;
        for (int i = end; i < lines.length && following == null; i++) {
            Matcher matcher = KEY_LINE.matcher(stripLineEnd(lines[i]));
            if (matcher.matches() && matcher.group(1).isEmpty()) {
                following = unquote(matcher.group(2));
            }
        }
        int before = following == null ? -1 : topLevelLine(own, following);
        if (before < 0) {
            String trimmed = text.stripTrailing();
            return trimmed + "\n\n" + section + "\n";
        }
        while (before > 0 && own[before - 1].startsWith("#")) {
            before--;
        }
        List<String> out = new ArrayList<>(List.of(own).subList(0, before));
        out.addAll(List.of(section.split("\n", -1)));
        out.add("");
        out.addAll(List.of(own).subList(before, own.length));
        return String.join("\n", out);
    }

    /** Where {@code storage.mysql.ssl-verify} goes, and the template its comment comes from. */
    static final String SSL_VERIFY = "storage.mysql.ssl-verify";

    /**
     * What {@link #addSslVerify} did.
     *
     * @param text    the file's new text (unchanged when the key could not be placed)
     * @param warning for the console, once: why verification is off; null when there is nothing to
     *                warn about
     * @param placed  whether the file now has {@code ssl-verify} (added, or there already). When it
     *                has not, a file with ssl on must stay at its old config-version: read at that
     *                version, a missing ssl-verify means false (see {@link StorageSettings})
     */
    public record SslVerifyUpgrade(String text, String warning, boolean placed) {
    }

    /**
     * Whether {@code storage.mysql.ssl} is on, read with {@link ConfigReader#bool} exactly as the
     * settings read it: true, yes or on in any case, quoted or not.
     */
    public static boolean sslOn(ConfigSource source) {
        return new ConfigReader(source).bool("storage.mysql.ssl", false);
    }

    /**
     * Whether {@code upgraded}, the file {@link #addSslVerify} produced, reads back with
     * {@code storage.mysql.ssl} as it was and, with ssl on, verification off. The upgrade is only
     * written when it does, whatever the file's layout.
     */
    public static boolean keepsSsl(ConfigSource upgraded, boolean ssl) {
        if (sslOn(upgraded) != ssl) {
            return false;
        }
        return !ssl || !new ConfigReader(upgraded).bool("storage.mysql.ssl-verify", true);
    }

    /**
     * Adds {@code storage.mysql.ssl-verify}, which 2.1.2 introduced, to a config that predates it,
     * right after {@code storage.mysql.ssl} and with the template's comment. A file that has
     * {@code ssl} on gets {@code ssl-verify: false}, so it keeps connecting exactly as it did
     * (encrypted, the certificate not checked), and a warning that says what that risks and how to
     * switch verification on; any other file gets the default, true. A file whose mysql section is
     * not laid out in lines HardcoreBan can add to (flow style, or none) is returned unchanged and
     * not {@link SslVerifyUpgrade#placed placed}.
     *
     * @param ssl     the file's {@code storage.mysql.ssl}, from {@link #sslOn}
     * @param between what sits between HardcoreBan and the database, for the warning ("this server")
     */
    public static SslVerifyUpgrade addSslVerify(String text, String template, boolean ssl, String between) {
        String[] own = text.split("\n", -1);
        Map<String, Integer> lines = keyLines(own);
        if (lines.containsKey(SSL_VERIFY)) {
            return new SslVerifyUpgrade(text, null, true);
        }
        Integer after = lines.get("storage.mysql.ssl");
        Integer section = lines.get("storage.mysql");
        if (after == null && section == null) {
            // No mysql section in block style to put it in.
            return new SslVerifyUpgrade(text, null, false);
        }
        String indent;
        int at;
        if (after != null) {
            indent = indentOf(own[after]);
            at = after + 1;
        } else {
            indent = indentOf(own[section]) + "  ";
            at = section + 1;
            if (at < own.length && KEY_LINE.matcher(stripLineEnd(own[at])).matches()
                    && indentOf(own[at]).length() > indentOf(own[section]).length()) {
                indent = indentOf(own[at]);
            } else if (!own[section].strip().endsWith(":")) {
                // mysql: {...} in flow style: nothing to add a line to.
                return new SslVerifyUpgrade(text, null, false);
            }
        }
        List<String> block = new ArrayList<>();
        String[] templateLines = template.split("\n", -1);
        Integer templateLine = keyLines(templateLines).get(SSL_VERIFY);
        if (templateLine != null) {
            int start = templateLine;
            while (start > 0 && templateLines[start - 1].strip().startsWith("#")) {
                start--;
            }
            for (int i = start; i < templateLine; i++) {
                block.add(indent + templateLines[i].strip());
            }
        }
        block.add(indent + "ssl-verify: " + !ssl);
        List<String> out = new ArrayList<>(List.of(own).subList(0, at));
        out.addAll(block);
        out.addAll(List.of(own).subList(at, own.length));
        String upgraded = String.join("\n", out);
        if (!ssl) {
            return new SslVerifyUpgrade(upgraded, null, true);
        }
        return new SslVerifyUpgrade(upgraded, "storage.mysql.ssl is on, so storage.mysql.ssl-verify: false was "
                + "written to config.yml to keep the database connection working as before. The connection is "
                + "encrypted, but the database server's certificate is NOT checked: anyone who can intercept the "
                + "traffic between " + between + " and the database can pose as the database. To check it, set "
                + "storage.mysql.ssl-verify: true and restart; the certificate must then come from an authority "
                + "Java trusts or be given in storage.mysql.properties (see the comment in config.yml), and "
                + "storage.mysql.host must be a name the certificate was issued for. This warning is shown once.",
                true);
    }

    /** The line of every {@code key:} in {@code lines}, by dotted path. */
    private static Map<String, Integer> keyLines(String[] lines) {
        Map<String, Integer> out = new LinkedHashMap<>();
        Deque<Integer> indents = new ArrayDeque<>();
        Deque<String> keys = new ArrayDeque<>();
        for (int i = 0; i < lines.length; i++) {
            String stripped = lines[i].strip();
            if (stripped.isEmpty() || stripped.startsWith("#") || stripped.startsWith("-")) {
                continue;
            }
            Matcher matcher = KEY_LINE.matcher(stripLineEnd(lines[i]));
            if (!matcher.matches()) {
                continue;
            }
            int indent = matcher.group(1).length();
            while (!indents.isEmpty() && indents.peek() >= indent) {
                indents.pop();
                keys.pop();
            }
            String key = unquote(matcher.group(2));
            String path = keys.isEmpty() ? key : String.join(".", reversed(keys)) + "." + key;
            out.putIfAbsent(path, i);
            indents.push(indent);
            keys.push(key);
        }
        return out;
    }

    private static String indentOf(String line) {
        return line.substring(0, line.length() - line.stripLeading().length());
    }

    /**
     * {@code text} with its top-level {@code config-version} set to {@code version}, or the key
     * added at the top when it has none.
     */
    public static String setVersion(String text, int version) {
        String[] lines = text.split("\n", -1);
        int at = topLevelLine(lines, "config-version");
        if (at < 0) {
            return "config-version: " + version + "\n" + text;
        }
        lines[at] = "config-version: " + version;
        return String.join("\n", lines);
    }

    /** The index of the line where top-level {@code key} starts, or -1. */
    private static int topLevelLine(String[] lines, String key) {
        for (int i = 0; i < lines.length; i++) {
            Matcher matcher = KEY_LINE.matcher(stripLineEnd(lines[i]));
            if (matcher.matches() && matcher.group(1).isEmpty() && unquote(matcher.group(2)).equals(key)) {
                return i;
            }
        }
        return -1;
    }

    /** Whether the comment block starting at {@code index} leads straight into a top-level key. */
    private static boolean nextTopLevelKeyFollows(String[] lines, int index) {
        int i = index;
        while (i < lines.length && lines[i].startsWith("#")) {
            i++;
        }
        return i < lines.length && !lines[i].isEmpty() && !lines[i].startsWith(" ");
    }

    /**
     * Returns {@code template} with the value of every dotted path in {@code values} replaced.
     *
     * @param unplaced receives the paths of {@code values} that the template does not contain
     */
    public static String fill(String template, Map<String, Object> values, List<String> unplaced) {
        Map<String, Object> remaining = new LinkedHashMap<>(values);
        String[] lines = template.split("\n", -1);
        StringBuilder out = new StringBuilder(template.length() + 64);
        Deque<int[]> indents = new ArrayDeque<>();
        Deque<String> keys = new ArrayDeque<>();

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String stripped = line.strip();
            Matcher matcher = stripped.isEmpty() || stripped.startsWith("#") || stripped.startsWith("-")
                    ? null : KEY_LINE.matcher(stripLineEnd(line));
            if (matcher == null || !matcher.matches()) {
                append(out, line, i, lines.length);
                continue;
            }
            int indent = matcher.group(1).length();
            while (!indents.isEmpty() && indents.peek()[0] >= indent) {
                indents.pop();
                keys.pop();
            }
            String key = unquote(matcher.group(2));
            String path = keys.isEmpty() ? key : String.join(".", reversed(keys)) + "." + key;
            String rest = matcher.group(3) == null ? "" : matcher.group(3).strip();

            if (remaining.containsKey(path)) {
                Object value = remaining.remove(path);
                append(out, matcher.group(1) + matcher.group(2) + ": " + render(value), i, lines.length);
                if (rest.isEmpty() || rest.startsWith("#")) {
                    // Skip the block list (or block scalar lines) that belonged to the old value.
                    while (i + 1 < lines.length && isChildOrListItem(lines[i + 1], indent)) {
                        i++;
                    }
                }
                continue;
            }
            append(out, line, i, lines.length);
            if (rest.isEmpty() || rest.startsWith("#")) {
                indents.push(new int[] {indent});
                keys.push(key);
            }
        }
        unplaced.addAll(remaining.keySet());
        return out.toString();
    }

    private static boolean isChildOrListItem(String line, int keyIndent) {
        String stripped = line.strip();
        if (stripped.isEmpty() || stripped.startsWith("#")) {
            return false;
        }
        int indent = line.length() - line.stripLeading().length();
        return indent > keyIndent || (indent == keyIndent && stripped.startsWith("-"));
    }

    private static List<String> reversed(Deque<String> keys) {
        List<String> out = new ArrayList<>(keys);
        java.util.Collections.reverse(out);
        return out;
    }

    private static String stripLineEnd(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    private static String unquote(String key) {
        if (key.length() >= 2 && (key.startsWith("\"") && key.endsWith("\"") || key.startsWith("'") && key.endsWith("'"))) {
            return key.substring(1, key.length() - 1);
        }
        return key;
    }

    private static void append(StringBuilder out, String line, int index, int count) {
        out.append(line);
        if (index < count - 1) {
            out.append('\n');
        }
    }

    /** YAML text for a scalar or a list of scalars. Strings are always double-quoted. */
    static String render(Object value) {
        if (value == null) {
            return "\"\"";
        }
        if (value instanceof Boolean || value instanceof Number) {
            return String.valueOf(value);
        }
        if (value instanceof List<?> list) {
            List<String> parts = new ArrayList<>();
            for (Object element : list) {
                parts.add(render(element));
            }
            return "[" + String.join(", ", parts) + "]";
        }
        String text = String.valueOf(value);
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\x%02x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
