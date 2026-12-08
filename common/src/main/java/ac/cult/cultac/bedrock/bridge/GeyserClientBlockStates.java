package ac.cult.cultac.bedrock.bridge;

import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.player.BedrockBlockLayers;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntMaps;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import java.util.function.ToIntFunction;
import org.cloudburstmc.nbt.NbtMap;
import org.geysermc.geyser.registry.BlockRegistries;
import org.geysermc.geyser.registry.type.BlockMappings;
import org.geysermc.geyser.registry.type.GeyserBedrockBlock;
import org.geysermc.geyser.session.GeyserSession;

/**
 * The server states a Bedrock version's client holds as another block. Geyser sends a Bedrock version that lacks a
 * block a stand-in block instead, and that client's collision, friction and mining follow the stand-in. Like the
 * ViaBackwards replacements of an older Java client, each such server state maps once per Bedrock version to the state
 * whose own block the stand-in is: the state Geyser's newest Bedrock version sends that block for.
 *
 * <p>A Geyser that speaks an older Java version than the server never sees a block added since: ViaBackwards hands it
 * another block's state, and every Bedrock version gets that block. Such a state is held as that block's state too.
 */
final class GeyserClientBlockStates {
    private static final Map<BlockMappings, Int2IntMap> REPLACEMENTS = new IdentityHashMap<>();

    private GeyserClientBlockStates() {}

    /** The replacements of the session behind a connection, or null while that session has no palette. */
    static Int2IntMap of(Object bridge) {
        if (!(bridge instanceof GeyserSession session)) return Int2IntMaps.EMPTY_MAP;
        BlockMappings mappings = session.getBlockMappings();
        return mappings == null ? null : replacements(mappings);
    }

    static synchronized Int2IntMap replacements(BlockMappings mappings) {
        return REPLACEMENTS.computeIfAbsent(mappings, GeyserClientBlockStates::create);
    }

    private static Int2IntMap create(BlockMappings mappings) {
        BlockMappings newest = newest();
        if (newest == null) return Int2IntMaps.EMPTY_MAP;
        var session = GeyserBlockStateMappings.tables(mappings);
        // The newest Bedrock version gets every block Geyser knows as itself.
        if (newest == mappings && session.foreignStates().isEmpty()) return Int2IntMaps.EMPTY_MAP;
        return replacements(mappings, session, newest, GeyserBlockStateMappings.tables(newest));
    }

    static Int2IntMap replacements(
            BlockMappings mappings,
            GeyserBlockStateMappings.Tables session,
            BlockMappings newest,
            GeyserBlockStateMappings.Tables latest) {
        var newestState = new HashMap<Block, Integer>();
        var newestByName = new HashMap<String, List<Map.Entry<Block, Integer>>>();
        for (GeyserBedrockBlock definition : newest.getBedrockRuntimeMap()) {
            Integer state = definition == null ? null : latest.palette().get(definition.getRuntimeId());
            Block block = Block.of(definition);
            if (state == null || block == null || newestState.putIfAbsent(block, state) != null) continue;
            newestByName
                    .computeIfAbsent(block.name(), ignored -> new ArrayList<>())
                    .add(Map.entry(block, state));
        }
        return replacements(
                session.sentDefinitions(),
                latest.sentDefinitions(),
                session.foreignStates()::get,
                runtimeId -> Block.of(mappings.getDefinition(runtimeId)),
                runtimeId -> Block.of(newest.getDefinition(runtimeId)),
                block -> {
                    Integer exact = newestState.get(block);
                    if (exact != null) return exact;
                    // A newer Bedrock version can add a state to the block (stairs gained a corner): the older
                    // client's block is the newer one with the states it has.
                    for (var candidate : newestByName.getOrDefault(block.name(), List.of())) {
                        if (candidate
                                .getKey()
                                .states()
                                .entrySet()
                                .containsAll(block.states().entrySet())) return candidate.getValue();
                    }
                    return -1;
                });
    }

    /** The block mappings of the newest Bedrock version Geyser registers: it sends every block Geyser knows as itself. */
    static BlockMappings newest() {
        BlockMappings newest = null;
        int newestProtocol = Integer.MIN_VALUE;
        for (var entry : BlockRegistries.BLOCKS.get().entrySet()) {
            if (entry.getKey() > newestProtocol) {
                newestProtocol = entry.getKey();
                newest = entry.getValue();
            }
        }
        return newest;
    }

    /**
     * @param sessionSent the runtime id the session's Bedrock version gets for each server state, or -1
     * @param newestSent the runtime id the newest Bedrock version gets for each server state, or -1
     * @param foreign whether Geyser's Java version lacks a server state, so that it is sent as another block's state
     * @param sessionBlock the Bedrock block of a session runtime id, or null
     * @param newestBlock the Bedrock block of a newest-version runtime id, or null
     * @param newestState the server state the newest Bedrock version gets a Bedrock block for, or -1
     * @return each server state the session's client holds as another block, mapped to that block's state
     */
    static <B> Int2IntMap replacements(
            int[] sessionSent,
            int[] newestSent,
            IntPredicate foreign,
            IntFunction<B> sessionBlock,
            IntFunction<B> newestBlock,
            ToIntFunction<B> newestState) {
        var registry = DataTables.defaults().registry();
        var replacements = new Int2IntOpenHashMap();
        replacements.defaultReturnValue(-1);
        for (int state = 0; state < registry.stateCount(); state++) {
            BedrockBlockLayers layers = BedrockBlockLayers.fromJava(state);
            int primary = layers.primary();
            if (primary >= sessionSent.length || primary >= newestSent.length) continue;
            if (sessionSent[primary] < 0 || newestSent[primary] < 0) continue;
            B sent = sessionBlock.apply(sessionSent[primary]);
            // The newest Bedrock version gets the same block: Geyser translates it, it does not stand in for it.
            // A state Geyser lacks has no translation: the block it is sent as belongs to another state.
            if (sent == null) continue;
            if (!foreign.test(primary) && sent.equals(newestBlock.apply(newestSent[primary]))) continue;
            int standIn = newestState.applyAsInt(sent);
            // A state of the same block is an older Bedrock version lacking a property; its client derives the rest.
            if (standIn < 0 || registry.blockIndex(standIn) == registry.blockIndex(primary)) continue;
            replacements.put(state, new BedrockBlockLayers(standIn, layers.extra()).combined());
        }
        replacements.trim();
        return Int2IntMaps.unmodifiable(replacements);
    }

    /** A Bedrock block by name and states; the tag's version differs between Bedrock versions. */
    record Block(String name, NbtMap states) {
        static Block of(GeyserBedrockBlock block) {
            if (block == null || block.getState() == null) return null;
            return new Block(
                    block.getState().getString("name"), block.getState().getCompound("states"));
        }
    }
}
