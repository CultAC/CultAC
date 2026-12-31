package ac.cult.cultac.utils.data;

import ac.cult.cultac.utils.enums.Pose;
import org.jetbrains.annotations.Nullable;

/**
 * The Java client's Entity#isSwimming. Entity#updateSwimming recomputes it in every Entity#baseTick from the local
 * sprint flag, eye and fluid state, so the client swims a round trip before the server's shared flag says so.
 *
 * <ul>
 *   <li>ClientPacketListener#handleSetEntityData overwrites it with the server's shared flag 4 between ticks.
 *   <li>Player#updatePlayerPose reads it at the end of the tick; the server never sends the local player its pose.
 * </ul>
 *
 * Where the engine's fluid, eye or flying state is uncertain the model keeps the client swimming. A Bedrock client
 * holds only the server's flag.
 */
public final class ClientSwimState {
    private boolean swimming;
    private boolean flewLastTick;
    private boolean mayHaveEnded;
    private boolean swumByServer;
    private int ticksOutOfWater;
    private @Nullable Pose poseOutOfSwim;

    /** Entity shared flag 4 from self entity data, applied by its bundled proof. */
    public void onServerFlag(boolean swimming) {
        this.swimming = swimming;
        this.swumByServer = swimming;
    }

    /**
     * A Java client tick's Entity#updateSwimming result, whether that update may have ended the swim instead, and its
     * Abilities#flying when the tick ended.
     */
    public void onClientTick(boolean swimming, boolean mayHaveEnded, boolean flying) {
        this.swimming = swimming;
        this.mayHaveEnded = swimming && mayHaveEnded;
        this.swumByServer = false;
        this.flewLastTick = flying;
        this.poseOutOfSwim = null;
    }

    /** Counts the client's ticks out of the water since it was last in it. */
    public void onWater(boolean dry) {
        ticksOutOfWater = dry ? ticksOutOfWater + 1 : 0;
    }

    /** The client ticks since the player was last in water. */
    public int ticksOutOfWater() {
        return ticksOutOfWater;
    }

    /**
     * The pose the tick's Player#updatePlayerPose left if its swim or, for a player no pose fits since, an earlier one
     * ended, or null when the client certainly holds the tracked pose.
     */
    public void onPoseUpdated(@Nullable Pose outOfSwim) {
        poseOutOfSwim = outOfSwim;
    }

    /** ClientPacketListener#handleRespawn copies the old shared flags only for KEEP_ENTITY_DATA. */
    public void onRespawn(boolean keepEntityData) {
        if (!keepEntityData) swimming = false;
        flewLastTick = false;
        mayHaveEnded = false;
        swumByServer = false;
        poseOutOfSwim = null;
    }

    /** ClientPacketListener#handleLogin creates a fresh LocalPlayer. */
    public void reset() {
        swimming = false;
        flewLastTick = false;
        mayHaveEnded = false;
        swumByServer = false;
        poseOutOfSwim = null;
    }

    /** Entity#isSwimming's shared flag as the client holds it. */
    public boolean swimming() {
        return swimming;
    }

    /**
     * Whether the last client tick's Entity#updateSwimming may have ended the swim {@link #swimming} holds. The
     * client's Player#updatePlayerPose then left the swimming pose in that tick.
     */
    public boolean mayHaveEnded() {
        return mayHaveEnded;
    }

    /**
     * Whether the server's flag set the swim since the client's last tick. Only then does a client whose own tick ended
     * the swim keep it in its next Entity#updateSwimming, which then replaces the flag.
     */
    public boolean swumByServer() {
        return swumByServer;
    }

    /** The pose the client may hold since its last tick in place of the tracked one, or null. */
    public @Nullable Pose poseOutOfSwim() {
        return poseOutOfSwim;
    }

    /** Whether the client flew when its last tick ended, which the next Player#updateSwimming reads. */
    public boolean flewLastTick() {
        return flewLastTick;
    }
}
