package ac.cult.cultac.utils.anticheat.update;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.collisions.HitboxData;
import ac.cult.cultac.utils.collisions.datatypes.CollisionBox;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;

public final class BlockBreak {
    public final BlockPos position;
    public final Direction face;
    public final int faceId;
    public final PlayerAction action;
    public final int sequence;
    public final int block;
    /** The position the client claimed before this action; Minecraft#pick casts the action's ray from its eye. */
    public final Vec3 clientPosition;
    /** The eye heights Minecraft#pick may have cast this action from, read when the client sent it. */
    public final List<Double> eyeHeights;

    private final CultPlayer player;

    @Getter
    private boolean cancelled;

    public BlockBreak(
            CultPlayer player,
            BlockPos position,
            Direction face,
            int faceId,
            PlayerAction action,
            int sequence,
            int block) {
        this.player = player;
        this.position = position;
        this.face = face;
        this.faceId = faceId;
        this.action = action;
        this.sequence = sequence;
        this.block = block;
        this.clientPosition = player.packetStateData.clientSidePosition;
        this.eyeHeights = player.getPossibleEyeHeights();
    }

    public void cancel() {
        this.cancelled = true;
    }

    /** The boxes of the block's outline; none for a block without one. */
    public List<SimpleCollisionBox> getBoxes() {
        CollisionBox placedOn =
                HitboxData.getBlockHitbox(player, block, position.getX(), position.getY(), position.getZ());

        List<SimpleCollisionBox> boxes = new ArrayList<>();
        placedOn.downCast(boxes);
        return boxes;
    }

    /** The part {@code boxes} share: each side is the one an eye has to be beyond to see any face of that side. */
    public SimpleCollisionBox getCombinedBox(List<SimpleCollisionBox> boxes) {
        SimpleCollisionBox combined = new SimpleCollisionBox(position.getX(), position.getY(), position.getZ());
        for (SimpleCollisionBox box : boxes) {
            double minX = Math.max(box.minX, combined.minX);
            double minY = Math.max(box.minY, combined.minY);
            double minZ = Math.max(box.minZ, combined.minZ);
            double maxX = Math.min(box.maxX, combined.maxX);
            double maxY = Math.min(box.maxY, combined.maxY);
            double maxZ = Math.min(box.maxZ, combined.maxZ);
            combined = new SimpleCollisionBox(minX, minY, minZ, maxX, maxY, maxZ);
        }

        return combined;
    }
}
