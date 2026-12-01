package ac.cult.cultac.platform.vanilla;

import ac.cult.cultac.platform.api.entity.CultEntity;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.utils.math.Location;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.NotNull;

public class VanillaEntity implements CultEntity {
    private final Entity entity;

    public VanillaEntity(Entity entity) {
        this.entity = Objects.requireNonNull(entity, "entity");
    }

    @Override
    public UUID getUniqueId() {
        return entity.getUUID();
    }

    @Override
    public boolean eject() {
        boolean had = !entity.getPassengers().isEmpty();
        VanillaServer.onServerThread(entity::ejectPassengers);
        return had;
    }

    @Override
    public CompletableFuture<Boolean> teleportAsync(Location location) {
        var result = new CompletableFuture<Boolean>();
        VanillaServer.onServerThread(() -> {
            ServerLevel level = location.getWorld() instanceof VanillaWorld world
                    ? world.level()
                    : (ServerLevel) entity.level();
            result.complete(entity.teleportTo(
                    level,
                    location.getX(),
                    location.getY(),
                    location.getZ(),
                    Set.of(),
                    location.getYaw(),
                    location.getPitch(),
                    true));
        });
        return result;
    }

    @Override
    public @NotNull Entity getNative() {
        return entity;
    }

    @Override
    public boolean isDead() {
        return !entity.isAlive();
    }

    @Override
    public PlatformWorld getWorld() {
        return new VanillaWorld((ServerLevel) entity.level());
    }

    @Override
    public Location getLocation() {
        return new Location(
                getWorld(), entity.getX(), entity.getY(), entity.getZ(), entity.getYRot(), entity.getXRot());
    }

    @Override
    public double distanceSquared(double x, double y, double z) {
        return entity.distanceToSqr(x, y, z);
    }
}
