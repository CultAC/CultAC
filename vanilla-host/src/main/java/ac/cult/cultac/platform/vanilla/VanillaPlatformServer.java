package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.CommandOutcome;
import ac.cult.cultac.platform.api.PlatformServer;
import ac.cult.cultac.platform.api.ServerFacts;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.platform.api.sender.Sender;
import ac.cult.cultac.utils.anticheat.LogUtil;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

public class VanillaPlatformServer implements PlatformServer {
    private final VanillaSenderFactory senders;
    private volatile @Nullable ServerFacts cloudFacts;

    public VanillaPlatformServer(VanillaSenderFactory senders) {
        this.senders = senders;
    }

    @Override
    public String getPlatformImplementationString() {
        var server = VanillaServer.get();
        return server.getServerModName() + " " + server.getServerVersion();
    }

    @Override
    public void dispatchCommand(Sender sender, String command) {
        CommandSourceStack source = senders.unwrap(sender);
        VanillaServer.onServerThread(() -> VanillaServer.get().getCommands().performPrefixedCommand(source, command));
    }

    /** On the server thread; an unknown root command is UNKNOWN, and what the command threw fails it. */
    @Override
    public CompletableFuture<CommandOutcome> runCommand(
            Sender sender, String command, @Nullable PlatformPlayer subject) {
        CommandSourceStack source = senders.unwrap(sender);
        var result = new CompletableFuture<CommandOutcome>();
        VanillaServer.onServerThread(() -> {
            try {
                var commands = VanillaServer.get().getCommands();
                String trimmed = command.startsWith("/") ? command.substring(1) : command;
                String root = trimmed.split(" ", 2)[0].toLowerCase(Locale.ROOT);
                boolean known = rootCommands(commands).getRoot().getChild(root) != null;
                commands.performPrefixedCommand(source, command);
                result.complete(CommandOutcome.of(known));
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    @Override
    public Sender getConsoleSender() {
        return senders.console();
    }

    @Override
    public void forwardAlert(String message) {
        // A vanilla server has no proxy alert channel.
    }

    @Override
    public boolean isProxyForwardingEnabled() {
        return false;
    }

    @Override
    public boolean isOnlineMode() {
        return VanillaServer.get().usesAuthentication();
    }

    @Override
    public void applyValidationBlock(PlatformPlayer player, int x, int y, int z, String state, Runnable applied) {
        VanillaServer.onServerThread(() -> {
            try {
                var server = VanillaServer.get();
                var parsed = BlockStateParser.parseForBlock(
                                server.registryAccess().lookupOrThrow(Registries.BLOCK), state, false)
                        .blockState();
                var level = ((ServerPlayer) player.getNative()).level();
                level.setBlock(new BlockPos(x, y, z), parsed, 2);
                applied.run();
            } catch (Exception failure) {
                LogUtil.warn("Cannot apply validation block " + state, failure);
            }
        });
    }

    @Override
    public double getTPS() {
        var server = VanillaServer.get();
        double rate = server.tickRateManager().tickrate();
        long average = server.getAverageTickTimeNanos();
        return average <= 0 ? rate : Math.min(rate, 1_000_000_000.0 / average);
    }

    @Override
    public ServerFacts cloudFacts() {
        ServerFacts facts = cloudFacts;
        if (facts == null) {
            var server = VanillaServer.get();
            var settings = new LinkedHashMap<String, String>();
            settings.put("keepalive-interval-ms", String.valueOf(keepAliveInterval()));
            float rate = server.tickRateManager().tickrate();
            cloudFacts = facts = new ServerFacts(
                    rate > 0 ? Math.round(1_000_000f / rate) : 0, getPlatformImplementationString(), settings);
        }
        return facts;
    }

    private static int keepAliveInterval() {
        try {
            return Class.forName("net.minecraft.server.network.ServerCommonPacketListenerImpl")
                    .getField("LATENCY_CHECK_INTERVAL")
                    .getInt(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unreadable) {
            return 15000;
        }
    }
    /** The root command tree: {@code Commands#getDispatcher} through 26.3, the parse box's dispatcher from 26.4. */
    private static com.mojang.brigadier.CommandDispatcher<?> rootCommands(net.minecraft.commands.Commands commands) {
        try {
            try {
                return (com.mojang.brigadier.CommandDispatcher<?>)
                        commands.getClass().getMethod("getDispatcher").invoke(commands);
            } catch (NoSuchMethodException absent) {
                Object box = commands.getClass().getMethod("parseBox").invoke(commands);
                Class<?> type = box.getClass();
                while (type != null) {
                    try {
                        var field = type.getDeclaredField("dispatcher");
                        field.setAccessible(true);
                        return (com.mojang.brigadier.CommandDispatcher<?>) field.get(box);
                    } catch (NoSuchFieldException inherited) {
                        type = type.getSuperclass();
                    }
                }
                throw new IllegalStateException("No command dispatcher on this server version");
            }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
