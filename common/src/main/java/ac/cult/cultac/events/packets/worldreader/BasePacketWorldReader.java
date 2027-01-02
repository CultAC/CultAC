package ac.cult.cultac.events.packets.worldreader;

import ac.cult.blocksim.data.BlockFamilies;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.WorldPackets.BlockEntityUpdate;
import ac.cult.cultac.network.packet.WorldPackets.BlockUpdate;
import ac.cult.cultac.network.packet.WorldPackets.Chunk;
import ac.cult.cultac.network.packet.WorldPackets.ChunkBiomes;
import ac.cult.cultac.network.packet.WorldPackets.Difficulty;
import ac.cult.cultac.network.packet.WorldPackets.RecipeInputs;
import ac.cult.cultac.network.packet.WorldPackets.SectionBlocksUpdate;
import ac.cult.cultac.network.packet.WorldPackets.TimeUpdate;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockChangedAck;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundBlockEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundForgetLevelChunk;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundGameEvent;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetChunkCacheCenter;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetChunkCacheRadius;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.utils.collisions.ViaClientBlockShapeMappings;
import ac.cult.cultac.utils.data.TeleportData;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedChunk;
import ac.cult.cultac.utils.latency.CompensatedWorld.CachedSection;
import ac.cult.cultac.utils.latency.PalettedSection;
import java.util.List;

public class BasePacketWorldReader {

    @CultPacketHandler
    public void onChunkCacheCenter(
            PacketSendEvent<ClientboundSetChunkCacheCenter> event,
            CultPlayer player,
            ClientboundSetChunkCacheCenter packet) {
        if (!player.isBedrockMovement()) player.compensatedWorld.setChunkCacheCenter(packet.x(), packet.z());
    }

    @CultPacketHandler
    public void onChunkCacheRadius(
            PacketSendEvent<ClientboundSetChunkCacheRadius> event,
            CultPlayer player,
            ClientboundSetChunkCacheRadius packet) {
        if (player.isBedrockMovement() || !player.compensatedWorld.setChunkCacheRadius(packet.radius())) return;
        player.compensatedWorld.resizeChunkCacheLater(appendFlushProofTransaction(event, player));
    }

    @CultPacketHandler
    public void onForgetLevelChunk(
            PacketSendEvent<ClientboundForgetLevelChunk> event, CultPlayer player, ClientboundForgetLevelChunk packet) {
        unloadChunk(event, player, packet.x(), packet.z());
    }

    @CultPacketHandler
    public void onLevelChunkWithLight(PacketSendEvent<Chunk> event, CultPlayer player, Chunk packet) {
        if (player.compensatedWorld.isClientboundUnresolved()) return;
        handleMapChunk(player, event, packet);
    }

    @CultPacketHandler
    public void onBlockUpdate(PacketSendEvent<BlockUpdate> event, CultPlayer player, BlockUpdate packet) {
        if (player.compensatedWorld.isClientboundUnresolved()) return;
        handleBlockChange(player, event, packet);
    }

    @CultPacketHandler
    public void onBlockEntityData(
            PacketSendEvent<BlockEntityUpdate> event, CultPlayer player, BlockEntityUpdate packet) {
        String dimension = packetDimension(player);
        int transaction = appendFlushProofTransaction(event, player);
        player.latencyUtils.addRealTimeTask(
                transaction, () -> player.compensatedWorld.applyClientBlockEntityData(dimension, packet));
    }

    @CultPacketHandler
    public void onTimeUpdate(PacketSendEvent<TimeUpdate> event, CultPlayer player, TimeUpdate packet) {
        var backendTicks = player.backendTicks();
        if (backendTicks != null) backendTicks.onGameTime(packet.gameTime(), System.nanoTime());
        // The client handles a bundle in one task, so a ping already in it proves the time with the updates beside it.
        int bundled = event.flushPing();
        Runnable apply = () -> player.compensatedWorld.applyClientTime(packet);
        if (bundled > 0) player.latencyUtils.addRealTimeTask(bundled, apply);
        else {
            player.latencyUtils.addRealTimeTaskNow(() -> player.compensatedWorld.onClientTimeMayArrive(packet));
            player.latencyUtils.addRealTimeTaskNext(apply);
        }
    }

    @CultPacketHandler
    public void onDifficulty(PacketSendEvent<Difficulty> event, CultPlayer player, Difficulty packet) {
        player.latencyUtils.addRealTimeTaskNext(() -> player.compensatedWorld.applyClientDifficulty(packet));
    }

    @CultPacketHandler
    public void onRecipeInputs(PacketSendEvent<RecipeInputs> event, CultPlayer player, RecipeInputs packet) {
        int transaction = appendFlushProofTransaction(event, player);
        player.latencyUtils.addRealTimeTask(transaction, () -> player.compensatedWorld.applyClientRecipeInputs(packet));
    }

    @CultPacketHandler
    public void onChunkBiomes(PacketSendEvent<ChunkBiomes> event, CultPlayer player, ChunkBiomes packet) {
        if (player.compensatedWorld.isClientboundUnresolved()) return;
        handleBiomes(player, event, packet);
    }

    @CultPacketHandler
    public void onBlockEvent(
            PacketSendEvent<ClientboundBlockEvent> event, CultPlayer player, ClientboundBlockEvent packet) {
        handleBlockEvent(player, event, packet);
    }

    @CultPacketHandler
    public void onSectionBlocksUpdate(
            PacketSendEvent<SectionBlocksUpdate> event, CultPlayer player, SectionBlocksUpdate packet) {
        if (player.compensatedWorld.isClientboundUnresolved()) return;
        handleMultiBlockChange(player, event, packet);
    }

    @CultPacketHandler
    public void onBlockChangedAck(
            PacketSendEvent<ClientboundBlockChangedAck> event, CultPlayer player, ClientboundBlockChangedAck packet) {
        player.getGhostBlockMitigator().onServerAckSent(packet.sequence());
        player.itemUseBurst.serverAck(packet.sequence());
        player.clientSideProjectiles.serverAnswerSent(packet.sequence());
        CultPlayer.TrackedTransaction transaction = player.appendTrailingProofTransaction(event);
        boolean refusedUnderClient;
        if (transaction != null) {
            refusedUnderClient = player.compensatedWorld.handlePredictionConfirmation(packet.sequence(), transaction);
            player.latencyUtils.addRealTimeTask(transaction.transaction(), () -> {
                player.clientItemUse.serverAnswered(packet.sequence());
                player.crystalPlacementsAnswered(packet.sequence());
                player.clientSideProjectiles.serverAnswered(
                        packet.sequence(), player.compensatedEntities.clientTicks());
            });
        } else {
            refusedUnderClient = player.compensatedWorld.handlePredictionConfirmation(packet.sequence());
            player.latencyUtils.addRealTimeTask(player.lastTransactionSent.get(), () -> {
                player.clientItemUse.serverAnswered(packet.sequence());
                player.crystalPlacementsAnswered(packet.sequence());
                player.clientSideProjectiles.serverAnswered(
                        packet.sequence(), player.compensatedEntities.clientTicks());
            });
        }
        event.getTasksAfterSend().add(() -> player.blockActionReconciler.serverAckSent(packet.sequence()));
        if (refusedUnderClient) {
            event.getTasksAfterSend().add(() -> player.getSetbackTeleportUtil().executeForceResync("refused place"));
        }
    }

    @CultPacketHandler
    public void onGameEvent(
            PacketSendEvent<ClientboundGameEvent> event, CultPlayer player, ClientboundGameEvent packet) {
        player.latencyUtils.addRealTimeTaskNow(
                () -> player.compensatedWorld.applyClientWeather(packet.event(), packet.param()));
    }

    public void handleMapChunk(CultPlayer player, PacketSendEvent<Chunk> event, Chunk packet) {
        // Subclasses decode the active chunk format.
    }

    public void handleBiomes(CultPlayer player, PacketSendEvent<?> event, ChunkBiomes packet) {
        // Subclasses decode the active biome palette format.
    }

    /** The column keeps {@code chunks}, {@code biomes} and the arrays in it; no caller writes them afterwards. */
    public void addChunkToCache(
            PacketSendEvent<?> event,
            CultPlayer player,
            CachedSection[] chunks,
            String dimension,
            int chunkX,
            int chunkZ,
            List<BlockPos> geyserTickers,
            List<BlockEntityUpdate> blockEntities,
            int[][] biomes,
            long[] motionBlocking) {
        addChunkToCache(
                event,
                player,
                chunks,
                dimension,
                chunkX,
                chunkZ,
                geyserTickers,
                blockEntities,
                biomes,
                null,
                motionBlocking);
    }

    /** The column keeps {@code chunks} and {@code biomes}; no caller writes them afterwards. */
    public void addChunkToCache(
            PacketSendEvent<?> event,
            CultPlayer player,
            CachedSection[] chunks,
            String dimension,
            int chunkX,
            int chunkZ,
            List<BlockPos> geyserTickers,
            List<BlockEntityUpdate> blockEntities,
            PalettedSection[] biomes,
            long[] motionBlocking) {
        addChunkToCache(
                event,
                player,
                chunks,
                dimension,
                chunkX,
                chunkZ,
                geyserTickers,
                blockEntities,
                null,
                biomes,
                motionBlocking);
    }

    private void addChunkToCache(
            PacketSendEvent<?> event,
            CultPlayer player,
            CachedSection[] chunks,
            String dimension,
            int chunkX,
            int chunkZ,
            List<BlockPos> geyserTickers,
            List<BlockEntityUpdate> blockEntities,
            int[][] biomes,
            PalettedSection[] biomeSections,
            long[] motionBlocking) {
        // The compensated world stores what this connection sees. Translate
        // before pooling so clients with different palettes cannot share wrong states.
        boolean replacesStates = ViaClientBlockShapeMappings.replacesBlockStates(player);
        for (int i = 0; i < chunks.length; i++) {
            if (chunks[i] != null && (replacesStates || !chunks[i].hasOnlyKnownStateIds()))
                chunks[i] = chunks[i].translatedStateIds(
                        state -> ViaClientBlockShapeMappings.clientBlockStateId(player, state));
        }
        double chunkCenterX = (chunkX << 4) + 8;
        double chunkCenterZ = (chunkZ << 4) + 8;
        boolean playerLoadingIntoChunk =
                Math.abs(player.x - chunkCenterX) < 16 && Math.abs(player.z - chunkCenterZ) < 16;

        for (TeleportData teleports : player.getSetbackTeleportUtil().pendingTeleports) {
            if (teleports.getFlags().getMask() != 0) {
                continue; // idk how to handle this... relative teleports SUCK for anticheats.
            }
            playerLoadingIntoChunk = playerLoadingIntoChunk
                    || (Math.abs(teleports.getLocation().x - chunkCenterX) < 16
                            && Math.abs(teleports.getLocation().z - chunkCenterZ) < 16);
        }

        if (playerLoadingIntoChunk) {
            // Wrap this between bread.
            player.sendTransaction();
        }
        int applyTransaction = appendFlushProofTransaction(event, player);
        if (player.chunkDebug) {
            player.sendMessage("Chunk " + chunkX + " " + chunkZ + " was added.");
        }
        CachedChunk column = biomeSections != null
                ? CachedChunk.received(chunks, applyTransaction, blockEntities, biomeSections)
                : CachedChunk.received(chunks, applyTransaction, blockEntities, biomes);
        player.compensatedWorld.addToCache(
                column, dimension, applyTransaction, chunkX, chunkZ, geyserTickers, motionBlocking);
    }

    private String packetDimension(CultPlayer player) {
        return player.compensatedWorld.getLastClientboundDimension().dimension();
    }

    public void unloadChunk(PacketSendEvent<?> event, CultPlayer player, int x, int z) {
        if (player.chunkDebug) {
            player.sendMessage("Chunk " + x + " " + z + " queued for unload.");
        }
        int applyTransaction = appendFlushProofTransaction(event, player);
        player.compensatedWorld.removeChunkLater(packetDimension(player), x, z, applyTransaction);
    }

    /** The flush ping that proves this world update; see {@link CultPlayer#appendFlushProofTransaction}. */
    protected int appendFlushProofTransaction(PacketSendEvent<?> event, CultPlayer player) {
        int transaction = player.appendFlushProofTransaction(event);
        return transaction > 0 ? transaction : player.lastTransactionSent.get();
    }

    public void handleBlockChange(CultPlayer player, PacketSendEvent<BlockUpdate> event, BlockUpdate blockChange) {
        int range = 16;

        BlockPos blockPosition = blockChange.position();
        int state = blockChange.state();
        // ClientPacketListener#handleBundlePacket handles the flush bundle in one task, so the
        // pong of a ping in it marks the point where the client has the new block state.
        if (isNearPlayer(player, blockPosition, range) || pendingJavaTeleport(player)) {
            int transaction = player.appendFlushProofTransaction(event);
            if (transaction > 0) {
                if (blockChange != event.getOriginalPacket()) event.replace(blockChange);
                player.compensatedWorld.queueServerBlockUpdate(
                        blockPosition.getX(), blockPosition.getY(), blockPosition.getZ(), state, transaction);
                return;
            }
        }

        player.compensatedWorld.queueServerBlockUpdate(
                blockPosition.getX(),
                blockPosition.getY(),
                blockPosition.getZ(),
                state,
                player.lastTransactionSent.get());
    }

    public void handleBlockEvent(
            CultPlayer player, PacketSendEvent<ClientboundBlockEvent> event, ClientboundBlockEvent blockEvent) {
        int range = 16;
        BlockPos blockPosition = new BlockPos(
                blockEvent.position().x(),
                blockEvent.position().y(),
                blockEvent.position().z());
        String dimension = packetDimension(player);
        if (isNearPlayer(player, blockPosition, range) || isShulkerBox(blockEvent.blockId())) {
            // ClientPacketListener#handleBlockEvent runs Level#blockEvent in the bundle's task, so
            // the flush proof proves the event exactly as it does the block updates around it.
            int transaction = player.appendFlushProofTransaction(event);
            if (transaction > 0) {
                if (blockEvent != event.getOriginalPacket()) event.replace(blockEvent);
                event.getTasksAfterSend().add(() -> {
                    Runnable applyEvent = () -> {
                        player.compensatedWorld.applyClientBlockEvent(dimension, blockEvent);
                        player.compensatedWorld.pistons.handleBlockEvent(
                                blockPosition,
                                blockEvent.blockId(),
                                blockEvent.action(),
                                blockEvent.parameter(),
                                transaction);
                    };
                    player.latencyUtils.addRealTimeTask(transaction, applyEvent);
                });
                return;
            }
        }

        player.latencyUtils.addRealTimeTaskNow(() -> {
            player.compensatedWorld.applyClientBlockEvent(dimension, blockEvent);
            player.compensatedWorld.pistons.handleBlockEvent(
                    blockPosition,
                    blockEvent.blockId(),
                    blockEvent.action(),
                    blockEvent.parameter(),
                    player.lastTransactionSent.get());
        });
    }

    public void handleMultiBlockChange(
            CultPlayer player, PacketSendEvent<SectionBlocksUpdate> event, SectionBlocksUpdate multiBlockChange) {
        int range = 16;
        if (multiBlockChange.size() == 0) {
            return;
        }

        boolean nearPlayer = false;
        for (int i = 0; i < multiBlockChange.size(); i++) {
            if (Math.abs(multiBlockChange.x(i) - player.x) < range
                    && Math.abs(multiBlockChange.y(i) - player.y) < range
                    && Math.abs(multiBlockChange.z(i) - player.z) < range) {
                nearPlayer = true;
                break;
            }
        }

        if (nearPlayer || pendingJavaTeleport(player)) {
            int transaction = player.appendFlushProofTransaction(event);
            if (transaction > 0) {
                player.compensatedWorld.queueServerBlockUpdates(multiBlockChange, transaction);
                return;
            }
        }

        player.compensatedWorld.queueServerBlockUpdates(multiBlockChange, player.lastTransactionSent.get());
    }

    private static boolean isShulkerBox(int blockId) {
        var blocks = DataTables.defaults().registry().blocks();
        return blockId >= 0
                && blockId < blocks.size()
                && BlockFamilies.SHULKER_BOX.test(blocks.get(blockId).defaultState());
    }

    // Until ClientPacketListener#handleMovePlayer answers, the old position cannot rule out a nearby
    // update at the destination. The teleport's trailing ping proves only the teleport. A later block
    // or section update needs its own flush proof, even if the server sends it before the answer arrives.
    private static boolean pendingJavaTeleport(CultPlayer player) {
        return !player.isBedrockMovement()
                && player.getSetbackTeleportUtil().javaTeleports().awaitsClient();
    }

    private boolean isNearPlayer(CultPlayer player, BlockPos pos, int range) {
        return Math.abs(pos.getX() - player.x) < range
                && Math.abs(pos.getY() - player.y) < range
                && Math.abs(pos.getZ() - player.z) < range;
    }
}
