package ac.cult.cultac.bedrock.bridge;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.player.BedrockBlockLayers;
import ac.cult.cultac.bedrock.prediction.geometry.BedrockServerStateMappings;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelBlockStates;
import ac.cult.cultac.protocol.data.ModelIdMappings;
import ac.cult.cultac.protocol.value.Direction;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.geysermc.geyser.registry.BlockRegistries;
import org.geysermc.geyser.registry.type.BlockMappings;

/** Inverts the session palette through the same server-to-Geyser protocol mappings as collision shapes. */
final class GeyserBlockStateMappings {
    private static final Map<BlockMappings, Tables> TABLES = new IdentityHashMap<>();

    private GeyserBlockStateMappings() {}

    static Map<Integer, Integer> palette(BlockMappings mappings) {
        return tables(mappings).palette();
    }

    static synchronized Tables tables(BlockMappings mappings) {
        return TABLES.computeIfAbsent(mappings, GeyserBlockStateMappings::create);
    }

    private static Tables create(BlockMappings mappings) {
        int server = ProtocolVersion.MODEL.protocol();
        int geyser = GeyserBlockMappingsAccess.javaProtocolVersion();
        // A Geyser whose Java version has the model's block states maps them as the model's own.
        if (geyser != server && ProtocolVersion.of(geyser).isModel()) geyser = server;
        int serverStates = DataTables.defaults().registry().stateCount();
        int geyserStates = mappings.getJavaToBedrockBlocks().length;
        if (server == geyser) {
            return tables(mappings, BedrockServerStateMappings.create(server, serverStates, geyser, geyserStates));
        }
        var states = ModelBlockStates.load(ProtocolVersion.of(geyser), ProtocolVersion.of(server));
        if (states.sourceCount() != geyserStates) {
            throw new IllegalStateException("Geyser's Java block states do not match protocol " + geyser);
        }
        BitSet foreign = foreignStates(states);
        if (!BedrockServerStateMappings.hostTranslates(server, geyser)) {
            // A proxy, or a server whose ViaVersion does not know the model, models Geyser's Java view through the
            // forward table, as for any older client, so each Bedrock block resolves to the state the compensated
            // world holds for it.
            var inversion = new Inversion(mappings);
            for (int javaId = 0; javaId < geyserStates; javaId++) inversion.add(javaId, states.toModel(javaId));
            // A state Geyser's version lacks reaches Geyser as the state the pinned ViaBackwards table gives.
            var backwards = ModelIdMappings.project(ProtocolVersion.of(server), ProtocolVersion.of(geyser));
            for (int state = foreign.nextSetBit(0); state >= 0; state = foreign.nextSetBit(state + 1)) {
                int javaId = backwards.blockState(state);
                if (javaId >= 0 && javaId < geyserStates) inversion.add(javaId, state);
            }
            return inversion.tables(foreign);
        }
        return tables(
                mappings, BedrockServerStateMappings.create(server, serverStates, geyser, geyserStates), foreign);
    }

    /** The server states no state of Geyser's Java version becomes: the blocks and properties added since. */
    private static BitSet foreignStates(ModelBlockStates states) {
        var foreign = new BitSet(states.targetCount());
        foreign.set(0, states.targetCount());
        for (int javaId = 0; javaId < states.sourceCount(); javaId++) foreign.clear(states.toModel(javaId));
        return foreign;
    }

    static Map<Integer, Integer> invert(BlockMappings mappings, int[] javaIds) {
        return tables(mappings, javaIds).palette();
    }

    static Tables tables(BlockMappings mappings, int[] javaIds) {
        return tables(mappings, javaIds, new BitSet());
    }

    /**
     * @param javaIds the Geyser state each server state reaches Geyser as
     * @param foreign the server states Geyser's Java version lacks. Such a state reaches Geyser as a state of another
     *     block, and that block's own states own its Bedrock block in the palette, whatever their order.
     */
    static Tables tables(BlockMappings mappings, int[] javaIds, BitSet foreign) {
        var inversion = new Inversion(mappings);
        for (int state = 0; state < javaIds.length; state++) {
            if (!foreign.get(state)) inversion.add(javaIds[state], state);
        }
        for (int state = 0; state < javaIds.length; state++) {
            if (foreign.get(state)) inversion.add(javaIds[state], state);
        }
        return inversion.tables(foreign);
    }

    /** Collects the Bedrock block Geyser sends for each server state, and the first state each block is sent for. */
    private static final class Inversion {
        private final BlockMappings mappings;
        private final Map<Integer, Integer> states = new HashMap<>();
        private final int[] sentDefinitions = new int[DataTables.defaults().registry().stateCount()];

        Inversion(BlockMappings mappings) {
            this.mappings = mappings;
            Arrays.fill(sentDefinitions, -1);
        }

        /** Records that server state {@code stateId} reaches Geyser as its state {@code javaId}. */
        void add(int javaId, int stateId) {
            var definition = mappings.getBedrockBlock(javaId);
            // Preserve the original registry lookup fallback for IDs outside the model.
            if (stateId < 0 || stateId >= sentDefinitions.length) stateId = BlockIds.AIR.defaultState();
            else if (sentDefinitions[stateId] < 0) sentDefinitions[stateId] = definition.getRuntimeId();
            int state = BedrockBlockLayers.dry(stateId);
            states.putIfAbsent(definition.getRuntimeId(), state);
            // Inventory holders deliberately send vanilla definitions even with custom overrides.
            states.putIfAbsent(mappings.getVanillaBedrockBlock(javaId).getRuntimeId(), state);
        }

        Tables tables(BitSet foreign) {
            states.put(mappings.getBedrockAir().getRuntimeId(), BlockIds.AIR.defaultState());
            // Bedrock item frames replace an otherwise empty block; their Java entity is tracked separately.
            if (mappings.getItemFrames() != null) {
                mappings.getItemFrames()
                        .values()
                        .forEach(definition ->
                                states.putIfAbsent(definition.getRuntimeId(), BlockIds.AIR.defaultState()));
            }
            // SkullCache sends these directly; they are not in javaToBedrockBlocks.
            var customStates = GeyserBlockMappingsAccess.customBlockStates(mappings);
            for (var skull : BlockRegistries.CUSTOM_SKULLS.get().values()) {
                for (int rotation = 0; rotation < 16; rotation++) {
                    var definition = customStates.get(skull.getFloorBlockState(rotation));
                    if (definition != null)
                        states.put(
                                definition.getRuntimeId(),
                                BlockProps.ROTATION_16.with(BlockIds.PLAYER_HEAD.defaultState(), rotation));
                }
                for (Direction direction : Direction.Plane.HORIZONTAL) {
                    var definition = customStates.get(skull.getWallBlockState(
                            switch (direction) {
                                case SOUTH -> 0;
                                case WEST -> 90;
                                case NORTH -> 180;
                                case EAST -> 270;
                                default -> throw new IllegalArgumentException("Non-horizontal skull facing");
                            }));
                    if (definition != null)
                        states.put(
                                definition.getRuntimeId(),
                                BlockProps.HORIZONTAL_FACING.with(
                                        BlockIds.PLAYER_WALL_HEAD.defaultState(), direction.get3DDataValue()));
                }
            }
            return new Tables(Map.copyOf(states), sentDefinitions, foreign);
        }
    }

    static int resolve(Map<Integer, Integer> palette, BlockDefinition definition) {
        Integer state = definition == null ? null : palette.get(definition.getRuntimeId());
        if (state == null) throw new IllegalStateException("Unmapped Geyser block definition: " + definition);
        return state;
    }

    /**
     * @param palette the server state each Bedrock block resolves to, by runtime id
     * @param sentDefinitions for each server state, the runtime id of the block Geyser sends for it, or -1
     * @param foreignStates the server states Geyser's Java version lacks, each sent as another block's state
     */
    record Tables(Map<Integer, Integer> palette, int[] sentDefinitions, BitSet foreignStates) {
        Tables(Map<Integer, Integer> palette, int[] sentDefinitions) {
            this(palette, sentDefinitions, new BitSet());
        }
    }
}
