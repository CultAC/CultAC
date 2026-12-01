package ac.cult.cultac.companion.bridge;

import ac.cult.cultac.bridge.protocol.BridgeMessage;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ClearActiveItem;
import ac.cult.cultac.bridge.protocol.BridgeMessage.CloseInventory;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ConsoleExec;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Marker;
import ac.cult.cultac.bridge.protocol.BridgeMessage.PlayerState;
import ac.cult.cultac.bridge.protocol.BridgeMessage.PlayerStateResult;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Result;
import ac.cult.cultac.bridge.protocol.BridgeMessage.SetGameMode;
import ac.cult.cultac.bridge.protocol.BridgeMessage.Teleport;
import ac.cult.cultac.bridge.protocol.BridgeMessage.TeleportToPlayer;
import ac.cult.cultac.bridge.protocol.BridgeMessage.ValidationBlock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.logging.Level;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * The proxy's server actions on a vanilla server, on the main thread; every request is answered with a RESULT. Also
 * answers MARKER frames at the end of the tick that reached them, as the Paper companion does.
 */
final class VanillaActions implements CompanionMessageHandler {
    private final MinecraftServer server;
    private final VanillaPlatform platform;
    private final BridgeService service;
    /** Each session's latest marker the server has reached this tick. Main thread only. */
    private final Map<CompanionSession, Integer> reached = new LinkedHashMap<>();
    /** Answers due at a later tick. Main thread only. */
    private final List<Delayed> delayed = new ArrayList<>();

    private record Delayed(int tick, Runnable action) {}

    VanillaActions(MinecraftServer server, VanillaPlatform platform, BridgeService service) {
        this.server = server;
        this.platform = platform;
        this.service = service;
    }

    @Override
    public void onMessage(CompanionSession session, BridgeMessage message) {
        switch (message) {
            case Marker marker -> session.runInPacketOrder(() -> reached.put(session, marker.marker()));
            case ClearActiveItem clear ->
                session.runInPacketOrder(() -> perform(session, player -> {
                    if (usingMatching(player, clear)) player.stopUsingItem();
                }));
            case SetGameMode mode -> {
                GameType type = gameType(mode.mode());
                if (type != null) platform.runMain(() -> perform(session, player -> player.setGameMode(type)));
            }
            case CloseInventory ignored -> {
                if (!session.runInPacketOrder(() -> perform(session, ServerPlayer::closeContainer)))
                    platform.runMain(() -> perform(session, ServerPlayer::closeContainer));
            }
            case Teleport teleport ->
                request(session, teleport.requestId(), player -> {
                    ServerLevel level = platform.level(teleport.world());
                    return level != null
                            && player.teleportTo(
                                    level,
                                    teleport.x(),
                                    teleport.y(),
                                    teleport.z(),
                                    Set.of(),
                                    teleport.yaw(),
                                    teleport.pitch(),
                                    true);
                });
            case TeleportToPlayer teleport ->
                request(session, teleport.requestId(), player -> {
                    ServerPlayer target = server.getPlayerList().getPlayer(teleport.target());
                    return target != null
                            && player.teleportTo(
                                    target.level(),
                                    target.getX(),
                                    target.getY(),
                                    target.getZ(),
                                    Set.of(),
                                    target.getYRot(),
                                    target.getXRot(),
                                    true);
                });
            case ValidationBlock block -> validationBlock(session, block);
            case ConsoleExec exec ->
                platform.runMain(() -> {
                    boolean success;
                    try {
                        success = consoleExec(exec.command());
                    } catch (Throwable failure) {
                        service.logger().log(Level.WARNING, "Proxy console command failed: " + exec.command(), failure);
                        success = false;
                    }
                    session.send(new Result(exec.requestId(), success));
                });
            case PlayerState query ->
                platform.runMain(() -> {
                    Object online = session.player();
                    if (!(online instanceof ServerPlayer player) || player.hasDisconnected()) {
                        session.send(new Result(query.requestId(), false));
                        return;
                    }
                    session.send(new PlayerStateResult(
                            query.requestId(),
                            wire(player.gameMode.getGameModeForPlayer()),
                            VanillaPlatform.levelId(player.level()),
                            player.getX(),
                            player.getY(),
                            player.getZ(),
                            player.getYRot(),
                            player.getXRot()));
                });
            default -> {}
        }
    }

    @Override
    public void onClosed(CompanionSession session) {
        reached.remove(session);
    }

    /** At the end of each server tick. */
    void tickEnd() {
        if (!delayed.isEmpty()) {
            int now = server.getTickCount();
            delayed.removeIf(task -> {
                if (task.tick() > now) return false;
                task.action().run();
                return true;
            });
        }
        if (reached.isEmpty()) return;
        reached.forEach((session, marker) -> session.send(new Marker(marker)));
        reached.clear();
    }

    private void perform(CompanionSession session, Consumer<ServerPlayer> action) {
        Object online = session.player();
        if (!(online instanceof ServerPlayer player) || player.hasDisconnected()) return;
        try {
            action.accept(player);
        } catch (Throwable failure) {
            service.logger().log(Level.WARNING, "Bridge action failed for " + player.getScoreboardName(), failure);
        }
    }

    private void request(CompanionSession session, int requestId, Predicate<ServerPlayer> action) {
        platform.runMain(() -> {
            Object online = session.player();
            boolean success = false;
            if (online instanceof ServerPlayer player && !player.hasDisconnected()) {
                try {
                    success = action.test(player);
                } catch (Throwable failure) {
                    service.logger()
                            .log(Level.WARNING, "Bridge request failed for " + player.getScoreboardName(), failure);
                }
            }
            session.send(new Result(requestId, success));
        });
    }

    /** Runs a console command; false when the server has no such command or it threw. */
    private boolean consoleExec(String command) {
        String line = command.startsWith("/") ? command.substring(1) : command;
        String root = line.split(" ", 2)[0];
        var commands = server.getCommands();
        if (commands.getDispatcher().getRoot().getChild(root) == null) return false;
        commands.performPrefixedCommand(server.createCommandSourceStack(), line);
        return true;
    }

    private void validationBlock(CompanionSession session, ValidationBlock block) {
        platform.runMain(() -> {
            Object online = session.player();
            if (!(online instanceof ServerPlayer player) || player.hasDisconnected()) {
                session.send(new Result(block.requestId(), false));
                return;
            }
            BlockState state;
            try {
                state = BlockStateParser.parseForBlock(
                                server.registryAccess().lookupOrThrow(Registries.BLOCK), block.blockState(), false)
                        .blockState();
            } catch (Exception unparsable) {
                service.logger().warning("Unknown validation block state " + block.blockState());
                session.send(new Result(block.requestId(), false));
                return;
            }
            BlockPos pos = new BlockPos(block.x(), block.y(), block.z());
            if (!block.packetOnly()) {
                player.level().setBlock(pos, state, Block.UPDATE_CLIENTS);
                session.send(new Result(block.requestId(), true));
                return;
            }
            player.connection.send(new ClientboundBlockUpdatePacket(pos, state));
            // As the Paper companion: answered two ticks later, once the client has the block.
            delayed.add(
                    new Delayed(server.getTickCount() + 2, () -> session.send(new Result(block.requestId(), true))));
        });
    }

    private static boolean usingMatching(ServerPlayer player, ClearActiveItem clear) {
        if (!player.isUsingItem()) return false;
        InteractionHand expected = switch (clear.hand()) {
            case ClearActiveItem.MAIN_HAND -> InteractionHand.MAIN_HAND;
            case ClearActiveItem.OFF_HAND -> InteractionHand.OFF_HAND;
            default -> null;
        };
        var item = player.getUseItem();
        String key = item.isEmpty()
                ? null
                : BuiltInRegistries.ITEM.getKey(item.getItem()).toString();
        return expected != null
                && player.getUsedItemHand() == expected
                && clear.itemKey().equals(key);
    }

    private static @Nullable GameType gameType(int wire) {
        return switch (wire) {
            case SetGameMode.SURVIVAL -> GameType.SURVIVAL;
            case SetGameMode.CREATIVE -> GameType.CREATIVE;
            case SetGameMode.ADVENTURE -> GameType.ADVENTURE;
            case SetGameMode.SPECTATOR -> GameType.SPECTATOR;
            default -> null;
        };
    }

    private static int wire(GameType type) {
        return switch (type) {
            case SURVIVAL -> SetGameMode.SURVIVAL;
            case CREATIVE -> SetGameMode.CREATIVE;
            case ADVENTURE -> SetGameMode.ADVENTURE;
            case SPECTATOR -> SetGameMode.SPECTATOR;
        };
    }
}
