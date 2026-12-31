package ac.cult.cultac.checks.impl.movement;

import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.type.CheckListener;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.NativeBlockCollisionHelper;
import java.util.ArrayList;
import java.util.List;

public class SetbackBlocker extends CultProcessor implements CheckListener {
    // LivingEntity.SLEEPING_DIMENSIONS
    private static final double SLEEPING_HALF_WIDTH = 0.2F / 2.0D;

    public SetbackBlocker(CultPlayer playerData) {
        super(playerData);
    }

    private void handleMovePlayer(
            final PacketReceiveEvent<ServerboundMovePlayer> event,
            ServerboundMovePlayer movePacket,
            boolean translatedBedrockMovement) {
        // This is transport integrity, not a check-level setback decision.
        // Real Geyser emits at most one MovePlayer projection for each
        // PlayerAuthInputPacket, followed by ClientTickEnd. Consume that one
        // permit for every projection shape (including Rot/StatusOnly) before
        // any configuration or disabled-player early return can bypass it.
        if (translatedBedrockMovement) {
            var authorization = player.packetStateData.bedrockTranslatedMovement.takePlayer();
            if (authorization == null || player.getSetbackTeleportUtil().blocksBedrockTranslatedMovement()) {
                event.setCancelled(true);
            } else {
                // A frame that acknowledged a teleport projects as the teleport response,
                // which the Java client sends with onGround=false.
                event.setAnswersTeleport(authorization.teleport());
                if (authorization.teleport()) player.packetStateData.teleportedThisClientTick = true;
                // Bedrock authored collision flags, not this Java ground bit. Normalize
                // Geyser's velocity-based projection from the already simulated frame here.
                boolean onGround = !authorization.teleport() && authorization.canonicalGround();
                if (onGround != movePacket.onGround() && !player.isDisabled() && !player.noModifyPacketPermission) {
                    event.replace(movePacket.withOnGround(onGround));
                }
            }
        }

        // Protocol integrity is independent of check/setback configuration.
        // LocalPlayer#tick emits only Rot (and, for a locally authoritative
        // root, MoveVehicle) while mounted on the client's timeline. Before
        // the client processes a server mount, ordinary movement must still
        // reach prediction and packet checks; forwarding is blocked afterward.
        // Packet-handler teleport acknowledgements have already set teleport.
        boolean teleport = event.answersTeleport();
        if (!player.isBedrockMovement()
                && !teleport
                && player.compensatedEntities.vehicles.hasClientPlayerPassengerState()
                && !(movePacket.rotationOnly())) {
            event.setCancelled(true);
        }

        // Java must be checked before setback blocking, as in Grim 3.0.
        // Bedrock's projection has already been predicted by its auth-input path.
        if (player.isBedrockMovement()) {
            blockMovePlayer(event, movePacket, translatedBedrockMovement);
            blockDeadMovePlayer(event);
        } else if (player.packetStateData.localPlayerRemoved || player.localPlayerRemovedThisTick()) {
            // From the tick LocalPlayer#tickDeath removes the player, no aiStep moves it.
            blockDeadMovePlayer(event);
        }
        blockInactiveMovePlayer(event, movePacket);
    }

    private void blockMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event,
            ServerboundMovePlayer movePacket,
            boolean translatedBedrockMovement) {
        if (player.isDisabled()) {
            return;
        } // Let's avoid letting people disable cult with cult.nomodifypackets
        if (!player.shouldEnforceMovementSetbacks()) return;

        boolean teleport = event.answersTeleport();
        ServerboundMovePlayer wrapper = movePacket;
        // The player must obey setbacks
        if (!teleport
                && wrapper.hasPosition()
                && player.getSetbackTeleportUtil().shouldBlockMovement(translatedBedrockMovement)) {
            if (player.getSetbackTeleportUtil().isDebug()) {
                LogUtil.info(player.getName() + " movement has been blocked! : "
                        + player.getSetbackTeleportUtil().getDebugStrings());
            }
            event.setCancelled(true);
        }
    }

    private void blockInactiveMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, ServerboundMovePlayer packet) {
        if (player.isDisabled() || !player.shouldEnforceMovementSetbacks()) return;
        boolean teleport = event.answersTeleport();
        // Invalid sleeping movement must not change the simulation's position anchor.
        if (!teleport && player.isInBed && packet.hasPosition()) {
            Vec3 bedPosition = player.bedPosition;
            if (bedPosition == null
                    || Math.max(Math.abs(packet.x() - bedPosition.x), Math.abs(packet.z() - bedPosition.z)) > 0.5D
                    || packet.y() < restingY(bedPosition)
                    || packet.y() - bedPosition.y >= 0.1D) {
                event.setCancelled(true);
            }
        }
    }

    /**
     * LivingEntity#tick runs aiStep for a dying Java player until LocalPlayer#tickDeath removes it at deathTime 20, so
     * its moves before that tick are predicted first; none of them reaches the server.
     */
    private void blockDeadMovePlayer(PacketReceiveEvent<ServerboundMovePlayer> event) {
        if (player.isDisabled() || !player.shouldEnforceMovementSetbacks()) return;
        if (!event.answersTeleport() && player.compensatedEntities.getSelf().isDead) {
            event.setCancelled(true);
        }
    }

    // LivingEntity#setPosToBed lifts the sleeper above the bed, whose top under the sleeping box it falls onto.
    private double restingY(Vec3 bedPosition) {
        int x = CultMath.floor(bedPosition.x);
        int y = CultMath.floor(bedPosition.y);
        int z = CultMath.floor(bedPosition.z);
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        NativeBlockCollisionHelper.getCollisionBox(
                        player, player.compensatedWorld.getBlockStateIdAt(x, y, z), x, y, z, bedPosition.y)
                .downCast(boxes);
        double top = Double.NEGATIVE_INFINITY;
        for (SimpleCollisionBox box : boxes) {
            if (box.minX < bedPosition.x + SLEEPING_HALF_WIDTH
                    && box.maxX > bedPosition.x - SLEEPING_HALF_WIDTH
                    && box.minZ < bedPosition.z + SLEEPING_HALF_WIDTH
                    && box.maxZ > bedPosition.z - SLEEPING_HALF_WIDTH) {
                top = Math.max(top, box.maxY);
            }
        }
        return top == Double.NEGATIVE_INFINITY ? bedPosition.y : top;
    }

    private void handleMoveVehicle(final PacketReceiveEvent<ServerboundMoveVehicle> event) {
        if (player.isDisabled()) {
            return;
        } // Let's avoid letting people disable cult with cult.nomodifypackets

        boolean teleport = event.answersTeleport();
        Integer serverVehicle = player.compensatedEntities.vehicles.serverPlayerVehicle;
        int ridingVehicle = player.getRidingVehicleId();

        // CheckManagerListener judges the moves of a removed vehicle, then keeps them from the server.
        boolean drivesRemoved = !teleport
                && player.compensatedEntities.vehicles.drivesRemovedVehicle(
                        player.compensatedEntities.playerEntity.getRiding());

        // The client must not move a vehicle unless the server currently has the player mounted.
        if (serverVehicle == null && !drivesRemoved) {
            event.setCancelled(true);
        }

        // If a player is in a different vehicle than what the server is telling them is the right one, ignore it
        // Mojang doesn't handle this scenario when over 50 ms of ping or so... great job mojang
        //
        // This won't patch any bypasses, but it will patch an annoying vanilla bug.
        // The client can send its first vehicle move before Cult's delayed passenger task runs.
        if (serverVehicle != null && ridingVehicle != Integer.MIN_VALUE && serverVehicle != ridingVehicle) {
            event.setCancelled(true);
        }

        // A client can intentionally delay transaction responses while continuing to send
        // movement. Only block this for Cult-owned vehicle setbacks; ordinary server
        // vehicle teleports may be pending while the client keeps moving old state.
        if (!teleport && player.getSetbackTeleportUtil().vehicleTeleports().hasUnacknowledgedSetbackVehicleTeleport()) {
            event.setCancelled(true);
        }

        if (!teleport && player.getSetbackTeleportUtil().shouldBlockVehicleMovement()) {
            event.setCancelled(true);
        }

        // A player is sleeping while in a vehicle
        if (!teleport && player.isInBed) {
            event.setCancelled(true);
        }

        // Player is dead
        if (!teleport && player.compensatedEntities.getSelf().isDead) {
            event.setCancelled(true);
        }
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        handleMovePlayer(event, packet, false);
    }

    /** Runs after Java prediction and packet checks, while teleport classification is still available. */
    public void onJavaMovePlayerAfterChecks(PacketReceiveEvent<ServerboundMovePlayer> event) {
        if (!player.isBedrockMovement()) {
            if (!event.getPacket().rotationOnly()
                    && !event.answersTeleport()
                    && player.compensatedEntities.vehicles.hasPlayerPassengerState()
                    && !player.compensatedEntities.vehicles.hasClientPlayerPassengerState()) {
                event.setCancelled(true);
            }
            blockMovePlayer(event, event.getPacket(), false);
            blockDeadMovePlayer(event);
        }
    }

    /**
     * Applies the shared movement gate to Geyser's Java projection without
     * treating that projection as a second prediction input. The raw auth-input
     * frame must already have been validated before Geyser translated it.
     */
    public void onTranslatedBedrockMove(PacketReceiveEvent<ServerboundMovePlayer> event, ServerboundMovePlayer packet) {
        handleMovePlayer(event, packet, true);
    }

    // ServerPlayerGameMode#handleBlockBreakAction judges a dig from the position the server holds for the player.
    // BedrockBlockBreakActions withholds a Bedrock dig before Geyser translates it.
    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        PlayerAction action = packet.action();
        if ((action == PlayerAction.START_DESTROY_BLOCK || action == PlayerAction.STOP_DESTROY_BLOCK)
                && !player.isBedrockMovement()
                && player.getSetbackTeleportUtil().withholdsClientActions()) {
            event.setCancelled(true);
        }
    }

    // ServerGamePacketListenerImpl#handleInteract judges an interaction from the position the server holds.
    @CultPacketHandler
    public void onInteract(
            PacketReceiveEvent<ServerboundInteract> event, CultPlayer player, ServerboundInteract packet) {
        if (packet.action() == InteractAction.ATTACK || !player.getSetbackTeleportUtil().withholdsClientActions()) {
            return;
        }
        event.setCancelled(true);
        // MultiPlayerGameMode#interact applies the interaction's item result on the client before the server judges it.
        if (!player.isObserveOnly())
            player.blockActionReconciler.rejectInteract(player.getInventory().interactionSlots(packet.hand()));
    }

    @CultPacketHandler
    public void onMoveVehicle(
            PacketReceiveEvent<ServerboundMoveVehicle> event, CultPlayer player, ServerboundMoveVehicle packet) {
        handleMoveVehicle(event);
    }
}
