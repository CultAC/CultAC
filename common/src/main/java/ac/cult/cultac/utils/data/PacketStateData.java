package ac.cult.cultac.utils.data;

import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.utils.math.Vec3;
import org.jetbrains.annotations.Nullable;

// This is to keep all the packet data out of the main player class
// Helps clean up the player class and makes devs aware they are sync'd to the netty thread
public class PacketStateData {
    // A completed server configuration installs a new Java PLAY listener/player.
    public boolean javaLocalPlayerPresent;
    public boolean packetPlayerOnGround = false;
    /** The last move's Entity#horizontalCollision, false for clients before 1.21.2, which do not send it. */
    public boolean packetPlayerHorizontalCollision = false;
    // A packet of this client tick answered a teleport.
    public boolean teleportedThisClientTick = false;
    // Minecraft#tick sends ServerboundClientTickEndPacket after LocalPlayer#tick, proving whether movement happened.
    public boolean receivedMovementThisClientTick = false;
    // The use_item_on packets of this client tick.
    public int useItemOnsThisClientTick;
    // The use_item packets of this client tick.
    public int useItemsThisClientTick;
    // A flight stop LocalPlayer#aiStep may have sent after travel on landing; that tick still travelled flying.
    public boolean flyingStopAfterTravel = false;
    // A flight start LocalPlayer#aiStep sent this client tick, ahead of its player_input and move.
    public boolean flyingStartBeforeTravel = false;
    // A flight stop this client tick's player_abilities sent.
    public boolean flightStopThisClientTick = false;
    // LocalPlayer#updateAutoJump can have set autoJumpTime for the next client tick.
    public boolean autoJumpPossible = false;
    // The jump key of the last client tick LocalPlayer#aiStep ran.
    public boolean lastTickJump = false;
    // The shift key of the last client tick LocalPlayer#aiStep ran, which its crouching check reads before input.tick.
    public boolean lastTickShift = false;
    // Bit t: Player#jumpTriggerTime can be t at the next LocalPlayer#aiStep flight toggle check.
    public int jumpTriggerTimes = 1;
    // Entity#isSwimming can be true from the last client tick's baseTick on; the server's entity data overwrites it.
    public boolean swimmingPossible = false;
    // Entity#wasEyeInWater at the next client tick's baseTick: the eye fluid at the last client tick's start.
    public boolean eyeInWaterBeforeTick = false;
    // Geyser forwards each auth frame before its movement. A horse move
    // precedes the rider's rotation; tick-end closes frames without movement.
    public final BedrockTranslatedMovementGate bedrockTranslatedMovement = new BedrockTranslatedMovementGate();
    // Geyser sent AcceptTeleportation; its teleport PosRot is the next MovePlayer.
    public boolean bedrockServerResponse;
    private Boolean desiredOnGround;
    // ClientPacketListener#hasClientLoaded: cleared by login and respawn, set with ServerboundPlayerLoadedPacket.
    // LocalPlayer#tick only runs while it is set. A connection attached mid-session starts loaded.
    public boolean playerLoadedIntoLevel = true;
    // The newest LocalPlayer's LevelLoadTracker left WaitingForServer: the client handled LEVEL_CHUNKS_LOAD_START.
    public boolean levelChunksLoadStarted = false;
    // acceptedClientTick when the client handled that LEVEL_CHUNKS_LOAD_START.
    public int levelChunksLoadStartTick;
    // A tick end of a client tick that ran LocalPlayer#tick came since the last login or respawn. Java attacks before
    // it are cancelled: ServerGamePacketListenerImpl#hasClientLoaded drops them on vanilla.
    public boolean localPlayerTickedSinceSpawn = true;
    // LocalPlayer#deathTime, which LocalPlayer#tickDeath advances each tick the player is dead; deathTime 20 removes
    // the player, and ClientLevel#tickEntities skips it until login or respawn creates a new one.
    public int localPlayerDeathTime;
    public boolean localPlayerRemoved;
    public int lastSlotSelected;
    // The server's selected hotbar slot: the last it sent, or took from a set_carried_item.
    public int serverSelectedSlot;
    // Block state MultiPlayerGameMode#startDestroyBlock reads for the last START_DESTROY_BLOCK, before its predicted break.
    public int startDestroyBlockState;
    // MultiPlayerGameMode#startDestroyBlock sent ABORT_DESTROY_BLOCK for the dig it replaces, whose destroyProgress its
    // START still reads; Minecraft#handleKeybinds sends no START after stopDestroyBlock's ABORT in the same tick.
    public boolean digAbortedThisClientTick;
    // Packet-ordered mirror of LocalPlayer's active item state.  Checks must not
    // read Bukkit's server-thread active item because the attack/use ordering is
    // decided on the Netty packet stream.
    public Hand itemInUseHand = Hand.MAIN_HAND;
    private int slowedByUsingItemSlot = Integer.MIN_VALUE;
    public KnownInput knownInput = KnownInput.DEFAULT;
    // A respawned LocalPlayer's kept lastSentInput holds shift, which its KeyboardInput reads at the first aiStep.
    public boolean respawnShiftPending;
    public int riptideLevel = 0;
    public int riptideAlternativeLevel = 0;
    public boolean riptideReleaseCertain = false;
    public int acceptedClientTick = 0;
    public int riptideUseStartClientTick = Integer.MIN_VALUE;
    // The last use_item of the tracked hand, which starts no use while the client still holds one.
    public int riptideLastUseClientTick = Integer.MIN_VALUE;
    public Hand riptideUseHand = null;
    public int riptideUseSlot;
    public int riptideSelectClientTick = Integer.MIN_VALUE;
    public int riptideSlotBeforeSelect;
    public int riptideFirstSelectSlot;
    public float serverTickRate = 20.0F;
    public boolean serverTicksFrozen = false;
    public int serverFrozenTickStepsRemaining = 0;
    // LocalPlayer#tick sends changed raw input before the mounted Rot/MoveVehicle pair.
    public boolean clientMovementInputKnown = false;
    public Vec3 clientMovementInput = new Vec3(0, 0, 0);
    public Vec3 clientSidePosition = new Vec3(0, 0, 0);
    // LocalPlayer#xLast: the position of the client's last tick movement packet, unknown until one arrives.
    public Vec3 lastSentTickPosition = null;
    public final SentPositionCache sentPositionCache = new SentPositionCache();
    // The rotation of the client's last tick movement packet that carried one, NaN while unknown. A new LocalPlayer
    // starts LocalPlayer#yRotLast and xRotLast at zero.
    public float lastSentTickYaw = Float.NaN;
    public float lastSentTickPitch = Float.NaN;
    /** The ping after the last LOGIN sent: until the client answers it, it may still tick in the level before. */
    public int loginProof;
    // LocalPlayer#yRotLast and xRotLast, written only by sendPosition: the rotation of the last tick movement packet
    // that carried one outside passenger Rot, NaN while unknown.
    public float lastSendPositionYaw = Float.NaN;
    public float lastSendPositionPitch = Float.NaN;
    // LocalPlayer#lastOnGround, written only by sendPosition: false for a new LocalPlayer.
    public boolean lastSendPositionOnGround = false;
    // LocalPlayer#tick emits passenger Rot immediately before MoveVehicle; packet-handler echoes send MoveVehicle
    // alone.
    private boolean awaitingVehicleMoveAfterPassengerRotation = false;
    private boolean mountedPassengerRotationSeenThisClientTick = false;
    private boolean vehicleMovementFromClientTick = false;
    public boolean vehicleMovedThisClientTick = false;
    // A MoveVehicle this client tick came from LocalPlayer#tick, checked or not.
    public boolean clientTickVehicleMoveThisClientTick = false;
    // The root took this client tick's Entity#commonTick interpolation step.
    public boolean rootInterpolatedThisClientTick = false;
    public boolean carriedItemChangedThisClientTick = false;
    public boolean carriedItemClaimedThisClientTick = false;
    // A player_input, player_command or player_abilities LocalPlayer#tick sent this client tick.
    public boolean localPlayerTickInputOrCommandThisClientTick = false;
    // ClientPacketListener#handleSetHeldSlot leaves MultiPlayerGameMode#carriedIndex, so the next tick sends this
    // slot back; -1 when no echo is due.
    public int heldSlotEcho = -1;
    // The last set_held_slot before the next tick applied while a screen was open, so it fixed that tick's slot.
    public boolean heldSlotSetWithScreenOpen = false;
    public boolean vehicleMovementStartOnGround = false;
    // Original-client-reported ground, excluding fields synthesized by protocol translation.
    public boolean vehicleMovementOnGroundPresent = true;
    /** The onGround of this client tick's vehicle move, if that move was withheld and reports one. */
    @Nullable
    public Boolean withheldVehicleGround;

    // Transaction observed at the last tick-end packet; used to prove tick-boundary state ordering.
    public int lastClientTickEndTransaction = Integer.MIN_VALUE;
    // Transaction observed at the last tick-end of a Java client tick whose LocalPlayer#tick or Entity#rideTick ran.
    public int lastDeltaConsumedTickEndTransaction = Integer.MIN_VALUE;

    /** LocalPlayer#tick sent its player_input, a player_command, player_abilities or its movement this client tick. */
    public boolean localPlayerTickSentThisClientTick() {
        return receivedMovementThisClientTick || localPlayerTickInputOrCommandThisClientTick;
    }

    public boolean isVehicleMovementFromClientTick() {
        return vehicleMovementFromClientTick;
    }

    public void stageDesiredOnGround(boolean onGround) {
        desiredOnGround = onGround;
    }

    public Boolean consumeDesiredOnGround() {
        Boolean onGround = desiredOnGround;
        desiredOnGround = null;
        return onGround;
    }

    public void clearDesiredOnGround() {
        desiredOnGround = null;
    }

    public boolean hasPassengerRotationThisClientTick() {
        return mountedPassengerRotationSeenThisClientTick;
    }

    public boolean isAwaitingVehicleMoveAfterPassengerRotation() {
        return awaitingVehicleMoveAfterPassengerRotation;
    }

    public void markPassengerRotation() {
        mountedPassengerRotationSeenThisClientTick = true;
        awaitingVehicleMoveAfterPassengerRotation = true;
    }

    /** {@code checkedClientTick}: LocalPlayer#tick moved a root this client controls, and prediction checks it. */
    public void markVehicleMove(boolean checkedClientTick) {
        vehicleMovedThisClientTick = true;
        vehicleMovementFromClientTick = checkedClientTick;
        awaitingVehicleMoveAfterPassengerRotation = false;
    }

    /**
     * A packet the client's main thread sent between a mounted Rot and the next MoveVehicle shows LocalPlayer#sendChanges
     * did not send them together.
     */
    public void breakPassengerRotationPair() {
        if (awaitingVehicleMoveAfterPassengerRotation) clearPendingVehicleMoveAfterPassengerRotation();
    }

    public void clearPendingVehicleMoveAfterPassengerRotation() {
        awaitingVehicleMoveAfterPassengerRotation = false;
        vehicleMovementFromClientTick = false;
    }

    public void clearMountedMovementTickState() {
        awaitingVehicleMoveAfterPassengerRotation = false;
        mountedPassengerRotationSeenThisClientTick = false;
        vehicleMovementFromClientTick = false;
    }

    // For future checks
    public float lastHealth, lastSaturation;
    public int lastFood;

    // Client-visible login/game-event option used by the death/respawn state machine.
    public boolean showsDeathScreen = true;

    public boolean lastServerTransWasValid = false;

    public void setSlowedByUsingItem(boolean slowedByUsingItem) {
        slowedByUsingItemSlot = slowedByUsingItem ? lastSlotSelected : Integer.MIN_VALUE;
    }

    public boolean isSlowedByUsingItem() {
        return slowedByUsingItemSlot != Integer.MIN_VALUE;
    }

    public int getSlowedByUsingItemSlot() {
        return slowedByUsingItemSlot;
    }
}
