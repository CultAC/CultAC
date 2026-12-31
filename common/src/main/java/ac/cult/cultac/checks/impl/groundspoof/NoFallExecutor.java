package ac.cult.cultac.checks.impl.groundspoof;

import ac.cult.cultac.checks.BedrockSupported;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CheckInfo;
import ac.cult.cultac.checks.RunsUnheld;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;

@BedrockSupported
@RunsUnheld
public class NoFallExecutor extends Check implements CheckListener {
    public static final CheckInfo INFO = CheckInfo.builder()
            .name("NoFall")
            .stableKey("cult.groundspoof.no_fall")
            .description("Sent an on-ground packet while not colliding with the ground")
            .setback(10)
            .build();

    public NoFallExecutor(CultPlayer cultPlayer) {
        super(cultPlayer, INFO);
    }

    private void handleMovePlayer(PacketReceiveEvent<ServerboundMovePlayer> event, ServerboundMovePlayer packet) {
        boolean forceGroundFalse = event.answersTeleport();
        // The prediction based NoFall check (that runs before us without the packet)
        // has asked us to set the player's onGround status to the ground state the
        // simulation derived, instead of blindly inverting the client's claim.
        //
        // Also flip teleports because vanilla doesn't handle the teleports well.
        Boolean desiredOnGround = player.packetStateData.consumeDesiredOnGround();
        if (desiredOnGround != null && !forceGroundFalse && shouldModifyPackets()) {
            event.replace(packet.withOnGround(desiredOnGround));
        }
        if (forceGroundFalse) {
            if (shouldModifyPackets()) {
                event.replace(packet.withOnGround(false));
            }
        }
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        handleMovePlayer(event, packet);
    }

    /** ServerGamePacketListenerImpl#handleMoveVehicle applies the reported ground to the root and its fall damage. */
    @CultPacketHandler
    public void onMoveVehicle(
            PacketReceiveEvent<ServerboundMoveVehicle> event, CultPlayer player, ServerboundMoveVehicle packet) {
        Boolean desiredOnGround = player.packetStateData.consumeDesiredOnGround();
        if (desiredOnGround != null && packet.hasOnGround() && shouldModifyPackets()) {
            event.replace(
                    new ServerboundMoveVehicle(packet.position(), packet.yaw(), packet.pitch(), desiredOnGround, true));
        }
    }
}
