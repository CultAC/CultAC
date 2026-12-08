package ac.cult.cultac.bedrock.bridge;

import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PlayerAction;

/**
 * The player actions CultAC sends through Geyser's Java connection. MCProtocolLib renamed the dig actions for 26.4,
 * so a constant is found by name and one build runs on a Geyser of either version.
 */
final class GeyserPlayerActions {
    /** Ends a dig without breaking the block. */
    static final PlayerAction ABORT_DIG = named("ABORT_DESTROY_BLOCK", "CANCEL_DIGGING");

    private GeyserPlayerActions() {}

    /** The first of {@code names} this MCProtocolLib has. */
    static PlayerAction named(String... names) {
        for (String name : names) {
            try {
                return PlayerAction.valueOf(name);
            } catch (IllegalArgumentException absent) {
                // The other version's name for it.
            }
        }
        throw new IllegalStateException("Unsupported Geyser API: no PlayerAction " + String.join(" or ", names));
    }
}
