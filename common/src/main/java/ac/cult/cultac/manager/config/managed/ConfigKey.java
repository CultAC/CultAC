package ac.cult.cultac.manager.config.managed;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jetbrains.annotations.Nullable;

/**
 * A key of a managed config, read into what it names; {@link #text} writes it back. The website, the cloud service and
 * the plugin share this vocabulary. {@link #parse} knows the shape of a key alone, not whether what it names exists.
 */
public sealed interface ConfigKey {
    /** What the name of a cloud check starts with: {@code c:AimAssist1}, its public name without spaces. */
    String CLOUD = "c:";

    /** The parts of a check: on, alert at and every, Discord at and every, their window, history, text, name, words. */
    List<String> CHECK_FIELDS = List.of("on", "al", "ae", "aw", "dc", "de", "hi", "tx", "nm", "ds");
    /** The parts of a group beside its checks. */
    List<String> GROUP_FIELDS = List.of("on", "name", "win", "mode", "min", "steps");

    /** A group's id, and one of its parts or its checks. */
    Pattern GROUP = Pattern.compile("g:([a-z0-9]{1,24})(?::([a-z]+)|\\+(.+))");

    /** The key as the wire has it. */
    String text();

    /** A setting by its dotted key in the config files; every key of no other shape, too. */
    record Setting(String key) implements ConfigKey {
        @Override
        public String text() {
            return key;
        }
    }

    /** One part of a check, {@code al:Timer}: a server check by its newest name, or a cloud check. */
    record CheckField(String field, String check) implements ConfigKey {
        @Override
        public String text() {
            return field + ":" + check;
        }
    }

    /** One part of a punishment group: {@code g:strong:steps}. */
    record GroupField(String group, String field) implements ConfigKey {
        @Override
        public String text() {
            return "g:" + group + ":" + field;
        }
    }

    /** Whether a check is in a punishment group: {@code g:strong+PlayerReach}. */
    record Member(String group, String check) implements ConfigKey {
        @Override
        public String text() {
            return "g:" + group + "+" + check;
        }
    }

    /** The command steps without one of their own run: {@code cmd:ban}, {@code cmd:kick}. */
    record SharedCommand(String kind) implements ConfigKey {
        @Override
        public String text() {
            return "cmd:" + kind;
        }
    }

    static ConfigKey parse(String key) {
        int colon = key.indexOf(':');
        if (colon < 0) return new Setting(key);
        String head = key.substring(0, colon);
        String rest = key.substring(colon + 1);
        if (CHECK_FIELDS.contains(head) && !rest.isEmpty()) return new CheckField(head, rest);
        if (head.equals("cmd") && (rest.equals("ban") || rest.equals("kick"))) return new SharedCommand(rest);
        Matcher group = GROUP.matcher(key);
        if (!group.matches()) return new Setting(key);
        if (group.group(3) != null) return new Member(group.group(1), group.group(3));
        return GROUP_FIELDS.contains(group.group(2))
                ? new GroupField(group.group(1), group.group(2))
                : new Setting(key);
    }

    /** The id of the punishment group the key is a part of; null for any other key. */
    static @Nullable String groupOf(String key) {
        return switch (parse(key)) {
            case GroupField field -> field.group();
            case Member member -> member.group();
            default -> null;
        };
    }

    /** The name a config has for the cloud check the service shows as {@code name}. */
    static String cloud(String name) {
        return CLOUD + name.replace(" ", "");
    }
}
