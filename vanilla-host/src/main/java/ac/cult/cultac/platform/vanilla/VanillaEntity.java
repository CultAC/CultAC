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
        boolean had = !current().getPassengers().isEmpty();
        VanillaServer.onServerThread(() -> current().ejectPassengers());
        return had;
    }

    @Override
    public CompletableFuture<Boolean> teleportAsync(Location location) {
        var result = new CompletableFuture<Boolean>();
        VanillaServer.onServerThread(() -> {
            Entity target = current();
            ServerLevel level = location.getWorld() instanceof VanillaWorld world
                    ? world.level()
                    : (ServerLevel) target.level();
            result.complete(target.teleportTo(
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

    /** The object to read and act on, which for a player is not always the one that names them. */
    Entity current() {
        return entity;
    }

    @Override
    public boolean isDead() {
        return !current().isAlive();
    }

    @Override
    public PlatformWorld getWorld() {
        return new VanillaWorld((ServerLevel) current().level());
    }

    @Override
    public Location getLocation() {
        Entity at = current();
        var world = new VanillaWorld((ServerLevel) at.level());
        return new Location(world, at.getX(), at.getY(), at.getZ(), at.getYRot(), at.getXRot());
    }

    @Override
    public double distanceSquared(double x, double y, double z) {
        return current().distanceToSqr(x, y, z);
    }
}
