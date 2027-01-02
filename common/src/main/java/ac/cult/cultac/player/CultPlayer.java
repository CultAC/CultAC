package ac.cult.cultac.player;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.CultAPI;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.impl.aim.processor.AimProcessor;
import ac.cult.cultac.checks.impl.combat.FairReach;
import ac.cult.cultac.checks.impl.combat.KeepSprint;
import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.checks.impl.movement.GhostBlockMitigator;
import ac.cult.cultac.checks.impl.movement.timer.ItemUseBurst;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.VehicleTimer;
import ac.cult.cultac.checks.impl.packetorder.PacketOrderProcessor;
import ac.cult.cultac.checks.impl.ping.TransactionOrder;
import ac.cult.cultac.checks.impl.prediction.checks.ItemUseDesync;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.impl.prediction.runner.ExplosionHandler;
import ac.cult.cultac.checks.impl.prediction.runner.KnockbackHandler;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.UnknownCollisionProvider;
import ac.cult.cultac.checks.verdict.FlagArbiter;
import ac.cult.cultac.events.packets.PacketEntityReplication;
import ac.cult.cultac.manager.LastInstanceManager;
import ac.cult.cultac.manager.PunishmentManager;
import ac.cult.cultac.manager.player.ActionManager;
import ac.cult.cultac.manager.player.CheckManager;
import ac.cult.cultac.manager.player.PluginChannelManager;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.manager.player.features.FeatureManagerImpl;
import ac.cult.cultac.manager.player.handlers.NoOpResyncHandler;
import ac.cult.cultac.network.CultConnection;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.LobbyMode;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.protocol.util.viaversion.ViaVersionUtil;
import ac.cult.cultac.network.routing.NetSettings;
import ac.cult.cultac.network.routing.NetworkModule;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.protocol.ConnectionLifecycle;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketBundlePolicy;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.MessageUtil;
import ac.cult.cultac.utils.anticheat.NettyScheduler;
import ac.cult.cultac.utils.blockplace.ClientFluidShapes;
import ac.cult.cultac.utils.blockplace.LookPlaceRecheck;
import ac.cult.cultac.utils.blockplace.UseSwing;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.BoatData;
import ac.cult.cultac.utils.data.ClientAttackStrength;
import ac.cult.cultac.utils.data.ClientBundleDrops;
import ac.cult.cultac.utils.data.ClientCombatAttributes;
import ac.cult.cultac.utils.data.ClientCrystalOptimizer;
import ac.cult.cultac.utils.data.ClientItemUseState;
import ac.cult.cultac.utils.data.ClientSideCrystals;
import ac.cult.cultac.utils.data.ClientSideProjectiles;
import ac.cult.cultac.utils.data.ClientSprintState;
import ac.cult.cultac.utils.data.ClientSwimState;
import ac.cult.cultac.utils.data.LocalPortalProcess;
import ac.cult.cultac.utils.data.PacketStateData;
import ac.cult.cultac.utils.data.RidingJumpCharge;
import ac.cult.cultac.utils.data.ServerSwingEcho;
import ac.cult.cultac.utils.data.VehicleData;
import ac.cult.cultac.utils.data.packetentity.HorseMountLook;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHappyGhast;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.latency.ClientInterpolationOptIn;
import ac.cult.cultac.utils.latency.CompensatedCameraEntity;
import ac.cult.cultac.utils.latency.CompensatedEntities;
import ac.cult.cultac.utils.latency.CompensatedFireworks;
import ac.cult.cultac.utils.latency.CompensatedInventory;
import ac.cult.cultac.utils.latency.CompensatedWorld;
import ac.cult.cultac.utils.latency.KeepAliveProcessor;
import ac.cult.cultac.utils.latency.LatencyUtils;
import ac.cult.cultac.utils.latency.UndeclaredLinearInterpolation;
import ac.cult.cultac.utils.math.CultMath;
import ac.cult.cultac.utils.math.TrigHandler;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.BoatRiderYaw;
import ac.cult.cultac.utils.nmsutil.Collisions;
import ac.cult.cultac.utils.nmsutil.EntityTypeUtil;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import ac.cult.cultac.utils.visibility.VisibilityDebug;
import ac.grim.grimac.api.AbstractCheck;
import ac.grim.grimac.api.GrimUser;
import ac.grim.grimac.api.PacketWorld;
import ac.grim.grimac.api.config.ConfigManager;
import ac.grim.grimac.api.event.events.GrimTransactionSendEvent;
import ac.grim.grimac.api.handler.ResyncHandler;
import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.connection.UserConnection;
import com.viaversion.viaversion.api.protocol.packet.PacketTracker;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import lombok.Getter;
import lombok.Setter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.checkerframework.checker.nullness.qual.MonotonicNonNull;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

// Everything in this class should be sync'd to the anticheat thread.
// Put variables sync'd to the Netty thread in PacketStateData
// Variables that need lag compensation should have their own class
// Soon there will be a generic class for lag compensation
public class CultPlayer implements GrimUser {
    private static final class TransactionChannels {
        private static final GrimTransactionSendEvent.Channel SEND =
                CultAPI.INSTANCE.getEventBus().get(GrimTransactionSendEvent.class);
    }

    /** A transaction and the ping that carries it; a {@code null} packet shares a ping already written. */
    public record TrackedTransaction(
            int transaction, @Nullable CultWrite packet, int kind) {
        public TrackedTransaction(int transaction, @Nullable CultWrite packet) {
            this(transaction, packet, 0);
        }

        public int id() {
            return ((ClientboundPing) packet.packet()).id();
        }
    }

    @lombok.Getter
    @lombok.RequiredArgsConstructor
    @lombok.experimental.Accessors(fluent = true)
    private static class SentTransaction extends PendingTransactions.Link {
        private final int transaction;
        private final int id;
        private final long sentAt;
    }

    // Only Bedrock entries carry native receipt state and callbacks.
    public static final class BedrockTransaction extends SentTransaction {
        private boolean acknowledged;
        private java.util.List<Runnable> acknowledgements;

        private BedrockTransaction(int transaction, int id) {
            super(transaction, id, System.nanoTime());
        }
    }

    public final @NotNull User user;
    public final @NotNull UUID playerUUID;
    public final long timeJoined;
    /**
     * The name this player is shown under in place of their account: the one their backend gives them, else the one
     * the server listed them under on their own client; null while there is none.
     */
    public volatile @Nullable String shownName;
    /** The profile name the server listed this player under on their own client; null while it lists none. */
    public volatile @Nullable String listedProfile;
    /** The profile name this player's backend gives them, when it is not their account; null while there is none. */
    public volatile @Nullable String backendName;

    private final Object naming = new Object();
    public @NotNull MovementPlatform movementPlatform = MovementPlatform.JAVA;
    public @Nullable BedrockPlayerState bedrockState;
    public long lastJoinedWorld;

    public int entityID;
    public @MonotonicNonNull PlatformPlayer platformPlayer;
    // Start transaction handling stuff
    // Determining player ping
    // The difference between keepalive and transactions is that keepalive is async while transactions are sync
    /** Written pings once a native boundary exists; until then {@link #writtenPings} holds them, and this is null. */
    private PendingTransactions<SentTransaction> transactionsSent;

    private final WrittenPings writtenPings = new WrittenPings();
    /** The entries of {@link #transactionsSent} by id; it never holds one id twice. */
    private final Int2ObjectOpenHashMap<SentTransaction> transactionsSentById = new Int2ObjectOpenHashMap<>();

    private final Int2ObjectOpenHashMap<@NotNull TrackedTransaction> transactionsPendingSend =
            new Int2ObjectOpenHashMap<>(4);
    /** Ping ids a client cannot predict from the ones it has answered. */
    private final SecureRandom wireIds = wireIdSource();

    private final WireIds wireIdBlock = new WireIds();
    private final IntSupplier nextWireWord = () -> wireIdBlock.next(wireIds);
    /** Backend pings in flight, whose ids a CultAC ping must not take or the backend's pong is swallowed. */
    private final ForeignPings foreignPings = new ForeignPings();
    /** Set once the connection has taken over this player's ping ids; it writes no ping after that. */
    private volatile boolean pingsRetired;

    public final @NotNull AtomicInteger lastTransactionSent = new AtomicInteger(0);
    public final @NotNull AtomicInteger lastTransactionReceived = new AtomicInteger(0);
    private final AtomicLong impulseSequence = new AtomicLong();
    /** Whether transactions record their provenance; the rings below are null until it first turns on. */
    private boolean recordProvenance;
    /** The wire ids of the last {@link #RECENT_WIRE_IDS} transactions, by transaction. */
    private int[] recentWireIds;
    /** The transaction each slot holds, so a stale slot is never read as a newer one. */
    private int[] recentTransactions;
    /** The kind of each of those pings, a {@code PING_} value; 0 for an empty slot. */
    private byte[] recentKinds;
    /** The server tick of each end-of-tick ping; 0 for the others. */
    private int[] recentTicks;
    // End transaction handling stuff
    // Manager like classes
    public @NotNull CheckManager checkManager;
    public @NotNull ActionManager actionManager;
    public final @NotNull PunishmentManager punishmentManager;

    @Getter
    private final @NotNull FeatureManagerImpl featureManager = new FeatureManagerImpl(this);
    // The resync handler defaults to a no-op until the packet-sending implementation is
    // available on this platform's networking stack.
    @Getter
    @Setter
    private @NotNull ResyncHandler resyncHandler = NoOpResyncHandler.INSTANCE;
    // Read on the packet thread, installed from the proxy bridge's event loop.
    @Getter
    @Setter
    private volatile @Nullable FlagArbiter flagArbiter;
    // End manager like classes
    public int riptideSpinAttackTicks;
    /** Whether the client is certainly in a riptide spin attack. */
    public boolean riptideSpinCertain;
    /**
     * Whether this LocalPlayer's autoSpinAttackDmg is positive: only Player#startAutoSpinAttack sets it, to 8, and
     * nothing clears it client-side.
     */
    public boolean riptideSpinDamage;

    private @MonotonicNonNull PacketTracker packetTracker;
    public final @NotNull PacketOrderProcessor packetOrderProcessor = new PacketOrderProcessor(this);
    // Debug stimulus: drops interactions so the resync paths can be exercised.
    public final ac.cult.cultac.utils.latency.InteractionPause interactionPause =
            new ac.cult.cultac.utils.latency.InteractionPause(this);
    public final ac.cult.cultac.utils.latency.BlockActionReconciler blockActionReconciler =
            new ac.cult.cultac.utils.latency.BlockActionReconciler(this);
    public final LookPlaceRecheck lookPlaceRecheck = new LookPlaceRecheck(this);
    public final ClientFluidShapes clientFluidShapes = new ClientFluidShapes(this);
    public final UseSwing useSwing = new UseSwing(this);
    public long rawTransactionPing = 0;
    public long lastTransSent = 0;

    public final long connectedAt = System.nanoTime();

    @Getter
    private long playerClockAtLeast = System.nanoTime();
    /**
     * The last poll before the first ping or during a protocol switch. A client attached in configuration
     * gets no ping until play traffic starts one, so the timeout runs from no earlier than this.
     */
    private volatile long pingsHeldAt = playerClockAtLeast;
    /** When the last Java movement or client tick end arrived, System#nanoTime; 0 before the first. */
    public volatile long lastClientTickArrivedAt;

    public int powderSnowFrozenTicks = 0;
    public double x;
    public double y;
    public double z;
    public double lastX;
    public double lastY;
    public double lastZ;
    // Mojang uses xRot for pitch and yRot for yaw
    public float xRot;
    public float yRot;
    // The client does not tell us last tick's rotation, so we must assume the worst case
    public float lastTickXRot;
    public float lastTickYRot;
    // LocalPlayer's yHeadRot: Player#aiStep copies the yaw, a boat's positionRider adds deltaRotation before
    // clampRotation clamps only the yaw, and ClientPacketListener#handleSetEntityPassengersPacket sets a boat's yaw on
    // a first mount.
    public float headYaw;
    // The head yaw a boat's clampRotation left unclamped this tick, NaN when the head may only follow the yaw.
    public float unclampedHeadYaw = Float.NaN;
    // The head yaws from headArcFrom through headArcLength degrees further that the head may hold instead, NaN when
    // none: those a boat's clampRotation may have pulled the yaw back from after an unseen mouse turn.
    public float headArcFrom = Float.NaN;
    public float headArcLength;
    // The boat yaw at the last tick end or first mount, which the next mouse turn's clampRotation bounds against.
    public float boatYawBeforeTurn = Float.NaN;
    // The yaw the client held before this tick's rotation packet.
    public float yawBeforeLook;
    // The yaw a first boat mount set before the client's next rotation packet, NaN when none did.
    public float mountYaw = Float.NaN;
    // The turns the server gave the client outside a teleport: a look_at and a mount.
    public int serverTurns;
    public final HorseMountLook horseMountLook = new HorseMountLook();
    public final ClientTickOrder clientTickOrder = new ClientTickOrder();
    public boolean onGround;
    public boolean lastOnGround;
    public boolean isSneaking;
    // The shift key of the last player_input the server received, from a server player that starts with it up
    public boolean forwardedShift;
    // The client's last START/STOP_SPRINTING (LocalPlayer#wasSprinting)
    public boolean isSprinting;
    // LocalPlayer#aiStep cleared the sprint flag of a passenger without a STOP_SPRINTING; the next tick that reaches
    // LocalPlayer#sendIsSprintingIfNeeded ends it.
    public boolean sprintClearedAsPassenger;
    public final ClientSprintState sprintState = new ClientSprintState();
    public final ClientInterpolationOptIn interpolationOptIn = new ClientInterpolationOptIn();
    public final UndeclaredLinearInterpolation undeclaredInterpolation = new UndeclaredLinearInterpolation();
    public final ClientSwimState swimState = new ClientSwimState();
    public final ClientAttackStrength attackStrength = new ClientAttackStrength();
    public final ClientCombatAttributes combatAttributes = new ClientCombatAttributes();
    public final ClientCrystalOptimizer crystalOptimizer = new ClientCrystalOptimizer();
    public final ClientSideCrystals clientSideCrystals = new ClientSideCrystals();
    public final ClientSideProjectiles clientSideProjectiles = new ClientSideProjectiles();
    public final ServerSwingEcho serverSwingEcho = new ServerSwingEcho();
    public final VisibilityDebug visibilityDebug = new VisibilityDebug(this);
    public boolean isFlying;
    public boolean canFly;
    /** The ping ahead of the packet that last took {@link #canFly} away. */
    private int flightRevokedAt = -1;
    public boolean canInstabuild;
    public boolean isInvulnerable;
    public boolean isGliding;
    public boolean isRiptidePose = false;
    public @NotNull SimpleCollisionBox boundingBox;
    public @NotNull Pose pose = Pose.STANDING;
    /** The scale of the current bounding box; vanilla resizes the box only in Entity#refreshDimensions. */
    public float dimensionScale = 1.0F;
    /**
     * The scale Entity#refreshDimensions last sized the client's eye at: at each pose refresh and at the end of each
     * LivingEntity#tick the client runs, whether or not the engine predicted that tick.
     */
    public float pickScale = 1.0F;

    public boolean isInBed = false;
    public final ac.cult.cultac.utils.latency.CompensatedOpenWindow openWindow;
    public boolean hasInventoryOpen = false;
    public long lastOpenedInventory;
    public int food = 20;
    public float flySpeed;
    public final ClientItemUseState clientItemUse = new ClientItemUseState();
    public final ClientBundleDrops bundleDrops = new ClientBundleDrops();
    public final ItemUseBurst itemUseBurst;
    public @NotNull BoatData boatData = new BoatData();
    // You cannot initialize everything here for some reason
    public final @NotNull LastInstanceManager lastInstanceManager;
    public final @NotNull CompensatedFireworks compensatedFireworks;
    public @NotNull CompensatedWorld compensatedWorld;
    public @NotNull CompensatedEntities compensatedEntities;
    // Constructed after compensatedEntities; CompensatedCameraEntity seeds itself from the self entity.
    public final @NotNull CompensatedCameraEntity cameraEntity;
    public @NotNull LatencyUtils latencyUtils;
    public final @NotNull KeepAliveProcessor keepAliveProcessor;
    public final @NotNull NettyScheduler nettyScheduler;
    public @NotNull TrigHandler trigHandler;
    public @NotNull PacketStateData packetStateData;
    public ClientComponentRegistries registryState;
    public final @NotNull KnockbackHandler knockbackHandler;
    public final @NotNull ExplosionHandler explosionHandler;
    public final @NotNull KeepSprint keepSprint;
    public final @NotNull PluginChannelManager pluginChannelManager;
    /** The Lunar Client mods the player's server last reported through Apollo; null before any report. */
    public volatile ac.cult.cultac.bridge.protocol.BridgeMessage.@Nullable ClientMods clientMods;

    public final @NotNull PacketEntityReplication packetEntityReplication;
    private final @NotNull GhostBlockMitigator ghostBlockMitigator;
    private final @NotNull ItemUseDesync itemUseDesync;

    public GhostBlockMitigator getGhostBlockMitigator() {
        return ghostBlockMitigator;
    }

    public ItemUseDesync getItemUseDesync() {
        return itemUseDesync;
    }

    public long lastRotated;
    public final @NotNull VehicleData vehicleData = new VehicleData();
    public final RidingJumpCharge ridingJumpCharge = new RidingJumpCharge();
    public boolean serverOpenedInventoryThisTick;
    // Whether this tick's movement intersected a nether portal block (see MultiActionsD)
    public boolean intersectedWithNetherPortal;
    public final LocalPortalProcess localPortalProcess = new LocalPortalProcess();

    public int minPlayerAttackSlow = 0;
    public int maxPlayerAttackSlow = 0;
    // Certain dampings from attacks after this tick's travel, which the next travel carries.
    public int attackSlowsAfterTravel = 0;
    // An attack since the last travel that would have damped X/Z had the client been sprinting without reporting it.
    public boolean unreportedSprintHit = false;
    // A prediction committed since the last tick end packet, accepted or not.
    public boolean travelPredictedThisClientTick = false;
    public @MonotonicNonNull GameMode gamemode;
    /** The mode of the last packet the server sent, which the client only adopts once it acknowledges that packet. */
    public @MonotonicNonNull GameMode serverGamemode;

    public @MonotonicNonNull String dimension;
    public @Nullable String world;
    public @Nullable Vec3 bedPosition;
    public long lastBlockPlaceUseItem = 0;
    public int totalFlyingPacketsSent;
    public final @NotNull AtomicInteger cancelledPackets = new AtomicInteger(0);
    private boolean loggedPacketSpam;
    /**
     * Client tick ends received while an {@link #observer} is set, counted before any handler runs, so a skipped handler
     * cannot shift the count.
     */
    public final @NotNull AtomicLong clientTickEnds = new AtomicLong();

    public final @NotNull ClientTickEndTimeout clientTickEndTimeout = new ClientTickEndTimeout(this);
    /** Follows this player's engine events; null while nothing does. */
    public volatile @Nullable PlayerObserver observer;

    public boolean isDead() {
        return compensatedEntities.getSelf().isDead;
    }

    public boolean isBedrockMovement() {
        return movementPlatform == MovementPlatform.BEDROCK;
    }

    /** The client handled the server's acknowledgement of every block prediction up to {@code sequence}. */
    public void crystalPlacementsAnswered(int sequence) {
        // A Java client's acceptedClientTick advances only on CLIENT_TICK_END, which clients send from 1.21.2.
        boolean ticksCounted = !isBedrockMovement() && getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
        clientSideCrystals.serverAnswered(sequence, packetStateData.acceptedClientTick, ticksCounted);
    }

    /** Whether every client tick ends with CLIENT_TICK_END, so the engine sees each pose the client acts from. */
    public boolean knowsActingPose() {
        return !isBedrockMovement() && getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2);
    }

    /**
     * The scale of the eye a pick sent now reads. LivingEntity#tick refreshes the client's dimensions at its end, so a
     * client whose ticks end with CLIENT_TICK_END picks at the scale its last tick installed.
     */
    public float pickEyeScale() {
        return knowsActingPose() ? pickScale : getScale();
    }

    /** Entity#isShiftKeyDown of the server's player, which ServerPlayerGameMode#useItemOn reads as secondary use. */
    public boolean isServerShiftKeyDown() {
        return isBedrockMovement() ? isSneaking : forwardedShift;
    }

    /**
     * LocalPlayer#tick runs only once ClientPacketListener#hasClientLoaded, which 1.21.4 introduced, and not after
     * LocalPlayer#tickDeath removed the player.
     */
    public boolean localPlayerTicks() {
        return !isBedrockMovement()
                && !packetStateData.localPlayerRemoved
                && (packetStateData.playerLoadedIntoLevel || getClientVersion().isOlderThan(ClientVersion.V_1_21_4));
    }

    /**
     * Whether the client may hold a look no packet reported. Until ClientPacketListener#hasClientLoaded,
     * LocalPlayer#sendChanges sends nothing, while MouseHandler#turnPlayer turns the player whenever no screen holds
     * the mouse: a server packet that replaced the LevelLoadingScreen lets the player close it and turn. A client
     * whose LevelLoadTracker passed its timeout has sent player_loaded before the dig of that tick.
     */
    public boolean lookUnreported() {
        return !isBedrockMovement()
                && getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && !packetStateData.playerLoadedIntoLevel
                && !openWindow.levelLoadingScreenShown()
                && !(packetStateData.levelChunksLoadStarted
                        && packetStateData.acceptedClientTick - packetStateData.levelChunksLoadStartTick
                                >= LEVEL_LOAD_TIMEOUT_TICKS);
    }

    /**
     * ClientPacketListener#handleGameEvent moves a LevelLoadTracker in WaitingForServer to WaitingForPlayerChunk, whose
     * timeoutAfter is at most 30 s away; a tracker past WaitingForServer ignores it.
     */
    public void levelChunksLoadStarted() {
        if (packetStateData.levelChunksLoadStarted || packetStateData.playerLoadedIntoLevel) return;
        packetStateData.levelChunksLoadStarted = true;
        packetStateData.levelChunksLoadStartTick = packetStateData.acceptedClientTick;
    }

    /** LocalPlayer#tickDeath reaches deathTime 20 in this client tick, whose LivingEntity#tick then skips aiStep. */
    public boolean localPlayerRemovedThisTick() {
        return localPlayerTicks()
                && packetStateData.localPlayerDeathTime == 19
                && !compensatedEntities.getSelf().actionAlive;
    }

    /**
     * Advances LocalPlayer#deathTime for a client tick that ran LocalPlayer#tick, from the health its packets left;
     * ServerboundClientTickEndPacket marks every client tick from 1.21.2.
     */
    public void tickLocalPlayerDeath() {
        if (compensatedEntities.getSelf().actionAlive || getClientVersion().isOlderThan(ClientVersion.V_1_21_2)) return;
        if (++packetStateData.localPlayerDeathTime == 20) packetStateData.localPlayerRemoved = true;
    }

    /** A client tick the model counts ended: a Java tick end, or a Bedrock auth-input frame. */
    public void endCountedClientTick() {
        packetStateData.acceptedClientTick++;
        packetStateData.lastClientTickEndTransaction = lastTransactionReceived.get();
        packetStateData.carriedItemChangedThisClientTick = false;
        packetStateData.carriedItemClaimedThisClientTick = false;
        serverOpenedInventoryThisTick = false;
    }

    public boolean shouldEnforceMovementSetbacks() {
        return movementPlatform == MovementPlatform.JAVA
                || (bedrockState != null && bedrockState.shouldEnforceSetbacks());
    }

    /** A login or respawn replaced the LocalPlayer, which has not ticked yet. */
    public void onLocalPlayerCreated(int portalCooldown) {
        localPortalProcess.onLocalPlayerCreated(portalCooldown);
        openWindow.onLocalPlayerCreated();
        packetStateData.localPlayerTickedSinceSpawn = false;
        packetStateData.levelChunksLoadStarted = false;
        packetStateData.localPlayerDeathTime = 0;
        packetStateData.localPlayerRemoved = false;
        packetStateData.lastSentTickYaw = 0;
        packetStateData.lastSentTickPitch = 0;
        packetStateData.lastSendPositionYaw = 0;
        packetStateData.lastSendPositionPitch = 0;
        packetStateData.lastSendPositionOnGround = false;
        headArcFrom = Float.NaN;
        unclampedHeadYaw = Float.NaN;
        boatYawBeforeTurn = Float.NaN;
        ridingJumpCharge.forget();
    }

    /**
     * Entity#absSnapRotationTo's look, its last-tick look with it, replacing a boat mount's yaw. Entity#setYRot and
     * Entity#setXRot keep a rotation that is not finite out.
     */
    public void snapLook(float yaw, float pitch) {
        if (Float.isFinite(yaw)) {
            xRot = yaw;
            lastTickXRot = yaw;
            mountYaw = Float.NaN;
        }
        if (Float.isFinite(pitch)) {
            yRot = pitch;
            lastTickYRot = pitch;
        }
    }

    /**
     * The head yaw a client tick ends with: the yaw it sends, or, in a boat whose clampRotation pulled the yaw back,
     * the yaw Player#aiStep copied plus the boat's deltaRotation, from the last yaw when no mouse turn came between, or
     * from within 105 degrees of the boat yaw the mouse turn's clampRotation bounded it to.
     */
    public void tickHeadYaw() {
        float before = yawBeforeLook;
        yawBeforeLook = xRot;
        // Player#aiStep runs in LocalPlayer#tick.
        if (!localPlayerTicks() || localPlayerRemovedThisTick()) return;
        float boatYawBefore = boatYawBeforeTurn;
        headYaw = xRot;
        unclampedHeadYaw = Float.NaN;
        headArcFrom = Float.NaN;
        boatYawBeforeTurn = Float.NaN;
        PacketEntity self = compensatedEntities.getSelf();
        PacketEntity boat = self.getRiding();
        if (boat == null || !boat.isBoat()) return;
        float boatYaw = boatData.clientYaw(boat);
        boatYawBeforeTurn = boatYaw;
        float turn = boatTurn(boat);
        float yaw = before + turn;
        if (Math.abs(CultMath.wrapDegrees(yaw - boatYaw)) > 105.0F && clampToBoat(yaw, boatYaw) == xRot) {
            unclampedHeadYaw = yaw;
        }
        if (Float.isNaN(boatYawBefore)) return;
        // The head lies more than 105 degrees to the sent yaw's side of the boat, and within 105 of the turned
        // reference, the boat yaw the mouse turn clamped against advanced by deltaRotation.
        float side = CultMath.wrapDegrees(xRot - boatYaw) > 0 ? 1.0F : -1.0F;
        float reference = side * CultMath.wrapDegrees(boatYawBefore + turn - boatYaw);
        float near;
        float far;
        if (reference >= 0) {
            near = 105.0F;
            far = Math.min(180.0F, reference + 105.0F);
        } else if (reference <= -75.0F) {
            near = Math.max(105.0F, reference + 255.0F);
            far = 180.0F;
        } else {
            return;
        }
        if (far <= near) return;
        float edge = xRot + side * (far - 105.0F);
        if (clampToBoat(edge, boatYaw) != xRot) return;
        headArcFrom = xRot + (side > 0 ? near - 105.0F : 105.0F - far);
        headArcLength = far - near;
    }

    /**
     * The yaw a client tick that began at {@code before} sends without a mouse turn: AbstractBoat#positionRider turns a
     * rider by the deltaRotation of the boat it drives, and clampRotation holds the yaw within 105 degrees of the boat.
     * Only valid once the tick's vehicle move is processed, which the client sends after the rider's Rot.
     */
    public float yawWithoutLook(float before) {
        PacketEntity boat = compensatedEntities.getSelf().getRiding();
        if (boat == null || !boat.isBoat()) return before;
        return clampToBoat(before + boatTurn(boat), boatData.clientYaw(boat));
    }

    /**
     * The yaw a client before 26.3 holds once Entity#rideTick ends, read at its tick end: AbstractBoat#positionRider
     * turns the rider from the yaw its Rot sent by the boat's deltaRotation, and clampRotation holds it within 105
     * degrees of the boat. A boat the player does not drive keeps the deltaRotation the player's last controlled tick
     * of it left, as AbstractBoat#tick only changes deltaRotation on the instance that controls it. NaN when the boat
     * the player drives reports a yaw that is not its turn.
     */
    public float yawAfterRideTick() {
        PacketEntity boat = compensatedEntities.getSelf().getRiding();
        if (boat == null || !boat.isBoat()) return xRot;
        if (!boatYawFollowsTurn()) return Float.NaN;
        float turn = drivesBoat(boat) ? boatData.deltaRotation : boatData.deltaRotationOf(boat);
        return clampToBoat(xRot + turn, boatData.clientYaw(boat));
    }

    /**
     * Whether a boat the player drives reports the yaw AbstractBoat#controlBoat gives it: the last tick's yaw turned by
     * deltaRotation. The client states that yaw in its vehicle move, so a yaw that differs says nothing about the turn
     * it gave the rider.
     */
    public boolean boatYawFollowsTurn() {
        PacketEntity boat = compensatedEntities.getSelf().getRiding();
        if (boat == null || !boat.isBoat() || !drivesBoat(boat)) return true;
        return boatData.clientYaw(boat) == boatYawBeforeTurn + boatData.deltaRotation;
    }

    // AbstractBoat#deltaRotation only turns a boat its controlling passenger drives.
    private float boatTurn(PacketEntity boat) {
        return drivesBoat(boat) ? boatData.deltaRotation : 0;
    }

    private boolean drivesBoat(PacketEntity boat) {
        return !boat.passengers.isEmpty() && boat.passengers.get(0) == compensatedEntities.getSelf();
    }

    // AbstractBoat#clampRotation's yaw for a player passenger, in its float operations, which need not return an
    // unclamped yaw unchanged.
    private static float clampToBoat(float yaw, float boatYaw) {
        return BoatRiderYaw.clampRotation(yaw, boatYaw);
    }

    public void onPacketCancel() {
        if (!serverChecksOff()) countInvalidPacket();
    }

    /**
     * Withholds a crash or exploit packet and counts it as invalid. It stays withheld where the server's checks are
     * off, which forwards every packet another handler cancels.
     */
    public void withholdHarmful(PacketReceiveEvent<?> event) {
        if (serverChecksOff()) event.cancelFinally();
        else event.setCancelled(true);
        countInvalidPacket();
    }

    private void countInvalidPacket() {
        if (spamThreshold != -1 && cancelledPackets.incrementAndGet() > spamThreshold) {
            if (isSetToObserve()) {
                if (!loggedPacketSpam) {
                    loggedPacketSpam = true;
                    LogUtil.info("Not disconnecting " + getName() + " for spamming invalid packets in observe-only");
                }
                cancelledPackets.set(0);
                return;
            }
            LogUtil.info("Disconnecting " + getName()
                    + " for spamming invalid packets, packets cancelled within a second " + cancelledPackets);
            disconnect(MessageUtil.miniMessage(MessageUtil.replacePlaceholders(
                    this, CultAPI.INSTANCE.getConfigManager().getDisconnectClosed())));
            cancelledPackets.set(0);
        }
    }

    // Support for test servers that want to be able to disable cult
    @Setter
    private boolean disabled = false;

    public boolean isDisabled() {
        // An unresolved level comes only from server-supplied registry data; its empty model would false flag.
        return disabled || (compensatedWorld != null && compensatedWorld.isLevelUnresolved());
    }

    @Getter
    @Setter
    private boolean experimentalChecks;

    @Getter
    @Setter
    private boolean exemptElytra;

    @Getter
    @Setter
    private boolean forceStuckSpeed = true;

    @Getter
    @Setter
    private boolean forceSlowMovement = true;

    private static final String DISABLED_PERMISSION = "cult.disabled";
    private static final int RECENT_WIRE_IDS = 128;
    // Client ticks after LEVEL_CHUNKS_LOAD_START by which LevelLoadTracker's 30 s timeout has passed: a client tick
    // takes at least 50 ms (Minecraft#getTickTargetMillis, DeltaTracker.Timer#advanceGameTime).
    private static final int LEVEL_LOAD_TIMEOUT_TICKS = 30_000 / 50 + 1;
    /** The kinds of ping CultAC writes: at the end of a server tick, after and before a packet it proves. */
    public static final int PING_END_OF_TICK = 1;

    public static final int PING_TRAILING = 2;
    public static final int PING_LEADING = 3;

    public void updateDisabled() {
        if (platformPlayer == null) return;
        boolean current = platformPlayer.hasPermission(DISABLED_PERMISSION, false);
        if (current != disabled) {
            disabled = current;
        }
    }

    public CultPlayer(@NotNull User user) {
        this(user, MovementPlatform.JAVA, null);
    }

    public CultPlayer(
            @NotNull User user, @NotNull MovementPlatform movementPlatform, @Nullable BedrockPlayerState bedrockState) {
        this.user = Objects.requireNonNull(user, "user");
        this.playerUUID = Objects.requireNonNull(user.getUUID(), "uuid");
        this.movementPlatform = movementPlatform;
        this.bedrockState = bedrockState;
        this.platformPlayer = user.getPlayer();
        this.timeJoined = System.currentTimeMillis();
        onReload();

        this.openWindow = new ac.cult.cultac.utils.latency.CompensatedOpenWindow(this);
        this.nettyScheduler = new NettyScheduler(this);
        this.packetEntityReplication = new PacketEntityReplication(this);
        this.ghostBlockMitigator = new GhostBlockMitigator(this);
        this.itemUseDesync = new ItemUseDesync(this);
        this.itemUseBurst = new ItemUseBurst(this);
        this.knockbackHandler = new KnockbackHandler(this);
        this.explosionHandler = new ExplosionHandler(this);
        this.keepSprint = new KeepSprint(this);
        this.actionManager = new ActionManager(this);
        this.pluginChannelManager = new PluginChannelManager(this);
        this.keepAliveProcessor = new KeepAliveProcessor(this);

        this.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(this, x, y, z);

        this.compensatedFireworks = new CompensatedFireworks(this); // Must be before checkmanager

        this.lastInstanceManager = new LastInstanceManager(this);
        this.checkManager = new CheckManager(this);
        this.punishmentManager = new PunishmentManager(this);

        this.compensatedWorld = new CompensatedWorld(this);
        this.compensatedEntities = new CompensatedEntities(this);
        this.cameraEntity = new CompensatedCameraEntity(this);
        this.latencyUtils = new LatencyUtils(this);
        this.trigHandler = new TrigHandler(this);

        this.packetStateData = new PacketStateData();
        if (platformPlayer != null && user.getCultConnection().platform() != null) {
            var binding = user.getCultConnection().platform().playerBinding();
            if (binding != null && binding.isCurrent()) binding.initialize(this);
        }
        // reload last: pulls config, per-check permissions, and the punishment manager
        reload();
    }

    public void onRemove() {
        punishmentManager.release();
        Runnable cleanup = () -> user.getCultConnection().runInModel(() -> {
            nettyScheduler.removeScheduler();
            compensatedWorld.clearChunks();
            FairReach fairReach = checkManager.getListener(FairReach.class);
            if (fairReach != null) {
                fairReach.onPlayerQuit();
            }
        });
        // Disposal runs after packet admission has sealed during plugin shutdown.
        // It must keep owner confinement without submitting another packet task.
        var owner = user.getPacketExecutor();
        if (owner.inEventLoop() || owner.isTerminated()) cleanup.run();
        else {
            try {
                owner.execute(cleanup);
            } catch (java.util.concurrent.RejectedExecutionException rejected) {
                owner.terminationFuture().addListener(ignored -> cleanup.run());
            }
        }
    }

    private long lastCheckedFlying = 0;

    // Players can get 0 ping by repeatedly sending invalid transaction packets, but that will only hurt them
    // The design is allowing players to miss transaction packets, which shouldn't be possible
    // But if some error made a client miss a packet, then it won't hurt them too bad.
    // Also it forces players to take knockback
    public synchronized boolean addTransactionResponse(int id) {
        SentTransaction answered = null;
        int sequence = -1;
        if (transactionsSent == null) {
            sequence = writtenPings.sequence(id);
            if (sequence < 0) return false;
        } else {
            answered = transactionsSentById.get(id);
            if (answered == null) {
                return false;
            }
        }

        // A skipped transaction is only suspicious with a valid keep alive baseline;
        // switching servers can legitimately drop transaction responses.
        if (!isBedrockMovement()
                && keepAliveProcessor.lastKeepAlivePing > 0
                && (answered == null ? sequence != writtenPings.headSequence() : transactionsSent.peek() != answered)) {
            // Count how many unacknowledged transactions this response jumps past. Each is acknowledged below.
            int skipped = 0;
            String detail = null;
            if (answered == null) {
                skipped = writtenPings.before(sequence);
                if (skipped > 0)
                    detail = SkippedPings.describe(writtenPings, sequence, user.getCultConnection(), System.nanoTime());
            } else
                for (SentTransaction pending : transactionsSent) {
                    if (pending == answered) break;
                    skipped++;
                }
            checkManager.getCheck(TransactionOrder.class).skipped(skipped, detail);
        }

        boolean acknowledged =
                transactionsSent == null ? acknowledgeWrittenThrough(id) : acknowledgeThrough(id) != null;
        if (!isBedrockMovement() && getSetbackTeleportUtil().javaTeleports().hasWithheldJavaTeleport()) {
            withheld("answered a ping sent after a teleport it did not answer");
        }

        // ViaVersion rate-limits inbound packets; our own transactions don't count
        if (packetTracker != null) {
            packetTracker.setIntervalPackets(packetTracker.getIntervalPackets() - 1);
        }

        pruneStalePistonStateWhenIdle();

        // A transaction response marks a new tick boundary for latency-compensated tasks
        latencyUtils.handleNettySyncTransaction(lastTransactionReceived.get());
        compensatedEntities.pongAnswered(playerClockAtLeast, System.nanoTime());
        return acknowledged;
    }

    /** As {@link #acknowledgeThrough}, over {@link #writtenPings}; whether ping {@code id} was among them. */
    private boolean acknowledgeWrittenThrough(int id) {
        int current;
        do {
            if (transactionsSent != null) return acknowledgeThrough(id) != null;
            if (writtenPings.isEmpty()) return false;
            current = writtenPings.headId();
            int transaction = writtenPings.headTransaction();
            long sentAt = writtenPings.headSentAt();
            writtenPings.removeHead();
            lastTransactionReceived.set(transaction);
            rawTransactionPing = System.nanoTime() - sentAt;
            playerClockAtLeast = sentAt;
            if (usesModernJavaItemUse()) itemUseBurst.acknowledge(transaction);
        } while (current != id);
        return true;
    }

    private SentTransaction acknowledgeThrough(int id) {
        SentTransaction current;
        do {
            current = transactionsSent.poll();
            if (current == null) {
                return null;
            }
            transactionsSentById.remove(current.id());
            lastTransactionReceived.set(current.transaction());
            rawTransactionPing = System.nanoTime() - current.sentAt();
            playerClockAtLeast = current.sentAt();
            if (usesModernJavaItemUse()) itemUseBurst.acknowledge(current.transaction());
            if (current instanceof BedrockTransaction bedrock) {
                // Drain ordinary compensation before callbacks on this exact wire boundary.
                latencyUtils.handleNettySyncTransaction(current.transaction());
                bedrock.acknowledged = true;
                var tasks = bedrock.acknowledgements;
                bedrock.acknowledgements = null;
                if (tasks != null) tasks.forEach(latencyUtils::runQueuedTask);
            }
        } while (current.id() != id);
        return current;
    }

    private void pruneStalePistonStateWhenIdle() {
        long now = System.currentTimeMillis();
        // When flying packets stop for 2s, the cleanup they normally trigger never runs
        if (now - lastCheckedFlying <= 2000 || now - actionManager.lastFlyingPacketTime <= 2000) {
            return;
        }
        lastCheckedFlying = now;
        compensatedWorld.removeInvalidPistonLikeStuff(lastTransactionReceived.get());
    }

    public float getMaxUpStep() {
        PacketEntity riding = compensatedEntities.getSelf().getRiding();
        if (riding == null) {
            Double stepHeight = compensatedEntities.getSelf().stepHeightAttribute;
            return stepHeight == null ? 0.6f : stepHeight.floatValue();
        }

        // Entity#maxUpStep: a boat is not a LivingEntity.
        if (EntityTypeUtil.isBoat(riding.type)) {
            return 0f;
        }

        // LivingEntity#maxUpStep: the vehicle's STEP_HEIGHT, at least 1.0 while a player controls it, which it does
        // for any vehicle the player moves. A step_height update below 1.0 therefore cannot lower it.
        if (riding.stepHeightAttribute != null) {
            return Math.max(riding.stepHeightAttribute.floatValue(), 1.0f);
        }

        // No controllable vehicle's type default exceeds 1.0; the camel family carries its 1.5 as the attribute.
        return 1.0f;
    }

    public void sendTransaction() {
        sendTransaction(false);
    }

    public void sendTransaction(boolean async) {
        sendTransaction(async, PING_LEADING, 0);
    }

    /** A ping written after the packets it proves, outside their group; its transaction, or -1 when none is sent. */
    public int sendTrailingTransaction() {
        return sendTransaction(false, PING_TRAILING, 0);
    }

    /** Ends server tick {@code serverTick}, after the tick's packets; see {@link #endServerTick}. */
    public void sendEndOfTickTransaction(int serverTick) {
        endServerTick(PING_END_OF_TICK, serverTick);
    }

    /** Ends an estimated server tick, which has no tick number; see {@link #endServerTick}. */
    public void sendEndOfTickTransaction() {
        endServerTick(PING_LEADING, 0);
    }

    /**
     * Proves the tick's packets at their outbound position. ClientPacketListener#handleBundlePacket handles a whole
     * bundle in one task and handlePing answers inside it, so when every packet written since the last CultAC ping
     * shares its bundle, that ping proves the tick the way a ping after them would; the tick then ends on it and
     * writes none. Geyser hands a Bedrock client no bundle, so any packet after the ping, such as a movement wave,
     * needs the tick's own ping.
     */
    private void endServerTick(int kind, int serverTick) {
        if (kind == PING_LEADING && serverTick == 0) {
            CultConnection connection = user.getCultConnection();
            if (connection.isCoalescingBackendFlush()) {
                if (!connection.isPreparingWrites() && connection.currentProvingPing() > 0) {
                    // Ensure endBackendBurstComplete still flushes the open bundle if the host skips readCompleted.
                    connection.markBackendFlushDeferred();
                    return;
                }
                connection.executeAfterWritesDeferredFlush(endEstimatedServerTickDeferred);
                return;
            }
            user.executeAfterWrites(endEstimatedServerTick);
            return;
        }
        user.executeAfterWrites(() -> endServerTickAfterWrites(kind, serverTick));
    }

    private final Runnable endEstimatedServerTick = () -> endServerTickAfterWrites(PING_LEADING, 0);
    private final CultConnection.WriteTask endEstimatedServerTickDeferred =
            new CultConnection.WriteTask(endEstimatedServerTick, false);

    private void endServerTickAfterWrites(int kind, int serverTick) {
        PlayerObserver observer = this.observer;
        if (kind == PING_END_OF_TICK && observer != null) observer.serverTickEnded(serverTick);
        if (user.getCultConnection().provingPing() <= 0) sendTransaction(false, kind, serverTick);
    }

    private int sendTransaction(boolean async, int kind, int serverTick) {
        if (async) {
            // The model owner can run ahead of I/O's queued packets. Allocate
            // the proof at its outbound position so acknowledgements stay ordered.
            user.executeAfterWrites(() -> sendTransaction(false, kind, serverTick));
            return -1;
        }

        if (!canSendTransactionNow()) {
            return -1;
        }

        lastTransSent = System.currentTimeMillis();
        TrackedTransaction transaction = createTrackedTransaction(kind, serverTick);
        user.write(transaction.packet());
        return transaction.transaction();
    }

    /**
     * ClientPacketListener#handleConfigurationStart clears the client level, and the clientbound
     * protocol has no play packets until the next login. Read on the connection owner.
     */
    public boolean canSendPlayPackets() {
        return user.getEncoderState() == ConnectionPhase.PLAY;
    }

    private boolean canSendTransactionNow() {
        var phase = user.getEncoderState();
        return user.getPlayer() != null
                && !pingsRetired
                && !protocolSwitchPending()
                && (phase == ConnectionPhase.PLAY || phase == ConnectionPhase.CONFIGURATION);
    }

    /** A ping the client reads with an unacknowledged terminal packet hits ProtocolSwapHandler's empty pipeline. */
    private boolean protocolSwitchPending() {
        return user.getEncoderState() != user.getConnectionState();
    }

    public int sendTransactionAndGetId() {
        // Only use this on the player's outbound thread. Async transactions are still sent through
        // sendTransaction(true), where the ID is deliberately allocated inside the event loop task.
        if (!canSendTransactionNow()) {
            return -1;
        }

        lastTransSent = System.currentTimeMillis();
        TrackedTransaction transaction = createTrackedTransaction(PING_LEADING, 0);
        user.write(transaction.packet());
        return transaction.transaction();
    }

    /**
     * The transaction that proves an ordinary entity, block or chunk update, or -1 when none can be sent. The
     * encoder keeps one flush bundle open from the first such update to the next Netty flush and starts it with
     * a ping. ClientPacketListener#handleBundlePacket handles the whole bundle in one task and handlePing answers
     * inside it, so the update shares the latest CultAC ping already in that bundle. Without one, a ping is
     * written directly before the update and opens the bundle, or makes the host bundle it is in the flush bundle.
     * A Bedrock player's flush group shares its ping the same way, to keep one ping per flush, though Geyser does
     * not hand the client the group as one task. Standalone level/player packets require a trailing proof instead.
     */
    public int appendFlushProofTransaction(PacketSendEvent<?> event) {
        // A listener may already have bracketed this packet. A new leading ping would be allocated later
        // but emitted before those older proofs, violating transaction order on the wire.
        if (event.receiptProof() > 0) return event.receiptProof();
        var connection = user.getCultConnection();
        if (!connection.isPreparingWrites() || PacketBundlePolicy.requiresStandalone(event.getPacketType())) {
            TrackedTransaction proof = appendTrailingProofTransaction(event);
            return proof == null ? -1 : proof.transaction();
        }
        int shared = event.flushPing();
        if (shared > 0) return shared;
        TrackedTransaction lead = createTrackedTransactionPacketForDeferredSend(PING_LEADING);
        if (lead == null) return -1;
        event.leadWith(lead.packet(), lead.transaction());
        event.getTasksAfterSend().add(() -> markTrackedTransactionPacketSent(lead));
        return lead.transaction();
    }

    /**
     * As {@link #appendFlushProofTransaction}, but only a ping the client answers before it handles the event's
     * packet, in the same bundle task; -1 when the packet cannot have one.
     */
    public int appendLeadingFlushProofTransaction(PacketSendEvent<?> event) {
        int shared = event.flushPing();
        if (shared > 0) return shared;
        if (event.receiptProof() > 0
                || !user.getCultConnection().isPreparingWrites()
                || PacketBundlePolicy.requiresStandalone(event.getPacketType())) return -1;
        return appendFlushProofTransaction(event);
    }

    public long nextImpulseSequence() {
        return impulseSequence.incrementAndGet();
    }

    @Nullable
    public TrackedTransaction createTrackedTransactionPacketForBundle() {
        return createTrackedTransactionPacketForDeferredSend();
    }

    @Nullable
    public TrackedTransaction appendTrailingProofTransaction(PacketSendEvent<?> event) {
        return appendTrailingProofTransaction(event, List.of());
    }

    /**
     * Writes {@code packetsBeforeProof} and then a tracked ping directly after the event's packet. The
     * encoder bundles a packet that expands to several frames, and ClientPacketListener#handleBundlePacket
     * handles the sub-packets in order in one task, so the pong proves the packet was applied before the
     * client's next tick. In a Java flush bundle that already holds a CultAC ping, that ping is handled in the
     * same task and proves the packet without another. Standalone packets instead retain a FIFO trailing proof,
     * without claiming bundle atomicity or application before the next client tick. Protocol transitions cannot
     * carry an old-phase proof. Returns null, writing nothing, when no transaction can be sent.
     * Calls that share one flush-bundle ping may return the same immutable record.
     */
    @Nullable
    public TrackedTransaction appendTrailingProofTransaction(
            PacketSendEvent<?> event, List<CultWrite> packetsBeforeProof) {
        int shared = !isBedrockMovement() && PacketBundlePolicy.requiresStandalone(event.getPacketType())
                ? 0
                : event.flushPing();
        if (shared > 0) {
            event.getWritesAfterSend().addAll(packetsBeforeProof);
            TrackedTransaction proof = sharedProof;
            if (proof == null || proof.transaction() != shared)
                sharedProof = proof = new TrackedTransaction(shared, null);
            return proof;
        }
        return writeTrailingProofTransaction(event, packetsBeforeProof);
    }

    // The last shared flush-bundle proof handed out; a record, so any thread may return it.
    private TrackedTransaction sharedProof;

    /**
     * Writes a tracked ping of its own directly after the event's packet, for a packet whose client handler sends a
     * response, such as ClientPacketListener#handleRotatePlayer's Rot. A ping earlier in the bundle is answered
     * before that handler runs, so only a ping after the packet orders its pong after the response. Returns null,
     * writing nothing, when no transaction can be sent.
     */
    @Nullable
    public TrackedTransaction appendResponseProofTransaction(PacketSendEvent<?> event) {
        return writeTrailingProofTransaction(event, List.of());
    }

    /** As {@link #appendResponseProofTransaction(PacketSendEvent)}, after {@code packetsBeforeProof}. */
    @Nullable
    public TrackedTransaction appendResponseProofTransaction(
            PacketSendEvent<?> event, List<CultWrite> packetsBeforeProof) {
        return writeTrailingProofTransaction(event, packetsBeforeProof);
    }

    @Nullable
    private TrackedTransaction writeTrailingProofTransaction(
            PacketSendEvent<?> event, List<CultWrite> packetsBeforeProof) {
        if (ConnectionLifecycle.handles(event.getPacketType())) return null;
        TrackedTransaction proof = createTrackedTransactionPacketForDeferredSend();
        if (proof == null) {
            return null;
        }
        event.getWritesAfterSend().addAll(packetsBeforeProof);
        event.getWritesAfterSend().add(proof.packet());
        event.getTasksAfterSend().add(() -> markTrackedTransactionPacketSent(proof));
        return proof;
    }

    @Nullable
    public TrackedTransaction createTrackedTransactionPacketForDeferredSend() {
        return createTrackedTransactionPacketForDeferredSend(PING_TRAILING);
    }

    /** As {@link #createTrackedTransactionPacketForDeferredSend()}, for a ping of {@code kind}, a {@code PING_} value. */
    @Nullable
    public TrackedTransaction createTrackedTransactionPacketForDeferredSend(int kind) {
        // Use this when the caller will write the ping later in the same outbound packet group.
        // The caller must mark the packet sent after the group is flushed, because the generated
        // ping may not pass through Cult's normal outbound ping listener.
        if (!canSendTransactionNow()) {
            return null;
        }

        lastTransSent = System.currentTimeMillis();
        return createTrackedTransaction(kind, 0);
    }

    private synchronized TrackedTransaction createTrackedTransaction(int kind, int serverTick) {
        int transactionID = nextTransactionId();
        CultWrite packet = new CultWrite(new ClientboundPing(transactionID), false);
        TrackedTransaction transaction = new TrackedTransaction(lastTransactionSent.incrementAndGet(), packet, kind);
        transactionsPendingSend.put(transactionID, transaction);
        if (pingsRetired) user.getCultConnection().retirePing(transactionID);
        if (recordProvenance) {
            int slot = Math.floorMod(transaction.transaction(), RECENT_WIRE_IDS);
            recentTransactions[slot] = transaction.transaction();
            recentWireIds[slot] = transactionID;
            recentKinds[slot] = (byte) kind;
            recentTicks[slot] = serverTick;
        }
        return transaction;
    }

    /** Starts or stops recording each transaction's provenance for {@link #pingProvenance} and {@link #wireIdOf}. */
    public synchronized void recordProvenance(boolean record) {
        if (record && recentWireIds == null) {
            recentWireIds = new int[RECENT_WIRE_IDS];
            recentTransactions = new int[RECENT_WIRE_IDS];
            recentKinds = new byte[RECENT_WIRE_IDS];
            recentTicks = new int[RECENT_WIRE_IDS];
        }
        recordProvenance = record;
    }

    /**
     * The ping of wire id {@code wireId} as CultAC wrote it: its {@code PING_} kind in the low byte and, for an
     * end-of-tick ping, its server tick above; 0 when it is not one of the last {@link #RECENT_WIRE_IDS} CultAC wrote,
     * or provenance is not recorded.
     */
    public synchronized long pingProvenance(int wireId) {
        if (!recordProvenance) return 0;
        int newest = lastTransactionSent.get();
        for (int back = 0; back < RECENT_WIRE_IDS; back++) {
            int slot = Math.floorMod(newest - back, RECENT_WIRE_IDS);
            if (recentKinds[slot] != 0 && recentWireIds[slot] == wireId) {
                return (long) recentTicks[slot] << 8 | recentKinds[slot];
            }
        }
        return 0;
    }

    /**
     * The ping id {@code transaction} went out with; null when it is not one of the last {@link #RECENT_WIRE_IDS}, or
     * provenance is not recorded.
     */
    public synchronized @Nullable Integer wireIdOf(int transaction) {
        if (!recordProvenance) return null;
        int slot = Math.floorMod(transaction, RECENT_WIRE_IDS);
        return transaction > 0 && recentTransactions[slot] == transaction ? recentWireIds[slot] : null;
    }

    public void markTrackedTransactionPacketSent(@Nullable TrackedTransaction transaction) {
        if (transaction == null || transaction.packet() == null) {
            return;
        }

        // Replacement bundles created inside a packet-send handler are flattened
        // after handler dispatch, so the generated ping sub-packet may not pass
        // through the outbound ping listener. Mirror the send-side tracking here.
        if (markTransactionPacketSent(transaction.packet())) {
            packetStateData.lastServerTransWasValid = true;
        }
    }

    public boolean markTransactionPacketSent(CultWrite packet) {
        return markTransactionPacketSent(((ClientboundPing) packet.packet()).id(), System.currentTimeMillis());
    }

    public boolean markTransactionPacketSent(int id, long timestamp) {
        return markTrackedPingSent(id, timestamp) > 0;
    }

    /** As {@link #markTransactionPacketSent(int, long)}; the transaction of CultAC's ping {@code id}, or -1. */
    public synchronized int markTrackedPingSent(int id, long timestamp) {
        TrackedTransaction transaction = transactionsPendingSend.remove(id);
        if (transaction == null) {
            return -1;
        }

        SentTransaction sent;
        if (isBedrockMovement()) {
            sent = new BedrockTransaction(transaction.transaction(), transaction.id());
            bedrockTransactions().add(sent);
            transactionsSentById.put(sent.id(), sent);
        } else if (transactionsSent == null) {
            writtenPings.add(
                    transaction.transaction(),
                    transaction.id(),
                    System.nanoTime(),
                    transaction.kind(),
                    user.getEncoderState());
        } else {
            sent = new SentTransaction(transaction.transaction(), transaction.id(), System.nanoTime());
            transactionsSent.add(sent);
            transactionsSentById.put(sent.id(), sent);
        }
        if (!TransactionChannels.SEND.isEmpty()) {
            TransactionChannels.SEND.fire(
                    ac.cult.cultac.runtime.RuntimeEnvironment.outwardUser(this), transaction.id(), timestamp);
        }
        return transaction.transaction();
    }

    /** Records a ping CultAC did not write, so no CultAC ping takes its id while it is in flight. */
    public synchronized void foreignPingSent(int id) {
        foreignPings.add(id);
    }

    public synchronized void foreignPongReceived(int id) {
        foreignPings.remove(id);
    }

    /**
     * Hands the ids of every ping this player wrote or queued and has no pong for to its connection, before the
     * player is detached from a connection that stays open; the player writes no ping afterwards.
     */
    public synchronized void retirePings() {
        pingsRetired = true;
        var connection = user.getCultConnection();
        connection.retirePings(transactionsSentById.keySet());
        connection.retirePings(writtenPings.ids());
        connection.retirePings(transactionsPendingSend.keySet());
    }

    /** Whether {@code id} is a ping CultAC created whose response has not arrived yet. */
    public synchronized boolean awaitsTransactionResponse(int id) {
        return transactionsPendingSend.containsKey(id)
                || transactionsSentById.containsKey(id)
                || writtenPings.contains(id);
    }

    private int nextTransactionId() {
        return nextTransactionId(nextWireWord);
    }

    int nextTransactionId(IntSupplier random) {
        int id;
        boolean used;
        do {
            id = nextWireId(random);
            used = transactionsSentById.containsKey(id);
            used |= writtenPings.contains(id);
            used |= transactionsPendingSend.containsKey(id);
            used |= foreignPings.contains(id);
            used |= user.getCultConnection().holdsRetiredPing(id);
        } while (used);
        return id;
    }

    /** A ping id in [MIN_VALUE, -32769]; backend anticheats use non-negative ids or the signed-short range. */
    static int nextWireId(IntSupplier random) {
        int id;
        do {
            id = random.getAsInt() | Integer.MIN_VALUE;
        } while (id >= Short.MIN_VALUE);
        return id;
    }

    /** A generator of its own per player, so players never wait on each other's ping ids. */
    private static SecureRandom wireIdSource() {
        try {
            return SecureRandom.getInstance("DRBG");
        } catch (NoSuchAlgorithmException unavailable) {
            return new SecureRandom();
        }
    }

    private PendingTransactions<SentTransaction> bedrockTransactions() {
        if (transactionsSent == null) {
            PendingTransactions<SentTransaction> sent = new PendingTransactions<>();
            while (!writtenPings.isEmpty()) {
                var written = new SentTransaction(
                        writtenPings.headTransaction(), writtenPings.headId(), writtenPings.headSentAt());
                writtenPings.removeHead();
                sent.add(written);
                transactionsSentById.put(written.id(), written);
            }
            transactionsSent = sent;
        }
        return transactionsSent;
    }

    public synchronized BedrockTransaction getLastClientboundBedrockTransaction() {
        return bedrockState.lastClientboundTransaction;
    }

    /** Insert at the actual wire position, before Java pings allocated but not yet written. */
    public synchronized BedrockTransaction createBedrockTransactionAfterClientbound() {
        if (!isBedrockMovement()) throw new IllegalStateException("Native boundary requires Bedrock transport");
        BedrockTransaction previous = bedrockState.lastClientboundTransaction;
        BedrockTransaction transaction = new BedrockTransaction(
                previous == null ? lastTransactionReceived.get() : previous.transaction(), nextTransactionId());
        var pending = bedrockTransactions();
        if (previous == null || previous.acknowledged) {
            pending.addFirst(transaction);
        } else {
            if (!pending.contains(previous)) throw new IllegalStateException("Last written transaction is missing");
            pending.addAfter(previous, transaction);
        }
        transactionsSentById.put(transaction.id(), transaction);
        return transaction;
    }

    public synchronized void addBedrockTransactionTask(BedrockTransaction transaction, Runnable task) {
        if (!isBedrockMovement()) throw new IllegalStateException("Native boundary requires Bedrock transport");
        if (transaction == null || transaction.acknowledged) {
            latencyUtils.runQueuedTask(task);
        } else {
            if (transaction.acknowledgements == null) transaction.acknowledgements = new java.util.ArrayList<>(2);
            transaction.acknowledgements.add(task);
        }
    }

    /** Observe actual Bedrock writes, not Java allocation order. */
    public synchronized void markBedrockTransactionClientbound(long id) {
        if (id != (int) id) return;
        if (transactionsSentById.get((int) id) instanceof BedrockTransaction sent) {
            bedrockState.lastClientboundTransaction = sent;
        }
    }

    public float getScale() {
        return compensatedEntities == null ? 1.0f : compensatedEntities.getSelf().scale;
    }

    public double getEyeHeight() {
        return pose.eyeHeight * dimensionScale;
    }

    public float getBukkitHeight() {
        return pose.height * dimensionScale;
    }

    public void refreshPlayerPose() {
        refreshPlayerPose(determineCurrentPoseLikeVanilla());
    }

    /** Installs a pose the client already holds without recomputing Player#updatePlayerPose. */
    public void refreshPlayerPose(Pose chosenPose) {
        pose = chosenPose;
        dimensionScale = getScale();
        pickScale = dimensionScale;

        if (isInBed) {
            if (bedPosition == null) {
                bedPosition = new Vec3(x, y, z);
            }
        } else {
            bedPosition = null;
        }

        boundingBox = GetBoundingBox.getCollisionBoxForPlayer(this, x, y, z);
    }

    private Pose determineCurrentPoseLikeVanilla() {
        return updatedPose(swimState.swimming(), x, y, z);
    }

    /**
     * The pose Player#updatePlayerPose left at the end of the client tick whose tick-end is handled: the one its
     * movement packet committed, or, of a tick that sent none, the one its world gives.
     */
    public Pose poseAtTickEnd() {
        return isBedrockMovement() || packetStateData.receivedMovementThisClientTick || !localPlayerTicks()
                ? pose
                : determineCurrentPoseLikeVanilla();
    }

    /** Player#updatePlayerPose with the player at {@code (x, y, z)} and Entity#isSwimming {@code swimming}. */
    public Pose updatedPose(boolean swimming, double x, double y, double z) {
        Pose desiredPose = getDesiredPoseLikeVanilla(swimming);
        if (compensatedWorld == null || compensatedEntities == null) {
            return desiredPose;
        }

        // The vanilla local player only evaluates pose fallback when it can fit the
        // swimming box, then falls back from the desired pose to crouching and finally
        // to swimming based on exact collision tests at the current position.
        if (!canPlayerFitWithinBlocksAndEntitiesWhen(Pose.SWIMMING, x, y, z)) {
            return isBedrockMovement() ? desiredPose : pose;
        }

        if (gamemode == GameMode.SPECTATOR
                || compensatedEntities.getSelf().inVehicle()
                || canPlayerFitWithinBlocksAndEntitiesWhen(desiredPose, x, y, z)) {
            return desiredPose;
        }

        if (canPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, x, y, z)) {
            return Pose.CROUCHING;
        }

        return Pose.SWIMMING;
    }

    private Pose getDesiredPoseLikeVanilla(boolean swimming) {
        if (isInBed) {
            return Pose.SLEEPING;
        }
        // Player#isSwimming
        if (swimming && !isFlying && gamemode != GameMode.SPECTATOR) {
            return Pose.SWIMMING;
        }
        if (isGliding) {
            return Pose.FALL_FLYING;
        }
        if (isRiptidePose) {
            return Pose.SPIN_ATTACK;
        }
        return isSneaking && !isFlying ? Pose.CROUCHING : Pose.STANDING;
    }

    // Fit-query scratch: read only within one query on the player's thread, never stored or returned.
    private final SimpleCollisionBox fitBox = new SimpleCollisionBox();
    private final SimpleCollisionBox fitStandingBox = new SimpleCollisionBox();
    private final SimpleCollisionBox fitBandBox = new SimpleCollisionBox();
    private final SimpleCollisionBox fitEntityBox = new SimpleCollisionBox();
    private final SimpleCollisionBox fitEntityScratch = new SimpleCollisionBox();
    private double fitX, fitY, fitZ;

    /**
     * Player#canPlayerFitWithinBlocksAndEntitiesWhen with the player at {@code (x, y, z)}.
     * Call on this player's packet thread only: the query uses per-player scratch boxes.
     */
    public boolean canPlayerFitWithinBlocksAndEntitiesWhen(Pose newPose, double x, double y, double z) {
        setFitPosition(x, y, z);
        Boolean beforePass = compensatedWorld.pistons.fitBeforePass(newPose, x, y, z);
        if (beforePass != null) return beforePass;
        SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        fitBox, x, y, z, newPose.width * getScale(), newPose.height * getScale())
                .expand(-1.0E-7D);
        return Collisions.isEmpty(this, box, y) && hasNoEntityCollision(box) && !outsideBorderCollides(box, x, z);
    }

    /**
     * The border's shape outside its box for a fit query from just past the edge, which Collisions#isEmpty reads only
     * from inside. CollisionGetter#noCollision tests it for Java clients from 1.21.11.
     */
    private boolean outsideBorderCollides(SimpleCollisionBox box, double x, double z) {
        return !isBedrockMovement()
                && getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && checkManager.getWorldBorder().collides(x, z, box);
    }

    /**
     * {@link #canPlayerFitWithinBlocksAndEntitiesWhen} for the crouching pose with every border the client can hold.
     * Call on this player's packet thread only: the query uses per-player scratch boxes.
     */
    public boolean crouchCertainlyFits(double x, double y, double z) {
        return canPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, x, y, z)
                && !outsideBorderMayCollide(fitBox, x, z);
    }

    private boolean outsideBorderMayCollide(SimpleCollisionBox box, double x, double z) {
        return !isBedrockMovement()
                && getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && checkManager.getWorldBorder().mayCollide(x, z, box);
    }

    /**
     * Whether the {@code newPose} box at the position may fit within blocks and entities: false when blocks or an
     * entity at each of its possible positions overlap it.
     * Call on this player's packet thread only: the query uses per-player scratch boxes.
     */
    public boolean mayPlayerFitWithinBlocksAndEntitiesWhen(Pose newPose, double x, double y, double z) {
        setFitPosition(x, y, z);
        SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        fitBox, x, y, z, newPose.width * getScale(), newPose.height * getScale())
                .expand(-1.0E-7D);
        if (!Collisions.isEmpty(this, box, y)) return false;
        PacketEntity rootOfSelf = compensatedEntities.rootOfSelf();
        SimpleCollisionBox entityBox = fitEntityBox;
        SimpleCollisionBox scratch = fitEntityScratch;
        List<PacketEntity> candidates = compensatedEntities.poseCollisionCandidates();
        for (int i = 0, size = candidates.size(); i < size; i++) {
            PacketEntity entity = candidates.get(i);
            if (canCollideWithForPoseCheck(rootOfSelf, entity)
                    && collidesWithPoseBox(entity, box, entityBox, scratch)
                    && overlapsAtEachPossiblePosition(entity, box, entityBox)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether at some possible position of each entity the crouching box at the position fits blocks and entities while
     * the standing box does not: the standing box is the crouching one with a band above it, so something must overlap
     * that band without overlapping the crouching box.
     * Call on this player's packet thread only: the query uses per-player scratch boxes.
     */
    public boolean mayFitOnlyCrouchingWhen(double x, double y, double z) {
        if (!mayPlayerFitWithinBlocksAndEntitiesWhen(Pose.CROUCHING, x, y, z)) return false;
        SimpleCollisionBox crouching = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        fitBox, x, y, z, Pose.CROUCHING.width * getScale(), Pose.CROUCHING.height * getScale())
                .expand(-1.0E-7D);
        SimpleCollisionBox standing = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        fitStandingBox, x, y, z, Pose.STANDING.width * getScale(), Pose.STANDING.height * getScale())
                .expand(-1.0E-7D);
        SimpleCollisionBox band = fitBandBox.set(
                standing.minX, crouching.maxY, standing.minZ, standing.maxX, standing.maxY, standing.maxZ);
        if (!Collisions.isEmpty(this, band, y)) return true;
        PacketEntity rootOfSelf = compensatedEntities.rootOfSelf();
        SimpleCollisionBox entityBox = fitEntityBox;
        SimpleCollisionBox scratch = fitEntityScratch;
        List<PacketEntity> candidates = compensatedEntities.poseCollisionCandidates();
        for (int c = 0, size = candidates.size(); c < size; c++) {
            PacketEntity entity = candidates.get(c);
            if (!canCollideWithForPoseCheck(rootOfSelf, entity)
                    || !collidesWithPoseBox(entity, standing, entityBox, scratch)) {
                continue;
            }
            for (int i = 0, count = entity.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
                SimpleCollisionBox candidate = fitCandidate(entity, i, entityBox);
                if (entityBlocksFit(candidate, band) && !entityBlocksFit(candidate, crouching)) return true;
            }
        }
        return false;
    }

    /**
     * {@link #crouchCertainlyFits} where the crouching box at the position is known to be empty of blocks: only its
     * entity and outside-border parts are left to test.
     * Call on this player's packet thread only: the query uses per-player scratch boxes.
     */
    public boolean crouchFitsGivenBlocksEmpty(double x, double y, double z) {
        setFitPosition(x, y, z);
        SimpleCollisionBox box = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        fitBox, x, y, z, Pose.CROUCHING.width * getScale(), Pose.CROUCHING.height * getScale())
                .expand(-1.0E-7D);
        return hasNoEntityCollision(box) && !outsideBorderMayCollide(box, x, z);
    }

    /**
     * {@link #mayFitOnlyCrouchingWhen} where {@link #mayPlayerFitWithinBlocksAndEntitiesWhen} is known to hold for the
     * crouching pose at the position.
     * Call on this player's packet thread only: the query uses per-player scratch boxes.
     */
    public boolean mayFitOnlyCrouchingGivenCrouchMayFit(double x, double y, double z) {
        setFitPosition(x, y, z);
        SimpleCollisionBox crouching = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        fitBox, x, y, z, Pose.CROUCHING.width * getScale(), Pose.CROUCHING.height * getScale())
                .expand(-1.0E-7D);
        SimpleCollisionBox standing = GetBoundingBox.getBoundingBoxFromPosAndSize(
                        fitStandingBox, x, y, z, Pose.STANDING.width * getScale(), Pose.STANDING.height * getScale())
                .expand(-1.0E-7D);
        SimpleCollisionBox band = fitBandBox.set(
                standing.minX, crouching.maxY, standing.minZ, standing.maxX, standing.maxY, standing.maxZ);
        if (!Collisions.isEmpty(this, band, y)) return true;
        PacketEntity rootOfSelf = compensatedEntities.rootOfSelf();
        SimpleCollisionBox entityBox = fitEntityBox;
        SimpleCollisionBox scratch = fitEntityScratch;
        List<PacketEntity> candidates = compensatedEntities.poseCollisionCandidates();
        for (int c = 0, size = candidates.size(); c < size; c++) {
            PacketEntity entity = candidates.get(c);
            if (!canCollideWithForPoseCheck(rootOfSelf, entity)
                    || !collidesWithPoseBox(entity, standing, entityBox, scratch)) {
                continue;
            }
            for (int i = 0, count = entity.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
                SimpleCollisionBox candidate = fitCandidate(entity, i, entityBox);
                if (entityBlocksFit(candidate, band) && !entityBlocksFit(candidate, crouching)) return true;
            }
        }
        return false;
    }

    private boolean overlapsAtEachPossiblePosition(
            PacketEntity entity, SimpleCollisionBox playerBox, SimpleCollisionBox entityBox) {
        for (int i = 0, count = entity.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
            if (!entityBlocksFit(fitCandidate(entity, i, entityBox), playerBox)) return false;
        }
        return true;
    }

    private boolean hasNoEntityCollision(SimpleCollisionBox playerBox) {
        PacketEntity rootOfSelf = compensatedEntities.rootOfSelf();
        SimpleCollisionBox entityBox = fitEntityBox;
        SimpleCollisionBox scratch = fitEntityScratch;
        List<PacketEntity> candidates = compensatedEntities.poseCollisionCandidates();
        for (int i = 0, size = candidates.size(); i < size; i++) {
            PacketEntity entity = candidates.get(i);
            if (!canCollideWithForPoseCheck(rootOfSelf, entity)
                    || !collidesWithPoseBox(entity, playerBox, entityBox, scratch)) {
                continue;
            }

            if (entityBlocksFit(fitBox(entity, entity.getPossibleMovementCollisionBoxes(entityBox, scratch)), playerBox)
                    && overlapsAtAPossiblePosition(entity, playerBox, entityBox)) {
                return false;
            }
        }
        return true;
    }

    /** Whether the entity collides with this player in {@code playerBox}, which HappyGhast#canBeCollidedWith limits. */
    private boolean collidesWithPoseBox(
            PacketEntity entity,
            SimpleCollisionBox playerBox,
            SimpleCollisionBox entityBox,
            SimpleCollisionBox scratch) {
        if (!(entity instanceof PacketEntityHappyGhast ghast)) return true;
        Vec3 position = new Vec3(
                (playerBox.minX + playerBox.maxX) / 2.0D, playerBox.minY, (playerBox.minZ + playerBox.maxZ) / 2.0D);
        return UnknownCollisionProvider.canBeCollidedWith(
                ghast, fitBox(ghast, ghast.getPossibleMovementCollisionBoxes(entityBox, scratch)), null, position);
    }

    // Player#updatePlayerPose runs in the player's own tick, after the entities that tick before it.
    private SimpleCollisionBox fitBox(PacketEntity entity, SimpleCollisionBox box) {
        return entity.atScale(this, box, compensatedEntities.scaleInSelfTick(entity));
    }

    private SimpleCollisionBox fitCandidate(PacketEntity entity, int index, SimpleCollisionBox out) {
        return fitBox(entity, entity.possibleMovementCollisionBoxCandidate(index, out));
    }

    private boolean overlapsAtAPossiblePosition(
            PacketEntity entity, SimpleCollisionBox playerBox, SimpleCollisionBox entityBox) {
        for (int i = 0, count = entity.possibleMovementCollisionBoxCandidateCount(); i < count; i++) {
            if (entityBlocksFit(fitCandidate(entity, i, entityBox), playerBox)) return true;
        }
        return false;
    }

    private void setFitPosition(double x, double y, double z) {
        fitX = x;
        fitY = y;
        fitZ = z;
    }

    /**
     * Whether EntityGetter#getEntityCollisions returns an entity at {@code entityBox} for the fit query box
     * {@code fitBox}, which Player#canPlayerFitWithinBlocksAndEntitiesWhen deflated by 1.0E-7. From 1.21.11 it looks
     * the entities up with the box inflated by 1.0E-7 again and keeps each whose box AABB#intersects it, so an
     * overlap of any size with the pose's own box makes the pose unfit. An overlap of under 1.0E-7 per side counts
     * only where Entity#collide cannot have left it: the entity's overlapped face moved toward the player after the
     * collision placed the player at the query position, or no collision placed it there.
     */
    private boolean entityBlocksFit(SimpleCollisionBox entityBox, SimpleCollisionBox fitBox) {
        if (isBedrockMovement() || getClientVersion().isOlderThan(ClientVersion.V_1_21_11)) {
            return entityBox.isIntersected(fitBox);
        }
        if (!(entityBox.minX < fitBox.maxX + 1.0E-7D
                && entityBox.maxX > fitBox.minX - 1.0E-7D
                && entityBox.minY < fitBox.maxY + 1.0E-7D
                && entityBox.maxY > fitBox.minY - 1.0E-7D
                && entityBox.minZ < fitBox.maxZ + 1.0E-7D
                && entityBox.maxZ > fitBox.minZ - 1.0E-7D)) {
            return false;
        }
        return entityBox.isIntersected(fitBox)
                || !checkManager.getSimulationProcessor().collidedAtEndWith(fitX, fitY, fitZ, entityBox, fitBox);
    }

    /** The box at each possible position of each entity Entity#collide stops this player against. */
    public List<SimpleCollisionBox> entityCollisionBoxes() {
        PacketEntity rootOfSelf = compensatedEntities.rootOfSelf();
        List<SimpleCollisionBox> boxes = new ArrayList<>();
        for (PacketEntity entity : compensatedEntities.poseCollisionCandidates()) {
            if (canCollideWithForPoseCheck(rootOfSelf, entity)) {
                boxes.addAll(entity.getPossibleMovementCollisionBoxCandidates());
            }
        }
        return boxes;
    }

    /**
     * Entity#canBeCollidedWith admits this player for boats, shulkers and happy ghasts; AbstractMinecart keeps its
     * false, so a minecart never blocks a pose or a move. An entity of the player's own riding tree, whose root is
     * {@code rootOfSelf}, never does either, however many vehicles lie between them.
     */
    private boolean canCollideWithForPoseCheck(@Nullable PacketEntity rootOfSelf, PacketEntity entity) {
        if (entity == null || !(entity.isBoat() || entity.type == EntityTypeIds.SHULKER || entity.isHappyGhast())) {
            return false;
        }

        if (entity.isDead || entity.getEntityId() == entityID) {
            return false;
        }

        if (compensatedEntities.isUntrackedRider(entity)) {
            return false;
        }

        return !compensatedEntities.sharesRootVehicleWithSelf(entity, rootOfSelf);
    }

    public void closeInventorySafely() {
        if (platformPlayer != null) {
            platformPlayer.closeInventory();
        }
    }

    public void timedOut() {
        withheld("no ping answered within " + maxTransactionTime + " s");
    }

    /** A client withholding a packet a vanilla client always sends is treated as one withholding its pongs. */
    public void withheld(String what) {
        // Not failsOpen(): the client decides whether to answer a ping, so withholding them must not buy an exemption.
        if (isSetToObserve()) {
            LogUtil.warn("Not inspecting " + getName() + " any more; " + what);
            CultAPI.INSTANCE.getPlayerDataManager().exemptUser(user);
            return;
        }
        // The kick lands on the player's scheduler, so pollData keeps timing out until the connection closes.
        if (hasDisconnected.get()) return;
        LogUtil.warn(getName() + " " + what);
        disconnect(MessageUtil.miniMessage(MessageUtil.replacePlaceholders(
                this, CultAPI.INSTANCE.getConfigManager().getDisconnectTimeout())));
    }

    private final AtomicBoolean hasDisconnected = new AtomicBoolean(false);

    public void disconnect(Component reason) {
        if (!hasDisconnected.compareAndSet(false, true)) {
            return;
        }

        final String textReason;
        if (reason instanceof TranslatableComponent translatableComponent) {
            textReason = translatableComponent.key();
        } else {
            textReason = LegacyComponentSerializer.legacySection().serialize(reason);
        }
        LogUtil.info("Disconnecting " + user.getProfile().getName() + " for " + MessageUtil.stripColor(textReason));
        try {
            user.write(new CultWrite(MessageUtil.disconnectPacket(reason), false));
        } catch (Exception ignored) { // The player may be in the wrong state to receive a disconnect packet
            LogUtil.warn("Failed to send disconnect packet to disconnect "
                    + user.getProfile().getName() + "! Disconnecting anyways.");
        }
        user.closeConnection();
        if (platformPlayer != null) {
            CultAPI.INSTANCE
                    .getScheduler()
                    .getEntityScheduler()
                    .execute(
                            platformPlayer,
                            CultAPI.INSTANCE.getGrimPlugin(),
                            () -> platformPlayer.kickPlayer(textReason),
                            null,
                            1);
        }
    }

    public void pollData() {
        // Send a transaction at least once a tick, for timer and post check purposes
        // Don't be the first to send the transaction, or we will stack overflow
        //
        // This will only really activate if there's no entities around the player being tracked
        // 80 is a magic value that is roughly every other tick, we don't want to spam too many packets.
        boolean lobby = inLobby();
        if (!lobby && lastTransSent != 0 && lastTransSent + 80 < System.currentTimeMillis()) {
            sendTransaction(true); // send on netty thread
        }
        long now = System.nanoTime();
        // Pings flow in configuration as in play (ConfigurationProtocols registers ping and pong), so the
        // timeout runs there too.
        if (lobby || protocolSwitchPending() || lastTransSent == 0) {
            pingsHeldAt = now;
        } else if (now - Math.max(getPlayerClockAtLeast(), pingsHeldAt) > maxTransactionTime * 1e9) {
            timedOut();
        }

        CultConnection client = user.getCultConnection();
        if (client != null && client.lobby().waiting()) runSafely(client.lobby()::enterAfterClientTick);

        if (!CultAPI.INSTANCE.getPlayerDataManager().shouldCheck(user)) {
            CultAPI.INSTANCE.getPlayerDataManager().remove(user);
        }

        if (packetTracker == null && ViaVersionUtil.isAvailable()) {
            UserConnection connection = Via.getManager().getConnectionManager().getConnectedClient(playerUUID);
            packetTracker = connection != null ? connection.getPacketTracker() : null;
        }

        if (this.platformPlayer == null && user.getPlayer() != null) {
            this.platformPlayer = user.getPlayer();
            updatePermissions();
            runSafely(this::applyNetworkSettings);
        }

        // Datastore session heartbeat — throttled internally to once per
        // `database.session.heartbeat-interval-ms`, so this runs every tick
        // but only emits a row upsert every N seconds. Bounds how stale
        // last_activity_epoch_ms can be when the server crashes.
        CultAPI.INSTANCE
                .getDataStoreLifecycle()
                .sessionTracker()
                .pollHeartbeat(playerUUID, user.getConnectionId(), System.currentTimeMillis());
    }

    /** Whether the player is on a lobby server and only {@link LobbyMode}'s protection runs. Any thread. */
    public boolean inLobby() {
        CultConnection connection = user.getCultConnection();
        return connection != null && connection.lobby().active();
    }

    /** The model of the player ends as it does when the client leaves the level. On the packet owner. */
    public void lobbyEntered() {
        getSetbackTeleportUtil().levelLeft();
        getGhostBlockMitigator().clearLevel();
        compensatedWorld.clearChunks();
        compensatedWorld.clearPistonLikeState();
        compensatedEntities.clearClientLevel();
        checkManager.getFairReach().levelLeft();
    }

    /**
     * The client leaves a lobby server, where no ping proved its clock, by answering a packet sent at {@code clock}.
     * On the packet owner.
     */
    public void lobbyLeft(long clock) {
        pingsHeldAt = System.nanoTime();
        playerClockAtLeast = Math.max(playerClockAtLeast, clock);
        // A balance that stood still would let the client send as many ticks as the lobby visit lasted.
        checkManager.getListener(TimerCheck.class).clientReached(clock);
        checkManager.getListener(VehicleTimer.class).clientReached(clock);
        for (AbstractCheck check : getChecks()) {
            if (check instanceof Check c) c.serverLeft(true);
        }
        clientTickEndTimeout.onTickEnd(System.nanoTime());
    }

    /**
     * Whether CultAC's own checks are off on the player's server while the cloud captures them there: the model runs
     * on, and but for the {@link RunsInLobby} checks CultAC flags nothing and changes nothing. Any thread.
     */
    public boolean serverChecksOff() {
        CultConnection connection = user.getCultConnection();
        return connection != null && connection.lobby().checksOff();
    }

    /** The client leaves a server where its checks were off. On the packet owner. */
    public void serverChecksOffLeft() {
        for (AbstractCheck check : getChecks()) {
            if (check instanceof Check c) c.serverLeft(false);
        }
    }

    public boolean noModifyPacketPermission = false;
    public boolean noSetbackPermission = false;
    public volatile boolean immunePermission = false;
    /** Whether the permissions were read, so that a false one means the player lacks it. */
    public volatile boolean permissionsRead = false;

    public boolean chatBypass = false;
    public boolean healthPermission = false;
    private static final int EXEMPT_READ_INTERVAL = 20;
    private volatile boolean exemptPermission = false;
    private int exemptReads;

    /**
     * Whether this player holds cult.exempt. With {@code changesAnnounced}, {@link #updatePermissions} runs on a
     * permission change, and the permission is read here only every {@value #EXEMPT_READ_INTERVAL}th call, the first
     * included, for a change that was not announced.
     */
    public boolean hasExemptPermission(boolean changesAnnounced) {
        if (!changesAnnounced || exemptReads++ % EXEMPT_READ_INTERVAL == 0) {
            exemptPermission = hasPermission("cult.exempt");
        }
        return exemptPermission;
    }

    // TODO: Create a configurable timer for this
    @Override
    public void updatePermissions() {
        if (platformPlayer == null) return;
        try {
            boolean noModifyPacket = platformPlayer.hasPermission("cult.nomodifypacket");
            boolean noSetback = platformPlayer.hasPermission("cult.nosetback");
            boolean immune = platformPlayer.hasPermission("cult.immune");
            boolean showHealth = platformPlayer.hasPermission("cult.showhealth");
            boolean bypassChat = platformPlayer.hasPermission("cult.chatbypass");
            boolean cultDisabled = platformPlayer.hasPermission(DISABLED_PERMISSION, false);
            boolean exempt = platformPlayer.hasPermission("cult.exempt");

            for (AbstractCheck check : getChecks()) {
                if (check instanceof Check c) {
                    c.updatePermissions();
                }
            }

            this.noModifyPacketPermission = noModifyPacket;
            this.noSetbackPermission = noSetback;
            this.immunePermission = immune;
            this.healthPermission = showHealth;
            this.chatBypass = bypassChat;
            this.disabled = cultDisabled;
            this.exemptPermission = exempt;
            this.permissionsRead = true;
        } catch (Exception e) {
            LogUtil.error("Failed to update permissions for " + getName() + "!", e);
        }
    }

    // start config
    private int spamThreshold = 100;
    private int maxTransactionTime = 60;
    /** The network's observe-only value for this player's backend server; null where the instance's own mode applies. */
    private volatile @Nullable Boolean observeOnlySet;
    /** The mode last applied, against which a change of mode is told. */
    private volatile boolean observeOnly =
            NetworkModule.setting(NetSettings.OBSERVE).on();

    private volatile boolean punishmentsPaused;
    // Whether the server that decides their punishments is not known yet.
    private volatile boolean punishmentsUndecided;
    private volatile @Nullable String lastServer;
    public boolean spoofHealth = false;
    public boolean throwError = false;
    public boolean chunkDebug = false;
    public boolean debugNoSlow = false;
    // end config

    public void onReload() {
        ConfigManager config = CultAPI.INSTANCE.getConfigManager().getConfig();
        spamThreshold = config.getIntElse("packet-spam-threshold", 100);
        blockActionReconciler.serverUseThreshold(
                config.getIntElse("incoming-packet-threshold", 300),
                config.getBooleanElse("enforce-incoming-packet-threshold", false));
        spoofHealth = config.getBooleanElse("cult.networking.spoof-health", false);
    }

    // TODO: Create a configurable timer for this
    @Override
    public final void reload(ConfigManager config) {
        reload(config, false);
    }

    /** {@link #reload(ConfigManager)} after {@link PunishmentManager#keepCounts}, which keeps the punishment counts. */
    public final void reloadKeepingCounts(ConfigManager config) {
        reload(config, true);
    }

    private void reload(ConfigManager config, boolean keepCounts) {
        updatePermissions();
        featureManager.onReload(config);
        maxTransactionTime = CultMath.clamp(config.getIntElse("max-transaction-time", 60), 1, 180);
        applyNetworkSettings();
        onReload();
        // reload all checks
        for (AbstractCheck value : getChecks()) value.reload();
        itemUseDesync.reload(config);
        // reload punishment manager
        if (keepCounts) punishmentManager.reloadKeepingCounts(config);
        else punishmentManager.reload(config);
    }

    @Override
    public void reload() {
        reload(CultAPI.INSTANCE.getConfigManager().getConfig());
    }

    /** Whether CultAC only observes this player: as set, or while their server's checks are off. */
    public boolean isObserveOnly() {
        return serverChecksOff() || isSetToObserve();
    }

    /** Whether the codec sends this packet to the server as the client sent it, whatever a handler decided. */
    public boolean forwardsOriginal(PacketReceiveEvent<?> event) {
        return isSetToObserve() || serverChecksOff() && !event.isFinal();
    }

    /**
     * Whether the network's shared settings make CultAC only observe this player on their backend server, else whether
     * the instance's own mode does.
     */
    public boolean isSetToObserve() {
        Boolean set = observeOnlySet;
        return set != null ? set : CultAPI.INSTANCE.getConfigManager().isObserveOnly();
    }

    /** Whether the punishment commands of punishments.yml are withheld for this player. */
    public boolean isPunishmentsPaused() {
        return punishmentsPaused;
    }

    /** Whether punishments wait for the player's backend server to be known, which decides them. */
    public boolean isPunishmentsUndecided() {
        return punishmentsUndecided;
    }

    /** The backend server the player was last on, also once they left or were kicked from it; null for none known. */
    public @Nullable String lastServer() {
        return lastServer;
    }

    /** Whether this player is checked as usual but the punishment commands of punishments.yml never run for them. */
    public boolean isImmune() {
        return immunePermission;
    }

    /**
     * Applies the network's shared settings for the backend server this player is on, else the instance's: observe-only,
     * paused punishments and the checks switched off. Runs on the player's packet owner.
     */
    public void applyNetworkSettings() {
        String backend = NetworkModule.backend(playerUUID, platformPlayer == null ? null : platformPlayer.serverName());
        NetSettings.Value punish = NetworkModule.playerSetting(NetSettings.PUNISH, backend);
        if (backend != null) lastServer = backend;
        punishmentsUndecided = punish == null;
        punishmentsPaused = punish == null || !punish.on();
        Set<String> off = NetworkModule.checksOff(backend);
        for (AbstractCheck check : getChecks()) {
            if (check instanceof Check c) c.setSwitchedOff(off.contains(c.getStableKey()));
        }
        NetSettings.Value observe = NetworkModule.setting(NetSettings.OBSERVE, backend);
        observeOnlySet = observe.source() == NetSettings.Source.CONFIG ? null : observe.on();
        boolean nowObserveOnly = isSetToObserve();
        if (nowObserveOnly == observeOnly) return;
        observeOnly = nowObserveOnly;
        if (nowObserveOnly) getSetbackTeleportUtil().policy().observeOnlyStarted();
        else {
            // Violations counted while nothing acted would otherwise set back on the next flag.
            for (AbstractCheck check : getChecks()) {
                if (check instanceof Check c) c.violations = 0;
            }
        }
    }

    public double getMovementThreshold() {
        // LocalPlayer reports coordinates only after squared displacement exceeds
        // (2.0E-4)^2; a status/rotation packet is not zero movement.
        return 0.0002;
    }

    // Alright, someone at mojang decided to not send a flying packet every tick with 1.9
    // Thanks for wasting my time to save 1 MB an hour
    //
    // MEANING, to get an "acceptable" 1.9+ reach check, we must only treat it like a 1.8 clients
    // when it is acting like one and sending a packet every tick.
    //
    // There are two predictable scenarios where this happens:
    // 1. The player moves more than 0.03/0.0002 blocks every tick
    //     - This code runs after the prediction engine to prevent a false when immediately switching back to 1.9-like
    // movements
    //     - 3 ticks is a magic value, but it should buffer out incorrect predictions somewhat.
    // 2. The player is in a vehicle
    public boolean isTickingReliablyFor(int ticks) {
        if (compensatedEntities.getSelf().inVehicle()) {
            return true;
        }
        return !checkManager.getSimulationProcessor().getLastTickSkip().hasOccurredSince(ticks);
    }

    @Contract(pure = true)
    public boolean usesModernJavaItemUse() {
        return !isBedrockMovement();
    }

    public boolean isClientUsingItem() {
        return usesModernJavaItemUse()
                ? clientItemUse.definitelyUsing() && clientItemUse.handKnown()
                : packetStateData.isSlowedByUsingItem();
    }

    public ac.cult.cultac.protocol.value.Hand getClientItemUseHand() {
        return usesModernJavaItemUse() ? clientItemUse.hand() : packetStateData.itemInUseHand;
    }

    public ac.cult.cultac.utils.latency.ClientWorldRegistries getWorldRegistries() {
        return registryState().worldRegistries(user.getCultConnection().platform()::initialWorldData);
    }

    /** This connection's received registries, created with the view its client has of them. */
    public ClientComponentRegistries registryState() {
        if (registryState == null)
            registryState = new ClientComponentRegistries(
                    bedrockState == null || !isBedrockMovement()
                            ? ac.cult.cultac.utils.latency.ClientWorldView.RECEIVED
                            : bedrockState.worldView);
        return registryState;
    }

    public CompensatedInventory getInventory() {
        return checkManager.getInventory();
    }

    /** Where Minecraft#tick picks this tick's digs, uses and attacks from, for a player that rides nothing. */
    public Vec3 pickPosition() {
        return compensatedWorld.pistons.pickPosition(new Vec3(x, y, z));
    }

    public List<Double> getPossibleEyeHeights() { // We don't return sleeping eye height
        double scale = dimensionScale;
        return Arrays.asList(0.4 * scale, 1.27 * scale, 1.62 * scale);
    }

    @Override
    public PacketWorld getPacketWorld() {
        final CompensatedWorld world = compensatedWorld;
        return new PacketWorld() {
            @Override
            public int getBlockStateId(int x, int y, int z) {
                return world.peekBlockStateIdAt(x, y, z);
            }

            @Override
            public boolean isChunkLoaded(int chunkX, int chunkZ) {
                return world.peekChunkLoaded(chunkX, chunkZ);
            }
        };
    }

    @Override
    public int getTransactionPing() {
        return CultMath.floor(rawTransactionPing / 1e6);
    }

    @Override
    public int getKeepAlivePing() {
        return platformPlayer == null ? -1 : platformPlayer.getPing();
    }

    @Override
    public int getLastTransactionReceived() {
        return lastTransactionReceived.get();
    }

    @Override
    public int getLastTransactionSent() {
        return lastTransactionSent.get();
    }

    /** Send time of the latest acknowledged transaction: a lower bound on the client's clock. */
    public long playerClockAtLeast() {
        return playerClockAtLeast;
    }

    public long getClockBehindInMs() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - playerClockAtLeast);
    }

    /** Since when a Java client owes its oldest unanswered ping, as {@link #pollData} times it; 0 while it owes none. */
    public synchronized long oldestPendingPingSince() {
        if (isBedrockMovement() || protocolSwitchPending()) return 0;
        if (transactionsSent == null) {
            return writtenPings.isEmpty() ? 0 : Math.max(writtenPings.headSentAt(), pingsHeldAt);
        }
        SentTransaction oldest = transactionsSent.peek();
        return oldest == null ? 0 : Math.max(oldest.sentAt(), pingsHeldAt);
    }

    public SetbackTeleportUtil getSetbackTeleportUtil() {
        return checkManager.getSetbackUtil();
    }

    public int getRidingVehicleId() {
        PacketEntity riding = compensatedEntities.getSelf().getRiding();
        return riding == null ? Integer.MIN_VALUE : riding.getEntityId();
    }

    public boolean canUseGameMasterBlocks() {
        return gamemode == GameMode.CREATIVE
                && canInstabuild
                && compensatedEntities.getSelf().getOpLevel() >= 2;
    }

    /** Whether the client may not have handled the last LOGIN yet. */
    public boolean loginInFlight() {
        return lastTransactionReceived.get() < packetStateData.loginProof;
    }

    /** Mayfly changes at the ping ahead of its packet. */
    public void setCanFly(boolean canFly) {
        if (this.canFly && !canFly) flightRevokedAt = lastTransactionReceived.get();
        this.canFly = canFly;
    }

    /** Whether the client may still hold mayfly: it has answered no ping behind the packet that took it away. */
    public boolean mayStillFly() {
        return canFly || lastTransactionReceived.get() == flightRevokedAt;
    }

    /** Until the client provably handles new abilities, only the values that refuse item-use starts are certain. */
    public void abilitiesSent(boolean instabuild, boolean invulnerable) {
        canInstabuild &= instabuild;
        isInvulnerable &= invulnerable;
    }

    public void abilitiesHandled(boolean instabuild, boolean invulnerable) {
        canInstabuild = instabuild;
        isInvulnerable = invulnerable;
    }

    /**
     * Runs {@code task} at a trailing proof written after the event's packet, or at the ping sent after it when no
     * proof can be written. Returns whether the proof shares the packet's bundle: ClientPacketListener#handleBundlePacket
     * then handles both in one task, and the client is never in the packet's state before the proof's pong.
     */
    public boolean runAtTrailingProof(PacketSendEvent<?> event, Runnable task) {
        TrackedTransaction proof = appendTrailingProofTransaction(event);
        if (proof == null) {
            latencyUtils.addRealTimeTaskNext(task);
            event.getTasksAfterSend().add(this::sendTransaction);
            return false;
        }
        latencyUtils.addRealTimeTask(proof.transaction(), task);
        if (PacketBundlePolicy.requiresStandalone(event.getPacketType())
                || !MovementProfiles.forPlayer(this).shouldUseBundledPacketProof(this)) return false;
        if (!event.isInsideBundle()) event.bundle();
        return true;
    }

    @Override
    public void runSafely(Runnable runnable) {
        Objects.requireNonNull(runnable, "runnable");
        this.user.execute(runnable);
    }

    @Override
    public void addRealTimeTask(int transaction, Runnable runnable) {
        latencyUtils.addRealTimeTask(transaction, runnable);
    }

    @Override
    public String getName() {
        return user.getName();
    }

    /** Sets {@link #shownName}, telling the network roster when it changes. */
    public void shownName(@Nullable String name) {
        String previous = shownName;
        shownName = name;
        if (!Objects.equals(previous, name)) NetworkModule.shownNameChanged(playerUUID);
    }

    /** Sets {@link #listedProfile}, and {@link #shownName} from it while the backend gives no name. */
    public void listed(@Nullable String profile) {
        synchronized (naming) {
            listedProfile = profile;
            show();
        }
    }

    /** Sets {@link #backendName} from the profile name the backend gives this player, null for none. */
    public void backendName(@Nullable String name) {
        synchronized (naming) {
            backendName = name == null || name.equalsIgnoreCase(getName()) ? null : name;
            show();
        }
    }

    private void show() {
        String backend = backendName;
        String profile = listedProfile;
        if (backend != null) shownName(backend);
        else shownName(profile != null && !profile.equalsIgnoreCase(getName()) ? profile : null);
    }

    @Override
    public UUID getUniqueId() {
        return user.getProfile().getUUID();
    }

    @Override
    public @Nullable String getWorldName() {
        return platformPlayer != null ? platformPlayer.getWorld().getName() : null;
    }

    @Override
    public @Nullable UUID getWorldUID() {
        return platformPlayer != null ? platformPlayer.getWorld().getUID() : null;
    }

    public ClientClassification getClientClassification() {
        if (isBedrockMovement()) {
            return new ClientClassification(
                    ClientClassification.Type.BEDROCK,
                    ClientClassification.Type.UNSET,
                    ClientClassification.Type.UNSET);
        }
        var mods = clientMods;
        return new ClientClassification(
                checkManager.getCheck(ClientBrand.class).isHasBrand()
                        ? ClientClassification.brandType(getBrand())
                        : ClientClassification.Type.UNKNOWN,
                pluginChannelManager.getChannelType(),
                mods != null && mods.lunar() ? ClientClassification.Type.LUNAR : ClientClassification.Type.UNSET,
                pluginChannelManager.getChannelTypes());
    }

    @Override
    public String getBrand() {
        var check = checkManager.getCheck(ac.cult.cultac.checks.impl.misc.ClientBrand.class);
        return check == null ? "Unknown" : check.getBrand();
    }

    private volatile ClientVersion resolvedClientVersion;

    public ac.cult.cultac.protocol.ProtocolVersion getObservedProtocol() {
        return user.getObservedProtocol();
    }

    @org.jetbrains.annotations.Nullable
    public ac.cult.cultac.protocol.ProtocolVersion getClientProtocol() {
        return user.getCultConnection().getClientProtocol();
    }

    private static final ClientVersion MODEL_CLIENT_VERSION =
            ClientVersion.fromProtocolVersion(ProtocolVersion.MODEL.protocol());

    public ClientVersion getClientVersion() {
        ClientVersion resolved = resolvedClientVersion;
        return resolved != null ? resolved : resolveClientVersion();
    }

    private ClientVersion resolveClientVersion() {
        ClientVersion resolved;
        // Packet decoding uses the observed protocol. Physics uses the original
        // client identity, even when Via has translated the stream before Cult.
        var clientProtocol = user.getCultConnection().getClientProtocol();
        if (clientProtocol != null) {
            resolved = ClientVersion.fromProtocolVersion(clientProtocol.protocol());
            resolvedClientVersion = resolved;
            return resolved;
        }
        // Offline fixtures and pre-authentication callers may have no identity.
        // Never cache this fallback or resolve a different session by account UUID.
        return MODEL_CLIENT_VERSION;
    }

    @Override
    public String getVersionName() {
        return getClientVersion().getReleaseName();
    }

    /** Java mouse sensitivity, or {@link Double#NaN} when the client does not supply Java mouse rotations. */
    @Override
    public double getHorizontalSensitivity() {
        return isBedrockMovement() ? Double.NaN : checkManager.getCheck(AimProcessor.class).sensitivityX;
    }

    /** Java mouse sensitivity, or {@link Double#NaN} when the client does not supply Java mouse rotations. */
    @Override
    public double getVerticalSensitivity() {
        return isBedrockMovement() ? Double.NaN : checkManager.getCheck(AimProcessor.class).sensitivityY;
    }

    @Override
    public boolean isVanillaMath() {
        return trigHandler.isVanillaMath();
    }

    @Override
    public Collection<? extends AbstractCheck> getChecks() {
        return checkManager.getAllChecks();
    }

    public boolean inVehicle() {
        return compensatedEntities.getSelf().inVehicle();
    }

    /**
     * Whether the client's sprint flag is set. LocalPlayer#aiStep clears it for a passenger whose vehicle cannot
     * sprint or that it does not control, and LocalPlayer#sendChanges sends no STOP_SPRINTING for a vehicle it does
     * not control, so {@link #isSprinting} keeps the last START_SPRINTING. A tick on foot or on a camel the player
     * controls ends in LocalPlayer#sendIsSprintingIfNeeded, after which the flag is the last command sent.
     */
    public boolean isClientSprinting() {
        return isSprinting && !sprintClearedAsPassenger;
    }

    /**
     * A client tick mounted on {@code vehicle}. Every other vehicle ends the tick with the flag cleared (only
     * Camel#canSprint); a camel the player controls ends it in LocalPlayer#sendIsSprintingIfNeeded. Control follows
     * the passenger list the client has applied.
     */
    public void onMountedClientTick(PacketEntity vehicle) {
        sprintClearedAsPassenger = !compensatedEntities.vehicles.vehicleCanSprint(vehicle);
    }

    /** A client tick on foot: LocalPlayer#sendPosition ends it in LocalPlayer#sendIsSprintingIfNeeded. */
    public void onFootClientTick() {
        sprintClearedAsPassenger = false;
    }

    @Override
    public void sendMessage(String message) {
        if (platformPlayer != null) {
            platformPlayer.sendMessage(message);
        }
    }

    public void sendMessage(Component message) {
        if (platformPlayer != null) {
            platformPlayer.sendMessage(message);
        }
    }

    @Override
    public boolean hasPermission(String s) {
        return platformPlayer != null && platformPlayer.hasPermission(s);
    }

    public boolean hasPermission(String s, boolean defaultIfUnset) {
        return platformPlayer != null && platformPlayer.hasPermission(s, defaultIfUnset);
    }

    // The player's own shared-flags metadata entry as most recently sent by the server.
    public volatile ac.cult.cultac.network.packet.EntityMetadata.Entry serverSentSelfSharedFlags;

    /**
     * Resends the server's shared flags for this player. The client keeps its locally predicted
     * fall-flying flag until the server's value replaces it, so this ends an unconfirmed glide.
     */
    public void resyncPose() {
        runSafely(() -> {
            if (!canSendPlayPackets()) return;
            var flags = serverSentSelfSharedFlags;
            if (flags == null) {
                flags = ac.cult.cultac.network.packet.EntityMetadata.Entry.byteValue(
                        ac.cult.cultac.utils.nmsutil.WatchableIndexUtil.ENTITY_SHARED_FLAGS, (byte) 0);
            }
            user.write(new ac.cult.cultac.network.packet.EntityMetadata(entityID, List.of(flags)));
        });
    }

    // The player's own DATA_LIVING_ENTITY_FLAGS entry as most recently sent by the server.
    public volatile EntityMetadata.Entry serverSentSelfLivingFlags;
    // Whether the self living flags being written are resyncItemUse's resend rather than the server's.
    public boolean resendingSelfLivingFlags;

    /**
     * Resends the server's living flags for this player. SynchedEntityData#assignValues calls
     * LocalPlayer#onSyncedDataUpdated even for an unchanged byte, which starts or stops the client's use to match the
     * server's, so an item use the client and Cult disagree on ends at this packet's proof.
     */
    public void resyncItemUse() {
        runSafely(() -> writeSelfLivingFlags(false));
    }

    /**
     * {@link #resyncItemUse} behind a clear. LocalPlayer#onSyncedDataUpdated leaves a running use as it is, and a use of
     * the stack the hand held before its latest slot runs until LivingEntity#updatingUsingItem ticks: only a clear lets
     * the flags start the stack the hand holds.
     */
    public void restartItemUse() {
        runSafely(() -> writeSelfLivingFlags(true));
    }

    /** Dispatches at the outbound position, where the send handlers run inside the write and see the flag. */
    private void writeSelfLivingFlags(boolean clearFirst) {
        if (!canSendPlayPackets()) return;
        if (!user.isPreparingWrites()) {
            user.executeAfterWrites(() -> writeSelfLivingFlags(clearFirst));
            return;
        }
        var flags = serverSentSelfLivingFlags;
        byte others = flags != null && flags.value() instanceof Byte sent ? (byte) (sent & ~1) : 0;
        var cleared = EntityMetadata.Entry.byteValue(WatchableIndexUtil.LIVING_ENTITY_FLAGS, others);
        resendingSelfLivingFlags = true;
        try {
            if (clearFirst && flags != null) user.write(new EntityMetadata(entityID, List.of(cleared)));
            user.write(new EntityMetadata(entityID, List.of(flags == null ? cleared : flags)));
        } finally {
            resendingSelfLivingFlags = false;
        }
    }

    @Nullable
    public ac.cult.cultac.manager.tick.BackendTickEstimator backendTicks() {
        return user.getCultConnection().platform().backendTicks();
    }

    @Nullable
    public String compressedForwardStats() {
        return user.getCultConnection().platform().compressedForwardStats();
    }

    public void resetCompressedForwardStats() {
        user.getCultConnection().platform().resetCompressedForwardStats();
    }

    /** A serverbound play packet the client sent, before any handler reads it. Netty thread. */
    public void receivedPlayPacket(PacketType<?> type) {
        clientTickOrder.received(type);
    }

    /** The serverbound connection left play. Netty thread. */
    public void leftPlay() {
        clientTickOrder.reset();
    }

    /** True when a debug interaction pause drops this serverbound packet. Owner thread only. */
    public boolean discardsPausedInteraction(Object packet) {
        return interactionPause.discards(packet);
    }

    /** An estimated server tick boundary: ends this tick and starts the next. Owner thread only. */
    public void onServerTickEnd() {
        onEndOfTickEvent();
    }

    public void onEndOfTickEvent() {
        tick++;
        packetEntityReplication.onEndOfTickEvent();
        blockActionReconciler.tickEnded();
    }

    /** Paper's end of server tick {@code serverTick}. Owner thread only. */
    public void onEndOfTickEvent(int serverTick) {
        tick++;
        packetEntityReplication.onEndOfTickEvent(serverTick);
        blockActionReconciler.tickEnded();
    }

    @Getter
    private int tick;
}
