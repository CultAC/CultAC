package ac.cult.cultac.bedrock.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PlayerAction;
import org.junit.jupiter.api.Test;

/** No test names a dig constant directly: the build's MCProtocolLib has one version's names only. */
class GeyserPlayerActionsTest {
    @Test
    void theDigAbortIsFoundUnderEitherVersionsName() {
        PlayerAction abort = GeyserPlayerActions.ABORT_DIG;
        assertTrue(Set.of("ABORT_DESTROY_BLOCK", "CANCEL_DIGGING").contains(abort.name()), abort.name());
        // MCProtocolLib writes the constant's position; the abort is action 2 on the wire in both versions.
        assertEquals(2, abort.ordinal());
    }

    @Test
    void aNameThisVersionLacksFallsThroughToTheNext() {
        assertSame(PlayerAction.DROP_ITEM, GeyserPlayerActions.named("NOT_IN_THIS_VERSION", "DROP_ITEM"));
        assertThrows(IllegalStateException.class, () -> GeyserPlayerActions.named("NOT_IN_THIS_VERSION"));
    }
}
