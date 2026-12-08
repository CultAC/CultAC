package ac.cult.cultac.bedrock.bridge;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.BlockProps;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.player.BedrockBlockLayers;
import ac.cult.cultac.bedrock.prediction.api.BedrockBlockShapeContext;
import ac.cult.cultac.bedrock.prediction.geometry.BedrockBlockConnections;
import ac.cult.cultac.bedrock.prediction.geometry.BedrockServerStateMappings;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ModelBlockStates;
import ac.cult.cultac.protocol.value.Direction;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.geysermc.geyser.registry.BlockRegistries;
import org.geysermc.geyser.registry.type.BlockMappings;
import org.geysermc.geyser.registry.type.GeyserBedrockBlock;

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
        if (server != geyser && !BedrockServerStateMappings.hostTranslates(server, geyser)) {
            // A proxy, or a server whose ViaVersion does not know the model, models Geyser's Java view through the
            // forward table, as for any older client, so each Bedrock block resolves to the state the compensated
            // world holds for it.
            var states = ModelBlockStates.load(ProtocolVersion.of(geyser), ProtocolVersion.of(server));
            if (states.sourceCount() != mappings.getJavaToBedrockBlocks().length) {
                throw new IllegalStateException("Geyser's Java block states do not match protocol " + geyser);
            }
            return invert(mappings, states.sourceCount(), javaId -> javaId, states::toModel);
        }
        int[] javaIds = BedrockServerStateMappings.create(
                server,
                DataTables.defaults().registry().stateCount(),
                geyser,
                mappings.getJavaToBedrockBlocks().length);
        return tables(mappings, javaIds);
    }

    static Map<Integer, Integer> invert(BlockMappings mappings, int[] javaIds) {
        return tables(mappings, javaIds).palette();
    }

    static Tables tables(BlockMappings mappings, int[] javaIds) {
        return invert(mappings, javaIds.length, serverId -> javaIds[serverId], serverId -> serverId);
    }

    private static Tables invert(
            BlockMappings mappings, int count, IntUnaryOperator javaIdOf, IntUnaryOperator serverIdOf) {
        var states = new HashMap<Integer, Integer>();
        int[] sentDefinitions = new int[DataTables.defaults().registry().stateCount()];
        Arrays.fill(sentDefinitions, -1);
        int[] connectionRules = new int[sentDefinitions.length];
        byte[] connectors = new byte[sentDefinitions.length];
        Arrays.fill(connectionRules, BedrockBlockConnections.NO_RULE);
        Arrays.fill(connectors, (byte) BedrockBlockConnections.NO_CONNECTOR);
        for (int index = 0; index < count; index++) {
            int javaId = javaIdOf.applyAsInt(index);
            var definition = mappings.getBedrockBlock(javaId);
            int stateId = serverIdOf.applyAsInt(index);
            // Preserve the original registry lookup fallback for IDs outside the model.
            if (stateId < 0 || stateId >= DataTables.defaults().registry().stateCount())
                stateId = BlockIds.AIR.defaultState();
            else if (sentDefinitions[stateId] < 0) {
                sentDefinitions[stateId] = definition.getRuntimeId();
                if (definition instanceof GeyserBedrockBlock bedrock && bedrock.getState() != null) {
                    String name = bedrock.getState().getString("name");
                    var blockStates = bedrock.getState().getCompound("states");
                    connectionRules[stateId] = BedrockBlockConnections.rule(name, blockStates);
                    connectors[stateId] = (byte) BedrockBlockConnections.connectorType(name);
                }
            }
            int state = BedrockBlockLayers.dry(stateId);
            states.putIfAbsent(definition.getRuntimeId(), state);
            // Inventory holders deliberately send vanilla definitions even with custom overrides.
            states.putIfAbsent(mappings.getVanillaBedrockBlock(javaId).getRuntimeId(), state);
        }
        states.put(mappings.getBedrockAir().getRuntimeId(), BlockIds.AIR.defaultState());
        // Bedrock item frames replace an otherwise empty block; their Java entity is tracked separately.
        if (mappings.getItemFrames() != null) {
            mappings.getItemFrames()
                    .values()
                    .forEach(definition -> states.putIfAbsent(definition.getRuntimeId(), BlockIds.AIR.defaultState()));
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
        int[] sentStates = new int[sentDefinitions.length];
        for (int state = 0; state < sentStates.length; state++) {
            Integer resolved = sentDefinitions[state] < 0 ? null : states.get(sentDefinitions[state]);
            sentStates[state] = resolved == null ? -1 : resolved;
        }
        return new Tables(
                Map.copyOf(states),
                sentStates,
                sentDefinitions,
                stairCornersSent(sentDefinitions),
                chorusConnectionsSent(sentDefinitions),
                fenceConnectionsSent(sentDefinitions),
                new BedrockBlockShapeContext.Connections(connectionRules, connectors));
    }

    /** Whether the session sends a fence's connections: two of an oak fence's states become different Bedrock blocks. */
    private static boolean fenceConnectionsSent(int[] sentDefinitions) {
        var fence = DataTables.defaults().registry().block("minecraft:oak_fence");
        int first = fence.firstState();
        for (int state = first; state < first + fence.stateCount(); state++) {
            if (sentDefinitions[first] >= 0
                    && sentDefinitions[state] >= 0
                    && sentDefinitions[first] != sentDefinitions[state]) return true;
        }
        return false;
    }

    /** Whether the session sends a chorus plant's connections: two of its states become different Bedrock blocks. */
    private static boolean chorusConnectionsSent(int[] sentDefinitions) {
        int first = BlockIds.CHORUS_PLANT.defaultState();
        for (int state = 0; state < sentDefinitions.length; state++) {
            if (sentDefinitions[state] < 0 || !BlockIds.is(state, BlockIds.CHORUS_PLANT)) continue;
            if (sentDefinitions[first] >= 0 && sentDefinitions[first] != sentDefinitions[state]) return true;
        }
        return false;
    }

    /** Whether the session sends a stair's corner: two Java shapes of one stair become different Bedrock blocks. */
    private static boolean stairCornersSent(int[] sentDefinitions) {
        for (int state = 0; state < sentDefinitions.length; state++) {
            if (sentDefinitions[state] < 0 || !BlockProps.STAIRS_SHAPE.has(state)) continue;
            int straight = BlockProps.STAIRS_SHAPE.with(state, 0);
            if (sentDefinitions[straight] >= 0 && sentDefinitions[straight] != sentDefinitions[state]) return true;
        }
        return false;
    }

    /**
     * @param palette the server state each Bedrock block resolves to, by runtime id
     * @param sentStates for each server state, the state {@code palette} resolves the block Geyser sends for it to,
     *     or -1 where Geyser has no block for it; a sent block resolving to the same state is its translation
     * @param sentDefinitions for each server state, the runtime id of the block Geyser sends for it, or -1
     */
    /** The session palette inverted, the state the client holds for each sent state, and whether stairs carry corners. */
    record Tables(
            Map<Integer, Integer> palette,
            int[] sentStates,
            int[] sentDefinitions,
            boolean stairCorners,
            boolean chorusConnections,
            boolean fenceConnections,
            BedrockBlockShapeContext.Connections connections) {
        Tables(Map<Integer, Integer> palette, int[] sentStates) {
            this(palette, sentStates, new int[0], true, true, true, BedrockBlockShapeContext.Connections.NONE);
        }
    }

    static int resolve(Map<Integer, Integer> palette, BlockDefinition definition) {
        Integer state = definition == null ? null : palette.get(definition.getRuntimeId());
        if (state == null) throw new IllegalStateException("Unmapped Geyser block definition: " + definition);
        return state;
    }
}
