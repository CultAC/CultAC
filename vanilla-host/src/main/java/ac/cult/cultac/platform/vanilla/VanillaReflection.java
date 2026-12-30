package ac.cult.cultac.platform.vanilla;

import io.netty.channel.Channel;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.jetbrains.annotations.Nullable;

/** The two private members the boundary reads: a connection's channel and a packet listener's connection. */
final class VanillaReflection {
    private static final Field CHANNEL = field(Connection.class, Channel.class);
    private static final Field LISTENER_CONNECTION = field(ServerCommonPacketListenerImpl.class, Connection.class);

    private VanillaReflection() {}

    static @Nullable Channel channel(Connection connection) {
        try {
            return (Channel) CHANNEL.get(connection);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static @Nullable Connection connection(ServerPlayer player) {
        if (player.connection == null) return null;
        try {
            return (Connection) LISTENER_CONNECTION.get(player.connection);
        } catch (IllegalAccessException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Field field(Class<?> owner, Class<?> type) {
        for (Field candidate : owner.getDeclaredFields()) {
            if (candidate.getType() != type || Modifier.isStatic(candidate.getModifiers())) continue;
            candidate.setAccessible(true);
            return candidate;
        }
        throw new IllegalStateException("No " + type.getSimpleName() + " field in " + owner.getName());
    }
}
