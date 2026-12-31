package ac.cult.cultac.utils.visibility;

import ac.cult.blocksim.engine.BlockPos;
import ac.cult.blocksim.engine.Direction;
import ac.cult.blocksim.engine.Vec3;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.utils.blockplace.BlockSimulatorWorldView;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.nmsutil.ReachUtils;

/** The block hit CollisionGetter#clipIncludingBorder can return even when the outline ray missed every block. */
final class BorderPick {
    private static final double TABLE_STEP = 360.0 / 65536;
    private final CultPlayer player;
    private final ServerboundUseItemOn packet;
    private final BlockSimulatorWorldView world;
    private final Vec3 eye;
    private final double reach;
    private final double[] movements;

    BorderPick(CultPlayer player, ServerboundUseItemOn packet, double reach, double[] movements) {
        this.player = player;
        this.packet = packet;
        this.reach = reach;
        this.movements = movements;
        var origin = player.pickPosition();
        eye = new Vec3(origin.x, origin.y + player.getEyeHeight(), origin.z);
        world = new BlockSimulatorWorldView(
                player.compensatedWorld,
                player.checkManager.getWorldBorder(),
                ClientBlockActions.binding(player).states());
    }

    boolean matches() {
        // MultiPlayerGameMode#useItemOn checks the block origin before sending. At a fractional minimum
        // the clamped point can be inside the border while its containing block starts outside.
        var pos = packet.blockPosition();
        if (!world.isWithinBorder(new BlockPos(pos.x(), pos.y(), pos.z()))) return false;

        // UseItemOn precedes the pitch report. The border never clamps Y, so invert the full-length ray first.
        // For a shortened or motion-extended ray, either unclamped horizontal component gives the pitch as well.
        var cursor = packet.cursor();
        double down = eye.y() - (pos.y() + cursor.y());
        if (matchesPitch(Math.asin(down / reach))) return true;
        var yaw = ReachUtils.getLook(player, player.headYaw, 0);
        return matchesPitch(Math.atan2(down, (pos.x() + cursor.x() - eye.x()) / yaw.getX()))
                || matchesPitch(Math.atan2(down, (pos.z() + cursor.z() - eye.z()) / yaw.getZ()));
    }

    private boolean matchesPitch(double radians) {
        if (!(Math.abs(radians) <= Math.PI / 2)) return false;
        // Aim at the middle of the Mth sine table cell. Only a forward clip reproducing all three wire floats counts.
        double index = Math.rint(Math.toDegrees(radians) / TABLE_STEP);
        if (!player.trigHandler.roundsMth()) index += Math.copySign(0.5, radians);
        var look = ReachUtils.getLook(player, player.headYaw, (float) Math.clamp(index * TABLE_STEP, -90, 90));
        var direction = new Vec3(look.getX(), look.getY(), look.getZ());
        for (int i = 0; i < movements.length; i += 3) {
            double along = movements[i] * direction.x()
                    + movements[i + 1] * direction.y()
                    + movements[i + 2] * direction.z();
            if (matchesRay(eye.addScaled(direction, reach + Math.max(0, along)))) return true;
        }
        return false;
    }

    private boolean matchesRay(Vec3 end) {
        if (world.borderHit(eye, end) == null) return false;
        var block = player.compensatedWorld.geometry().clipOutline(point(eye), point(end), player, state -> false);
        var original = block == null ? end : block.location();
        var hit = world.borderHit(eye, original);
        if (hit == null || Direction.approximateNearest(original.subtract(eye)).ordinal() != packet.blockFace().ordinal())
            return false;
        double range = player.compensatedEntities.getSelf().getBlockInteractionRange();
        if (!(eye.distanceSquared(hit) < range * range)) return false;
        var pos = packet.blockPosition();
        var cursor = packet.cursor();
        return matchesCoordinate(pos.x(), hit.x(), cursor.x())
                && matchesCoordinate(pos.y(), hit.y(), cursor.y())
                && matchesCoordinate(pos.z(), hit.z(), cursor.z());
    }

    private static boolean matchesCoordinate(int cell, double value, double cursor) {
        return Math.floor(value) == cell && (cell + (double) (float) (value - cell)) - cell == cursor;
    }

    private static ac.cult.cultac.utils.math.Vec3 point(Vec3 v) {
        return new ac.cult.cultac.utils.math.Vec3(v.x(), v.y(), v.z());
    }
}
