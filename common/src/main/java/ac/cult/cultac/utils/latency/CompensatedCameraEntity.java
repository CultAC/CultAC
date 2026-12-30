package ac.cult.cultac.utils.latency;

import ac.cult.cultac.checks.Check;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public class CompensatedCameraEntity extends Check {
    private static final int NO_SERVER_CAMERA = Integer.MIN_VALUE;

    private final ArrayDeque<PacketEntity> entities = new ArrayDeque<>(1);
    // The camera the server last sent; NO_SERVER_CAMERA means the player itself.
    private int serverCamera = NO_SERVER_CAMERA;
    // The one possibility while entities holds exactly one, else null; every write to entities ends in refreshOnly.
    private PacketEntity only;
    // Whether only is the player's own entity; refreshed whenever only or the own entity changes.
    private boolean onlySelf;
    // Whether a move of the client's shows that it handled the camera's return, whose ping it has not answered.
    private boolean returnShown;

    public CompensatedCameraEntity(CultPlayer player) {
        super(player);
        reset();
    }

    public void onSetCamera(int camera) {
        serverCamera = camera;
        Runnable followDisplay = player.compensatedEntities.displays.follow(camera);
        player.sendTransaction();

        player.latencyUtils.addRealTimeTaskNow(() -> {
            if (followDisplay != null) followDisplay.run();
            PacketEntity entity = player.compensatedEntities.getEntity(camera);
            if (entity != null) {
                entities.add(entity);
                refreshOnly();
            }
            if (entity != player.compensatedEntities.getSelf()) returnShown = false;
        });

        player.latencyUtils.addRealTimeTaskNext(() -> {
            while (entities.size() > 1) {
                entities.poll();
            }

            if (entities.isEmpty()) {
                entities.add(player.compensatedEntities.getSelf());
            }
            refreshOnly();
        });
    }

    public boolean isSelf() {
        if (only != null) return onlySelf;
        PacketEntity self = player.compensatedEntities.getSelf();
        for (PacketEntity entity : entities) {
            if (entity != self) {
                return false;
            }
        }

        return true;
    }

    /**
     * LocalPlayer#sendPosition ran, which sends only while LocalPlayer#isControlledCamera: where the client held another
     * camera and its return is on the way, it has handled that return.
     */
    public void onOwnCameraMove() {
        PacketEntity self = player.compensatedEntities.getSelf();
        // A camera the client may still have to handle leaves the own one ahead of it.
        boolean returnSent = serverCamera == player.entityID || serverCamera == NO_SERVER_CAMERA;
        if (returnSent && !entities.isEmpty() && entities.peekFirst() != self) returnShown = true;
    }

    /** Whether another entity may be the camera, so that LocalPlayer#sendPosition sends nothing for a tick's travel. */
    public boolean mayLeaveTicksUnreported() {
        return !returnShown && !isSelf();
    }

    public boolean isServerCamera(int entityId) {
        return entityId == serverCamera;
    }

    public List<PacketEntity> getPossibilities() {
        return new ArrayList<>(entities);
    }

    /** The server sent a login or respawn: ClientPacketListener#handleLogin and #handleRespawn reset the camera. */
    public void localPlayerSent() {
        serverCamera = NO_SERVER_CAMERA;
    }

    /** The client handled a login or respawn; a camera sent after it is still the server's camera. */
    public void reset() {
        entities.clear();
        entities.add(player.compensatedEntities.getSelf());
        returnShown = false;
        refreshOnly();
    }

    /** CompensatedEntities replaced the player's own entity. */
    public void selfReplaced() {
        refreshOnly();
    }

    private void refreshOnly() {
        only = entities.size() == 1 ? entities.peekFirst() : null;
        onlySelf = only != null && only == player.compensatedEntities.getSelf();
    }
}
