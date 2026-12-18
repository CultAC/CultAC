package ac.cult.cultac.checks.info;

import java.util.List;
import java.util.Locale;
import org.jetbrains.annotations.Nullable;

/** The group a moderator finds a check under; the label each shows is in {@code check-info/en.yml}. */
public enum CheckCategory {
    AIM,
    REACH,
    CLICKING,
    KNOCKBACK,
    EXPLOSIVES,
    AUTOMATION,
    MOVEMENT,
    BUILDING,
    INVENTORY,
    PACKETS,
    CLIENT,
    CLOUD;

    /** The categories of checks on fighting, which the {@code combat} alias names. */
    public static final List<CheckCategory> FIGHTING = List.of(AIM, REACH, CLICKING, KNOCKBACK, EXPLOSIVES, AUTOMATION);

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static @Nullable CheckCategory byId(String id) {
        for (CheckCategory category : values()) {
            if (category.id().equalsIgnoreCase(id)) return category;
        }
        return null;
    }

    /**
     * The categories the group {@code id} names, whatever its case: its own category, or the categories an alias
     * stands for ({@code elytra}, {@code vehicles}, {@code crash}, {@code chat}, {@code combat}). Empty when it names
     * none.
     */
    public static List<CheckCategory> group(String id) {
        CheckCategory category = byId(id);
        if (category != null) return List.of(category);
        return switch (id.toLowerCase(Locale.ROOT)) {
            case "elytra", "vehicles" -> List.of(MOVEMENT);
            case "crash" -> List.of(PACKETS);
            case "chat" -> List.of(CLIENT, INVENTORY);
            case "combat" -> FIGHTING;
            default -> List.of();
        };
    }
}
