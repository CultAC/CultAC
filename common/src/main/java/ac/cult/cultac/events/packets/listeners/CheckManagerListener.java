package ac.cult.cultac.events.packets.listeners;

import ac.cult.blocksim.data.DataTables;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.blocksim.interaction.SimInteraction;
import ac.cult.cultac.bedrock.prediction.integration.BedrockVehicleControl;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsJ;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsVehicle;
import ac.cult.cultac.checks.impl.combat.ReachCheck;
import ac.cult.cultac.checks.impl.crash.CrashC;
import ac.cult.cultac.checks.impl.crystal.EndCrystals;
import ac.cult.cultac.checks.impl.movement.GhostBlockMitigator;
import ac.cult.cultac.checks.impl.movement.SetbackBlocker;
import ac.cult.cultac.checks.impl.movement.VehiclePredictionRunner;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.movement.timer.TickTimer;
import ac.cult.cultac.checks.impl.movement.timer.VehicleTimer;
import ac.cult.cultac.checks.impl.prediction.DesyncStatus;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.checks.impl.prediction.runner.UnsentLook;
import ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAiStepSprint;
import ac.cult.cultac.checks.impl.prediction.stage.uncertainty.BoatTransform;
import ac.cult.cultac.checks.impl.vehicle.VehicleGround;
import ac.cult.cultac.checks.type.LegacyPacketEventSemantics;
import ac.cult.cultac.events.packets.blockplace.PlaceHandler;
import ac.cult.cultac.manager.player.CheckManager;
import ac.cult.cultac.manager.player.SetbackTeleportUtil;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.ForwardHold;
import ac.cult.cultac.network.OpaqueReceiveListener;
import ac.cult.cultac.network.PacketHandlerScanner;
import ac.cult.cultac.network.PacketReceiveHandler;
import ac.cult.cultac.network.PacketRouteBuilder;
import ac.cult.cultac.network.PacketSendHandler;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.util.SpigotConversionUtil;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketDirection;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundCustomPayload;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMoveVehicle;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerAction;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerCommand;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSetCarriedItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundSwing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItem;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundUseItemOn;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.value.PlayerCommandAction;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.anticheat.update.PositionUpdate;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.anticheat.update.RotationUpdate;
import ac.cult.cultac.utils.anticheat.update.VehiclePositionUpdate;
import ac.cult.cultac.utils.blockplace.ClientBlockActions;
import ac.cult.cultac.utils.blockplace.GhostBlock;
import ac.cult.cultac.utils.data.BedrockTranslatedMovementGate;
import ac.cult.cultac.utils.data.HeadRotation;
import ac.cult.cultac.utils.data.PacketStateData;
import ac.cult.cultac.utils.data.SetBackData;
import ac.cult.cultac.utils.data.TeleportAcceptData;
import ac.cult.cultac.utils.data.VehicleTeleportData;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.data.packetentity.PacketEntityHorse;
import ac.cult.cultac.utils.data.packetentity.PacketEntityNautilus;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemTypes;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.latency.CompensatedVehicleState;
import ac.cult.cultac.utils.latency.ClientBlockEntityPass;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.math.VectorUtils;
import ac.cult.cultac.utils.nmsutil.BlockBreakSpeed;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Nullable;

/**
 * Takes every serverbound play packet through CheckManager in packet order: the pre-prediction checks, the packet's
 * effect on the modelled client, then the receive checks. A family with no effect of its own takes the generic route.
 */
public class CheckManagerListener implements OpaqueReceiveListener {
    // Minecraft#startUseItem sends at most one use_item_on and one use_item for each hand per click
    // Minecraft#handleKeybinds consumes.
    private static final int USES_PER_TICK = 2 * ReachCheck.ATTACKS_PER_TICK;
    private static final PacketReceiveHandler<Object> GENERIC_RECEIVE =
            (event, player, packet) -> receiveGeneric(event, player);
    private static final PacketReceiveHandler<Object> EARLY_RECEIVE_FORWARDER = new CheckManagerEarlyReceiveForwarder();
    private static final PacketSendHandler<Object> SEND_FORWARDER = new CheckManagerSendForwarder();

    /** Every serverbound play family the runtime decodes. Each one reaches CheckManager. */
    public static List<PacketType<?>> receiveDispatchPacketTypes(PacketHandlerScanner scanner) {
        ProtocolRuntime runtime = scanner.runtime();
        List<PacketType<?>> types = new ArrayList<>();
        for (PacketType<?> type : runtime.catalog()) {
            if (type.direction() == PacketDirection.SERVERBOUND
                    && type.phases().contains(ConnectionPhase.PLAY)
                    && runtime.supports(type)) {
                types.add(type);
            }
        }
        return List.copyOf(types);
    }

    @Override
    public void registerOpaqueReceivePackets(PacketRouteBuilder registrar, PacketListenerPriority priority) {
        List<PacketType<?>> dedicated = registrar.packetTypes(CheckManagerListener.class, PacketDirection.SERVERBOUND);
        for (PacketType<?> type : receiveDispatchPacketTypes(registrar.scanner())) {
            if (!dedicated.contains(type)) {
                registrar.receiveRoute(type, priority, GENERIC_RECEIVE, PacketRouteBuilder.ReceiveStage.ORDINARY);
            }
        }
    }

    public void registerForwardingEarlyReceivePackets(PacketRouteBuilder registrar, PacketListenerPriority priority) {
        for (var route : receiveDispatchPacketTypes(registrar.scanner())) {
            registrar.earlyReceiveRoute(route, priority, EARLY_RECEIVE_FORWARDER);
        }
    }

    public void registerForwardingSendPackets(PacketRouteBuilder registrar, PacketListenerPriority priority) {
        for (var route : CheckManager.sendDispatchPacketTypes(registrar)) {
            registrar.sendRoute(route, priority, SEND_FORWARDER);
        }
    }

    /** A packet whose only effect on the model is through the checks it reaches. */
    public static void receiveGeneric(PacketReceiveEvent<?> event, CultPlayer player) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        breakPassengerRotationPair(event, player);
        try {
            player.checkManager.dispatchPrePredictionReceive(event);
            player.checkManager.dispatchReceiveHandlers(event);
        } finally {
            endPacket(player);
        }
    }

    // LocalPlayer#sendChanges sends a mounted Rot and the root's MoveVehicle back to back on the client's main thread.
    // Only a packet the client sends from another thread can come between them.
    private static void breakPassengerRotationPair(PacketReceiveEvent<?> event, CultPlayer player) {
        if (!LegacyPacketEventSemantics.isAsync(event)) player.packetStateData.breakPassengerRotationPair();
    }

    // A NoFall ground decision staged during this packet's prediction belongs to this packet alone.
    private static void endPacket(CultPlayer player) {
        player.packetStateData.clearDesiredOnGround();
    }

    // In observe-only the codec forwards a cancelled packet unchanged, so the server applies it.
    private static boolean reachesServer(PacketReceiveEvent<?> event, CultPlayer player) {
        return !event.isCancelled() || player.isObserveOnly();
    }

    // The server drops this sequenced action without acknowledging it; withheld, it is answered like any other.
    private static void withholdDroppedAction(PacketReceiveEvent<?> event, CultPlayer player) {
        if (player.blockActionReconciler.serverDropsActions()) event.setCancelled(true);
    }

    // ServerGamePacketListenerImpl#checkLimit returns from this use before it acknowledges the sequence; withheld, it
    // is answered like any other. The ticks a stalled client queued reach the server within one window, and a tick's
    // clicks past the limit are no invalid packets.
    private static void withholdUnhandledUse(PacketReceiveEvent<?> event, CultPlayer player, int usesThisTick) {
        // GeyserItemUse#allow asks for a Bedrock client's uses before Geyser writes them.
        if (event.isCancelled() || player.isObserveOnly() || player.isBedrockMovement()) return;
        if (!player.blockActionReconciler.serverLimitsUse()) return;
        event.setCancelled(true);
        if (usesThisTick > USES_PER_TICK) player.onPacketCancel();
    }

    @CultPacketHandler
    public void onAcceptTeleportation(
            PacketReceiveEvent<ServerboundAcceptTeleportation> event,
            CultPlayer player,
            ServerboundAcceptTeleportation packet) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        if (player.isBedrockMovement()) {
            // Geyser confirms each Java teleport on receipt like the Java client. Before 26.3 the wire carries an
            // ID-only acknowledgement and a PosRot(onGround=false) after it; from 26.3 the acknowledgement carries the
            // position and nothing follows. Bedrock's own acknowledgement is its HANDLE_TELEPORT frame.
            player.packetStateData.bedrockServerResponse = !packet.hasPosition();
            return;
        }
        // The teleport ID acknowledgement interrupts a Rot -> MoveVehicle pair.
        player.packetStateData.clearPendingVehicleMoveAfterPassengerRotation();
        receiveGeneric(event, player);
    }

    @CultPacketHandler
    public void onSetCarriedItem(
            PacketReceiveEvent<ServerboundSetCarriedItem> event, CultPlayer player, ServerboundSetCarriedItem packet) {
        receiveGeneric(event, player);
        int slot = packet.slot();
        if (event.getPhase() != ConnectionPhase.PLAY || slot < 0 || slot > 8 || !reachesServer(event, player)) return;
        player.itemUseBurst.onSetCarriedItem(event, player, packet);
        // ServerGamePacketListenerImpl#handleSetCarriedItem stops a main-hand use on a slot other than its own.
        PacketStateData state = player.packetStateData;
        if (state.serverSelectedSlot != slot && player.usesModernJavaItemUse())
            player.clientItemUse.claimedSlotChanged(state.acceptedClientTick);
        state.serverSelectedSlot = slot;
    }

    @CultPacketHandler
    public void onContainerClick(PacketReceiveEvent<InventoryClick> event, CultPlayer player, InventoryClick packet) {
        receiveGeneric(event, player);
        if (reachesServer(event, player)) player.getInventory().onClickForwarded(packet);
        else player.getInventory().resyncCancelledClick(packet);
    }

    @CultPacketHandler
    public void onCustomPayload(
            PacketReceiveEvent<ServerboundCustomPayload> event, CultPlayer player, ServerboundCustomPayload packet) {
        if (event.isCancelled()) {
            if (event.getPhase() == ConnectionPhase.PLAY) breakPassengerRotationPair(event, player);
            return;
        }
        receiveGeneric(event, player);
    }

    @CultPacketHandler
    public void onPlayerCommand(
            PacketReceiveEvent<ServerboundPlayerCommand> event, CultPlayer player, ServerboundPlayerCommand packet) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        if (!player.isBedrockMovement() && sentByLocalPlayerTick(packet.action())) {
            player.packetStateData.localPlayerTickInputOrCommandThisClientTick = true;
        }
        // PacketEntityAction runs immediately before this listener. A glide start it rejected stays out of the ordinary
        // check route.
        if (event.isCancelled() && packet.action() == PlayerCommandAction.START_FLYING_WITH_ELYTRA) {
            breakPassengerRotationPair(event, player);
            return;
        }
        receiveGeneric(event, player);
    }

    // LocalPlayer#sendChanges sends player_input; LocalPlayer#tick sends its player_commands from aiStep on.
    private static boolean sentAfterAiStepStart(Object packet) {
        return packet instanceof ServerboundPlayerInput
                || packet instanceof ServerboundPlayerCommand command && sentByLocalPlayerTick(command.action());
    }

    // InBedChatScreen sends STOP_SLEEPING and Minecraft#handleKeybinds OPEN_INVENTORY; LocalPlayer#tick sends the rest.
    private static boolean sentByLocalPlayerTick(PlayerCommandAction action) {
        return action != PlayerCommandAction.STOP_SLEEPING && action != PlayerCommandAction.OPEN_INVENTORY;
    }

    @CultPacketHandler("serverbound.player_loaded")
    public void onPlayerLoaded(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        // ClientPacketListener#notifyPlayerLoaded sends this as it sets clientLoaded, before this tick's player tick.
        player.packetStateData.playerLoadedIntoLevel = true;
        receiveGeneric(event, player);
        if (reachesServer(event, player)) player.blockActionReconciler.loadReachedServer();
    }

    @CultPacketHandler
    public void onMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        try {
            // Reject raw non-finite values before teleport matching or last-sent tick state can consume them. CrashC
            // is also an early receive check, so a routed packet it rejected arrives here already cancelled.
            if (!event.isCancelled()) player.checkManager.getCheck(CrashC.class).onMovePlayer(event, player, packet);
            if (event.isCancelled()) {
                breakPassengerRotationPair(event, player);
                return;
            }
            if (player.isBedrockMovement()) receiveBedrockMovePlayer(event, player, packet);
            else receiveJavaMovePlayer(event, player, packet);
        } finally {
            endPacket(player);
        }
    }

    private static void receiveJavaMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        player.lastClientTickArrivedAt = System.nanoTime();
        PacketStateData state = player.packetStateData;
        SetbackTeleportUtil setbacks = player.getSetbackTeleportUtil();
        // Through 26.2 the intercepted wire carries an ID acknowledgement followed by PosRot; 26.3 carries the
        // coordinates in the acknowledgement.
        boolean legacyWire = !player.user.getObservedProtocol().atLeast(ProtocolVersion.V26_3);
        // LocalPlayer#sendPosition compares and caches unclamped coordinates.
        Vec3 sentPosition = new Vec3(packet.xOr(player.x), packet.yOr(player.y), packet.zOr(player.z));
        Vec3 position = VectorUtils.clampVector(sentPosition);
        TeleportAcceptData teleport;
        if (packet.hasPosition()) {
            if (legacyWire && packet.hasRotation()) setbacks.javaTeleports().posRotReceived();
            teleport = legacyWire || setbacks.javaTeleports().hasIdlessJavaPositionTeleport()
                    ? setbacks.javaTeleports().checkTeleportQueue(position.x, position.y, position.z)
                    : new TeleportAcceptData();
        } else if (packet.rotationOnly()) {
            teleport = setbacks.javaTeleports().checkRotationTeleportQueue(packet.yaw(), packet.pitch());
        } else {
            teleport = new TeleportAcceptData();
        }
        if (teleport.isTeleport()) {
            event.setAnswersTeleport(true);
            state.teleportedThisClientTick = true;
            if (packet.hasPosition()) {
                receiveJavaTeleportPosition(event, player, packet, teleport, legacyWire);
                return;
            }
        }

        if (packet.hasPosition())
            player.compensatedWorld.declaredPlacements().moved(position.x, position.y, position.z);

        // LocalPlayer#tick emits Rot, never StatusOnly, while mounted.
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        boolean passengerRotation = packet.rotationOnly()
                && (player.compensatedEntities.getSelf().inVehicle()
                        || vehicles.canServerPlayerVehicleBeLocalAuthoritative()
                        || vehicles.hasClientPlayerPassengerState()
                        || isBufferedLocalAuthoritativeRoot(player, vehicles.serverVehicleEntity()));
        updatePassengerRotationPair(player, passengerRotation, teleport.isTeleport());

        // LocalPlayer#sendPosition sends one movement per client tick, before Minecraft#tick ends it.
        boolean laterMovementThisClientTick = false;
        // A teleport acknowledgement is not LocalPlayer#tick movement.
        if (!teleport.isTeleport()) {
            // The first movement after a horse mount reports the look AbstractHorse#addPassenger turned the player to.
            if (packet.hasRotation() && player.horseMountLook.reports(packet.yaw(), packet.pitch())) {
                player.snapLook(packet.yaw(), packet.pitch());
            }
            player.horseMountLook.clear();
            // LocalPlayer#sendPosition follows the client tick's use-ons with the yaw they were made with. A rider's
            // Rot follows Entity#positionRider, which may have turned it since.
            if (packet.hasRotation() && !passengerRotation) player.lookPlaceRecheck.yawKnown(packet.yaw());
            player.lookPlaceRecheck.tickEnded();
            player.clientFluidShapes.clicksEnded();
            player.getInventory().useAnswered(false);
            player.blockActionReconciler.clientTickEnded();
            player.bundleDrops.movementSent(player);
            laterMovementThisClientTick = state.sentPositionCache.tickSentMovement()
                    && player.user.getCultConnection().runtime().supports(ServerboundPackets.CLIENT_TICK_END);
            // Before the pre-prediction checks: a setback they raise rejects this movement.
            setbacks.movementReceived();
            // The entities ticking before the player have moved it by the time LocalPlayer#tick sends this. A rider's
            // Rot carries no travel: the MoveVehicle LocalPlayer#sendPosition sends after it predicts the root's.
            if (!state.receivedMovementThisClientTick && !passengerRotation)
                player.checkManager.getSimulationProcessor().applyEntityMovesBeforeTravel();
            state.receivedMovementThisClientTick = true;
            // Only LocalPlayer#tick sends movement, and it requires ClientPacketListener#hasClientLoaded.
            state.playerLoadedIntoLevel = true;
            // Its tickDeath has run: a removal drops this move before prediction (SetbackBlocker).
            startLocalPlayerTick(player);
            onAiStepStarted(player);
            if (packet.hasPosition()) state.lastSentTickPosition = position;
            if (!passengerRotation) state.lastSendPositionOnGround = packet.onGround();
            if (!laterMovementThisClientTick)
                state.sentPositionCache.onTickMovement(packet.hasPosition(), sentPosition);
            if (packet.hasRotation()) {
                state.lastSentTickYaw = packet.yaw();
                state.lastSentTickPitch = packet.pitch();
                if (!passengerRotation) {
                    state.lastSendPositionYaw = packet.yaw();
                    state.lastSendPositionPitch = packet.pitch();
                }
            }
            player.sprintState.onClientTickEnd();
            player.sprintState.onTickMovement();
            // LocalPlayer#sendPosition sends this tick's START/STOP_SPRINTING before its movement.
            onAiStepObserved(player);
        }

        player.checkManager.dispatchPrePredictionReceive(event);

        // The player flagged crasher or timer checks, therefore we must protect predictions against these attacks
        // and not a teleport (it's dangerous to prevent teleports from going through simulation processors)
        if (event.isCancelled() && !teleport.isTeleport()) {
            // Only LocalPlayer#sendPosition's movement, the tick's first, carries the tick's look and position, and
            // only a timer rejects a movement the client's tick did send.
            if (event.isTimerRejected() && !laterMovementThisClientTick) {
                // LocalPlayer#sendPosition follows the tick's handleKeybinds actions and its input and sprint commands.
                player.checkManager.dispatchRejectedTickMovement(packet.hasPosition());
                claimRejectedTickMovement(player, packet, position, teleport);
            }
            return;
        }
        // LocalPlayer#tick sends a passenger this in place of a position, which alone reaches prediction.
        if (!teleport.isTeleport() && player.compensatedEntities.getSelf().inVehicle())
            player.checkManager.getSimulationProcessor().getLastMovementTime().add(player.lastClientTickArrivedAt);
        // A client tick's further movement advances no tick.
        if (laterMovementThisClientTick && packet.hasPosition()) state.sentPositionCache.onPositionSent(sentPosition);

        // Receive handlers such as Phase check this movement after its prediction pass. Its safe position commits
        // once they have run, so a setback they raise rolls back past it.
        setbacks.holdSafePosition();
        try {
            boolean lastSentLook = !packet.hasRotation() && keepsLastSentRotation(player, teleport);
            UnsentLook unsentLook = player.checkManager.getSimulationProcessor().getUnsentLook();
            if (packet.hasRotation()) {
                unsentLook.rotationSent(packet.yaw());
            } else if (lastSentLook && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)) {
                unsentLook.turnedWithoutSending(player.xRot, player.yRot, state.lastSendPositionYaw);
            }
            unsentLook.tickMovementSent();
            handleFlying(
                    player,
                    position.x,
                    position.y,
                    position.z,
                    lastSentLook ? state.lastSendPositionYaw : packet.yawOr(player.xRot),
                    lastSentLook ? state.lastSendPositionPitch : packet.pitchOr(player.yRot),
                    packet.hasPosition(),
                    packet.hasRotation() || lastSentLook,
                    packet.hasRotation(),
                    packet.onGround(),
                    teleport);

            // While a violation setback is pending, forward nothing but teleport confirms.
            // Prediction and packet checks still observe Java movement before the deferred
            // SetbackBlocker runs. Also cancel non-position packets and the packet that
            // caused the setback, so none of them can reach Paper in this window.
            // Paper adopting any of these lets the setback echo register as an upward move
            // and wipe fallDistance (fall-overshoot-wipe bypass).
            if (setbacks.isPendingSetback() && !teleport.isTeleport()) event.setCancelled(true);

            player.checkManager.dispatchReceiveHandlers(event);
        } finally {
            setbacks.releaseSafePosition();
        }
        player.checkManager.getSetbackBlocker().onJavaMovePlayerAfterChecks(event);
        if (reachesServer(event, player)) {
            player.checkManager.getSimulationProcessor().onMovementForwarded(event.getPacket());
        }
    }

    /**
     * A movement packet answering a positioned teleport: the PosRot ClientPacketListener#handleMovePlayer sends before
     * 26.3, or an idless 26.3 teleport's answer. It is not LocalPlayer#tick movement.
     */
    private static void receiveJavaTeleportPosition(
            PacketReceiveEvent<ServerboundMovePlayer> event,
            CultPlayer player,
            ServerboundMovePlayer packet,
            TeleportAcceptData teleport,
            boolean legacyWire) {
        // Via folds the pre-26.3 PosRot into the acknowledgement, not an ordinary position move; idless 26.3 teleports
        // still consume ordinary movement.
        event.setTeleportPositionResponse(legacyWire
                && packet.hasRotation()
                && !teleport.getTeleportData().isPositionOnly());
        event.setAuthoredTeleportResponse(packet.hasRotation()
                && teleport.getTeleportData().isAuthored()
                && !teleport.getTeleportData().isPositionOnly()
                && !teleport.getTeleportData().isRotationOnly());
        Vec3 forwarded = teleport.getForwardedPosition();
        if (forwarded != null) {
            // The answer is itself a server movement packet. Forward the accepted target, or the seat a passenger
            // stayed in, never the client's coordinates, including a relative teleport's near match.
            event.replace(packet.withPosition(forwarded.x, forwarded.y, forwarded.z, false));
        }
        updatePassengerRotationPair(player, false, true);
        player.checkManager.getSimulationProcessor().getUnsentLook().teleportAnswered(teleport.getTeleportData());
        player.checkManager.dispatchPrePredictionReceive(event);
        applyTeleportResponse(
                player, teleport, packet.yawOr(player.xRot), packet.pitchOr(player.yRot), packet.hasRotation());
        player.checkManager.dispatchReceiveHandlers(event);
    }

    // LocalPlayer#sendChanges sends a mounted Rot immediately before the root's MoveVehicle.
    private static void updatePassengerRotationPair(CultPlayer player, boolean passengerRotation, boolean teleport) {
        PacketStateData state = player.packetStateData;
        if (passengerRotation && !teleport) {
            state.markPassengerRotation();
            return;
        }
        if (!passengerRotation) state.breakPassengerRotationPair();
        if (player.compensatedEntities.vehicles.serverPlayerVehicle != null
                || player.compensatedEntities.getSelf().inVehicle()) {
            // A position packet breaks the mounted Rot/MoveVehicle pair.
            state.clearPendingVehicleMoveAfterPassengerRotation();
        }
    }

    /**
     * The movement of a client tick that a timer check rejected. The client ran that tick: Minecraft#tick
     * picked its use-ons and digs with the look LocalPlayer#sendPosition then sent, and picks the next tick's from the
     * position it sent. Both are taken here; prediction, which the rejection protects, takes no part of the movement.
     */
    private static void claimRejectedTickMovement(
            CultPlayer player, ServerboundMovePlayer packet, Vec3 position, TeleportAcceptData teleport) {
        PacketStateData state = player.packetStateData;
        boolean lastSentLook = !packet.hasRotation() && keepsLastSentRotation(player, teleport);
        if (packet.hasRotation() || lastSentLook) {
            float yaw = lastSentLook ? state.lastSendPositionYaw : packet.yaw();
            float pitch = lastSentLook ? state.lastSendPositionPitch : packet.pitch();
            if (player.xRot != yaw || player.yRot != pitch) {
                player.lastTickXRot = player.xRot;
                player.lastTickYRot = player.yRot;
            }
            applyRotation(player, yaw, pitch, packet.hasRotation(), teleport);
        }
        player.checkManager.doChecksWithKnownLook();
        if (packet.hasPosition()) state.clientSidePosition = position;
    }

    // LocalPlayer#sendPosition sends no rotation while the player's equals the last one it sent; a teleport
    // acceptance or a cancelled move can leave the simulated rotation elsewhere. An equal one is no rotation update.
    private static boolean keepsLastSentRotation(CultPlayer player, TeleportAcceptData teleport) {
        PacketStateData state = player.packetStateData;
        return !teleport.isTeleport()
                && !Float.isNaN(state.lastSendPositionYaw)
                && (state.lastSendPositionYaw != player.xRot || state.lastSendPositionPitch != player.yRot);
    }

    /**
     * Geyser's Java projection of a Bedrock frame. Bedrock's client-authored movement arrives through
     * PlayerAuthInputPacket, so this packet never becomes a second teleport acceptance or simulation path; only a
     * rider's look reaches the checks.
     */
    private static void receiveBedrockMovePlayer(
            PacketReceiveEvent<ServerboundMovePlayer> event, CultPlayer player, ServerboundMovePlayer packet) {
        PacketStateData state = player.packetStateData;
        boolean answersTeleport = state.bedrockServerResponse;
        state.bedrockServerResponse = false;
        if (answersTeleport && packet.hasPosition() && packet.hasRotation()) {
            // Geyser's teleport PosRot answers the server, not a Bedrock auth frame.
            event.setTeleportPositionResponse(true);
            if (packet.onGround() && !player.isDisabled() && !player.noModifyPacketPermission) {
                event.replace(packet.withOnGround(false));
            }
            player.getSetbackTeleportUtil()
                    .bedrockTeleports()
                    .setBedrockPaperVisiblePosition(new Vec3(packet.x(), packet.y(), packet.z()));
            return;
        }

        if (!player.compensatedEntities.vehicles.hasPlayerPassengerState()) {
            // Auth input owns movement; this projection still passes through the setback gate.
            player.checkManager.getListener(SetbackBlocker.class).onTranslatedBedrockMove(event, packet);
            player.checkManager.dispatchReceiveHandlers(event);
            if (!event.isCancelled() && event.getPacket().hasPosition()) {
                var projected = event.getPacket();
                player.getSetbackTeleportUtil()
                        .bedrockTeleports()
                        .setBedrockPaperVisiblePosition(
                                new Vec3(projected.xOr(player.x), projected.yOr(player.y), projected.zOr(player.z)));
            }
            return;
        }
        if (!packet.rotationOnly()) {
            // Mounted Bedrock movement may only project rotation here.
            event.setCancelled(true);
            player.getSetbackTeleportUtil().executeForceResync("bedrock mounted player movement");
            return;
        }
        // Geyser sends vehicle movement before rider rotation. Expire an unused decision here if it omitted the
        // vehicle move.
        if (state.bedrockTranslatedMovement.take() == BedrockTranslatedMovementGate.Rejected.INSTANCE) {
            event.setCancelled(true);
            return;
        }

        SetbackTeleportUtil setbacks = player.getSetbackTeleportUtil();
        setbacks.movementReceived();
        state.receivedMovementThisClientTick = true;
        state.playerLoadedIntoLevel = true;
        player.sprintState.onClientTickEnd();
        player.checkManager.dispatchPrePredictionReceive(event);
        if (event.isCancelled()) return;
        setbacks.holdSafePosition();
        try {
            handleFlying(
                    player,
                    player.x,
                    player.y,
                    player.z,
                    packet.yaw(),
                    packet.pitch(),
                    false,
                    true,
                    true,
                    packet.onGround(),
                    new TeleportAcceptData());
            if (setbacks.isPendingSetback()) event.setCancelled(true);
            player.checkManager.dispatchReceiveHandlers(event);
        } finally {
            setbacks.releaseSafePosition();
        }
    }

    // LocalPlayer#aiStep starts with handlePortalTransitionEffect, before every player_input, player_command and
    // movement LocalPlayer#tick sends, so the first of them or else the tick end applies its screen close.
    private static void onAiStepStarted(CultPlayer player) {
        if (player.localPlayerTicks() && player.localPortalProcess.takeScreenCloseOfNextAiStep()) {
            player.openWindow.onPortalClosedScreen();
        }
    }

    // LocalPlayer#aiStep ran: the sprint state settles, and a respawned LocalPlayer's KeyboardInput#tick read the held
    // shift its kept lastSentInput holds.
    private static void onAiStepObserved(CultPlayer player) {
        // After startLocalPlayerTick: the tick LocalPlayer#tickDeath removes the player in skips aiStep.
        if (!player.localPlayerTicks()) return;
        if (player.packetStateData.respawnShiftPending) {
            player.packetStateData.respawnShiftPending = false;
            player.isSneaking = true;
        }
        player.boatData.onAiStep(player.packetStateData.knownInput);
        // Noncontrolling passengers skip sendIsSprintingIfNeeded, but still run aiStep: a vehicle that
        // cannot sprint clears the local flag and, if it was set, the modifier. Keep the announcement separate.
        PacketEntity vehicle = player.compensatedEntities.getSelf().getRiding();
        if (vehicle != null) {
            player.onMountedClientTick(vehicle);
            player.sprintState.onClientTick(player.isClientSprinting());
            // A silent setSprinting(false) while riding still removes the modifier the player dismounts with.
            switch (JavaAiStepSprint.clearsModifierRiding(player, vehicle)) {
                case TRUE -> player.sprintState.onModifierCleared();
                case UNKNOWN -> player.sprintState.onModifierPossiblyCleared();
                case FALSE -> {}
            }
            return;
        }
        if (player.compensatedEntities.getSelf().inVehicle()) return;
        player.onFootClientTick();
        // The travel decides whether this aiStep's setSprinting(false) removed the modifier (JavaAiStepSprint).
        player.sprintState.onClientTick(player.isSprinting);
    }

    /**
     * LocalPlayer#tick starts with LivingEntity#baseTick's LocalPlayer#tickDeath, before aiStep and before any
     * movement the tick sends: through 26.2 the tick whose tickDeath removes the player skips aiStep but still runs
     * sendPosition. Applied once per client tick, at its first LocalPlayer#tick movement or else at its tick end;
     * returns whether LocalPlayer#tick ran in this client tick.
     */
    private static boolean startLocalPlayerTick(CultPlayer player) {
        return startLocalPlayerTick(player, true);
    }

    /** {@code clientTick}: false for the watchdog's synthetic tick end, a timeout that advances no deathTime. */
    private static boolean startLocalPlayerTick(CultPlayer player, boolean clientTick) {
        PacketStateData state = player.packetStateData;
        if (!state.localPlayerTickStarted) {
            state.localPlayerTickStarted = true;
            state.localPlayerTickStartPosition = new Vec3(player.x, player.y, player.z);
            state.localPlayerTickRan = player.localPlayerTicks() && rideTickReached(player);
            if (state.localPlayerTickRan && clientTick)
                player.compensatedEntities.getSelf().tickDeath();
        }
        return state.localPlayerTickRan;
    }

    // ClientLevel#tickPassenger reaches a rider only from a root ClientLevel#tickEntities ticks.
    private static boolean rideTickReached(CultPlayer player) {
        PacketEntity vehicle = player.compensatedEntities.getSelf().getRiding();
        return vehicle == null || player.compensatedEntities.ticksInClientTick(vehicle);
    }

    /** {@link CultPlayer#localPlayerTicks()}. */
    public static boolean localPlayerTicked(CultPlayer player) {
        return player.localPlayerTicks();
    }

    // Player#tick advances the attack ticker every client tick, including Entity#rideTick.
    private static void onLocalPlayerAttackTick(CultPlayer player) {
        player.attackStrength.onClientTick(
                player.getInventory().getHeldItem(), player.packetStateData.carriedItemChangedThisClientTick);
    }

    @CultPacketHandler
    public void onMoveVehicle(
            PacketReceiveEvent<ServerboundMoveVehicle> event, CultPlayer player, ServerboundMoveVehicle packet) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        try {
            if (player.checkManager.getCheck(CrashC.class).rejectMoveVehicle(event, packet)) {
                breakPassengerRotationPair(event, player);
                return;
            }
            Vec3d position = packet.position();
            Vec3 newPos = VectorUtils.clampVector(new Vec3(position.x(), position.y(), position.z()));
            if (player.isBedrockMovement()) receiveBedrockMoveVehicle(event, player, packet, newPos);
            else receiveJavaMoveVehicle(event, player, packet, newPos);
        } finally {
            endPacket(player);
        }
    }

    /**
     * Geyser emits MoveVehicle both from client-predicted auth input and from its independent session vehicle tick.
     * Neither is Java client movement, so it never reaches Java simulation.
     */
    private static void receiveBedrockMoveVehicle(
            PacketReceiveEvent<ServerboundMoveVehicle> event,
            CultPlayer player,
            ServerboundMoveVehicle packet,
            Vec3 newPos) {
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        SetbackTeleportUtil setbacks = player.getSetbackTeleportUtil();
        PacketEntity controlledVehicle = BedrockVehicleControl.controlledVehicle(player);
        Integer serverVehicle = vehicles.serverPlayerVehicle;
        PacketEntity riding = player.compensatedEntities.getSelf().getRiding();
        PacketEntity packetRoot = riding != null ? riding : vehicles.serverVehicleEntity();
        Integer teleportVehicleId = packetRoot == null ? serverVehicle : Integer.valueOf(packetRoot.getEntityId());
        TeleportAcceptData teleport =
                setbacks.vehicleTeleports().checkVehicleTeleportQueue(teleportVehicleId, newPos.x, newPos.y, newPos.z);
        BedrockTranslatedMovementGate movementGate = player.packetStateData.bedrockTranslatedMovement;
        if (!teleport.isTeleport() && (movementGate.isRejected() || setbacks.blocksBedrockTranslatedMovement())) {
            // A rejection belongs to the auth frame's rider rotation; an
            // older grant expires when a correction starts blocking movement.
            if (!movementGate.isRejected()) movementGate.clear();
            event.setCancelled(true);
            return;
        }
        var decision = movementGate.take();
        if (teleport.isTeleport()) {
            if (packetRoot != null && controlledVehicle == null) {
                applyAcceptedVehicleTeleportState(player, packetRoot, newPos, packet, teleport);
            }
            return;
        }
        // BedrockVehicleControl#controlledVehicle requires a living root: a vehicle with health still moves under its
        // rider, while the dead flag can outlive it.
        boolean authorizedVehicleMove = decision instanceof BedrockTranslatedMovementGate.Vehicle permit
                && controlledVehicle != null
                && serverVehicle != null
                && serverVehicle == controlledVehicle.getEntityId()
                && permit.entityId() == controlledVehicle.getEntityId();
        if (!authorizedVehicleMove
                || !vehicles.isServerPlayerPassengerOf(serverVehicle)
                || setbacks.shouldBlockVehicleMovement(true)
                || player.isInBed) {
            event.setCancelled(true);
        }
    }

    private static void receiveJavaMoveVehicle(
            PacketReceiveEvent<ServerboundMoveVehicle> event,
            CultPlayer player,
            ServerboundMoveVehicle packet,
            Vec3 newPos) {
        PacketStateData state = player.packetStateData;
        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        SetbackTeleportUtil setbacks = player.getSetbackTeleportUtil();
        // MCP-Reborn LocalPlayer#sendChanges sends the passenger Rot immediately before ServerboundMoveVehiclePacket.
        // ClientPacketListener#handleMoveVehicle and #handleTeleportEntity echo MoveVehicle alone from the packet
        // handler, which snaps state without advancing AbstractBoat#tick state.
        boolean paired = state.isAwaitingVehicleMoveAfterPassengerRotation();
        boolean firstTickMove = !state.clientTickVehicleMoveThisClientTick;
        boolean fromClientTick = paired || (state.hasPassengerRotationThisClientTick() && firstTickMove);
        PacketEntity root = currentVehicleRoot(player, fromClientTick);
        TeleportAcceptData teleport = setbacks.vehicleTeleports()
                .checkVehicleTeleportQueue(
                        // Handler responses precede the mount's pong, so the acknowledged graph may still name
                        // the preceding vehicle. The ordered response queue identifies which entity answered.
                        !fromClientTick || root == null ? null : root.getEntityId(),
                        newPos.x,
                        newPos.y,
                        newPos.z,
                        fromClientTick);
        if (teleport.isTeleport() && teleport.getVehicleTeleportId() != null) {
            root = player.compensatedEntities.getEntity(teleport.getVehicleTeleportId());
        }
        if (!teleport.isTeleport() && !fromClientTick && firstTickMove) {
            // While the vehicle-switch buffer covers a root this client controls, its move counts as this tick's.
            PacketEntity buffered = bufferedLocalAuthoritativeRoot(player, root);
            if (buffered != null) {
                fromClientTick = true;
                root = buffered;
            }
        }
        if (fromClientTick && vehicles.canOpenVehicleSwitchBufferForMovementPacket(root)) {
            // Minecraft#tick sends carried-slot changes before keybind handling,
            // then LocalPlayer#tick may move with a newly visible vehicle-control
            // mode. Keep the packet on the prediction path and let the bounded
            // vehicle-switch buffer decide how much uncertainty can be absorbed.
            vehicles.markVehicleSwitchMovementPacketBoundary();
        }
        // After the boundary above, which can open the buffer for this root.
        boolean canMove = vehicles.canClientAuthoritativelyMoveVehicleForMovementPacket(root, fromClientTick)
                || (fromClientTick && vehicles.isVehicleSwitchBufferActiveFor(root));
        // LocalPlayer#sendChanges reports only Entity#getRootVehicle, so no client tick moves a vehicle that rides
        // another entity, even one the player controls.
        boolean clientRoot = root != null
                && root.getRiding() == null
                && !player.compensatedEntities.displays.carrySelfUntracked();
        boolean tickMove = fromClientTick && clientRoot && canMove && !teleport.isTeleport();
        if (tickMove && !vehicles.steersWithItem(root)) {
            player.checkManager.getListener(VehiclePredictionRunner.class).evaluateItemControlledVehicle(root);
            setbacks.executeForceResync("mount steered without its item");
            tickMove = false;
        }
        if (!teleport.isTeleport() && !tickMove) {
            rejectVehicleMove(event, player, packet, clientRoot ? root : null, root, fromClientTick);
            return;
        }
        if (tickMove && !vehicles.takeRemovedVehicleMove(root)) {
            rejectVehicleMove(event, player, packet, root, root, true);
            return;
        }
        if (tickMove && !reportedRootTicked(player, root)) {
            receiveUntickedRootReport(event, player, root, packet, newPos);
            return;
        }

        if (teleport.isTeleport()) {
            event.setAnswersTeleport(true);
            state.teleportedThisClientTick = true;
            Vec3 forwarded = teleport.getForwardedPosition();
            if (forwarded != null && (forwarded.x != newPos.x || forwarded.y != newPos.y || forwarded.z != newPos.z)) {
                // The engine and the server take the queued target, never the client's coordinates near it.
                packet = new ServerboundMoveVehicle(
                        new Vec3d(forwarded.x, forwarded.y, forwarded.z),
                        packet.yaw(),
                        packet.pitch(),
                        packet.onGround(),
                        packet.hasOnGround());
                event.replace(packet);
                newPos = forwarded;
            }
        }
        state.markVehicleMove(tickMove);
        if (fromClientTick) {
            state.clientTickVehicleMoveThisClientTick = true;
            if (!teleport.isTeleport()) {
                // The rider's Rot before this move left the root's pre-travel pass to it.
                if (!state.receivedMovementThisClientTick
                        || firstTickMove && state.hasPassengerRotationThisClientTick())
                    player.checkManager.getSimulationProcessor().applyEntityMovesBeforeTravel();
                state.receivedMovementThisClientTick = true;
                state.sentPositionCache.onTickVehicleMovement();
            }
        }

        // LocalPlayer#tick sends one vehicle move per client tick, after the root's own tick.
        boolean ranTick = tickMove && firstTickMove;
        boolean withheldTick = ranTick && setbackBlocksVehicleMovement(player);
        player.checkManager.dispatchPrePredictionReceive(event);
        // 1.21.2/1.21.3 MoveVehicle has no on-ground field. ViaBackwards
        // 1.21.4 -> 1.21.2 appends literal true when upgrading that packet,
        // so the observed codec's field presence alone is not client evidence.
        // Keep the raw packet intact and use collision-derived ground carry
        // unless both the original client and observed layout report the bit.
        boolean clientReportsOnGround =
                packet.hasOnGround() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_4);
        // A timer rejection must take effect before interpolation, boat state, or pig/strider boost advances.
        if (event.isCancelled() && !teleport.isTeleport()) {
            if (ranTick && root instanceof PacketEntityNautilus nautilus) nautilus.takeRidingJump();
            if (ranTick && root instanceof PacketEntityHorse horse) horse.takeRidingJump(horse.onGround);
            if (ranTick && paired) tickBoost(player, root);
            state.vehicleMovementOnGroundPresent = clientReportsOnGround;
            state.vehicleMovementReportedOnGround = clientReportsOnGround && packet.onGround();
            boolean ranWithheldTick = withheldTick
                    && vehicles.runWithheldTick(
                            root, newPos, state.vehicleMovementReportedOnGround, packet.yaw(), packet.pitch());
            if (!ranWithheldTick && tickMove && clientReportsOnGround && setbackBlocksVehicleMovement(player)) {
                vehicles.applyWithheldTickGround(root, packet.onGround());
            }
            if (ranTick && root.isBoat()) {
                BoatTransform.turnWithheldTick(player, root);
                // A correction on its way snaps the boat's yaw, unless the boat is already at its target.
                if (!setbackBlocksVehicleMovement(player)) root.clientPhysicalYaw += player.boatData.deltaRotation;
                else setbacks.vehicleTeleports().boatTurned(root, player.boatData.deltaRotation);
            }
            if (ranTick) setbacks.vehicleTeleports().moveReported(root, newPos);
            return;
        }
        // A paired move is a client tick move, never a teleport answer, so it has a root.
        // Count even if its prediction subsequently requires a correction.
        if (paired) tickBoost(player, root);
        state.vehicleMovementOnGroundPresent = clientReportsOnGround;
        state.vehicleMovementReportedOnGround = clientReportsOnGround && packet.onGround();
        if (tickMove && firstTickMove)
            vehicles.settleRootPaths(
                    root, newPos, state.vehicleMovementReportedOnGround, packet.yaw(), packet.pitch());
        state.vehicleMovementStartOnGround = root == null ? packet.onGround() : root.onGround;
        if (root != null) {
            // Through 26.2 AbstractBoat#tick takes getStatus() and runs super.tick()'s fluid update before its own
            // InterpolationHandler#interpolate moves the boat. From 26.3 Entity#commonTick interpolates before tick().
            boolean interpolatesBeforeBoatTick = player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_26_3);
            if (interpolatesBeforeBoatTick && tickMove && firstTickMove) root.interpolateBeforeLocalTravel(player);
            if (tickMove && root.isBoat()) player.boatData.tick(player);
            if (!interpolatesBeforeBoatTick && tickMove && firstTickMove) root.interpolateBeforeLocalTravel(player);
            Vec3 from = currentVehiclePhysicalPosition(root, new Vec3(player.x, player.y, player.z));
            float yaw = vehicles.controlledTravelYaw(root, packet.yaw());
            float pitch = vehicles.controlledTravelPitch(root, packet.pitch());
            double lastX = player.lastX, lastY = player.lastY, lastZ = player.lastZ;
            double x = player.x, y = player.y, z = player.z;
            player.lastX = x;
            player.lastY = y;
            player.lastZ = z;
            player.x = newPos.x;
            player.y = newPos.y;
            player.z = newPos.z;
            if (tickMove) {
                // Protocols through 1.21.3 do not encode an on-ground bit in
                // ServerboundMoveVehiclePacket. Preserve that absence instead of
                // fabricating false; the simulation can still prove the resulting
                // ground state from the movement collision.
                boolean reportedOnGround =
                        clientReportsOnGround ? packet.onGround() : state.vehicleMovementStartOnGround;
                VehiclePositionUpdate update = new VehiclePositionUpdate(
                        from, newPos, yaw, pitch, reportedOnGround, clientReportsOnGround, true);
                setbacks.holdSafePosition();
                try {
                    player.checkManager.onVehiclePositionUpdate(update);
                } finally {
                    setbacks.releaseSafePosition();
                }
                VehiclePredictionRunner runner = player.checkManager.getListener(VehiclePredictionRunner.class);
                Boolean correctedOnGround = runner.takeCorrectedOnGround();
                float correctedYaw = runner.takeCorrectedYaw();
                if (setbackBlocksVehicleMovement(player)) {
                    if (tickMove && clientReportsOnGround && root instanceof PacketEntityHorse) {
                        vehicles.applyWithheldTickGround(root, packet.onGround());
                    }
                    event.setCancelled(true);
                    player.lastX = lastX;
                    player.lastY = lastY;
                    player.lastZ = lastZ;
                    player.x = x;
                    player.y = y;
                    player.z = z;
                    if (ranTick) {
                        if (root.isBoat())
                            setbacks.vehicleTeleports().boatTurned(root, player.boatData.deltaRotation);
                        setbacks.vehicleTeleports().moveReported(root, newPos);
                    }
                    return;
                }
                if (!Float.isNaN(correctedYaw)) {
                    // The boat's yaw is the one AbstractBoat#controlBoat turned it to, which the next tick turns on.
                    yaw = correctedYaw;
                    packet = correctYawClaim(event, player, packet, yaw);
                }
                // The root's ground is the one its own move set; the prediction stages it where the report differs.
                boolean onGround = correctedOnGround != null
                        ? correctedOnGround
                        : clientReportsOnGround ? state.desiredOnGroundOr(packet.onGround()) : root.onGround;
                if (correctedOnGround != null) correctOnGroundClaim(event, player, packet, onGround);
                vehicles.applyControlledVehicleMove(root, newPos, onGround, yaw, pitch);
                setbacks.vehicleTeleports().forgetReportedPlace();
            } else {
                applyAcceptedVehicleTeleportState(player, root, newPos, packet, teleport);
                float answerYaw = answerYaw(teleport, root);
                if (!Float.isNaN(answerYaw)) packet = correctYawClaim(event, player, packet, answerYaw);
                // ServerboundMoveVehiclePacket#fromEntity echoes the root's onGround, which the response handler
                // took from the server or left as it was. The server reads the echo's bit, so it gets that one.
                if (clientReportsOnGround) correctOnGroundClaim(event, player, packet, root.onGround);
            }
        }

        // ServerGamePacketListenerImpl#handleMoveVehicle moves whatever root the server has the player controlling.
        // A checked move still reaches it only while that root is the vehicle the client moved; across a sent
        // mount, dismount or stacking the client has not answered yet, the server never sees it.
        if (!vehicles.serverMovesVehicleFor(root)) event.setCancelled(true);

        player.checkManager.dispatchReceiveHandlers(event);
    }

    /** Pig#tickRidden and Strider#tickRidden tick the boost inside travelRidden, gated on isAlive(). */
    private static void tickBoost(CultPlayer player, PacketEntity root) {
        if (root instanceof PacketEntityRideable rideable
                && rideable.actionAlive
                && rideable.hasSaddle
                && player.compensatedEntities.vehicles.passengerIndex(rideable) == 0) {
            rideable.boost.tick(player.packetStateData.acceptedClientTick);
        }
    }

    /**
     * Whether the client tick that sent this checked MoveVehicle ran its root's entity tick. Before 26.3
     * LocalPlayer#tick sends it from the rider's Entity#rideTick, which ClientLevel#tickPassenger only runs under the
     * root's tick. From 26.3 Minecraft#tick runs LocalPlayer#sendChanges after ClientLevel#tickEntities whether or not
     * that skipped the root. The report has not moved the root yet, so its ticking section is the one the tick began
     * with.
     */
    private static boolean reportedRootTicked(CultPlayer player, PacketEntity root) {
        return player.getClientVersion().isOlderThan(ClientVersion.V_26_3)
                || player.compensatedEntities.ticksInClientTick(root);
    }

    /**
     * A 26.3 LocalPlayer#sendChanges report of a root ClientLevel#tickEntities skipped. Neither AbstractBoat#tick nor
     * LivingEntity#travel ran, so the report advances no vehicle state, and ServerboundMoveVehiclePacket#fromEntity
     * states the root where it was: any other position is a move the client cannot make.
     */
    private static void receiveUntickedRootReport(
            PacketReceiveEvent<ServerboundMoveVehicle> event,
            CultPlayer player,
            PacketEntity root,
            ServerboundMoveVehicle packet,
            Vec3 reported) {
        PacketStateData state = player.packetStateData;
        state.markVehicleMove(false);
        state.clientTickVehicleMoveThisClientTick = true;
        state.receivedMovementThisClientTick = true;
        state.sentPositionCache.onTickVehicleMovement();
        if (!reportsUnmovedRoot(player, root, reported)) {
            player.checkManager.getCheck(VehicleTimer.class).onMoveVehicle(event, player, packet);
            event.setCancelled(true);
            if (!setbackBlocksVehicleMovement(player)) {
                player.compensatedEntities.vehicles.forceResyncVehicleSwitchBuffer(root, "unticked-root-moved");
                player.checkManager.getCheck(BadPacketsVehicle.class).handleInvalidVehiclePacket(true);
            }
            return;
        }

        player.checkManager.dispatchPrePredictionReceive(event);
        // ServerGamePacketListenerImpl#handleMoveVehicle applies the reported ground; the root kept its own.
        if (packet.hasOnGround()) state.stageDesiredOnGround(root.onGround);
        if (!player.compensatedEntities.vehicles.serverMovesVehicleFor(root)) event.setCancelled(true);
        player.checkManager.dispatchReceiveHandlers(event);
    }

    /**
     * ServerboundMoveVehiclePacket#fromEntity of a root that did not move: its interpolation target while it has one,
     * read back from the target's box, or else its position.
     */
    private static boolean reportsUnmovedRoot(CultPlayer player, PacketEntity root, Vec3 reported) {
        var interpolation = root.newPacketLocation;
        if (interpolation != null && interpolation.hasActiveInterpolationTarget()) {
            return reported.distanceToSqr(interpolation.targetPosition()) < 1.0E-12D;
        }
        Vec3 position = currentVehiclePhysicalPosition(root, new Vec3(player.x, player.y, player.z));
        return reported.x == position.x && reported.y == position.y && reported.z == position.z;
    }

    /** A MoveVehicle that is neither a teleport answer nor a checkable LocalPlayer#tick move of this client's root. */
    private static void rejectVehicleMove(
            PacketReceiveEvent<ServerboundMoveVehicle> event,
            CultPlayer player,
            ServerboundMoveVehicle packet,
            @Nullable PacketEntity clientRoot,
            @Nullable PacketEntity root,
            boolean fromClientTick) {
        PacketStateData state = player.packetStateData;
        // VehicleTimer observes every decoded movement, also the moves rejected here before the checks.
        player.checkManager.getCheck(VehicleTimer.class).onMoveVehicle(event, player, packet);
        event.setCancelled(true);
        state.markVehicleMove(false);
        boolean removed = fromClientTick && player.compensatedEntities.vehicles.ridesRemovedVehicle(root);
        // forceResyncVehicleSwitchBuffer can start the setback the second test reads.
        if (!removed && !setbackBlocksVehicleMovement(player)) {
            player.compensatedEntities.vehicles.forceResyncVehicleSwitchBuffer(
                    root, "vehicle-switch-buffer-invalid-packet");
        }
        if (!removed && (!setbackBlocksVehicleMovement(player) || !fromClientTick)) {
            player.checkManager.getCheck(BadPacketsVehicle.class).handleInvalidVehiclePacket(fromClientTick);
        }
        if (fromClientTick) {
            // LocalPlayer#sendChanges reports only Entity#getRootVehicle: a vehicle riding another entity has no
            // client tick move to interpolate before.
            if (clientRoot != null && !state.clientTickVehicleMoveThisClientTick)
                clientRoot.interpolateBeforeLocalTravel(player);
            state.clientTickVehicleMoveThisClientTick = true;
            state.receivedMovementThisClientTick = true;
            state.sentPositionCache.onTickVehicleMovement();
        }
    }

    private static void applyAcceptedVehicleTeleportState(
            CultPlayer player,
            PacketEntity packetRoot,
            Vec3 position,
            ServerboundMoveVehicle vehiclePacket,
            TeleportAcceptData teleportData) {
        player.checkManager.getListener(VehiclePredictionRunner.class).dropZeroVerticalCarry();
        VehicleTeleportData vehicleTeleportData = teleportData.getVehicleTeleportData();
        if (vehicleTeleportData != null && vehicleTeleportData.getEntityId() == packetRoot.getEntityId()) {
            if (vehicleTeleportData.getApplication() != VehicleTeleportData.Application.ENTITY_TELEPORT) {
                player.compensatedEntities.vehicles.applyAcceptedVehicleCorrection(packetRoot, vehicleTeleportData);
                SetBackData setback = teleportData.getSetback();
                // Entity#absSnapTo keeps the onGround the client's last tick left.
                player.compensatedEntities.vehicles.settleCorrectedGround(packetRoot, setback);
                Vec3 physical = packetRoot.clientPhysicalPosition;
                player.x = physical.x;
                player.y = physical.y;
                player.z = physical.z;
                return;
            }
            player.compensatedEntities.vehicles.applyAcceptedVehicleTeleportEntityState(
                    vehicleTeleportData.getEntityId(),
                    vehicleTeleportData.getPosition(),
                    vehicleTeleportData.getYaw(),
                    vehicleTeleportData.getPitch(),
                    vehicleTeleportData.getOnGround(),
                    vehicleTeleportData.getDeltaMovement(),
                    false);
            if (!player.isBedrockMovement())
                player.packetEntityReplication.teleportAnswered(
                        packetRoot, teleportData.getVehicleTeleportTransaction());
            player.compensatedEntities.vehicleTeleportAnswered(packetRoot, vehicleTeleportData.getPosition());
        } else {
            // MCP-Reborn ClientPacketListener#handleMoveVehicle snaps only position and rotation (Entity#absSnapTo),
            // so its ServerboundMoveVehiclePacket#fromEntity echo carries the onGround the root's last tick left. The
            // echo cannot change it; Geyser writes the Bedrock packet from its own state.
            boolean onGround;
            if (player.isBedrockMovement() && vehiclePacket.hasOnGround()) {
                onGround = vehiclePacket.onGround();
            } else {
                SetBackData setback = teleportData.getSetback();
                DesyncStatus horseOnGround = setback == null ? null : setback.getHorseOnGround();
                // The last tick's onGround belongs to the movement this setback rejected; the horse leaves the setback
                // with the onGround of the move that reached its position, for every version's next tick.
                onGround = horseOnGround == null ? packetRoot.onGround : horseOnGround.determinePessimistically();
                if (horseOnGround != null) {
                    player.checkManager.getSimulationProcessor().setCorrectedRootGround(onGround);
                }
            }
            player.compensatedEntities.vehicles.applyVehiclePacketPosition(
                    packetRoot, position, onGround, vehiclePacket.yaw(), vehiclePacket.pitch());
        }
    }

    /**
     * The yaw ServerboundMoveVehiclePacket#fromEntity echoes for an answered ClientboundMoveVehicle: the yaw
     * ClientPacketListener#handleMoveVehicle snapped the root to, or the root's own yaw when it did not snap. NaN for
     * an answer to another teleport, and while the root's yaw is not known or it reports an interpolation target.
     */
    private static float answerYaw(TeleportAcceptData teleport, PacketEntity root) {
        VehicleTeleportData correction = teleport.getVehicleTeleportData();
        if (correction == null
                || correction.getEntityId() != root.getEntityId()
                || correction.getApplication() == VehicleTeleportData.Application.ENTITY_TELEPORT) {
            return Float.NaN;
        }
        if (correction.getApplication() == VehicleTeleportData.Application.MOVE_VEHICLE_SNAP) {
            return correction.getYaw();
        }
        return root.clientPhysicalYawCurrent && !root.hasActiveLocalRootInterpolation()
                ? root.clientPhysicalYaw
                : Float.NaN;
    }

    /** Forwards {@code packet} with the yaw the engine holds for the root when the claim differs; the packet sent on. */
    private static ServerboundMoveVehicle correctYawClaim(
            PacketReceiveEvent<ServerboundMoveVehicle> event,
            CultPlayer player,
            ServerboundMoveVehicle packet,
            float yaw) {
        if (Float.compare(packet.yaw(), yaw) == 0
                || !player.checkManager.getCheck(VehicleOffset.class).shouldModifyPackets()) return packet;
        ServerboundMoveVehicle corrected = new ServerboundMoveVehicle(
                packet.position(), yaw, packet.pitch(), packet.onGround(), packet.hasOnGround());
        event.replace(corrected);
        return corrected;
    }

    /** Forwards {@code packet} with the onGround the engine holds for the root when the claim differs. */
    private static void correctOnGroundClaim(
            PacketReceiveEvent<ServerboundMoveVehicle> event,
            CultPlayer player,
            ServerboundMoveVehicle packet,
            boolean onGround) {
        if (packet.onGround() == onGround
                || !player.checkManager.getCheck(VehicleGround.class).shouldModifyPackets()) return;
        event.replace(new ServerboundMoveVehicle(
                packet.position(), packet.yaw(), packet.pitch(), onGround, packet.hasOnGround()));
    }

    static boolean setbackBlocksVehicleMovement(CultPlayer player) {
        SetbackTeleportUtil setbacks = player.getSetbackTeleportUtil();
        return setbacks.vehicleTeleports().hasUnacknowledgedSetbackVehicleTeleport()
                || setbacks.shouldBlockVehicleMovement();
    }

    static Vec3 currentVehiclePhysicalPosition(PacketEntity root, Vec3 fallback) {
        Vec3 physical = root.clientPhysicalPosition == null ? root.desyncClientPos : root.clientPhysicalPosition;
        return physical == null ? fallback : physical;
    }

    @Nullable
    private static PacketEntity currentVehicleRoot(CultPlayer player, boolean fromClientTick) {
        PacketEntity root = player.compensatedEntities.getSelf().getRiding();
        if (root != null) return root;

        CompensatedVehicleState vehicles = player.compensatedEntities.vehicles;
        PacketEntity serverVehicle = vehicles.serverVehicleEntity();
        return serverVehicle != null
                        && (vehicles.canServerPlayerVehicleBeLocalAuthoritativeForMovementPacket(fromClientTick)
                                || fromClientTick
                                        && (vehicles.canOpenVehicleSwitchBufferForMovementPacket(serverVehicle)
                                                || vehicles.isVehicleSwitchBufferActiveFor(serverVehicle)))
                ? serverVehicle
                : null;
    }

    @Nullable
    private static PacketEntity bufferedLocalAuthoritativeRoot(CultPlayer player, @Nullable PacketEntity packetRoot) {
        if (isBufferedLocalAuthoritativeRoot(player, packetRoot)) return packetRoot;
        PacketEntity serverVehicle = player.compensatedEntities.vehicles.serverVehicleEntity();
        return isBufferedLocalAuthoritativeRoot(player, serverVehicle) ? serverVehicle : null;
    }

    private static boolean isBufferedLocalAuthoritativeRoot(CultPlayer player, @Nullable PacketEntity root) {
        return player.compensatedEntities.vehicles.isVehicleSwitchBufferActiveFor(root)
                && player.compensatedEntities.vehicles.canClientAuthoritativelyMoveVisibleRoot(root);
    }

    @CultPacketHandler
    public void onPlayerAction(
            PacketReceiveEvent<ServerboundPlayerAction> event, CultPlayer player, ServerboundPlayerAction packet) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        PlayerAction action = packet.action();
        boolean predictedDig = action == PlayerAction.START_DESTROY_BLOCK || action == PlayerAction.STOP_DESTROY_BLOCK;
        if (predictedDig) player.compensatedWorld.advanceClientPredictionSequence(packet.sequence());
        breakPassengerRotationPair(event, player);
        try {
            player.checkManager.dispatchPrePredictionReceive(event);
            if (predictedDig) withholdDroppedAction(event, player);
            if (action == PlayerAction.START_DESTROY_BLOCK) {
                player.packetStateData.startDestroyBlockState =
                        player.compensatedWorld.clientLevelStateAt(packet.position());
            }
            if (predictsBreak(player, packet)) {
                // MultiPlayerGameMode#destroyBlock breaks the block the ClientLevel holds.
                player.compensatedWorld.setClientOnlyView(true);
                player.compensatedWorld.startPredicting();
                try {
                    if (action == PlayerAction.START_DESTROY_BLOCK) {
                        player.compensatedWorld
                                .unsentSlotStart()
                                .breaking(packet, player.compensatedWorld.clientPredictionSequence());
                    }
                    ClientBlockActions.breakBlock(player, packet.position());
                } finally {
                    player.compensatedWorld.stopPredicting(packet.sequence());
                    player.compensatedWorld.setClientOnlyView(false);
                }
            } else if (action == PlayerAction.START_DESTROY_BLOCK) {
                int sequence = player.compensatedWorld.clientPredictionSequence();
                player.compensatedWorld.declaredPlacements().started(packet, sequence);
                ClientBlockActions.attackBlock(player, packet);
                player.compensatedWorld.unsentSlotStart().started(packet, sequence);
            } else if (action == PlayerAction.ABORT_DESTROY_BLOCK) {
                player.packetStateData.digAbortedThisClientTick = true;
            }
            player.checkManager.dispatchReceiveHandlers(event);
            var reconciler = player.blockActionReconciler;
            if (predictedDig) {
                // BlockStatePredictionHandler keeps the predicted break until a block-changed ack reaches its sequence.
                // abortServerDestroy can forward a rejected STOP as an ABORT, so reaching the server is read after it.
                if (!reachesServer(event, player)) reconciler.abortServerDestroy(event, packet);
                if (!reachesServer(event, player)) reconciler.rejectDig(packet);
                else if (!settlesWithHold(player, packet, event.getPacket())) reconciler.forwarded(packet.sequence());
            }
        } finally {
            endPacket(player);
        }
    }

    /**
     * A dig a check holds for the look its client tick sends reaches the server only if that look judges it so.
     * {@code sent} is the dig, or the ABORT that already took its place. A held STOP that would end the server's
     * destroy session goes as an ABORT when dropped, which ends the session and acknowledges the sequence. False when
     * no check holds the dig.
     */
    private static boolean settlesWithHold(
            CultPlayer player, ServerboundPlayerAction packet, ServerboundPlayerAction sent) {
        var connection = player.user.getCultConnection();
        var reconciler = player.blockActionReconciler;
        ServerboundPlayerAction abort =
                sent.action() == PlayerAction.ABORT_DESTROY_BLOCK ? sent : reconciler.abortInPlaceOf(sent);
        boolean held = connection.forwardHold().whenSettled(forwarded -> {
            // Observe-only holds no dig.
            if (forwarded || abort != null || player.isObserveOnly()) {
                reconciler.forwarded(packet.sequence());
                return;
            }
            reconciler.rejectDig(packet);
        });
        if (held && abort != null) connection.forwardIfHeldPacketDropped(ServerboundPackets.PLAYER_ACTION, abort);
        return held;
    }

    // The client destroys the block at once when STOP finishes a breakable block, or START breaks it instantly. No
    // damage means it is unbreakable by creative players (with swords).
    private static boolean predictsBreak(CultPlayer player, ServerboundPlayerAction packet) {
        int block = player.compensatedWorld.clientLevelStateAt(packet.position());
        return switch (packet.action()) {
            case STOP_DESTROY_BLOCK ->
                DataTables.defaults().registry().facts(block).destroyTime() != -1.0f;
            case START_DESTROY_BLOCK -> BlockBreakSpeed.getBlockDamage(player, block) >= 1;
            default -> false;
        };
    }

    @CultPacketHandler
    public void onUseItemOn(
            PacketReceiveEvent<ServerboundUseItemOn> event, CultPlayer player, ServerboundUseItemOn packet) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        player.compensatedWorld.advanceClientPredictionSequence(packet.sequence());
        breakPassengerRotationPair(event, player);
        int useOnsThisTick = ++player.packetStateData.useItemOnsThisClientTick;
        try {
            player.checkManager.dispatchPrePredictionReceive(event);
            withholdDroppedAction(event, player);
            Hand hand = packet.hand();
            player.lastBlockPlaceUseItem = System.currentTimeMillis();

            SimItemStack placedWith = player.blockActionReconciler.judgedHandItem(hand);
            if (player.getInventory().getHandItem(hand).getItem() == ItemTypes.END_CRYSTAL
                    && EndCrystals.isCrystalBase(player, packet.blockPosition())) {
                player.clientSideCrystals.placed(packet.sequence());
            }
            BlockPlace blockPlace = new BlockPlace(
                    player,
                    hand,
                    packet.blockPosition(),
                    packet.blockFace(),
                    placedWith,
                    SpigotConversionUtil.fromProtocolVec(packet.cursor()),
                    packet.sequence());

            // Deny fun stuff like teleport bridging
            BlockPos placedAgainst = blockPlace.getPlacedAgainstBlockLocation();
            GhostBlockMitigator ghostBlockMitigator = player.getGhostBlockMitigator();

            // The server resolves a use against the state it has at the clicked block, not the client's.
            boolean clientsBlock = player.compensatedWorld.holdsBlockServerLacks(placedAgainst);
            if (clientsBlock) blockPlace.withhold();

            // Should we call the anticheat placing checks?
            if (!clientsBlock
                    && !ghostBlockMitigator.isDesyncPos(placedAgainst)
                    && BlockPlace.places(placedWith)) {
                player.checkManager.onBlockPlace(blockPlace);
                player.checkManager.queuePostFlyingBlockPlace(blockPlace);
            }
            if (!blockPlace.isCancelled() && !player.getSetbackTeleportUtil().withholdsClientActions()) {
                withholdUnhandledUse(event, player, useOnsThisTick);
            }
            // The player tried placing blocks in air/water or failed other checks
            // Or the player tried playing blocks while pending a teleport
            ClientBlockActions.Prediction applied = null;
            if (!player.isObserveOnly()
                    && (blockPlace.isCancelled()
                            || event.isCancelled()
                            || player.getSetbackTeleportUtil().withholdsClientActions())) {
                // Invalid block place due to placing on a ghost block
                blockPlace.withhold();

                if (!event.isCancelled()) {
                    event.setCancelled(true);
                    // Neither a tick's clicks on a block only the client holds nor those sent before the client took
                    // the correction in flight are invalid packets.
                    if (blockPlace.isInvalid() || useOnsThisTick > USES_PER_TICK) player.onPacketCancel();
                }

                ClientBlockActions.Prediction withheld = player.blockActionReconciler.rejectPlace(packet);
                // Only a use the engine itself withholds reports the client's swing, not one a place check cancels.
                if (!blockPlace.isInvalid()) ClientBlockActions.useOnSwing(player, hand, withheld);
            } else { // Legit place
                ghostBlockMitigator.handlePseudoPlace(new GhostBlock(placedAgainst, placedWith));
                player.compensatedWorld.markForBlockPrediction(placedAgainst);
                BlockPos normal = blockPlace.getNormalBlockFace();
                BlockPos relative = placedAgainst.offset(normal.getX(), normal.getY(), normal.getZ());
                ghostBlockMitigator.handlePseudoPlace(new GhostBlock(relative, placedWith));
                player.compensatedWorld.markForBlockPrediction(relative);
                applied = PlaceHandler.handleQueuedUseItemOn(player, packet);
            }

            var place = new PredictedPlace(player, packet, applied);
            player.checkManager.dispatchReceiveHandlers(event);
            ForwardHold.Settlement settlement = forwarded -> {
                if (forwarded) player.blockActionReconciler.forwarded(packet.sequence());
                else place.reject();
            };
            if (hand == Hand.MAIN_HAND && reachesServer(event, player)) place.awaitSwing();
            // A use-on a check holds for the look its client tick sends reaches the server once that look has judged
            // it.
            if (!reachesServer(event, player)) settlement.settled(false);
            else if (!player.user.getCultConnection().forwardHold().whenSettled(settlement)) settlement.settled(true);
        } finally {
            endPacket(player);
        }
    }

    private static boolean doesNothing(ClientBlockActions.Prediction prediction) {
        return prediction.result().decline() == null
                && prediction.result().interaction().swing() == SimInteraction.Swing.NONE
                && prediction.writes().isEmpty();
    }

    /** A use_item_on's prediction and the correction a use-on the server does not receive needs. */
    private static final class PredictedPlace {
        private final CultPlayer player;
        private final ServerboundUseItemOn packet;
        private final int batch;
        private final Runnable placeDroppedStack = this::placeDroppedStack;
        private ClientBlockActions.Prediction applied;

        PredictedPlace(CultPlayer player, ServerboundUseItemOn packet, ClientBlockActions.Prediction applied) {
            this.player = player;
            this.packet = packet;
            this.applied = applied;
            this.batch = player.compensatedWorld.clientPredictionSequence();
        }

        void awaitSwing() {
            if (applied != null && doesNothing(applied) && player.getInventory().mayHoldDroppedStack()) {
                player.getInventory().awaitUseSwing(placeDroppedStack);
            }
        }

        /**
         * The client's use of a stack the server dropped. The server finds an empty hand, changes nothing and answers
         * with its block_changed_ack. A client that has handled the answer keeps only the stack it placed from.
         */
        private void placeDroppedStack() {
            if (!player.compensatedWorld.repeatPrediction(batch, packet.sequence(), () -> {
                if (player.getInventory().getHandItem(Hand.MAIN_HAND).getItem() == ItemTypes.END_CRYSTAL
                        && EndCrystals.isCrystalBase(player, packet.blockPosition())) {
                    player.clientSideCrystals.placed(packet.sequence());
                }
                applied = PlaceHandler.repeatUseItemOn(player, packet);
            })) PlaceHandler.handleAnsweredUseItemOn(player, packet);
        }

        void reject() {
            // Observe-only forwards every use-on.
            if (player.isObserveOnly()) {
                player.blockActionReconciler.forwarded(packet.sequence());
                return;
            }
            player.getInventory().stopAwaitingUseSwing(placeDroppedStack);
            if (applied == null) return;
            player.blockActionReconciler.rejectPlace(packet, applied, batch);
            player.lookPlaceRecheck.withheld(packet);
        }
    }

    @CultPacketHandler
    public void onUseItem(PacketReceiveEvent<ServerboundUseItem> event, CultPlayer player, ServerboundUseItem packet) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        // MultiPlayerGameMode#useItem sends the rotation the use-ons of this click were made with.
        player.lookPlaceRecheck.yawKnown(packet.yaw());
        player.compensatedWorld.advanceClientPredictionSequence(packet.sequence());
        breakPassengerRotationPair(event, player);
        if (packet.hand() == Hand.MAIN_HAND) player.getInventory().settleUnsentSlotDrop();
        SimItemStack used = player.getInventory().getHandItem(packet.hand());
        if (used.getItem() == ItemTypes.WIND_CHARGE || used.getItem() == ItemTypes.ENDER_PEARL) {
            player.clientSideProjectiles.thrown(packet.sequence());
        }
        int usesThisTick = ++player.packetStateData.useItemsThisClientTick;
        try {
            player.checkManager.dispatchPrePredictionReceive(event);
            withholdDroppedAction(event, player);
            withholdUnhandledUse(event, player, usesThisTick);
            boolean restart = player.usesModernJavaItemUse()
                    && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                    && player.clientItemUse.restartsBeforeCompletion();
            SimItemStack restartStack = restart ? player.getInventory().getHandItem(packet.hand()) : null;
            // The blocks of a use the server does not receive stay the server's.
            boolean entersWorld = reachesServer(event, player) || player.isBedrockMovement();
            var use = new PredictedUse(player, packet, entersWorld);
            use.predict();
            player.clientFluidShapes.onSuccess(use::predictAgain);
            player.lastBlockPlaceUseItem = System.currentTimeMillis();
            player.checkManager.dispatchReceiveHandlers(event);
            if (reachesServer(event, player)) {
                ForwardHold.Settlement settlement = forwarded -> {
                    if (forwarded) player.blockActionReconciler.forwarded(packet.sequence());
                    else use.reject();
                };
                if (!player.user.getCultConnection().forwardHold().whenSettled(settlement)) settlement.settled(true);
                if (restart)
                    player.clientItemUse.restarted(
                            packet.hand(), restartStack, packet.sequence(), player.packetStateData.acceptedClientTick);
            } else {
                use.reject();
            }
        } finally {
            endPacket(player);
        }
    }

    /** A use_item's prediction and the correction a use the server does not receive needs. */
    private static final class PredictedUse {
        private final CultPlayer player;
        private final ServerboundUseItem packet;
        private final SimItemStack held;
        private boolean entersWorld;
        private ClientBlockActions.Prediction applied;
        private int batch;
        private boolean rejected;

        PredictedUse(CultPlayer player, ServerboundUseItem packet, boolean entersWorld) {
            this.player = player;
            this.packet = packet;
            this.held = ItemUtil.copy(player.getInventory().getHandItem(packet.hand()));
            this.entersWorld = entersWorld;
        }

        void predict() {
            applied = entersWorld
                    ? PlaceHandler.handleQueuedUseItem(player, packet)
                    : PlaceHandler.handleWithheldUseItem(player, packet);
            batch = player.compensatedWorld.clientPredictionSequence();
        }

        void predictAgain() {
            if (entersWorld
                    && !player.compensatedWorld.repeatPrediction(
                            batch, packet.sequence(), () -> applied = PlaceHandler.repeatUseItem(player, packet))) {
                // The client has the server's blocks back, and the stack its use left until the server sends another.
                if (!held.matches(player.getInventory().getHandItem(packet.hand()))) return;
                entersWorld = false;
            }
            if (!entersWorld) applied = PlaceHandler.handleWithheldUseItem(player, packet);
            if (rejected) reject();
        }

        void reject() {
            rejected = true;
            if (applied == null) return;
            if (player.isObserveOnly()) {
                player.blockActionReconciler.forwarded(packet.sequence());
                return;
            }
            if (entersWorld) player.blockActionReconciler.rejectUse(packet, applied, batch);
            else player.blockActionReconciler.rejectUse(packet, applied);
        }
    }

    @CultPacketHandler("serverbound.client_tick_end")
    public void onClientTickEnd(PacketReceiveEvent<Opaque> event, CultPlayer player, Opaque packet) {
        processClientTickEndReceive(event, player);
    }

    /** Minecraft#tick ends every client tick with this packet; ClientTickEndTimeout also closes a stalled one. */
    public static void processClientTickEndReceive(PacketReceiveEvent<?> event, CultPlayer player) {
        if (event.getPhase() != ConnectionPhase.PLAY) return;
        player.lookPlaceRecheck.tickEnded();
        // A tick end made for a stalled client says nothing of the packets still on their way.
        if (event.isSynthetic()) player.clientFluidShapes.interrupted();
        else player.clientFluidShapes.clicksEnded();
        if (!event.isSynthetic()) player.useSwing.tickEnded();
        player.blockActionReconciler.clientTickEnded();
        if (!event.isSynthetic()) player.bundleDrops.clientTickEnded(player);
        player.compensatedWorld.unsentSlotStart().tickEnded();
        player.compensatedWorld.declaredPlacements().tickEnded();
        player.compensatedEntities.vehicles.tickEnded();
        player.packetStateData.digAbortedThisClientTick = false;
        player.getInventory().useAnswered(false);
        player.horseMountLook.clear();
        player.interpolationOptIn.clientTickEnded();
        player.sprintState.onTickEndReceived();
        if (!event.isSynthetic()) {
            player.clientTickEndTimeout.onTickEnd(System.nanoTime());
            player.lastClientTickArrivedAt = System.nanoTime();
        }
        breakPassengerRotationPair(event, player);
        PacketStateData state = player.packetStateData;
        try {
            // The Geyser bridge ends each Bedrock client tick after translating its frame. Geyser's tick end here only
            // closes that frame's Java projection.
            if (!player.isBedrockMovement() && !endJavaClientTick(event, player)) return;
            state.receivedMovementThisClientTick = false;
            state.useItemOnsThisClientTick = 0;
            state.useItemsThisClientTick = 0;
            state.localPlayerTickStarted = false;
            state.glidingBeforeClientAction = null;
            state.bedrockTranslatedMovement.clear();
            state.clearMountedMovementTickState();
            if (state.serverFrozenTickStepsRemaining > 0) state.serverFrozenTickStepsRemaining--;
            state.teleportedThisClientTick = false;
        } finally {
            endPacket(player);
        }
    }

    /**
     * Ends a Java client tick in its order: the timer judges the boundary, then the look, LocalPlayer#aiStep's effects
     * and the receive checks, then the tick counters and per-tick state. Returns false when the timer cancelled the
     * boundary, which then ends no tick: it neither starts nor closes one, nor runs the tick-end simulation, and the
     * next accepted tick end closes the tick. LocalPlayer's position reminder still counts it. The watchdog's
     * synthetic tick end is a recovery boundary and always closes.
     */
    private static boolean endJavaClientTick(PacketReceiveEvent<?> event, CultPlayer player) {
        PacketStateData state = player.packetStateData;
        // The timer must judge the boundary before it advances idle physics, attack cooldown, or the tick index.
        player.checkManager.dispatchPrePredictionReceive(event);
        if (event.isCancelled() && !event.isSynthetic()) {
            // The client ran the tick whose end the timer rejects.
            state.sentPositionCache.onClientTickEnd();
            // Its use-ons and digs that no movement followed were picked with the look the client still holds.
            player.checkManager.doChecksWithKnownLook();
            BadPacketsJ useRotation = player.checkManager.getListener(BadPacketsJ.class);
            if (useRotation != null) useRotation.onRejectedTickEnd();
            ClientBlockEntityPass pass = player.compensatedWorld.onRejectedTickEnd();
            player.checkManager.dispatchRejectedTickEnd(state.receivedMovementThisClientTick);
            player.checkManager.getSimulationProcessor().travelRejectedSilentTick();
            player.checkManager.getListener(VehiclePredictionRunner.class).onRejectedTickEnd();
            endRejectedBoatTick(player);
            // LocalPlayer#aiStep read this tick's jump key, and the next one reads it as wasJumping.
            if (player.localPlayerTicks()) {
                FlightToggle.onClientTick(player);
                if (player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)) {
                    player.ridingJumpCharge.onClientTick(
                            player.compensatedEntities.vehicles.ridingJumpable(), player.boatData.nextVehicleJump);
                }
                if (state.flyingStopAfterTravel) {
                    player.checkManager.getSimulationProcessor().stopFlyingAfterTravel();
                }
            }
            state.flyingStartBeforeTravel = false;
            state.flightStopThisClientTick = false;
            TickTimer tickTimer = player.checkManager.getCheck(TickTimer.class);
            if (tickTimer != null) tickTimer.onRejectedTickEnd();
            player.checkManager.getCheck(VehicleTimer.class).onRejectedTickEnd();
            player.checkManager.getListener(DumbTimer.class).onRejectedTickEnd();
            // ClientLevel#tickNonPassenger ticks the mount before Entity#rideTick seats the player on it.
            player.packetEntityReplication.onRejectedTickEnd();
            player.compensatedEntities.vehicles.onRejectedTickEnd();
            player.compensatedEntities.onRejectedTickEnd(pass);
            player.checkManager.getSimulationProcessor().onTickAfterRejected();
            PlayerObserver observer = player.observer;
            if (observer != null) observer.tickRejected();
            // The client's next packets belong to its next tick.
            player.openWindow.onClientTick();
            state.receivedMovementThisClientTick = false;
            state.localPlayerTickInputOrCommandThisClientTick = false;
            state.carriedItemClaimedThisClientTick = false;
            state.heldSlotEcho = -1;
            state.vehicleMovedThisClientTick = false;
            state.clientTickVehicleMoveThisClientTick = false;
            state.clearMountedMovementTickState();
            return false;
        }
        // Where a loaded client's LocalPlayer#sendChanges would have sent this tick's MoveVehicle.
        if (!event.isSynthetic()) JavaLoadingRootTick.travel(player);
        // Where a loaded client's LocalPlayer#sendChanges must have sent it and did not.
        if (!event.isSynthetic()) JavaUnreportedRootTick.travel(player);
        // LivingEntity#baseTick runs LocalPlayer#tickDeath first. Its removal skips this tick's aiStep, while the
        // rest of Player#tick, attack ticker included, still runs. A synthetic tick end is a timeout, not a client
        // tick.
        boolean playerTicked = startLocalPlayerTick(player, !event.isSynthetic());
        // ClientPacketListener#handleMovePlayer leaves both xLast and yRotLast / xRotLast alone.
        // A silent step back to the last sent position also kept the last sent look. Treat the
        // missing rotation like a Pos packet, including the look the teleport itself stated.
        if (state.teleportedThisClientTick
                && !state.receivedMovementThisClientTick
                && !event.isSynthetic()
                && state.lastSentTickPosition != null
                && !state.lastSentTickPosition.equals(state.clientSidePosition)
                && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
                && player.localPlayerTicks()
                && !player.localPlayerRemovedThisTick()
                && player.cameraEntity.isSelf()
                && !player.compensatedEntities.vehicles.hasClientPlayerPassengerState()
                && !state.hasPassengerRotationThisClientTick()) {
            TeleportAcceptData movement = new TeleportAcceptData();
            if (keepsLastSentRotation(player, movement)) {
                UnsentLook look = player.checkManager.getSimulationProcessor().getUnsentLook();
                look.turnedWithoutSending(player.xRot, player.yRot, state.lastSendPositionYaw);
                look.tickMovementSent();
                player.lastTickXRot = player.xRot;
                player.lastTickYRot = player.yRot;
                applyRotation(player, state.lastSendPositionYaw, state.lastSendPositionPitch, false, movement);
            }
        }
        player.checkManager.doChecksWithKnownLook();
        // LocalPlayer#aiStep finished before ServerboundClientTickEndPacket.
        onAiStepObserved(player);
        if (playerTicked) onLocalPlayerAttackTick(player);
        onAiStepStarted(player);
        player.checkManager.dispatchReceiveHandlers(event);
        // Player#tick assigned noPhysics from isSpectator; the next tick's early pushes read it.
        if (playerTicked) state.localPlayerNoPhysics = player.gamemode == GameMode.SPECTATOR;
        // LivingEntity#tick skips aiStep on the tick LocalPlayer#tickDeath removes the player.
        boolean aiStep = player.localPlayerTicks();
        boolean ticked = aiStep || player.localPlayerRemovedThisTick();
        // FlightToggle reads this tick's ClientSprintState#flagBeforeAiStep, which onClientTickEnd releases.
        if (aiStep) FlightToggle.onClientTick(player);
        // Entity#isAffectedByBlocks excludes the noPhysics spectator, and Entity#canUsePortal a passenger.
        if (aiStep) {
            player.localPortalProcess.onAiStep(
                    player.intersectedWithNetherPortal && player.gamemode != GameMode.SPECTATOR && !player.inVehicle());
        }
        if (aiStep && !event.isSynthetic() && player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_2)) {
            player.ridingJumpCharge.onClientTick(
                    player.compensatedEntities.vehicles.ridingJumpable(), player.boatData.nextVehicleJump);
        } else {
            player.ridingJumpCharge.forget();
        }
        player.sprintState.onClientTickEnd();
        // A synthetic tick end is a timeout, not a client tick that runs LocalPlayer#sendPosition.
        if (!event.isSynthetic()) state.sentPositionCache.onClientTickEnd();

        player.endCountedClientTick();
        if (!event.isSynthetic()) player.bundleDrops.clientTickCounted();
        if (ticked) state.localPlayerTickedSinceSpawn = true;
        // ClientLevel#tickPassenger runs Entity#rideTick even while LocalPlayer#tick waits for the client to load.
        if (aiStep || player.compensatedEntities.getSelf().inVehicle()) {
            state.lastDeltaConsumedTickEndTransaction = player.lastTransactionReceived.get();
        }
        state.heldSlotEcho = -1;
        state.heldSlotSetWithScreenOpen = false;
        state.flyingStartBeforeTravel = false;
        state.flightStopThisClientTick = false;
        state.localPlayerTickInputOrCommandThisClientTick = false;
        state.vehicleMovedThisClientTick = false;
        state.clientTickVehicleMoveThisClientTick = false;
        return true;
    }

    // The boat turned by the move the client sent before the rejected tick end, and its next turn starts from there.
    private static void endRejectedBoatTick(CultPlayer player) {
        PacketEntity riding = player.compensatedEntities.getSelf().getRiding();
        if (riding == null || !riding.isBoat()) return;
        player.boatData.onClientTickEnd(player);
        player.tickHeadYaw();
    }

    /**
     * Applies a transaction-matched teleport response without producing a movement tick. Before 26.3 the response is
     * ClientPacketListener#handleMovePlayer's PosRot; from 26.3 it is ServerboundAcceptTeleportationPacket, which
     * carries the same position and look and no PosRot follows. Both reach checks as the same teleport position and
     * rotation update, so no check depends on which packet carried it.
     */
    public static void applyTeleportResponse(CultPlayer player, TeleportAcceptData accepted, float yaw, float pitch) {
        applyTeleportResponse(player, accepted, yaw, pitch, true);
    }

    private static void applyTeleportResponse(
            CultPlayer player, TeleportAcceptData accepted, float yaw, float pitch, boolean hasLook) {
        player.packetStateData.teleportedThisClientTick = true;
        if (accepted.isMatchedTeleportPosition()) {
            if (player.compensatedEntities.vehicles.hasClientVisiblePendingDismount()) {
                player.compensatedEntities.vehicles.applyClientVisibleDismount();
            }
            if (!player.isBedrockMovement()) player.compensatedEntities.onAcceptedPosition();
            Vec3 target = accepted.getTeleportData().getLocation();
            handleFlying(player, target.x, target.y, target.z, yaw, pitch, true, hasLook, hasLook, false, accepted);
            return;
        }
        // ClientPacketListener#handleMovePlayer leaves a passenger in place and only takes the look.
        if (hasLook) {
            if (player.xRot != yaw || player.yRot != pitch) {
                player.lastTickXRot = player.xRot;
                player.lastTickYRot = player.yRot;
            }
            applyRotation(player, yaw, pitch, true, accepted);
        }
        Vec3 position = new Vec3(player.x, player.y, player.z);
        player.getSetbackTeleportUtil()
                .onPredictionComplete(new PredictionComplete(new PositionUpdate(
                        position, position, player.xRot, player.yRot, player.onGround, accepted, null)));
    }

    static HeadRotation rotationOrigin(
            float previousYaw, float previousPitch, float yaw, float pitch, TeleportAcceptData accepted) {
        var sent = accepted == null ? null : accepted.getTeleportData();
        return sent != null && yaw == sent.getFinalYaw() && pitch == sent.getFinalPitch()
                ? givenLook(previousYaw, previousPitch, accepted)
                : new HeadRotation(previousYaw, previousPitch);
    }

    /** The look an accepted teleport leaves a client with that held the previous one. */
    private static HeadRotation givenLook(float previousYaw, float previousPitch, TeleportAcceptData accepted) {
        var sent = accepted.getTeleportData();
        if (!accepted.isTeleport() || sent == null || sent.isSentWhileVehicle() && !sent.isRotationOnly()) {
            return new HeadRotation(previousYaw, previousPitch);
        }
        if (sent.getPlayerRotation() != null) {
            // The turn from the last report to the rotation handleRotatePlayer started from is the player's.
            return new HeadRotation(
                    RotationUpdate.finiteFloat((double) sent.getFinalYaw() - sent.getSourceYaw() + previousYaw),
                    RotationUpdate.finiteFloat((double) sent.getFinalPitch() - sent.getSourcePitch() + previousPitch));
        }
        return new HeadRotation(sent.getFinalYaw(), sent.getFinalPitch());
    }

    private static void applyRotation(
            CultPlayer player, float yaw, float pitch, boolean lookSent, TeleportAcceptData accepted) {
        boolean changed = player.xRot != yaw || player.yRot != pitch;
        HeadRotation from = rotationOrigin(player.xRot, player.yRot, yaw, pitch, accepted);
        HeadRotation given = accepted.isTeleport() ? givenLook(player.xRot, player.yRot, accepted) : null;
        player.yawBeforeLook = Float.isNaN(player.mountYaw) ? player.xRot : player.mountYaw;
        player.mountYaw = Float.NaN;
        player.horseMountLook.clear();
        player.xRot = yaw;
        player.yRot = pitch;
        RotationUpdate update = new RotationUpdate(
                from,
                new HeadRotation(player.xRot, player.yRot),
                player.xRot - from.yaw(),
                player.yRot - from.pitch(),
                given,
                lookSent);
        if (changed) {
            player.lastRotated = System.currentTimeMillis();
        }
        player.checkManager.onRotationUpdate(update);
    }

    private static void handleFlying(
            CultPlayer player,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            boolean hasPosition,
            boolean hasLook,
            boolean lookSent,
            boolean onGround,
            TeleportAcceptData teleportData) {
        boolean teleport = teleportData.isTeleport();
        // A teleport response is handled in the same packet phase as a screen the server opened; tick end clears it.
        if (!teleport) player.serverOpenedInventoryThisTick = false;
        if (hasLook && (player.xRot != yaw || player.yRot != pitch)) {
            player.lastTickXRot = player.xRot;
            player.lastTickYRot = player.yRot;
        }

        // We can set the new pos after the places
        if (hasPosition) {
            player.packetStateData.clientSidePosition = VectorUtils.clampVector(new Vec3(x, y, z));
        }

        if (!teleport) player.packetStateData.packetPlayerOnGround = onGround;

        if (hasLook) applyRotation(player, yaw, pitch, lookSent, teleportData);

        player.checkManager.doChecksWithKnownLook();

        if (hasPosition) {
            Vec3 position = new Vec3(x, y, z);
            Vec3 clampVector = VectorUtils.clampVector(position);
            PositionUpdate update = new PositionUpdate(
                    new Vec3(player.x, player.y, player.z), position, player.xRot, player.yRot, onGround, teleportData);

            if (!player.compensatedEntities.getSelf().inVehicle()) {
                player.lastX = player.x;
                player.lastY = player.y;
                player.lastZ = player.z;

                player.x = clampVector.x;
                player.y = clampVector.y;
                player.z = clampVector.z;

                if (teleport) player.compensatedEntities.observeLocalPlayerPosition(clampVector);

                player.checkManager.onPositionUpdate(update);
            } else if (teleport) {
                // Mojang doesn't use their own exit vehicle field to leave vehicles, manually call the setback handler
                player.getSetbackTeleportUtil().onPredictionComplete(new PredictionComplete(update));
            }
        }

        // Teleport acknowledgements do not consume per-movement state.
        if (!teleport) player.vehicleData.wasVehicleSwitch = false;
    }

    private static final class CheckManagerEarlyReceiveForwarder implements PacketReceiveHandler<Object> {
        @Override
        public void handle(PacketReceiveEvent event, CultPlayer player, Object packet) {
            if (event.getPhase() != ConnectionPhase.PLAY) return;
            if (packet instanceof ServerboundSwing swing) {
                if (player.useSwing.swung(swing.hand())) {
                    player.clientFluidShapes.swung(swing.hand());
                    player.getInventory().useAnswered(swing.hand() == Hand.MAIN_HAND);
                } else {
                    player.clientFluidShapes.maySwing();
                }
                player.serverSwingEcho.classify(swing.hand(), player.lastTransactionReceived.get());
            }
            if (!player.isBedrockMovement() && sentAfterAiStepStart(packet)) onAiStepStarted(player);
            player.compensatedWorld.unsentSlotStart().received(packet);
            // The checks of a dig read the level an earlier tick's START left.
            var declared = player.compensatedWorld.declaredPlacements();
            if (packet instanceof ServerboundPlayerAction dig) {
                // Before the dig's own prediction takes the next sequence.
                player.clientFluidShapes.clicksEnded();
                player.useSwing.dug(dig);
                // Minecraft#startUseItem sends nothing between a use and its swing.
                player.getInventory().useAnswered(false);
                declared.dug(dig);
            } else if (packet instanceof ServerboundUseItemOn
                    || packet instanceof ServerboundUseItem
                    || packet instanceof ServerboundInteract interact && interact.action() != InteractAction.ATTACK) {
                declared.used();
                if (packet instanceof ServerboundUseItemOn use) {
                    player.compensatedWorld.unsentSlotStart().usedOnBlock(use.blockPosition());
                }
                player.getInventory().useAnswered(false);
            }
            if (packet instanceof ServerboundUseItemOn use) {
                player.clientFluidShapes.using(use.hand(), true);
                player.useSwing.using(use.blockPosition());
            } else if (packet instanceof ServerboundUseItem use) {
                player.clientFluidShapes.using(use.hand(), false);
                player.useSwing.using(null);
            } else if (packet instanceof ServerboundInteract) {
                player.clientFluidShapes.interrupted();
                player.useSwing.clickedEntity();
            }
            player.checkManager.dispatchEarlyReceive(event);
            // An early cancel ends this packet's dispatch before the ordinary route.
            if (event.isCancelled()) {
                player.checkManager.onEarlyCancel(packet);
                breakPassengerRotationPair(event, player);
            }
            if (!reachesServer(event, player)) player.blockActionReconciler.rejectEarly(packet);
        }
    }

    private static final class CheckManagerSendForwarder implements PacketSendHandler<Object> {
        @Override
        public void handle(PacketSendEvent<Object> event, CultPlayer player, Object packet) {
            if (event.getPhase() == ConnectionPhase.PLAY) player.checkManager.dispatchSendHandlers(event);
        }
    }
}
