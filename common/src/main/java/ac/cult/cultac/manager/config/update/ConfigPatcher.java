package ac.cult.cultac.manager.config.update;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ConfigPatcher {

    private final File file;
    private final List<String> lines;
    private final Map<List<String>, NodePosition> locationMap;

    // ... (formatValue and YAML_KEYWORDS/SPECIAL_CHARS constants are unchanged) ...
    private static final Set<String> YAML_KEYWORDS_TO_QUOTE = new HashSet<>(Arrays.asList(
            "y", "Y", "yes", "Yes", "YES", "n", "N", "no", "No", "NO", "true", "True", "TRUE", "false", "False",
            "FALSE", "on", "On", "ON", "off", "Off", "OFF", "null", "Null", "NULL", "~"));
    private static final String YAML_SPECIAL_CHARS = ":{}[]#|>&*!%@`'\",-?!^$";

    public ConfigPatcher(File configFile) throws IOException {
        this.file = configFile;
        this.lines = Files.readAllLines(configFile.toPath(), StandardCharsets.UTF_8);
        this.locationMap = new HashMap<>();
        mapFile();
    }

    /** The block-style node at these literal keys, one per map level. */
    public NodePosition getNodePosition(List<String> path) {
        return locationMap.get(path);
    }

    public void applyChange(PendingChange change) {
        if (change.value() instanceof List) {
            replaceListBlock(change.position(), (List<?>) change.value());
        } else {
            replaceScalarValue(change.position(), change.value());
        }
    }

    /** Insert a new setting beneath its closest existing parent, keeping surrounding text. */
    public void addMissingValue(List<String> path, Object value) {
        int parentDepth = path.size() - 1;
        NodePosition parent = null;
        while (parentDepth > 0) {
            parent = locationMap.get(path.subList(0, parentDepth));
            if (parent != null) break;
            parentDepth--;
        }
        Object nested = value;
        for (int i = path.size() - 1; i >= parentDepth; i--) {
            nested = Collections.singletonMap(path.get(i), nested);
        }
        org.yaml.snakeyaml.DumperOptions options = new org.yaml.snakeyaml.DumperOptions();
        options.setDefaultFlowStyle(org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK);
        String yaml = new org.yaml.snakeyaml.Yaml(options).dump(nested);
        String indent = " ".repeat(parent == null ? 0 : childIndent(path.subList(0, parentDepth), parent));
        List<String> inserted = yaml.lines().map(line -> indent + line).toList();
        lines.addAll(parent == null ? lines.size() : parent.lineIndex() + 1, inserted);
        locationMap.clear();
        mapFile();
    }

    /** The indent of {@code parentPath}'s existing children, or two past the parent's when it has none. */
    private int childIndent(List<String> parentPath, NodePosition parent) {
        for (Map.Entry<List<String>, NodePosition> entry : locationMap.entrySet()) {
            List<String> path = entry.getKey();
            if (path.size() == parentPath.size() + 1
                    && path.subList(0, parentPath.size()).equals(parentPath)
                    && entry.getValue().indent() > parent.indent()) return entry.getValue().indent();
        }
        return parent.indent() + 2;
    }

    /**
     * One pending YAML value-replacement, sortable by descending line index
     * so list-block replacements at low line numbers don't invalidate the
     * cached positions of changes at higher line numbers.
     */
    public record PendingChange(NodePosition position, Object value) implements Comparable<PendingChange> {
        @Override
        public int compareTo(PendingChange other) {
            return Integer.compare(other.position.lineIndex(), this.position.lineIndex());
        }
    }

    private void mapFile() {
        List<String> pathStack = new ArrayList<>();
        List<Integer> indentStack = new ArrayList<>();
        Pattern keyPattern = Pattern.compile("^(\\s*)([^#:]+):(.*)");

        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.trim().isEmpty() || line.trim().startsWith("#")) continue;
            Matcher matcher = keyPattern.matcher(line);
            if (matcher.matches()) {
                int currentIndent = matcher.group(1).length();
                String key = literalKey(matcher.group(2).trim());
                while (!indentStack.isEmpty() && currentIndent <= indentStack.get(indentStack.size() - 1)) {
                    pathStack.remove(pathStack.size() - 1);
                    indentStack.remove(indentStack.size() - 1);
                }
                pathStack.add(key);
                indentStack.add(currentIndent);
                locationMap.put(List.copyOf(pathStack), new NodePosition(i, currentIndent));
            }
        }
    }

    /** The key a quoted YAML key names; a plain key, dots included, is already literal. */
    private static String literalKey(String key) {
        if (key.length() < 2) return key;
        char quote = key.charAt(0);
        if (quote != key.charAt(key.length() - 1)) return key;
        String quoted = key.substring(1, key.length() - 1);
        if (quote == '\'') return quoted.replace("''", "'");
        if (quote == '"') return quoted.replace("\\\"", "\"").replace("\\\\", "\\");
        return key;
    }

    private void replaceScalarValue(NodePosition position, Object value) {
        String line = lines.get(position.lineIndex);
        String valueStr = formatValue(value);
        Pattern linePattern = Pattern.compile("^(\\s*[^:]+:\\s*)(.*?)(\\s*#.*)?$");
        Matcher matcher = linePattern.matcher(line);
        if (matcher.matches()) {
            lines.set(
                    position.lineIndex,
                    matcher.group(1) + valueStr + (matcher.group(3) != null ? matcher.group(3) : ""));
        }
    }

    private void replaceListBlock(NodePosition keyPosition, List<?> newList) {
        // If the key has an inline list on its own line (e.g. `chain: [a, b]`),
        // strip the inline value off the line first so it doesn't co-exist with
        // the block-list items we're about to insert below.
        scrubInlineListFromKeyLine(keyPosition.lineIndex);

        int blockStartLine = -1, blockEndLine = keyPosition.lineIndex + 1, listIndent = -1;
        for (int i = keyPosition.lineIndex + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.trim().isEmpty() || line.trim().startsWith("#")) {
                if (blockStartLine != -1) blockEndLine = i + 1; // Include comments/blank lines within the block
                continue;
            }
            int currentIndent = getIndentation(line);
            if (currentIndent <= keyPosition.indent) {
                blockEndLine = i;
                break;
            }
            if (line.trim().startsWith("-")) {
                if (blockStartLine == -1) {
                    blockStartLine = i;
                    listIndent = currentIndent;
                }
                blockEndLine = i + 1;
            }
        }
        if (blockStartLine == -1) {
            blockStartLine = keyPosition.lineIndex + 1;
            blockEndLine = blockStartLine;
            listIndent = keyPosition.indent + 2;
        }
        String newBlock = generateListBlock(newList, listIndent);
        if (blockEndLine > blockStartLine) {
            lines.subList(blockStartLine, blockEndLine).clear();
        }
        if (!newBlock.isEmpty()) {
            lines.addAll(blockStartLine, Arrays.asList(newBlock.split("\r?\n")));
        }
    }

    // ... (generateListBlock, formatValue, getIndentation, save, NodePosition are unchanged from previous correct
    // version) ...
    private String generateListBlock(List<?> list, int indentation) {
        if (list.isEmpty()) return "";
        StringBuilder block = new StringBuilder();
        String indentStr = " ".repeat(indentation);
        for (int i = 0; i < list.size(); i++) {
            block.append(indentStr).append("- ").append(formatValue(list.get(i)));
            if (i < list.size() - 1) block.append(System.lineSeparator());
        }
        return block.toString();
    }

    private String formatValue(Object value) {
        if (value == null) return "null";
        if (value instanceof Boolean || value instanceof Number) return value.toString();
        String s = value.toString();
        if (s.isEmpty()) return "\"\"";
        boolean needsQuotes = false;
        if (YAML_KEYWORDS_TO_QUOTE.contains(s)
                || s.startsWith(" ")
                || s.endsWith(" ")
                || s.indexOf('\n') >= 0
                || s.indexOf('\r') >= 0
                || s.indexOf('\t') >= 0) {
            needsQuotes = true;
        } else {
            try {
                if (s.matches("^[+-]?([0-9]*[.])?[0-9]+$")) {
                    Double.parseDouble(s);
                    needsQuotes = true;
                }
            } catch (NumberFormatException e) {
                /* Good */
            }
        }
        if (!needsQuotes) {
            for (char c : YAML_SPECIAL_CHARS.toCharArray()) {
                if (s.indexOf(c) != -1) {
                    needsQuotes = true;
                    break;
                }
            }
        }
        if (needsQuotes) {
            // Double-quoted YAML scalars interpret backslash escapes, so a
            // raw `\d` from a regex round-trips as an "unknown escape"
            // parser error. Escape `\` first so the `\` we inject ahead of
            // any embedded `"` doesn't get re-doubled by the second pass.
            // A raw line break inside quotes reads back as a space.
            return "\""
                    + s.replace("\\", "\\\\")
                            .replace("\"", "\\\"")
                            .replace("\n", "\\n")
                            .replace("\r", "\\r")
                            .replace("\t", "\\t")
                    + "\"";
        }
        return s;
    }

    private int getIndentation(String line) {
        for (int i = 0; i < line.length(); i++) if (line.charAt(i) != ' ') return i;
        return 0;
    }

    /**
     * If the key on {@code lineIndex} has an inline list value
     * ({@code key: [a, b, c]}), rewrite the line to {@code key:} so the
     * block-list rewrite below the key doesn't end up doubling the values.
     * Trailing comments are preserved. Lines without an inline-list shape
     * are left untouched.
     */
    private void scrubInlineListFromKeyLine(int lineIndex) {
        String line = lines.get(lineIndex);
        int colonIdx = line.indexOf(':');
        if (colonIdx < 0) return;
        String afterColon = line.substring(colonIdx + 1);
        // Split off any trailing comment so the bracket detection is local
        // to the value portion only.
        int hashIdx = -1;
        boolean inString = false;
        char quote = 0;
        for (int i = 0; i < afterColon.length(); i++) {
            char c = afterColon.charAt(i);
            if (inString) {
                if (c == quote && (i == 0 || afterColon.charAt(i - 1) != '\\')) inString = false;
            } else if (c == '"' || c == '\'') {
                inString = true;
                quote = c;
            } else if (c == '#') {
                hashIdx = i;
                break;
            }
        }
        String valuePart = (hashIdx >= 0 ? afterColon.substring(0, hashIdx) : afterColon).trim();
        String trailingComment =
                hashIdx >= 0 ? "  " + afterColon.substring(hashIdx).trim() : "";
        if (valuePart.startsWith("[") && valuePart.endsWith("]")) {
            // Inline-list form. Keep "key:" + any trailing comment; let the
            // block-list rewrite happen below.
            lines.set(lineIndex, line.substring(0, colonIdx + 1) + trailingComment);
        }
    }

    public void save() throws IOException {
        Path target = file.toPath().toAbsolutePath();
        Path temporary = Files.createTempFile(target.getParent(), ".cult-config-", ".tmp");
        try {
            Files.write(temporary, lines, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public record NodePosition(int lineIndex, int indent) {}
}
