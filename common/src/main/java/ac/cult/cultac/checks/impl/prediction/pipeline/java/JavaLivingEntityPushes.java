package ac.cult.cultac.checks.impl.prediction.pipeline.java;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPlayer;
import ac.cult.cultac.utils.data.packetentity.PacketEntityPolarBear;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;

/** ClientLevel#getPushableEntities selects only LocalPlayer; the remote entity's tick calls player.push(pusher). */
public final class JavaLivingEntityPushes {
    private JavaLivingEntityPushes() {}

    /**
     * Whether a push in this tick moves the player. Entity#push also skips a player with noPhysics, which an entity
     * ticking {@code before} the player reads as the last Player#tick assigned it.
     */
    public static boolean playerPushable(
            CultPlayer player, SimulationContext context, Vec3 position, boolean gliding, boolean before) {
        return !player.isDead()
                && player.gamemode != GameMode.SPECTATOR
                && !(before && player.packetStateData.localPlayerNoPhysics)
                && !context.getEntities().selfCertainlyCarriesPassenger()
                && !Collisions.onClimbable(player, position.x, position.y, position.z, gliding);
    }

    /**
     * A living pusher's LivingEntity#doPush calls player.push(pusher), and LivingEntity#push(Entity) returns while
     * the player isSleeping. AbstractBoat#tick calls boat.push(player) instead, so a boat still pushes a sleeper.
     */
    public static boolean pushedByLiving(CultPlayer player) {
        return !player.isInBed;
    }

    public static boolean ticksPush(PacketEntity entity) {
        // Bat and Parrot do not push players; ArmorStand pushes only rideable minecarts. Dragon's aiStep
        // implements its own server-side wing knockback rather than LivingEntity#pushEntities.
        return entity.isLivingEntity()
                && entity.type != EntityTypeIds.BAT
                && entity.type != EntityTypeIds.PARROT
                && entity.type != EntityTypeIds.ARMOR_STAND
                && entity.type != EntityTypeIds.ENDER_DRAGON;
    }

    /**
     * Whether Entity#push skips {@code entity} as the pusher for its noPhysics. A spectating remote player has it, and
     * Vex#tick sets it around super.tick(), whose LivingEntity#aiStep#pushEntities is the only call where a Vex
     * pushes the player, so a Vex never pushes it.
     */
    public static boolean noPhysics(CultPlayer player, PacketEntity entity) {
        if (entity.type == EntityTypeIds.VEX) return true;
        if (!(entity instanceof PacketEntityPlayer remote)) return false;
        if (!remote.actionPresent) return true;
        var info = remote.cachedInfo != null
                ? remote.cachedInfo
                : remote.profile == null ? null : player.compensatedEntities.clientPlayerModes.get(remote.profile);
        return info != null && info.mode() == GameMode.SPECTATOR;
    }

    /** Avatar pose metadata sizes its actual box; position snapshots themselves retain the type dimensions. */
    public static SimpleCollisionBox physicalBox(CultPlayer player, PacketEntity entity, SimpleCollisionBox position) {
        if (entity.isAvatar()) return avatarBox(entity, position, new SimpleCollisionBox());
        return pushBox(player, entity, entity.toBoundingBox(player, position.copy()));
    }

    /**
     * {@link #physicalBox} as LivingEntity#pushEntities reads it: aiStep runs before the tick's refreshDirtyAttributes,
     * so an entity whose scale attribute resized its box this client tick still pushed with the box before it.
     */
    public static SimpleCollisionBox pushingBox(CultPlayer player, PacketEntity entity, SimpleCollisionBox position) {
        return pushingBox(player, entity, position, new SimpleCollisionBox());
    }

    private static SimpleCollisionBox pushingBox(
            CultPlayer player, PacketEntity entity, SimpleCollisionBox position, SimpleCollisionBox out) {
        float scale = entity.scaleBeforeTickRefresh(player);
        if (scale != scale) {
            if (entity.isAvatar()) return avatarBox(entity, position, out, entity.scale);
            out.set(position);
            // A position read behind the entity's tick has the size that tick's end gives it.
            if (entity.hasDirtyScale()) entity.positionBoxBeforeTickRefresh(player, out);
            return pushBox(player, entity, entity.toBoundingBox(player, out));
        }
        if (entity.isAvatar()) return avatarBox(entity, position, out, scale);
        SimpleCollisionBox before = entity.positionBoxBeforeTickRefresh(player, out.set(position));
        return pushBox(player, entity, entity.toBoundingBox(player, before));
    }

    private static SimpleCollisionBox pushBox(CultPlayer player, PacketEntity entity, SimpleCollisionBox box) {
        return entity instanceof PacketEntityPolarBear bear ? bear.toPushBox(player, box) : box;
    }

    /**
     * Whether the {@link #physicalBox} of one of {@code entity}'s movement candidates intersects {@code playerBox}.
     * Without one, every {@link #impulses} entry is zero. Reads the candidates by index into {@code candidate} and
     * {@code physical}, so it allocates nothing. Only for entities whose candidate list is their indexed candidates,
     * which excludes shulkers.
     */
    static boolean anyCandidateIntersects(
            CultPlayer player,
            PacketEntity entity,
            SimpleCollisionBox playerBox,
            SimpleCollisionBox candidate,
            SimpleCollisionBox physical) {
        for (int i = 0, count = entity.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
            entity.possibleMovementCollisionBoxCandidate(i, candidate);
            if (intersects(pushingBox(player, entity, candidate, physical), playerBox)) return true;
        }
        return false;
    }

    private static SimpleCollisionBox avatarBox(
            PacketEntity entity, SimpleCollisionBox position, SimpleCollisionBox out) {
        return avatarBox(entity, position, out, entity.scale);
    }

    private static SimpleCollisionBox avatarBox(
            PacketEntity entity, SimpleCollisionBox position, SimpleCollisionBox out, float scale) {
        double x = (position.minX + position.maxX) * 0.5D;
        double z = (position.minZ + position.maxZ) * 0.5D;
        return GetBoundingBox.getBoundingBoxFromPosAndSize(
                out,
                x,
                position.minY,
                z,
                PacketEntity.avatarWidth(entity.actionPose, scale),
                PacketEntity.avatarHeight(entity.actionPose, scale));
    }

    /** The impulse a pusher whose physical box is {@code box} gives the player at {@code position}, or zero. */
    public static Vec3 push(SimpleCollisionBox box, SimpleCollisionBox playerBox, Vec3 position) {
        return intersects(box, playerBox) ? impulse(box, position) : Vec3.ZERO;
    }

    public static boolean intersects(SimpleCollisionBox box, SimpleCollisionBox other) {
        return box.minX < other.maxX
                && box.maxX > other.minX
                && box.minY < other.maxY
                && box.maxY > other.minY
                && box.minZ < other.maxZ
                && box.maxZ > other.minZ;
    }

    /** Entity#push's operations, including its float 0.01 and 0.05 constants and their order. */
    public static Vec3 impulse(SimpleCollisionBox pusher, Vec3 position) {
        return impulse(
                new Vec3((pusher.minX + pusher.maxX) * 0.5D, pusher.minY, (pusher.minZ + pusher.maxZ) * 0.5D),
                position);
    }

    public static Vec3 impulse(Vec3 pusher, Vec3 position) {
        double x = pusher.x - position.x;
        double z = pusher.z - position.z;
        double max = Math.max(Math.abs(x), Math.abs(z));
        if (max < 0.01F) return Vec3.ZERO;
        double root = Math.sqrt(max);
        x /= root;
        z /= root;
        double scale = Math.min(1.0D / root, 1.0D);
        x *= scale;
        z *= scale;
        x *= 0.05F;
        z *= 0.05F;
        return new Vec3(-x, 0.0D, -z);
    }
}
