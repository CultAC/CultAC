package ac.cult.cultac.bedrock.player;

import ac.cult.cultac.player.CultPlayer;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntMaps;
import java.util.function.Function;

/**
 * The block a Bedrock player's client holds for a server state, where its bridge sends that client a stand-in. The
 * compensated world stores what the client holds, so the stand-in replaces the state once when it is written.
 */
public final class BedrockClientBlockStates {
    // Set while the Geyser bridge runs: the replacements of the session behind a connection, null until it has a
    // palette.
    private static volatile Function<Object, Int2IntMap> sessionReplacements;

    private BedrockClientBlockStates() {}

    public static void install(Function<Object, Int2IntMap> replacements) {
        sessionReplacements = replacements;
    }

    public static void uninstall() {
        sessionReplacements = null;
    }

    public static int clientBlockStateId(CultPlayer player, int state) {
        Int2IntMap replacements = replacements(player);
        if (replacements.isEmpty()) return state;
        int replacement = replacements.get(state);
        return replacement < 0 ? state : replacement;
    }

    public static boolean replacesBlockStates(CultPlayer player) {
        return !replacements(player).isEmpty();
    }

    private static Int2IntMap replacements(CultPlayer player) {
        BedrockPlayerState bedrock = player.bedrockState;
        Int2IntMap known = bedrock.clientBlockStates();
        if (known != null) return known;
        var resolver = sessionReplacements;
        var connection = player.user.getCultConnection();
        Object bridge = connection == null ? null : connection.bedrockBridge();
        // Without a bridge yet, or before its session has a palette, ask again on the next write.
        if (resolver == null || bridge == null) return Int2IntMaps.EMPTY_MAP;
        Int2IntMap replacements = resolver.apply(bridge);
        if (replacements == null) return Int2IntMaps.EMPTY_MAP;
        bedrock.clientBlockStates(replacements);
        return replacements;
    }
}
