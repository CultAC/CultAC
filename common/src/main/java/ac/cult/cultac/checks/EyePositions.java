package ac.cult.cultac.checks;

import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.Vec3;
import java.util.List;

public final class EyePositions {
    private EyePositions() {}

    public static SimpleCollisionBox box(CultPlayer player, List<Double> eyeHeights) {
        return box(new Vec3(player.x, player.y, player.z), eyeHeights);
    }

    public static SimpleCollisionBox box(Vec3 at, List<Double> eyeHeights) {
        double minEyeHeight = Double.MAX_VALUE;
        double maxEyeHeight = Double.MIN_VALUE;
        for (double height : eyeHeights) {
            minEyeHeight = Math.min(minEyeHeight, height);
            maxEyeHeight = Math.max(maxEyeHeight, height);
        }

        return new SimpleCollisionBox(at.x, at.y + minEyeHeight, at.z, at.x, at.y + maxEyeHeight, at.z);
    }
}
