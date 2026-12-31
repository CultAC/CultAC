package ac.cult.cultac.manager.player;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.BedrockSupported;
import ac.cult.cultac.checks.Check;
import ac.cult.cultac.checks.CultProcessor;
import ac.cult.cultac.checks.impl.aim.*;
import ac.cult.cultac.checks.impl.aim.processor.AimProcessor;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerThrow;
import ac.cult.cultac.checks.impl.badpackets.*;
import ac.cult.cultac.checks.impl.bedrock.BedrockMovement;
import ac.cult.cultac.checks.impl.breaking.*;
import ac.cult.cultac.checks.impl.chat.*;
import ac.cult.cultac.checks.impl.cloud.Cloud;
import ac.cult.cultac.checks.impl.cloud.CloudAutomation;
import ac.cult.cultac.checks.impl.cloud.CloudAutomationExperimental;
import ac.cult.cultac.checks.impl.cloud.CloudClient;
import ac.cult.cultac.checks.impl.cloud.CloudClientExperimental;
import ac.cult.cultac.checks.impl.cloud.CloudCombat;
import ac.cult.cultac.checks.impl.cloud.CloudCombatExperimental;
import ac.cult.cultac.checks.impl.cloud.CloudExploit;
import ac.cult.cultac.checks.impl.cloud.CloudExploitExperimental;
import ac.cult.cultac.checks.impl.combat.AutoCart;
import ac.cult.cultac.checks.impl.combat.AutoCartCycle;
import ac.cult.cultac.checks.impl.combat.BedrockEntityHitboxes;
import ac.cult.cultac.checks.impl.combat.BedrockEntityReach;
import ac.cult.cultac.checks.impl.combat.BedrockPlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.BedrockPlayerReach;
import ac.cult.cultac.checks.impl.combat.EntityHitboxes;
import ac.cult.cultac.checks.impl.combat.EntityReach;
import ac.cult.cultac.checks.impl.combat.FairReach;
import ac.cult.cultac.checks.impl.combat.MultiInteractA;
import ac.cult.cultac.checks.impl.combat.MultiInteractB;
import ac.cult.cultac.checks.impl.combat.PlayerHitboxes;
import ac.cult.cultac.checks.impl.combat.PlayerReach;
import ac.cult.cultac.checks.impl.combat.RidingInteract;
import ac.cult.cultac.checks.impl.combat.SelfInteract;
import ac.cult.cultac.checks.impl.crash.*;
import ac.cult.cultac.checks.impl.crystal.CrystalA;
import ac.cult.cultac.checks.impl.crystal.CrystalB;
import ac.cult.cultac.checks.impl.crystal.CrystalC;
import ac.cult.cultac.checks.impl.crystal.CrystalD;
import ac.cult.cultac.checks.impl.elytra.*;
import ac.cult.cultac.checks.impl.exploit.ExploitA;
import ac.cult.cultac.checks.impl.exploit.ExploitB;
import ac.cult.cultac.checks.impl.exploit.ExploitC;
import ac.cult.cultac.checks.impl.exploit.ExploitF;
import ac.cult.cultac.checks.impl.groundspoof.NoFallExecutor;
import ac.cult.cultac.checks.impl.misc.BrandSpoofA;
import ac.cult.cultac.checks.impl.misc.BrandSpoofB;
import ac.cult.cultac.checks.impl.misc.ClientBrand;
import ac.cult.cultac.checks.impl.misc.GhostBlockMitigation;
import ac.cult.cultac.checks.impl.misc.SkinBlinker;
import ac.cult.cultac.checks.impl.movement.GhostFriction;
import ac.cult.cultac.checks.impl.movement.SetbackBlocker;
import ac.cult.cultac.checks.impl.movement.VehiclePredictionRunner;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.ItemUseBurst;
import ac.cult.cultac.checks.impl.movement.timer.NegativeTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TickTimer;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.VehicleTimer;
import ac.cult.cultac.checks.impl.multiactions.*;
import ac.cult.cultac.checks.impl.packetorder.*;
import ac.cult.cultac.checks.impl.ping.PingA;
import ac.cult.cultac.checks.impl.ping.TransactionOrder;
import ac.cult.cultac.checks.impl.post.PostCheck;
import ac.cult.cultac.checks.impl.prediction.DebugHandler;
import ac.cult.cultac.checks.impl.prediction.FlagCaller;
import ac.cult.cultac.checks.impl.prediction.OffsetHandler;
import ac.cult.cultac.checks.impl.prediction.SuperDebug;
import ac.cult.cultac.checks.impl.prediction.checks.ItemUseDesync;
import ac.cult.cultac.checks.impl.prediction.checks.NoSlow;
import ac.cult.cultac.checks.impl.prediction.checks.Phase;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.*;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAutoJump;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfile;
import ac.cult.cultac.checks.impl.prediction.profile.MovementProfiles;
import ac.cult.cultac.checks.impl.prediction.runner.ExplosionHandler;
import ac.cult.cultac.checks.impl.prediction.runner.KnockbackHandler;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.checks.impl.scaffolding.*;
import ac.cult.cultac.checks.impl.sprint.*;
import ac.cult.cultac.checks.impl.vehicle.*;
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.AttackPlayerVisibility;
import ac.cult.cultac.checks.impl.visibility.BedrockAttackEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.BedrockAttackPlayerVisibility;
import ac.cult.cultac.checks.impl.visibility.BedrockBreakVisibility;
import ac.cult.cultac.checks.impl.visibility.BedrockPlaceVisibility;
import ac.cult.cultac.checks.impl.visibility.BreakVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractEntityVisibility;
import ac.cult.cultac.checks.impl.visibility.InteractPlayerVisibility;
import ac.cult.cultac.checks.impl.visibility.PlaceVisibility;
import ac.cult.cultac.checks.type.*;
import ac.cult.cultac.events.packets.*;
import ac.cult.cultac.network.PacketHandlerScanner;
import ac.cult.cultac.network.PacketReceiveHandler;
import ac.cult.cultac.network.PacketReceiveRoute;
import ac.cult.cultac.network.PacketRouteBuilder;
import ac.cult.cultac.network.PacketRouteBuilder.ReceiveStage;
import ac.cult.cultac.network.PacketSendRoute;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.PacketTypeTable;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPacket;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.anticheat.update.BlockBreak;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.anticheat.update.PositionUpdate;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.anticheat.update.RotationUpdate;
import ac.cult.cultac.utils.anticheat.update.VehiclePositionUpdate;
import ac.cult.cultac.utils.latency.CompensatedCooldown;
import ac.cult.cultac.utils.latency.CompensatedInventory;
import ac.cult.cultac.utils.latency.KeepAliveProcessor;
import ac.cult.cultac.utils.lists.EvictingQueue;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import com.google.common.collect.ClassToInstanceMap;
import com.google.common.collect.ImmutableClassToInstanceMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

public class CheckManager {
    private static final List<Class<? extends CheckListener>> SEND_DISPATCH_LISTENER_TYPES = List.of(
            CrashD.class,
            ActionManager.class,
            FairReach.class,
            PacketEntityReplication.class,
            PacketChangeGameState.class,
            CompensatedInventory.class,
            PacketPlayerAbilities.class,
            PacketServerTickingState.class,
            PacketWorldBorder.class,
            KeepAliveProcessor.class,
            BadPacketsO.class,
            BadPacketsP.class,
            BadPacketsM.class,
            AutoclickerThrow.class,
            PostCheck.class,
            ExplosionHandler.class,
            ClientBrand.class);

    private final CultPlayer player;

    final ClassToInstanceMap<CheckListener> packetChecks;
    final ClassToInstanceMap<CheckListener> positionCheck;
    final ClassToInstanceMap<RotationListener> rotationCheck;
    final ClassToInstanceMap<VehicleListener> vehicleCheck;
    final ClassToInstanceMap<CheckListener> identityChecks;
    final ClassToInstanceMap<CheckListener> prePredictionChecks;

    final ClassToInstanceMap<BlockPlaceCheck> blockPlaceCheck;
    final ClassToInstanceMap<PostPredictionListener> postPredictionCheck;
    final ClassToInstanceMap<PostPredictionListener> pseudoCheck;

    // Dispatch snapshots of the immutable maps above, in their iteration order.
    private final CheckListener[] positionUpdateListeners;
    private final RotationListener[] rotationListeners;
    private final VehicleListener[] vehicleListeners;
    private final BlockPlaceCheck[] blockPlaceListeners;
    private final PostPredictionListener[] predictionListeners;
    private final PostPredictionListener[] pseudoListeners;
    // The listeners of the arrays above that the movement loops call, as of the key below.
    private CheckListener[] runningPositionUpdateListeners;
    private RotationListener[] runningRotationListeners;
    private VehicleListener[] runningVehicleListeners;
    private PostPredictionListener[] runningPredictionListeners;
    private PostPredictionListener[] runningPseudoListeners;
    private int runningChanges;
    private boolean runningSkips;
    private boolean runningBedrock;
    private final Map<Class<?>, CheckListener> listenersByClass;
    private final PacketWorldBorder worldBorder;
    private final SetbackBlocker setbackBlocker;
    private final NoSlow noSlow;
    private final JavaAutoJump javaAutoJump;
    private final NoFallPseudo noFallPseudo;
    private final InvalidStep invalidStep;
    private final VerticalOffset verticalOffset;
    private final CompensatedCooldown compensatedCooldown;
    private final DebugHandler debugHandler;
    private final NoFallExecutor noFallExecutor;
    private final OffsetHandler offsetHandler;
    private final FairReach fairReach;
    private final Speed speed;
    private final Strafe strafe;

    List<BlockPlace> placesToCheck = new EvictingQueue<>(20);

    private final List<CheckListener> blockBreakListeners = new ArrayList<>();
    private final List<CheckListener> postFlyingBlockBreakListeners = new ArrayList<>();
    private final List<BlockBreak> breaksToCheck = new EvictingQueue<>(20);

    public final ClassToInstanceMap<CheckListener> allCheckListeners;

    public final Map<Class<? extends Check>, Check> allChecks = new HashMap<>();
    private final PacketHandlerScanner recordScanner;
    private final List<TickEndHandlerRegistration> tickEndHandlers = new ArrayList<>();
    // config.yml's skip-unheld-checks as the last punishments reload applied it.
    private boolean skipsUnheld;
    /** Set on the packet thread while a received tick end's handlers run; synthetic recovery cuts no capture frame. */
    private boolean dispatchingTickEnd;

    private PacketTypeTable<PacketReceiveRoute<Object>> earlyReceiveRoutes = PacketTypeTable.empty();
    private final List<DecodedPacketReceiveListener> decodedReceiveListeners = new ArrayList<>();
    private final List<CameraDetachListener> cameraDetachListeners = new ArrayList<>();
    private final List<RejectedTickListener> rejectedTickListeners = new ArrayList<>();
    private final List<PacketReceiveHandler<ServerboundPacket>> nonAsyncReceiveHandlers = new ArrayList<>();
    private PacketTypeTable<PacketReceiveRoute<Object>> prePredictionReceiveRoutes = PacketTypeTable.empty();
    private PacketTypeTable<PacketReceiveRoute<Object>> receiveRoutes = PacketTypeTable.empty();
    private PacketTypeTable<PacketSendRoute<Object>> sendRoutes = PacketTypeTable.empty();

    public Collection<Check> getAllChecks() {
        return allChecks.values();
    }

    public static List<PacketType<?>> sendDispatchPacketTypes(PacketRouteBuilder registrar) {
        LinkedHashSet<PacketType<?>> packetTypes = new LinkedHashSet<>();
        for (Class<? extends CheckListener> listenerType : SEND_DISPATCH_LISTENER_TYPES) {
            packetTypes.addAll(registrar.packetTypes(listenerType, PacketDirection.CLIENTBOUND));
        }
        return List.copyOf(packetTypes);
    }

    public CheckManager(CultPlayer player) {
        this.player = player;
        this.recordScanner = CultAPI.INSTANCE.getNetworkManager().dispatcher().scanner();

        packetChecks = buildPacketChecks(player);
        positionCheck = buildPositionChecks(player);
        rotationCheck = buildRotationChecks(player);
        vehicleCheck = buildVehicleChecks(player);
        identityChecks = buildIdentityChecks(player);
        postPredictionCheck = buildPostPredictionChecks(player);
        blockPlaceCheck = buildBlockPlaceChecks(player, packetChecks.getInstance(ClientVisibilityProcessor.class));
        prePredictionChecks = buildPrePredictionChecks(player);
        pseudoCheck = buildPseudoChecks(player);

        allCheckListeners = ImmutableClassToInstanceMap.<CheckListener>builder()
                .putAll(packetChecks)
                .putAll(positionCheck)
                .putAll(rotationCheck)
                .putAll(vehicleCheck)
                .putAll(identityChecks)
                .putAll(postPredictionCheck)
                .putAll(blockPlaceCheck)
                .putAll(prePredictionChecks)
                .putAll(pseudoCheck)
                .build();
        listenersByClass = new IdentityHashMap<>(allCheckListeners);
        worldBorder = getListener(PacketWorldBorder.class);
        setbackBlocker = getListener(SetbackBlocker.class);
        noSlow = getListener(NoSlow.class);
        javaAutoJump = getListener(JavaAutoJump.class);
        noFallPseudo = getListener(NoFallPseudo.class);
        invalidStep = getListener(InvalidStep.class);
        verticalOffset = getListener(VerticalOffset.class);
        compensatedCooldown = getListener(CompensatedCooldown.class);
        debugHandler = getListener(DebugHandler.class);
        noFallExecutor = getListener(NoFallExecutor.class);
        offsetHandler = getListener(OffsetHandler.class);
        fairReach = getListener(FairReach.class);

        List<CheckListener> positionUpdates = new ArrayList<>();
        for (var checks : List.of(prePredictionChecks, positionCheck, packetChecks)) {
            for (CheckListener check : checks.values()) {
                if (overridesPositionUpdate(check)) positionUpdates.add(check);
            }
        }
        positionUpdateListeners = positionUpdates.toArray(CheckListener[]::new);

        List<RotationListener> rotations = new ArrayList<>(rotationCheck.values());
        for (BlockPlaceCheck check : blockPlaceCheck.values()) {
            if (check instanceof RotationListener rotationListener) rotations.add(rotationListener);
        }
        rotationListeners = rotations.toArray(RotationListener[]::new);
        vehicleListeners = vehicleCheck.values().toArray(VehicleListener[]::new);
        blockPlaceListeners = blockPlaceCheck.values().toArray(BlockPlaceCheck[]::new);

        List<PostPredictionListener> predictions = new ArrayList<>();
        for (PostPredictionListener check : postPredictionCheck.values()) {
            if (overridesPredictionComplete(check)) predictions.add(check);
        }
        predictionListeners = predictions.toArray(PostPredictionListener[]::new);
        List<PostPredictionListener> pseudos = new ArrayList<>();
        for (PostPredictionListener check : pseudoCheck.values()) {
            if (overridesPredictionComplete(check)) pseudos.add(check);
        }
        pseudoListeners = pseudos.toArray(PostPredictionListener[]::new);

        for (CheckListener listener : allCheckListeners.values()) {
            if (listener instanceof BlockBreakListener) {
                blockBreakListeners.add(listener);
            }
            if (listener instanceof PostFlyingBlockBreakListener) {
                postFlyingBlockBreakListeners.add(listener);
            }
        }

        registerLoopListeners();
        var registrations = new PacketRegistrations(recordScanner);
        registerPacketDispatch(registrations);
        validatePacketDispatchCoverage(registrations);
        buildPacketRoutes(registrations);

        for (CheckListener listener : allCheckListeners.values()) {
            if (listener instanceof Check check) {
                allChecks.put(check.getClass(), check);
                check.reload();
            } else if (listener instanceof CultProcessor processor) {
                processor.reload();
            }
        }
        speed = getCheck(Speed.class);
        strafe = getCheck(Strafe.class);
    }

    // Keys each listener by its concrete class, preserving list order in the resulting map.
    @SuppressWarnings("unchecked")
    private static <T> ClassToInstanceMap<T> listenerMap(List<? extends T> listeners) {
        ImmutableClassToInstanceMap.Builder<T> builder = ImmutableClassToInstanceMap.builder();
        for (T listener : listeners) {
            // Guava's put(Class<S>, S) ties key and value to the same type variable; the
            // wildcard cast broke that inference on this Guava version, so cast to Class<T>.
            builder.put((Class<T>) listener.getClass(), listener);
        }
        return builder.build();
    }

    // Packet-dispatched listeners. SetbackBlocker must stay last in this map: while it
    // blocks packets, no check after it is allowed to observe the packet.
    private static ClassToInstanceMap<CheckListener> buildPacketChecks(CultPlayer player) {
        var visibility = new ClientVisibilityProcessor(player);
        return listenerMap(List.<CheckListener>of(
                new SimulationProcessor(player),
                player.actionManager,
                player.pluginChannelManager,
                new PlayerReach(player, visibility),
                new EntityReach(player, visibility),
                new BedrockPlayerReach(player, visibility),
                new BedrockEntityReach(player, visibility),
                visibility,
                new PlaceVisibility(player, visibility),
                new BreakVisibility(player, visibility),
                new AttackPlayerVisibility(player, visibility),
                new AttackEntityVisibility(player, visibility),
                new InteractEntityVisibility(player, visibility),
                new InteractPlayerVisibility(player, visibility),
                new RidingInteract(player, visibility),
                new PlayerHitboxes(player),
                new EntityHitboxes(player),
                new BedrockPlayerHitboxes(player),
                new BedrockEntityHitboxes(player),
                new BedrockAttackPlayerVisibility(player),
                new BedrockAttackEntityVisibility(player),
                new BedrockPlaceVisibility(player),
                new BedrockBreakVisibility(player),
                new FairReach(player, visibility),
                player.packetEntityReplication,
                new PacketChangeGameState(player),
                new CompensatedInventory(player),
                new PacketPlayerAbilities(player),
                new PacketServerTickingState(player),
                new PacketWorldBorder(player),
                player.keepAliveProcessor,
                new ChatA(player),
                new ChatB(player),
                new ChatC(player),
                new ChatD(player),
                new ChatE(player),
                new ClientBrand(player),
                new SkinBlinker(player),
                new BrandSpoofA(player),
                new BrandSpoofB(player),
                new NoFallExecutor(player),
                new PingA(player),
                new TransactionOrder(player),
                new BadPacketsO(player),
                new BadPacketsA(player),
                new BadPacketsB(player),
                new BadPacketsC(player),
                new BadPacketsD(player),
                new BadPacketsE(player),
                new BadPacketsF(player),
                new BadPacketsG(player),
                new BadPacketsI(player),
                new BadPacketsJ(player),
                new BadPacketsVehicle(player),
                new BadPacketsK(player),
                new BadPacketsL(player),
                new BadPacketsM(player),
                new BadPacketsN(player),
                new BadPacketsP(player),
                new BadPacketsQ(player),
                new BadPacketsR(player),
                new BadPacketsT(player),
                new BadPacketsU(player),
                new BadPacketsV(player),
                new FreecamA(player),
                new BadPacketsW(player),
                new BadPacketsY(player),
                new BadPacketsWindow(player),
                new BadPacketsZ(player),
                player.packetOrderProcessor,
                new PacketOrderB(player),
                new PacketOrderC(player),
                new PacketOrderD(player),
                new PacketOrderF(player),
                new PacketOrderG(player),
                new PacketOrderH(player),
                new PacketOrderJ(player, visibility),
                new PacketOrderK(player),
                new PacketOrderL(player),
                new PacketOrderM(player),
                new PacketOrderO(player),
                new SelfInteract(player),
                new MultiActionsA(player),
                new MultiActionsB(player),
                new MultiActionsC(player),
                new MultiActionsD(player),
                new AutoCart(player),
                new AutoCartCycle(player),
                new MultiActionsE(player),
                new MultiActionsH(player),
                new MultiActionsI(player),
                new MultiActionsJ(player),
                new MultiActionsL(player),
                new MultiActionsM(player),
                new MultiActionsN(player),
                new MultiActionsP(player),
                new MultiActionsQ(player),
                new MultiActionsR(player),
                new MultiActionsS(player),
                new MultiActionsT(player),
                new MultiActionsU(player),
                new MultiActionsV(player),
                new MultiInteractA(player),
                new CrystalB(player),
                new CrystalC(player),
                new CrystalD(player),
                new MultiInteractB(player),
                player.openWindow,
                new VehicleGround(player),
                new VehicleD(player),
                new VehicleE(player),
                new VehicleF(player),
                new AirLiquidBreak(player),
                new WrongBreak(player),
                new RotationBreak(player, visibility),
                new FastBreak(player),
                new NoSwingBreak(player),
                new FarBreak(player, visibility),
                new PositionBreakA(player, visibility),
                new PositionBreakB(player),
                new MultiBreak(player),
                new AutoclickerLimit(player),
                new AutoclickerThrow(player),
                new SetbackBlocker(player)));
    }

    private static ClassToInstanceMap<CheckListener> buildPositionChecks(CultPlayer player) {
        return listenerMap(List.<CheckListener>of(new CompensatedCooldown(player)));
    }

    private static ClassToInstanceMap<RotationListener> buildRotationChecks(CultPlayer player) {
        return listenerMap(List.<RotationListener>of(
                // AimProcessor attaches itself to the update before dependent checks consume it.
                new AimProcessor(player),
                new AimModulo360(player),
                new AimDuplicateLook(player),
                new ExploitF(player),
                new MultiActionsO(player)));
    }

    private static ClassToInstanceMap<VehicleListener> buildVehicleChecks(CultPlayer player) {
        return listenerMap(List.<VehicleListener>of(new VehiclePredictionRunner(player)));
    }

    // Runtime check identities which deliberately own no callback in the
    // baseline. Keeping them out of callback lists preserves registration and
    // configuration without inventing behavior.
    private static ClassToInstanceMap<CheckListener> buildIdentityChecks(CultPlayer player) {
        return listenerMap(List.<CheckListener>of(
                new VehicleC(player),
                new BedrockMovement(player),
                new Cloud(player),
                new CloudCombat(player),
                new CloudCombatExperimental(player),
                new CloudAutomation(player),
                new CloudAutomationExperimental(player),
                new CloudClient(player),
                new CloudClientExperimental(player),
                new CloudExploit(player),
                new CloudExploitExperimental(player)));
    }

    private static ClassToInstanceMap<PostPredictionListener> buildPostPredictionChecks(CultPlayer player) {
        return listenerMap(List.<PostPredictionListener>of(
                player.getGhostBlockMitigator(),
                // Before every listener that shows the Cult Log identifier: the first one to show it builds the log.
                new SuperDebug(player),
                new FlagCaller(player),
                new NoSlow(player),
                player.getItemUseDesync(),
                player.itemUseBurst,
                new Phase(player),
                new PostCheck(player),
                new OffsetHandler(player),
                new NegativeTimerCheck(player),
                new DebugHandler(player),
                new SetbackTeleportUtil(player), // setback state depends on current friction
                player.knockbackHandler,
                player.explosionHandler,
                player.keepSprint,
                new GhostFriction(player),
                player.compensatedFireworks,
                player.lastInstanceManager,
                new PacketOrderE(player),
                new PacketOrderI(player),
                new BadPacketsX(player),
                new SprintA(player),
                new SprintB(player),
                new SprintC(player),
                new SprintD(player),
                new SprintE(player),
                new SprintF(player),
                new SprintG(player),
                new SprintH(player),
                new SprintJ(player),
                new ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAutoJump(player),
                new ElytraA(player),
                new ElytraB(player),
                new ElytraC(player),
                new ElytraD(player),
                new ElytraE(player),
                new ElytraF(player),
                new ElytraG(player),
                new ElytraH(player),
                new ElytraI(player),
                new ElytraJ(player)));
    }

    private static ClassToInstanceMap<BlockPlaceCheck> buildBlockPlaceChecks(
            CultPlayer player, ClientVisibilityProcessor visibility) {
        return listenerMap(List.<BlockPlaceCheck>of(
                new BadPacketsH(player),
                new InvalidPlaceA(player),
                new AirLiquidPlace(player),
                new MultiPlace(player),
                new MultiActionsF(player),
                new CrystalA(player),
                new MultiActionsG(player),
                new MultiActionsK(player),
                new CrashG(player),
                new FarPlace(player, visibility),
                new FabricatedPlace(player),
                new RotationPlace(player, visibility),
                new PacketOrderN(player),
                new DuplicateRotPlace(player),
                new GhostBlockMitigation(player)));
    }

    private static ClassToInstanceMap<CheckListener> buildPrePredictionChecks(CultPlayer player) {
        return listenerMap(List.<CheckListener>of(
                new TimerCheck(player),
                new TickTimer(player),
                new DumbTimer(player),
                new CrashA(player),
                new CrashB(player),
                new CrashC(player),
                new CrashD(player),
                new CrashE(player),
                new CrashF(player),
                new CrashH(player),
                new CrashI(player),
                new ExploitA(player),
                new ExploitB(player),
                new ExploitC(player),
                new VehicleTimer(player)));
    }

    private static ClassToInstanceMap<PostPredictionListener> buildPseudoChecks(CultPlayer player) {
        return listenerMap(List.<PostPredictionListener>of(
                new InvalidStep(player),
                new NoSneakSlow(player),
                new InputKeys(player),
                new OmniSprint(player),
                new NoFallPseudo(player),
                new VerticalOffset(player),
                new ElytraPseudo(player),
                new RiptideOffset(player),
                new VehicleOffset(player),
                new BoatPseudo(player),
                new HappyGhastPseudo(player),
                new Speed(player),
                new Strafe(player),
                new Angle(player)));
    }

    private void registerPacketDispatch(PacketRegistrations registrations) {
        // These callbacks were pre-Via in the committed listener. The raw
        // packet identity is unavailable here, but decoded cancellation and
        // relative ordering are preserved ahead of every ordinary processor.
        registerEarlyReceive(registrations, packetChecks.get(ChatA.class));
        registerEarlyReceive(registrations, packetChecks.get(ChatB.class));
        registerEarlyReceive(registrations, packetChecks.get(ChatC.class));
        registerEarlyReceive(registrations, packetChecks.get(ChatD.class));
        registerEarlyReceive(registrations, packetChecks.get(ChatE.class));
        for (Class<? extends CheckListener> type : List.of(
                MultiActionsI.class,
                MultiActionsJ.class,
                MultiActionsM.class,
                MultiActionsN.class,
                MultiActionsP.class,
                MultiActionsQ.class,
                MultiActionsR.class,
                MultiActionsT.class,
                MultiActionsU.class,
                MultiActionsV.class)) {
            registerEarlyReceive(registrations, packetChecks.get(type));
        }
        registerEarlyReceive(registrations, postPredictionCheck.get(SprintH.class));
        registerEarlyReceive(registrations, postPredictionCheck.get(SprintJ.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsA.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsC.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsF.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsG.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsI.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsK.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsM.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsU.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsW.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsY.class));
        registerEarlyReceive(registrations, packetChecks.get(BadPacketsZ.class));
        registerEarlyReceive(registrations, packetChecks.get(PacketOrderB.class));
        registerEarlyReceive(registrations, packetChecks.get(PacketOrderC.class));
        registerEarlyReceive(registrations, packetChecks.get(PacketOrderD.class));
        registerEarlyReceive(registrations, packetChecks.get(SelfInteract.class));
        registerEarlyReceive(registrations, packetChecks.get(MultiActionsA.class));
        registerEarlyReceive(registrations, packetChecks.get(MultiActionsE.class));
        registerEarlyReceive(registrations, packetChecks.get(AirLiquidBreak.class));
        registerEarlyReceive(registrations, packetChecks.get(FastBreak.class));
        registerEarlyReceive(registrations, packetChecks.get(MultiBreak.class));
        registerEarlyReceive(registrations, packetChecks.get(NoSwingBreak.class));

        registerPreReceive(registrations, prePredictionChecks.get(TimerCheck.class));
        registerPreReceive(registrations, prePredictionChecks.get(TickTimer.class));
        // Use, release and slot packets are timed at arrival, before other handlers mutate state.
        registerPreReceive(registrations, postPredictionCheck.get(ItemUseBurst.class));
        // A use is classified by the stack its hand held before the client's own use changed it.
        registerPreReceive(registrations, packetChecks.get(AutoCartCycle.class));
        registerPreReceive(registrations, prePredictionChecks.get(DumbTimer.class));
        registerPreReceive(registrations, prePredictionChecks.get(CrashA.class));
        registerPreReceive(registrations, prePredictionChecks.get(CrashI.class));
        registerPreReceive(registrations, prePredictionChecks.get(VehicleTimer.class));
        registerPreReceive(registrations, packetChecks.get(SetbackBlocker.class));
        registerEarlyReceive(registrations, packetChecks.get(ClientVisibilityProcessor.class));
        registerEarlyReceive(registrations, packetChecks.get(PlaceVisibility.class));
        registerEarlyReceive(registrations, packetChecks.get(BreakVisibility.class));
        registerEarlyReceive(registrations, packetChecks.get(AttackPlayerVisibility.class));
        registerEarlyReceive(registrations, packetChecks.get(AttackEntityVisibility.class));
        registerEarlyReceive(registrations, packetChecks.get(InteractEntityVisibility.class));
        registerEarlyReceive(registrations, packetChecks.get(InteractPlayerVisibility.class));
        registerEarlyReceive(registrations, packetChecks.get(RidingInteract.class));

        registerReceive(registrations, packetChecks.get(SimulationProcessor.class));
        registerReceive(registrations, packetChecks.get(ActionManager.class));
        registerReceive(registrations, packetChecks.get(PluginChannelManager.class));
        registerReceive(registrations, packetChecks.get(PlayerReach.class));
        registerReceive(registrations, packetChecks.get(EntityReach.class));
        registerReceive(registrations, packetChecks.get(BedrockPlayerReach.class));
        registerReceive(registrations, packetChecks.get(BedrockEntityReach.class));
        registerReceive(registrations, packetChecks.get(FairReach.class));
        registerReceive(registrations, packetChecks.get(BadPacketsWindow.class));
        registerReceive(registrations, packetChecks.get(CompensatedInventory.class));
        registerReceive(registrations, packetChecks.get(PacketPlayerAbilities.class));
        registerReceive(registrations, packetChecks.get(KeepAliveProcessor.class));
        registerReceive(registrations, packetChecks.get(BadPacketsO.class));
        registerReceive(registrations, packetChecks.get(ClientBrand.class));
        registerReceive(registrations, packetChecks.get(SkinBlinker.class));
        registerReceive(registrations, packetChecks.get(BrandSpoofA.class));
        registerReceive(registrations, packetChecks.get(NoFallExecutor.class));
        registerReceive(registrations, prePredictionChecks.get(ExploitA.class));
        registerReceive(registrations, prePredictionChecks.get(ExploitB.class));
        registerReceive(registrations, packetChecks.get(BadPacketsD.class));
        registerReceive(registrations, packetChecks.get(BadPacketsE.class));
        registerReceive(registrations, packetChecks.get(BadPacketsJ.class));
        registerReceive(registrations, packetChecks.get(AutoclickerThrow.class));
        registerReceive(registrations, packetChecks.get(BadPacketsL.class));
        registerReceive(registrations, packetChecks.get(BadPacketsP.class));
        registerReceive(registrations, packetChecks.get(BadPacketsQ.class));
        registerReceive(registrations, packetChecks.get(BadPacketsR.class));
        registerReceive(registrations, packetChecks.get(BadPacketsT.class));
        registerReceive(registrations, packetChecks.get(BadPacketsV.class));
        registerReceive(registrations, packetChecks.get(FreecamA.class));
        registerReceive(registrations, blockPlaceCheck.get(BadPacketsH.class));
        registerReceive(registrations, packetChecks.get(PacketOrderProcessor.class));
        registerReceive(registrations, packetChecks.get(MultiActionsC.class));
        registerReceive(registrations, packetChecks.get(MultiActionsD.class));
        registerReceive(registrations, packetChecks.get(VehicleD.class));
        registerReceive(registrations, packetChecks.get(VehicleE.class));
        registerReceive(registrations, packetChecks.get(VehicleF.class));
        registerReceive(registrations, packetChecks.get(PositionBreakA.class));
        registerReceive(registrations, packetChecks.get(AutoclickerLimit.class));
        registerReceive(registrations, prePredictionChecks.get(CrashB.class));
        registerReceive(registrations, prePredictionChecks.get(CrashD.class));
        registerReceive(registrations, prePredictionChecks.get(CrashE.class));
        registerReceive(registrations, prePredictionChecks.get(CrashF.class));
        registerReceive(registrations, blockPlaceCheck.get(CrashG.class));
        registerReceive(registrations, prePredictionChecks.get(CrashH.class));

        registerReceive(registrations, postPredictionCheck.get(Phase.class));
        registerReceive(registrations, postPredictionCheck.get(PostCheck.class));
        // AimDuplicateLook (rotation listener) declares no packet handlers; registering it for
        // receive dispatch would throw in registerReceive at CheckManager construction.
        registerReceive(registrations, postPredictionCheck.get(NegativeTimerCheck.class));

        for (Class<? extends CheckListener> type : List.of(
                PacketOrderE.class,
                PacketOrderF.class,
                PacketOrderG.class,
                PacketOrderH.class,
                PacketOrderI.class,
                PacketOrderJ.class,
                PacketOrderK.class,
                PacketOrderL.class,
                PacketOrderM.class,
                PacketOrderO.class,
                BadPacketsX.class,
                MultiInteractA.class,
                MultiInteractB.class,
                ElytraB.class,
                ElytraC.class,
                ElytraD.class,
                ElytraE.class,
                ElytraF.class,
                ElytraG.class,
                ElytraH.class,
                ElytraI.class,
                ElytraJ.class)) {
            registerReceive(registrations, allCheckListeners.get(type));
        }
        for (Class<? extends BlockPlaceCheck> type :
                List.of(MultiPlace.class, MultiActionsF.class, MultiActionsG.class, PacketOrderN.class)) {
            registerReceive(registrations, blockPlaceCheck.get(type));
        }

        for (Class<? extends CheckListener> listenerType : SEND_DISPATCH_LISTENER_TYPES) {
            registerSend(registrations, allCheckListeners.get(listenerType));
        }
    }

    /** The listener loops, built once: each reads {@link #skipsUnheld()} itself, so rebuilt routes leave them be. */
    private void registerLoopListeners() {
        registerDecodedReceive(packetChecks.get(MultiActionsS.class));
        registerCameraDetach(packetChecks.get(BadPacketsJ.class));
        registerDecodedReceive(packetChecks.get(PacketOrderProcessor.class));
        registerCameraDetach(postPredictionCheck.get(BadPacketsX.class));
        registerCameraDetach(postPredictionCheck.get(ElytraC.class));

        registerRejectedTick(packetChecks.get(PacketOrderProcessor.class));
        registerRejectedTick(packetChecks.get(VehicleF.class));
        registerRejectedTick(packetChecks.get(AutoclickerThrow.class));
        registerRejectedTick(packetChecks.get(PlayerReach.class));
        registerRejectedTick(packetChecks.get(EntityReach.class));
        registerRejectedTick(packetChecks.get(ClientVisibilityProcessor.class));
        for (Class<? extends CheckListener> type : List.of(
                PacketOrderI.class,
                PacketOrderM.class,
                PacketOrderO.class,
                BadPacketsE.class,
                BadPacketsR.class,
                BadPacketsX.class,
                MultiInteractA.class,
                MultiInteractB.class,
                ElytraB.class,
                ElytraC.class)) {
            registerRejectedTick(allCheckListeners.get(type));
        }
        registerRejectedTick(packetChecks.get(AutoclickerLimit.class));
        registerRejectedTick(postPredictionCheck.get(PostCheck.class));
        registerRejectedTick(rotationCheck.get(MultiActionsO.class));
        for (Class<? extends BlockPlaceCheck> type :
                List.of(MultiPlace.class, MultiActionsF.class, PacketOrderN.class)) {
            registerRejectedTick(blockPlaceCheck.get(type));
        }

        registerTickEnd(packetChecks.get(ActionManager.class));
        registerTickEnd(packetChecks.get(PlayerReach.class));
        registerTickEnd(packetChecks.get(EntityReach.class));
        registerTickEnd(packetChecks.get(BedrockPlayerReach.class));
        registerTickEnd(packetChecks.get(BedrockEntityReach.class));
        registerTickEnd(packetChecks.get(ClientVisibilityProcessor.class));
        registerTickEnd(vehicleCheck.get(VehiclePredictionRunner.class));
        // MCP-Reborn Minecraft#tick computes the attack hit result before
        // ClientLevel#tickEntities interpolates remote entities, then sends
        // ServerboundClientTickEndPacket. The reach checks consume queued attacks first;
        // entity interpolation advances afterward for the next client tick.
        registerTickEnd(packetChecks.get(PacketEntityReplication.class));
        registerTickEnd(packetChecks.get(SimulationProcessor.class));
        registerTickEnd(postPredictionCheck.get(ItemUseDesync.class));
        registerTickEnd(postPredictionCheck.get(ItemUseBurst.class));
        registerTickEnd(packetChecks.get(AutoclickerLimit.class));
        registerTickEnd(packetChecks.get(PacketWorldBorder.class));
        registerTickEnd(positionCheck.get(CompensatedCooldown.class));
        registerTickEnd(packetChecks.get(MultiActionsH.class));
        registerTickEnd(postPredictionCheck.get(SprintH.class));
        registerTickEnd(postPredictionCheck.get(SprintJ.class));
        registerTickEnd(rotationCheck.get(MultiActionsO.class));
        registerTickEnd(rotationCheck.get(AimModulo360.class));
        registerTickEnd(packetChecks.get(BadPacketsJ.class));
        registerTickEnd(packetChecks.get(AutoclickerThrow.class));
        registerTickEnd(player.openWindow);
    }

    private void registerPreReceive(PacketRegistrations registrations, CheckListener listener) {
        registerReceive(registrations.prePredictionReceive, registrations.receiveListeners, listener);
    }

    private void registerEarlyReceive(PacketRegistrations packetRegistrations, CheckListener listener) {
        if (listener == null || !shouldRegister(listener)) {
            return;
        }
        packetRegistrations.receiveListeners.add(listener);

        List<PacketHandlerScanner.ReceiveRegistration> registrations =
                recordScanner.receiveHandlers(listener, dispatchGate(listener));
        if (registrations.isEmpty()) {
            if (!recordScanner.hasReceiveHandlerDeclaration(listener.getClass())) {
                throw new IllegalStateException("No receive @CultPacketHandler methods on "
                        + listener.getClass().getName());
            }
            return;
        }

        for (PacketHandlerScanner.ReceiveRegistration registration : registrations) {
            packetRegistrations.receive.receiveRoute(
                    registration.packetType(),
                    PacketListenerPriority.NORMAL,
                    registration.handler(),
                    ReceiveStage.EARLY);
        }
    }

    private void registerNonAsyncReceive(CheckListener listener, PacketReceiveHandler<ServerboundPacket> handler) {
        if (listener == null || !shouldRegister(listener)) {
            return;
        }
        nonAsyncReceiveHandlers.add((event, player, packet) -> {
            if ((!skipsUnheld || runs(listener)) && shouldDispatch(listener)) {
                handler.handle(event, player, packet);
            }
        });
    }

    private void registerDecodedReceive(CheckListener listener) {
        if (listener == null || !shouldRegister(listener)) {
            return;
        }
        if (!(listener instanceof DecodedPacketReceiveListener decodedListener)) {
            throw new IllegalStateException(
                    listener.getClass().getName() + " is not a decoded packet receive listener");
        }
        decodedReceiveListeners.add(decodedListener);
    }

    private void registerCameraDetach(CheckListener listener) {
        if (listener == null || !shouldRegister(listener)) {
            return;
        }
        if (!(listener instanceof CameraDetachListener cameraListener)) {
            throw new IllegalStateException(listener.getClass().getName() + " is not a camera detach listener");
        }
        cameraDetachListeners.add(cameraListener);
    }

    private void registerRejectedTick(CheckListener listener) {
        if (listener == null || !shouldRegister(listener)) {
            return;
        }
        if (!(listener instanceof RejectedTickListener rejectedListener)) {
            throw new IllegalStateException(
                    listener.getClass().getName() + " is not a rejected tick listener");
        }
        rejectedTickListeners.add(rejectedListener);
    }

    private void registerReceive(PacketRegistrations registrations, CheckListener listener) {
        registerReceive(registrations.receive, registrations.receiveListeners, listener);
    }

    private void registerSend(PacketRegistrations registrations, CheckListener listener) {
        registerSend(registrations.send, registrations.sendListeners, listener);
    }

    private void registerTickEnd(CheckListener listener) {
        if (listener == null) {
            return;
        }
        if (!shouldRegister(listener)) {
            return;
        }
        if (!(listener instanceof ClientTickEndListener tickEndListener)) {
            throw new IllegalStateException(listener.getClass().getName() + " is not a client tick-end listener");
        }
        tickEndHandlers.add(new TickEndHandlerRegistration(tickEndListener));
    }

    private void registerReceive(
            PacketRouteBuilder handlers, Set<CheckListener> registeredListeners, CheckListener listener) {
        if (listener == null) {
            return;
        }
        if (!shouldRegister(listener)) {
            return;
        }
        registeredListeners.add(listener);

        List<PacketHandlerScanner.ReceiveRegistration> registrations =
                recordScanner.receiveHandlers(listener, dispatchGate(listener));
        if (registrations.isEmpty()) {
            if (!recordScanner.hasReceiveHandlerDeclaration(listener.getClass())) {
                throw new IllegalStateException("No receive @CultPacketHandler methods on "
                        + listener.getClass().getName());
            }
            return;
        }
        for (PacketHandlerScanner.ReceiveRegistration registration : registrations) {
            handlers.receiveRoute(
                    registration.packetType(),
                    PacketListenerPriority.NORMAL,
                    registration.handler(),
                    ReceiveStage.ORDINARY);
        }
    }

    private void registerSend(
            PacketRouteBuilder handlers, Set<CheckListener> registeredListeners, CheckListener listener) {
        if (listener == null) {
            return;
        }
        if (!shouldRegister(listener)) {
            return;
        }
        registeredListeners.add(listener);

        List<PacketHandlerScanner.SendRegistration> registrations =
                recordScanner.sendHandlers(listener, dispatchGate(listener));
        if (registrations.isEmpty()) {
            if (!recordScanner.hasSendHandlerDeclaration(listener.getClass())) {
                throw new IllegalStateException("No send @CultPacketHandler methods on "
                        + listener.getClass().getName());
            }
            return;
        }
        for (PacketHandlerScanner.SendRegistration registration : registrations) {
            handlers.sendRoute(registration.packetType(), PacketListenerPriority.NORMAL, registration.handler());
        }
    }

    private void validatePacketDispatchCoverage(PacketRegistrations registrations) {
        List<String> missing = new ArrayList<>();
        for (CheckListener listener : allCheckListeners.values()) {
            if (!shouldRegister(listener)) {
                continue;
            }
            if (recordScanner.hasReceiveHandlerDeclaration(listener.getClass())
                    && !registrations.receiveListeners.contains(listener)) {
                missing.add(listener.getClass().getName() + " receive");
            }
            if (recordScanner.hasSendHandlerDeclaration(listener.getClass())
                    && !registrations.sendListeners.contains(listener)) {
                missing.add(listener.getClass().getName() + " send");
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Unregistered packet handler declarations: " + String.join(", ", missing));
        }
    }

    private void buildPacketRoutes(PacketRegistrations registrations) {
        earlyReceiveRoutes = PacketTypeTable.of(registrations.receive.receiveRoutes(ReceiveStage.EARLY));
        prePredictionReceiveRoutes =
                PacketTypeTable.of(registrations.prePredictionReceive.receiveRoutes(ReceiveStage.ORDINARY));
        receiveRoutes = PacketTypeTable.of(registrations.receive.receiveRoutes(ReceiveStage.ORDINARY));
        sendRoutes = PacketTypeTable.of(registrations.send.sendRoutes());
    }

    /** False only when the callback resolves to an interface's empty default, so skipping the call is a no-op. */
    static boolean overridesPositionUpdate(CheckListener listener) {
        return OVERRIDES_POSITION_UPDATE.get(listener.getClass());
    }

    /** False only when the callback resolves to the interface's empty default, so skipping the call is a no-op. */
    static boolean overridesPredictionComplete(PostPredictionListener listener) {
        return OVERRIDES_PREDICTION_COMPLETE.get(listener.getClass());
    }

    private static final ClassValue<Boolean> OVERRIDES_POSITION_UPDATE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return callbackOwner(type, "onPositionUpdate", PositionUpdate.class) != CheckListener.class;
        }
    };

    private static final ClassValue<Boolean> OVERRIDES_PREDICTION_COMPLETE = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return callbackOwner(type, "onPredictionComplete", PredictionComplete.class)
                    != PostPredictionListener.class;
        }
    };

    private static Class<?> callbackOwner(Class<?> type, String name, Class<?>... parameters) {
        try {
            return type.getMethod(name, parameters).getDeclaringClass();
        } catch (NoSuchMethodException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private boolean shouldRegister(CheckListener listener) {
        return !(listener instanceof Check check) || !player.isBedrockMovement() || check.isBedrockSupported();
    }

    private boolean shouldDispatch(CheckListener listener) {
        return shouldRegister(listener);
    }

    /** Whether {@code listener}'s handlers run whatever the player: false only for a check {@link Check#runs} stops. */
    private static boolean runs(Object listener) {
        return !(listener instanceof Check check) || check.runs();
    }

    /** Whether some of the player's checks may have stopped; while false every listener runs. */
    public boolean skipsUnheld() {
        return skipsUnheld;
    }

    /**
     * Sets {@link #skipsUnheld()}, on the player's packet owner. The route gates ask a check whether it runs only while
     * it is set, so a change rebuilds the routes.
     */
    public void skipUnheld(boolean skip) {
        if (skip == skipsUnheld) return;
        skipsUnheld = skip;
        var registrations = new PacketRegistrations(recordScanner);
        registerPacketDispatch(registrations);
        buildPacketRoutes(registrations);
    }

    /** {@link #shouldDispatch} for a player on Bedrock movement; for any other player it is true. */
    private static boolean dispatchesOnBedrock(CheckListener listener) {
        return !(listener instanceof Check check) || check.isBedrockSupported();
    }

    /**
     * Rebuilds the running movement listeners when a check started or stopped running, {@link #skipsUnheld()} changed
     * or the player's movement platform did; each keeps its dispatch array's order.
     */
    private void refreshRunningListeners() {
        int changes = Check.runsChanges();
        boolean skips = skipsUnheld;
        boolean bedrock = player.isBedrockMovement();
        if (runningPositionUpdateListeners != null
                && changes == runningChanges
                && skips == runningSkips
                && bedrock == runningBedrock) return;
        runningChanges = changes;
        runningSkips = skips;
        runningBedrock = bedrock;
        runningPositionUpdateListeners = running(positionUpdateListeners, skips, bedrock, null);
        runningRotationListeners = running(rotationListeners, skips, bedrock, null);
        runningVehicleListeners = running(vehicleListeners, skips, bedrock, null);
        runningPredictionListeners = running(predictionListeners, skips, bedrock, null);
        runningPseudoListeners = running(pseudoListeners, skips, bedrock, MovementProfiles.forPlayer(player));
    }

    /** The listeners a loop over {@code listeners} calls, in order; {@code pseudo} also filters pseudo checks. */
    private static <T extends CheckListener> T[] running(
            T[] listeners, boolean skips, boolean bedrock, MovementProfile pseudo) {
        T[] running = Arrays.copyOf(listeners, listeners.length);
        int size = 0;
        for (T listener : listeners) {
            if (skips && !runs(listener) || bedrock && !dispatchesOnBedrock(listener)) continue;
            if (pseudo != null && !pseudo.shouldRunPseudoCheck(listener.getClass())) continue;
            running[size++] = listener;
        }
        return Arrays.copyOf(running, size);
    }

    /**
     * {@link #shouldDispatch} of {@code listener} as a route gate, and while {@link #skipsUnheld()} whether it runs;
     * null where that is true whatever the player.
     */
    private BooleanSupplier dispatchGate(CheckListener listener) {
        if (!(listener instanceof Check check)) return null;
        boolean always = ALWAYS_BEDROCK_SUPPORTED.get(check.getClass());
        if (!skipsUnheld || check.runsUnheld()) return always ? null : () -> shouldDispatch(listener);
        return always ? check::runs : () -> check.runs() && shouldDispatch(listener);
    }

    /** Check's own {@code isBedrockSupported} reads only the class annotation, which a defined class keeps. */
    private static final ClassValue<Boolean> ALWAYS_BEDROCK_SUPPORTED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return callbackOwner(type, "isBedrockSupported") == Check.class
                    && type.isAnnotationPresent(BedrockSupported.class);
        }
    };

    public void reload() {
        for (CheckListener value : allCheckListeners.values()) {
            if (value instanceof CultProcessor) {
                CultProcessor processor = (CultProcessor) value;
                processor.reload();
            }
        }
    }

    /**
     * A Bedrock client tick's end, when the Geyser bridge has handled its PlayerAuthInput. As at a Java tick end, the
     * reach checks first measure the attacks sent since the last one, then the block uses the client's tick made are
     * judged from the path through this tick, then remote actors take their lerp step.
     */
    public void endBedrockClientTick() {
        player.packetStateData.localPlayerTickedSinceSpawn = true;
        getListener(BedrockPlayerReach.class).endClientTick();
        getListener(BedrockEntityReach.class).endClientTick();
        getListener(BedrockPlaceVisibility.class).endClientTick();
        getListener(PacketEntityReplication.class).tickBedrockClient();
    }

    @SuppressWarnings("unchecked")
    public <T extends CheckListener> T getListener(Class<T> check) {
        return (T) listenersByClass.get(check);
    }

    @SuppressWarnings("unchecked")
    public <T extends Check> T getCheck(Class<T> check) {
        return (T) allChecks.get(check);
    }

    public void dispatchPrePredictionReceive(final PacketReceiveEvent packet) {
        Object routedPacket = packet.getPacket();
        PacketReceiveRoute route = prePredictionReceiveRoutes.get(packet.getPacketType());
        if (route != null) {
            route.dispatch(packet, player, routedPacket);
        }
    }

    /** A timer rejected a movement LocalPlayer#sendPosition sent; see {@link RejectedTickListener}. */
    public void dispatchRejectedTickMovement(boolean hasPosition) {
        boolean skips = skipsUnheld;
        for (int i = 0, n = rejectedTickListeners.size(); i < n; i++) {
            RejectedTickListener listener = rejectedTickListeners.get(i);
            if (!skips || runs(listener)) listener.onRejectedTickMovement(hasPosition);
        }
    }

    /** A timer rejected a client tick's ServerboundClientTickEndPacket; see {@link RejectedTickListener}. */
    public void dispatchRejectedTickEnd(boolean movementArrived) {
        boolean skips = skipsUnheld;
        for (int i = 0, n = rejectedTickListeners.size(); i < n; i++) {
            RejectedTickListener listener = rejectedTickListeners.get(i);
            if (!skips || runs(listener)) listener.onRejectedTickEnd(movementArrived);
        }
    }

    public void dispatchEarlyReceive(final PacketReceiveEvent event) {
        Object routedPacket = event.getPacket();
        var route = earlyReceiveRoutes.get(event.getPacketType());
        if (route != null) route.dispatch(event, player, routedPacket);
    }

    /** An early handler cancelled {@code packet}, which skips every ordinary handler; these follow what was sent. */
    public void onEarlyCancel(Object packet) {
        if (packet instanceof ServerboundSetCarriedItem) player.compensatedEntities.vehicles.onSlotClaimed();
        BadPacketsH sequences = getListener(BadPacketsH.class);
        if ((!skipsUnheld || runs(sequences)) && shouldDispatch(sequences)) sequences.onEarlyCancel(packet);
        PositionBreakB faces = getListener(PositionBreakB.class);
        if ((!skipsUnheld || runs(faces)) && shouldDispatch(faces)) faces.onEarlyCancel(packet);
    }

    public void dispatchReceiveHandlers(final PacketReceiveEvent packet) {
        dispatchDecodedReceiveObservers(packet);

        Object routedPacket = packet.getPacket();
        PacketReceiveRoute route = receiveRoutes.get(packet.getPacketType());
        if (route != null) {
            route.dispatch(packet, player, routedPacket);
        }

        dispatchNonAsyncReceive(packet);

        if (packet.getPacketType() == ac.cult.cultac.protocol.packet.ServerboundPackets.CLIENT_TICK_END) {
            // MCP-Reborn Minecraft#tick sends ServerboundClientTickEndPacket only
            // after ClientLevel#tickEntities and Level#tickBlockEntities have
            // both finished. Tick-end handlers see the post-block-entity piston
            // phase and the post-entity interpolation state; the block entities'
            // own tick follows the travel they simulate.
            player.compensatedWorld.onClientTickEnd();
            dispatchingTickEnd = !packet.isSynthetic();
            try {
                boolean skips = skipsUnheld;
                for (TickEndHandlerRegistration handler : tickEndHandlers) {
                    if (!skips || runs(handler.listener)) handler.handle(packet, player);
                }
                player.packetEntityReplication.tickEntitiesAfterTravel();
                player.compensatedEntities.refreshTickedResizing();
                player.compensatedWorld.tickClientBlockEntities();
                PlayerObserver observer = player.observer;
                if (observer != null && !packet.isSynthetic()) observer.tickEnded();
            } finally {
                dispatchingTickEnd = false;
            }
            player.boatData.onClientTickEnd(player);
            player.tickHeadYaw();
            player.visibilityDebug.update();
        }
    }

    public void dispatchDecodedReceiveObservers(final PacketReceiveEvent event) {
        if (event.getPhase() != ConnectionPhase.PLAY) {
            return;
        }
        boolean bedrock = player.isBedrockMovement();
        boolean skips = skipsUnheld;
        for (int i = 0, n = decodedReceiveListeners.size(); i < n; i++) {
            DecodedPacketReceiveListener listener = decodedReceiveListeners.get(i);
            if ((!skips || runs(listener)) && (!bedrock || dispatchesOnBedrock(listener))) {
                listener.onDecodedPacketReceive(event);
            }
        }
        // No decoded observer writes camera state.
        for (int i = 0, n = cameraDetachListeners.size(); i < n; i++) {
            CameraDetachListener listener = cameraDetachListeners.get(i);
            if (skips && !runs(listener) || bedrock && !dispatchesOnBedrock(listener)) continue;
            if (player.cameraEntity.isSelf()) break;
            listener.onCameraDetached();
        }
    }

    /**
     * Dispatches explicitly registered callbacks for one non-async PLAY packet,
     * including packets that intentionally bypass the normal check route.
     */
    public void dispatchNonAsyncReceive(final PacketReceiveEvent<?> event) {
        if (LegacyPacketEventSemantics.isAsync(event)) {
            return;
        }
        ServerboundPacket packet = event.getPacket();
        for (PacketReceiveHandler<ServerboundPacket> handler : nonAsyncReceiveHandlers) {
            handler.handle(event, player, packet);
        }
    }

    public void dispatchSendHandlers(final PacketSendEvent<?> packet) {
        Object routedPacket = packet.getPacket();
        PacketSendRoute route = sendRoutes.get(packet.getPacketType());
        if (route != null) {
            route.dispatch(packet, player, routedPacket);
        }
    }

    public void doChecksWithKnownLook() {
        if (placesToCheck.isEmpty() && breaksToCheck.isEmpty()) return;
        boolean skips = skipsUnheld;
        // Evaluate places and breaks at the position claimed when they were queued.
        double lastX = player.x;
        double lastY = player.y;
        double lastZ = player.z;

        for (BlockPlace place : placesToCheck) {
            placeAtClaimedPosition(place.clientPosition);

            for (BlockPlaceCheck check : blockPlaceListeners) {
                if (skips && !runs(check) || !shouldDispatch(check)) {
                    continue;
                }
                check.onPostFlyingBlockPlace(place);
            }
        }
        placesToCheck.clear();

        for (BlockBreak blockBreak : breaksToCheck) {
            placeAtClaimedPosition(blockBreak.clientPosition);

            for (CheckListener check : postFlyingBlockBreakListeners) {
                if (skips && !runs(check) || !shouldDispatch(check)) {
                    continue;
                }
                ((PostFlyingBlockBreakListener) check).onPostFlyingBlockBreak(blockBreak);
            }
        }
        breaksToCheck.clear();

        player.x = lastX;
        player.y = lastY;
        player.z = lastZ;
    }

    private void placeAtClaimedPosition(Vec3 claimed) {
        player.x = claimed.x;
        player.y = claimed.y;
        player.z = claimed.z;

        if (player.inVehicle()) {
            Vec3 rider = player.compensatedEntities.riderActionPosition();
            player.x = rider.x;
            player.y = rider.y;
            player.z = rider.z;
        }
    }

    public void onPositionUpdate(final PositionUpdate position) {
        refreshRunningListeners();
        for (CheckListener check : runningPositionUpdateListeners) {
            check.onPositionUpdate(position);
        }
    }

    public void onRotationUpdate(final RotationUpdate rotation) {
        refreshRunningListeners();
        for (RotationListener check : runningRotationListeners) {
            check.process(rotation);
        }
    }

    public void onVehiclePositionUpdate(final VehiclePositionUpdate update) {
        refreshRunningListeners();
        for (VehicleListener check : runningVehicleListeners) {
            check.process(update);
        }
    }

    public void onPredictionFinish(final PredictionComplete complete) {
        SetbackTeleportUtil setbacks = getSetbackUtil();
        // A tick predicted without a movement packet is the client's movement for that tick as well.
        setbacks.movementReceived();
        try {
            refreshRunningListeners();
            for (PostPredictionListener check : runningPredictionListeners) {
                check.onPredictionComplete(complete);
            }
            for (PostPredictionListener check : runningPseudoListeners) {
                check.onPredictionComplete(complete);
            }
        } finally {
            // SetbackTeleportUtil stages the safe position where its friction is current; a listener after it that
            // sets this movement back must roll back past it.
            setbacks.commitSafePosition();
        }
    }

    public void onBlockPlace(final BlockPlace place) {
        // Minecraft#pick precedes handleKeybinds and all of this tick's local predictions.
        boolean skips = skipsUnheld;
        player.compensatedWorld.withSelectionSnapshot(() -> {
            for (BlockPlaceCheck check : blockPlaceListeners) {
                if (skips && !runs(check) || !shouldDispatch(check)) {
                    continue;
                }
                check.onBlockPlace(place);
            }
            return null;
        });
    }

    public void queuePostFlyingBlockPlace(final BlockPlace place) {
        placesToCheck.add(place);
    }

    public void onBlockBreak(final BlockBreak blockBreak) {
        boolean skips = skipsUnheld;
        for (CheckListener check : blockBreakListeners) {
            if (skips && !runs(check) || !shouldDispatch(check)) {
                continue;
            }
            ((BlockBreakListener) check).onBlockBreak(blockBreak);
        }
    }

    public void queuePostFlyingBlockBreak(final BlockBreak blockBreak) {
        breaksToCheck.add(blockBreak);
    }

    /** {@code getListener(PacketWorldBorder.class)}, read on every collision scan. */
    public PacketWorldBorder getWorldBorder() {
        return worldBorder;
    }

    /** {@code getListener(SetbackBlocker.class)}, read on every Java movement packet. */
    public SetbackBlocker getSetbackBlocker() {
        return setbackBlocker;
    }

    /** {@code getListener(NoSlow.class)}, read on every Java tick end and prediction. */
    public NoSlow getNoSlow() {
        return noSlow;
    }

    /** {@code getListener(JavaAutoJump.class)}, read on every Java tick end. */
    public JavaAutoJump getJavaAutoJump() {
        return javaAutoJump;
    }

    /** {@code getListener(NoFallPseudo.class)}, read on every prediction. */
    public NoFallPseudo getNoFallPseudo() {
        return noFallPseudo;
    }

    /** {@code getListener(InvalidStep.class)}. */
    public InvalidStep getInvalidStep() {
        return invalidStep;
    }

    /** {@code getListener(VerticalOffset.class)}. */
    public VerticalOffset getVerticalOffset() {
        return verticalOffset;
    }

    /** {@code getCheck(Speed.class)} as construction left it, read on every prediction. */
    public Speed getSpeed() {
        return speed;
    }

    /** {@code getCheck(Strafe.class)} as construction left it, read on every prediction. */
    public Strafe getStrafe() {
        return strafe;
    }

    private ExplosionHandler explosionHandlerCache;

    public ExplosionHandler getExplosionHandler() {
        if (explosionHandlerCache == null) {
            explosionHandlerCache = getListener(ExplosionHandler.class);
        }
        return explosionHandlerCache;
    }

    private SimulationProcessor cachedSimulationProcessor = null;

    public SimulationProcessor getSimulationProcessor() {
        if (cachedSimulationProcessor == null) {
            cachedSimulationProcessor = getListener(SimulationProcessor.class);
        }
        return cachedSimulationProcessor;
    }

    /** Whether a client tick end's handlers are running; on the packet thread. */
    public boolean isDispatchingTickEnd() {
        return dispatchingTickEnd;
    }

    private SetbackTeleportUtil cachedSetbackUtil = null;

    public SetbackTeleportUtil getSetbackUtil() {
        if (cachedSetbackUtil == null) {
            cachedSetbackUtil = getListener(SetbackTeleportUtil.class);
        }
        return cachedSetbackUtil;
    }

    public NoFallExecutor getNoFall() {
        return noFallExecutor;
    }

    private KnockbackHandler knockbackHandlerCache;

    public KnockbackHandler getKnockbackHandler() {
        if (knockbackHandlerCache == null) {
            knockbackHandlerCache = getListener(KnockbackHandler.class);
        }
        return knockbackHandlerCache;
    }

    private Angle angleCheck;

    public Angle getAngleCheck() {
        if (angleCheck == null) {
            angleCheck = getListener(Angle.class);
        }
        return angleCheck;
    }

    private CompensatedInventory inventory = null;

    public CompensatedInventory getInventory() {
        if (inventory == null) inventory = getListener(CompensatedInventory.class);
        return inventory;
    }

    public CompensatedCooldown getCompensatedCooldown() {
        return compensatedCooldown;
    }

    public DebugHandler getDebugHandler() {
        return debugHandler;
    }

    public OffsetHandler getOffsetHandler() {
        return offsetHandler;
    }

    /** {@code getListener(FairReach.class)}, read on every tracked player's movement. */
    public FairReach getFairReach() {
        return fairReach;
    }

    /** Construction data only: callbacks retain their listener, never these collections. */
    private static final class PacketRegistrations {
        final PacketRouteBuilder prePredictionReceive;
        final PacketRouteBuilder receive;
        final PacketRouteBuilder send;

        PacketRegistrations(PacketHandlerScanner scanner) {
            prePredictionReceive = new PacketRouteBuilder(scanner);
            receive = new PacketRouteBuilder(scanner);
            send = new PacketRouteBuilder(scanner);
        }

        final Set<CheckListener> receiveListeners = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<CheckListener> sendListeners = Collections.newSetFromMap(new IdentityHashMap<>());
    }

    /** A tick-end handler. One that throws is logged, once per player, and the handlers after it still run. */
    private static final class TickEndHandlerRegistration {
        final ClientTickEndListener listener;
        private boolean failed;

        TickEndHandlerRegistration(ClientTickEndListener listener) {
            this.listener = listener;
        }

        void handle(PacketReceiveEvent event, CultPlayer player) {
            try {
                listener.onPlayerTickEnd(event);
            } catch (RuntimeException | LinkageError failure) {
                if (failed) return;
                failed = true;
                LogUtil.error(
                        "Tick-end handler " + listener.getClass().getSimpleName() + " failed for " + player.getName()
                                + "; later failures of it are not logged",
                        failure);
            }
        }
    }
}
