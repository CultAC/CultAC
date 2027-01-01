package ac.cult.cultac.events.packets.listeners;

import ac.cult.blocksim.data.HolderSets;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.blocksim.environment.DimensionData;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsA;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsE;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsF;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsG;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsH;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsM;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsU;
import ac.cult.cultac.checks.impl.breaking.AirLiquidBreak;
import ac.cult.cultac.checks.impl.breaking.FastBreak;
import ac.cult.cultac.checks.impl.combat.AutoCartCycle;
import ac.cult.cultac.checks.impl.combat.FairReach;
import ac.cult.cultac.checks.impl.elytra.ElytraC;
import ac.cult.cultac.checks.impl.movement.timer.DumbTimer;
import ac.cult.cultac.checks.impl.prediction.runner.SimulationProcessor;
import ac.cult.cultac.events.packets.PacketChangeGameState;
import ac.cult.cultac.events.packets.RegistryGenerationAlerts;
import ac.cult.cultac.network.CultPacketHandler;
import ac.cult.cultac.network.CultWrite;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.player.PlayerObserver;
import ac.cult.cultac.protocol.packet.Opaque;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundLogin;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerCombatKill;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHealth;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.utils.anticheat.LogUtil;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.SprintingState;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.data.packetentity.PacketEntitySelf;
import ac.cult.cultac.utils.enums.Pose;
import ac.cult.cultac.utils.latency.ClientInterpolationOptIn;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.FlightToggle;
import org.jetbrains.annotations.Nullable;

public class PacketPlayerRespawn {

    @CultPacketHandler
    public void onPlayerCombatKill(
            PacketSendEvent<ClientboundPlayerCombatKill> event, CultPlayer player, ClientboundPlayerCombatKill packet) {
        if (packet.playerId() != player.entityID) return;
        player.blockActionReconciler.deathSent();
        if (!player.isBedrockMovement()) player.openWindow.onServerCombatKill(event);
    }

    // HIGH
    @CultPacketHandler
    public void onSetHealth(
            PacketSendEvent<ClientboundSetHealth> event, CultPlayer player, ClientboundSetHealth packet) {
        //
        player.packetStateData.lastFood = packet.food();
        player.packetStateData.lastHealth = packet.health();
        player.packetStateData.lastSaturation = packet.saturation();

        player.sendTransaction();
        int preceding = player.lastTransactionSent.get();

        final int level = player.compensatedWorld.level();
        if (packet.health() <= 0) {
            player.latencyUtils.addRealTimeTaskNow(() -> {
                PacketEntitySelf self = healthTarget(player, level);
                if (self != null) self.isDead = true;
                if (self != null && player.isBedrockMovement()) {
                    player.checkManager.getSimulationProcessor().markBedrockDeath();
                }
                player.checkManager.getListener(BadPacketsM.class).onDeath();
            });
        }

        // Player#canEat and sprint permission read the food level the client handled.
        boolean bundled = player.runAtTrailingProof(event, () -> {
            player.food = packet.food();
            player.clientItemUse.foodReceived();
            PacketEntitySelf self = healthTarget(player, level);
            if (self == null) return;
            if (packet.health() > 0) self.isDead = false;
            self.setHealth(packet.health());
        });
        // A higher food level refuses more starts and permits more sprinting.
        if (!bundled) {
            player.latencyUtils.addRealTimeTask(preceding, () -> player.food = Math.max(player.food, packet.food()));
        }
    }

    /**
     * The self ClientPacketListener#handleSetHealth writes when the client reads health sent in {@code level}, or null.
     * A respawn replaces the self only once the client reads it, so health sent after the respawn reaches the new
     * player. A LOGIN replaces it when sent: Java's handleLogin LocalPlayer starts at full health, so health sent
     * before it reaches no current self, while Geyser's session player keeps its health across a LOGIN.
     */
    private static @Nullable PacketEntitySelf healthTarget(CultPlayer player, int level) {
        if (!player.isBedrockMovement() && level != player.compensatedWorld.level()) return null;
        return player.compensatedEntities.getSelf();
    }

    @CultPacketHandler("clientbound.start_configuration")
    public void onStartConfiguration(PacketSendEvent<Opaque> event, CultPlayer player, Opaque packet) {
        PlayerObserver observer = player.observer;
        if (observer != null) observer.configurationStarted();
        player.getSetbackTeleportUtil().levelLeft();
        player.getGhostBlockMitigator().clearLevel();
    }

    @CultPacketHandler
    public void onLogin(PacketSendEvent<ClientboundLogin> event, CultPlayer player, ClientboundLogin packet) {
        PlayerObserver observer = player.observer;
        if (observer != null) observer.loginSent(packet);
        player.cameraEntity.localPlayerSent();
        // for the purposes of detecting mineflayer stuff, send a transaction
        // handles transaction split between JOIN_GAME and server teleport

        player.packetStateData.showsDeathScreen = packet.showDeathScreen();
        final boolean interpolationOffered = ClientInterpolationOptIn.offeredAtLogin(player);
        player.interpolationOptIn.loginSent(interpolationOffered);
        if (interpolationOffered) {
            event.getWritesBeforeSend().add(new CultWrite(player.interpolationOptIn.offer(), true));
        }
        final boolean newJavaLocalPlayer =
                !player.isBedrockMovement() && !player.packetStateData.javaLocalPlayerPresent;
        // Only a reconfiguration has silenced the client: after any other LOGIN a click it sent on the container it
        // still showed can be on its way, and closeFromLogin closes that container once the client handles the LOGIN.
        if (newJavaLocalPlayer) player.openWindow.onLoginSent();
        event.getTasksAfterSend().add(() -> {
            if (!player.isBedrockMovement()) player.packetStateData.javaLocalPlayerPresent = true;
            // The server-view use belongs to the former player. Clear it at LOGIN send,
            // before new self metadata can start another use; receipt resets only client state.
            // reset() preserves accumulated debt.
            if (newJavaLocalPlayer) player.itemUseBurst.reset();
            // A Java login places a new LocalPlayer, whose ticks start with it.
            if (!player.isBedrockMovement()) player.checkManager.getListener(DumbTimer.class).resetTimerWindow();
        });

        var spawnInfo = packet.spawnInfo();
        player.gamemode = ac.cult.cultac.protocol.value.GameMode.valueOf(
                spawnInfo.gameMode().name());
        player.serverGamemode = player.gamemode;
        player.canInstabuild = player.gamemode == ac.cult.cultac.protocol.value.GameMode.CREATIVE;
        player.isInvulnerable = player.gamemode == ac.cult.cultac.protocol.value.GameMode.CREATIVE
                || player.gamemode == ac.cult.cultac.protocol.value.GameMode.SPECTATOR;
        final GameMode loginMode = player.gamemode;
        // ClientPacketListener.handleLogin sets the local player's ID from this packet.
        // A proxy may rewrite it independently of the backend's native entity ID.
        player.entityID = packet.playerId();
        player.compensatedEntities.vehicles.clearSentRiding();
        ridingChangesProvenAfter(event, player);
        if (!player.isBedrockMovement()) {
            player.compensatedEntities.serverPositionsMap.clear();
            player.compensatedEntities.clientItems.levelDropSent();
            player.getSetbackTeleportUtil().loginSent();
        } else {
            // Geyser's JavaLoginTranslator switches dimension, and DimensionUtils#switchDimension runs
            // EntityCache#removeAllEntities, before the ping after LOGIN.
            player.compensatedEntities.clientItems.levelDropSent();
            player.latencyUtils.addRealTimeTaskNext(player.compensatedEntities.clientItems::levelDropHandled);
        }
        player.compensatedEntities.displays.selfReplacementSent();
        clearFairReachLevel(player);
        player.compensatedEntities.vehicles.clearServerVehicle();
        final PacketEntitySelf freshSelf = new PacketEntitySelf(player);
        // Geyser's JavaLoginTranslator keeps the session player for a server switch and resends only its movement
        // speed (SessionPlayerEntity#resetAttributes). The first LOGIN precedes the actor's creation.
        if (player.isBedrockMovement()) freshSelf.keepBedrockActorFrom(player.compensatedEntities.playerEntity);
        player.compensatedEntities.loginsSent++;
        player.compensatedEntities.setSelf(freshSelf);
        // ClientPacketListener#handleLogin clears clientLoaded until ServerboundPlayerLoadedPacket.
        player.packetStateData.playerLoadedIntoLevel = false;
        player.packetStateData.lastSentTickPosition = null;
        player.packetStateData.lastSentTickYaw = Float.NaN;
        player.packetStateData.lastSentTickPitch = Float.NaN;
        player.packetStateData.lastSendPositionYaw = Float.NaN;
        player.packetStateData.lastSendPositionPitch = Float.NaN;
        player.checkManager.getSimulationProcessor().getUnsentLook().localPlayerCreated();
        if (!player.isBedrockMovement()) player.onLocalPlayerCreated(spawnInfo.portalCooldown());
        if (!player.isBedrockMovement()) {
            // Minecraft#clearClientLevel discards the LocalPlayer before a reconfiguration login.
            player.isSprinting = false;
            player.sprintState.reset();
            player.swimState.reset();
            player.attackStrength.reset();
            player.combatAttributes.reset();
            player.checkManager.getListener(BadPacketsF.class).lastSprinting = false;
        }
        // The login replacement swaps the self-entity instance; the camera entity seeded its
        // identity-compared deque with the constructor-time instance, so re-seed it from the
        // replacement or isSelf() stays false forever after every login.
        player.cameraEntity.reset();
        player.compensatedEntities.resetClientTickOrder();
        player.compensatedEntities
                .getSelf()
                .onGameModeChange(player.gamemode == ac.cult.cultac.protocol.value.GameMode.CREATIVE);
        player.compensatedEntities.selfTrackedEntity =
                new TrackerData(0, 0, 0, 0, 0, EntityTypeIds.PLAYER, player.lastTransactionSent.get());
        player.dimension = HolderSets.identifier(spawnInfo.dimension());
        player.world = spawnInfo.dimension();
        // A Java ClientLevel is replaced at LOGIN receipt, below.
        if (player.isBedrockMovement()) player.compensatedWorld.clearChunks();
        player.compensatedWorld.serverWorldChangeSent();
        // handleLogin creates a fresh ClientLevel, including same-dimension switches.
        // Its replacement player has no prior travel carry, ground state or active use.
        // Apply only when the ping after LOGIN proves that ordered client processing.
        if (!player.isBedrockMovement()) {
            // ClientPacketListener#handleLogin can create the LocalPlayer.
            player.checkManager
                    .getListener(BadPacketsU.class)
                    .localPlayerMayBeReplaced(player.lastTransactionSent.get() + 1);
            // Minecraft#clearClientLevel leaves a reconfigured client without a MultiPlayerGameMode until
            // ClientPacketListener#handleLogin creates one, so every set_carried_item from here on comes from the new
            // one. Its echo of the server's set_held_slot can arrive ahead of the answer to the ping after LOGIN.
            if (newJavaLocalPlayer) player.checkManager.getListener(BadPacketsA.class).resetCarriedIndex();
            player.latencyUtils.addRealTimeTaskNext(() -> {
                player.compensatedWorld.clearChunks();
                player.compensatedWorld.clearPistonLikeState();
                player.compensatedEntities.clearClientLevel();
                player.interpolationOptIn.loginHandled(interpolationOffered);
                // ClientPacketListener#handleLogin's LocalPlayer#resetPos zeroes the new player's velocity.
                player.compensatedFireworks.localPlayerReplaced(false);
                player.compensatedWorld.isRaining = false;
                // A LOGIN without a reconfiguration replaces a game mode whose slots can still be on their way.
                if (!newJavaLocalPlayer) player.checkManager.getListener(BadPacketsA.class).resetCarriedIndex();
                player.checkManager.getListener(AirLiquidBreak.class).resetPending();
                player.checkManager.getListener(FastBreak.class).resetDestroyDelay();
                player.checkManager.getListener(AutoclickerLimit.class).onNewGameMode();
                player.useSwing.onNewGameMode();
                player.openWindow.closeFromLogin();
                player.checkManager.getListener(BadPacketsM.class).onLogin();
                player.checkManager.getListener(AutoCartCycle.class).onNewLocalPlayer();
                // ClientPacketListener#handleLogin runs MultiPlayerGameMode#setLocalMode on the local player.
                PacketChangeGameState.applyGameModeAbilities(player, loginMode, newJavaLocalPlayer);
                // ClientPacketListener#handleLogin gives the local player a new KeyboardInput, even one it keeps.
                player.packetStateData.lastTickJump = false;
                if (newJavaLocalPlayer) {
                    player.actionManager.onJavaPlayerReplacement();
                    // LocalPlayer starts from Input.EMPTY and sends PLAYER_INPUT once its keys differ from it.
                    player.packetStateData.knownInput = KnownInput.DEFAULT;
                    FlightToggle.reset(player.packetStateData, false);
                    // A new LocalPlayer's Abilities start at the default flying speed.
                    player.flySpeed = 0.05F;
                    player.boatData.clearInput();
                    player.onGround = player.lastOnGround = false;
                    player.isSneaking = false;
                    player.pose = Pose.STANDING;
                    player.packetStateData.respawnShiftPending = false;
                    player.isGliding = false;
                    player.isInBed = false;
                    // A fresh LocalPlayer starts with default living flags and no spin attack.
                    player.isRiptidePose = false;
                    player.riptideSpinDamage = false;
                    player.riptideSpinAttackTicks = 0;
                    player.riptideSpinCertain = false;
                    player.packetStateData.packetPlayerOnGround = false;
                    player.packetStateData.sentPositionCache.onNewLocalPlayer();
                    player.checkManager.getSimulationProcessor().handleRespawn();
                }
            });
            event.getTasksAfterSend().add(player::sendTransaction);
        }
        player.serverSentSelfSharedFlags = null;
        player.forwardedShift = false;
        player.serverSentSelfLivingFlags = null;
        player.compensatedWorld.onClientLogin();
        player.compensatedWorld.setChunkCacheRadius(packet.chunkRadius());
        var dimensionType = dimensionType(player, spawnInfo.dimensionTypeId());
        if (dimensionType != null) {
            player.compensatedWorld.setLastClientboundDimension(player.world, dimensionType.dimension());
            player.compensatedWorld.setDimension(player.world, dimensionType);
        } else {
            player.compensatedWorld.setLastClientboundUnresolved(player.world);
            player.compensatedWorld.setUnresolvedDimension(player.world);
        }
        player.compensatedWorld.clientSeaLevel(spawnInfo.seaLevel());
        player.compensatedWorld.clientBiomeZoomSeed(spawnInfo.biomeZoomSeed());
        player.compensatedWorld.resetClientPredictions();
        player.blockActionReconciler.loginSent();
        player.checkManager.getListener(BadPacketsH.class).resetLevel();
        player.getGhostBlockMitigator().clearLevel();
        final long joinedAt = System.currentTimeMillis();
        player.lastJoinedWorld = joinedAt;
    }

    /**
     * Null, reported, when the published generation cannot name this dimension type. The level reset still
     * applies and the level stays unresolved: its chunks are left out of the model and checks are paused.
     */
    private static DimensionData.Binding dimensionType(CultPlayer player, int id) {
        try {
            return player.getWorldRegistries().readableDimension(id);
        } catch (RuntimeException failure) {
            RegistryGenerationAlerts.unresolvedDimension(player, id, failure);
            return null;
        }
    }

    private static void clearFairReachLevel(CultPlayer player) {
        FairReach fairReach = player.checkManager.getListener(FairReach.class);
        if (fairReach != null) fairReach.clearLevel();
    }

    // A login or respawn drops riding links; the first ping written after it proves the client dropped them.
    private static void ridingChangesProvenAfter(PacketSendEvent<?> event, CultPlayer player) {
        event.getTasksAfterSend()
                .add(() -> player.compensatedEntities.vehicles.sentRidingChangesProvenAt(
                        player.lastTransactionSent.get() + 1));
    }

    @CultPacketHandler
    public void onRespawn(PacketSendEvent<ClientboundRespawn> event, CultPlayer player, ClientboundRespawn packet) {
        PlayerObserver observer = player.observer;
        if (observer != null) observer.respawnSent(packet);
        player.cameraEntity.localPlayerSent();
        var spawnInfo = packet.spawnInfo();
        String dimension = HolderSets.identifier(spawnInfo.dimension());
        String worldName = spawnInfo.dimension();
        final GameMode respawnMode = GameMode.valueOf(spawnInfo.gameMode().name());
        player.serverGamemode = respawnMode;
        final boolean instabuild = respawnMode == GameMode.CREATIVE;
        final boolean invulnerable = respawnMode == GameMode.CREATIVE || respawnMode == GameMode.SPECTATOR;
        int preceding = player.lastTransactionSent.get();
        boolean worldChange = player.compensatedWorld.isLastClientboundDimensionChange(worldName);
        String previousClientboundDimension =
                player.compensatedWorld.getLastClientboundDimension().dimension();
        var dimensionType = dimensionType(player, spawnInfo.dimensionTypeId());
        if (dimensionType != null)
            player.compensatedWorld.setLastClientboundDimension(worldName, dimensionType.dimension());
        else player.compensatedWorld.setLastClientboundUnresolved(worldName);
        // The server's new player entity starts from default shared and living flags.
        player.serverSentSelfSharedFlags = null;
        player.forwardedShift = false;
        player.serverSentSelfLivingFlags = null;

        // Force the player to accept a teleport before respawning
        // (We won't process movements until they accept a teleport, we won't let movements though either)
        // Also invalidate previous positions
        final ac.cult.cultac.manager.player.SetbackTeleportUtil setbacks = player.getSetbackTeleportUtil();
        setbacks.respawnSent();

        if (worldChange) {
            player.compensatedEntities.serverPositionsMap.clear();
            player.compensatedEntities.clientItems.levelDropSent();
            player.compensatedEntities.vehicles.clearSentRiding();
            clearFairReachLevel(player);
            player.compensatedWorld.serverWorldChangeSent();
        } else if (!player.isBedrockMovement()) {
            // In the same level, ClientLevel#addEntity of ClientPacketListener#handleRespawn's new LocalPlayer
            // discards the old one under its ID: Entity#setRemoved stops it riding and ejects its passengers.
            // KEEP_ENTITY_DATA copies synched data, delta movement and rotation, never a riding link.
            player.compensatedEntities.vehicles.onSentRemoval(player.entityID);
        }
        ridingChangesProvenAfter(event, player);
        player.compensatedEntities.displays.selfReplacementSent();
        // ClientPacketListener#handleRespawn creates a LocalPlayer with full food, adjusts its abilities to the
        // game mode, and on a dimension change starts a ClientLevel whose block predictions count from 1.
        BadPacketsH sequences = player.checkManager.getListener(BadPacketsH.class);
        boolean bundled = player.runAtTrailingProof(event, () -> {
            player.abilitiesHandled(instabuild, invulnerable);
            player.food = 20;
            if (worldChange) sequences.resetLevel();
        });
        if (!bundled) {
            player.latencyUtils.addRealTimeTask(preceding, () -> {
                player.abilitiesSent(instabuild, invulnerable);
                player.food = 20;
            });
        }
        event.getTasksAfterSend().add(player::sendTrailingTransaction);
        if (player.blockActionReconciler.isServerRespawn()) {
            event.getTasksAfterSend().add(() -> player.blockActionReconciler.serverRespawned(!worldChange));
        }

        final boolean keepEntityData = packet.shouldKeep(ClientboundRespawn.KEEP_ENTITY_DATA);
        final boolean keepAttributeModifiers = packet.shouldKeep(ClientboundRespawn.KEEP_ATTRIBUTE_MODIFIERS);
        // A later login replaces this level; its respawn must not touch the new one.
        int level = player.compensatedWorld.level();
        final int vehicleSends = player.compensatedEntities.vehicles.serverVehicleSends();
        final Runnable applyRespawnState = () -> {
            setbacks.respawnRead();
            if (level != player.compensatedWorld.level()) return;
            // From 1.21.6 ClientPacketListener#handleRespawn gives the new LocalPlayer the old lastSentInput with
            // KEEP_ENTITY_DATA; otherwise the new LocalPlayer starts from Input.EMPTY.
            if (!keepEntityData || player.getClientVersion().isOlderThan(ClientVersion.V_1_21_6)) {
                player.packetStateData.knownInput = KnownInput.DEFAULT;
            }
            // LocalPlayer#sendChanges resends no key a kept lastSentInput holds; the fresh KeyboardInput reads a held
            // shift at the first LocalPlayer#aiStep.
            player.packetStateData.respawnShiftPending =
                    !player.isBedrockMovement() && player.packetStateData.knownInput.shift();
            if (!player.isBedrockMovement()) player.boatData.onNewKeyboardInput();
            // LocalPlayer#isShiftKeyDown reads the fresh KeyboardInput's Input.EMPTY until the first aiStep.
            player.isSneaking = false;
            // ClientPacketListener#handleRespawn gives every new LocalPlayer a fresh KeyboardInput.
            FlightToggle.reset(player.packetStateData, keepEntityData);
            final BadPacketsF badPacketsF = player.checkManager.getListener(BadPacketsF.class);
            badPacketsF.exemptNext = true;
            player.lastOnGround = false;
            // ClientPacketListener#handleRespawn copies the old shared flags, fall flying included, only for
            // KEEP_ENTITY_DATA.
            if (!keepEntityData || player.isBedrockMovement()) player.isGliding = false;
            if (!player.isBedrockMovement()) {
                // Entity#onGround starts false on the new LocalPlayer, even with KEEP_ENTITY_DATA.
                player.onGround = false;
                // The copied living flags keep a riptide pose, and the copied sleeping position keeps the player
                // asleep until the server wakes it; LivingEntity only checks the bed on the server. A new
                // LocalPlayer's autoSpinAttackTicks always start at 0.
                if (!keepEntityData) {
                    player.isRiptidePose = false;
                    player.isInBed = false;
                }
                player.riptideSpinAttackTicks = 0;
                player.riptideSpinCertain = false;
            } else {
                player.isInBed = false;
            }
            // Respawn permits one glide-state re-entry.
            ElytraC elytraC = player.checkManager.getListener(ElytraC.class);
            if (elytraC != null) {
                elytraC.exempt = true;
            }
            player.packetStateData.packetPlayerOnGround =
                    false; // If somewhere else pulls last ground to fix other issues
            player.packetStateData.clientSidePosition = Vec3.ZERO;
            player.packetStateData.lastClientTickEndTransaction = Integer.MIN_VALUE;
            player.packetStateData.lastDeltaConsumedTickEndTransaction = Integer.MIN_VALUE;
            player.packetStateData.clearPendingVehicleMoveAfterPassengerRotation();
            final ac.cult.cultac.manager.player.ActionManager actions = player.actionManager;
            actions.onRespawn();
            player.checkManager.getListener(BadPacketsM.class).onRespawn();
            player.checkManager.getListener(AutoCartCycle.class).onNewLocalPlayer();

            // TODO: Perhaps make this an event, make this more OOP
            final SimulationProcessor simulation = player.checkManager.getListener(SimulationProcessor.class);
            simulation.handleRespawn();
            // ClientPacketListener#handleRespawn copies the old delta movement only with KEEP_ENTITY_DATA.
            if (!keepEntityData && !player.isBedrockMovement()) {
                simulation.seedStartingVelocity(Vec3.ZERO);
                simulation.dropCarriedPush();
            }
            player.compensatedFireworks.localPlayerReplaced(keepEntityData);
            final BadPacketsE badPacketsE = player.checkManager.getListener(BadPacketsE.class);
            badPacketsE.handleRespawn(); // Reminder ticks reset
            player.checkManager.getListener(BadPacketsG.class).handleRespawn();
            // The copied delta movement holds every impulse handled since the last tick. The new LocalPlayer spends it on
            // its first tick, once the level has loaded.
            if (!keepEntityData || player.isBedrockMovement()) {
                player.checkManager.getKnockbackHandler().exempt();
                player.checkManager.getExplosionHandler().exempt();
            }

            if (setbacks.isDebug()) {
                LogUtil.info(player.getName() + " respawned! World=" + worldName + " DimensionName=" + dimension);
            }
            // Keep latency-visible entity/player state ordered behind Cult's respawn transaction.
            if (worldChange) {
                if (setbacks.isDebug()) {
                    LogUtil.info(player.getName() + " moved to a new world!");
                }
                player.compensatedEntities.clearEntityMap();
                player.compensatedWorld.clearPistonLikeState();
                player.compensatedWorld.clearChunksForDimension(previousClientboundDimension);
                player.compensatedWorld.resetClientPredictions();
                player.getGhostBlockMitigator().clearLevel();
                player.compensatedWorld.isRaining = false;
                final long worldJoinTime = System.currentTimeMillis();
                player.lastJoinedWorld = worldJoinTime;
            }
            player.dimension = dimension;
            player.world = worldName;

            // All entities get removed on respawn. A mount sent after this respawn already replaced the state this
            // clears: Entity#teleportCrossDimension seats its passengers on the vehicle's copy in the same server
            // tick, and that copy's pairing mounts the player before the client can answer the respawn.
            if (player.compensatedEntities.vehicles.serverVehicleSends() == vehicleSends) {
                player.compensatedEntities.vehicles.clearServerVehicle();
            }
            final PacketEntitySelf oldSelf = player.compensatedEntities.playerEntity;
            final PacketEntitySelf respawnedSelf = new PacketEntitySelf(player, oldSelf);
            if (player.isBedrockMovement()) {
                // Geyser's JavaRespawnTranslator restores the actor's health on every respawn.
                respawnedSelf.keepBedrockActorFrom(oldSelf);
            } else if (keepEntityData) {
                respawnedSelf.keepEntityDataFrom(oldSelf);
            }
            player.compensatedEntities.setSelf(respawnedSelf);
            // Same self-instance replacement as login: re-seed the identity-compared camera
            // deque from the new self or isSelf() is permanently false after respawn.
            player.cameraEntity.reset();
            if (!player.isBedrockMovement()) {
                player.openWindow.closeFromRespawn();
                player.checkManager
                        .getListener(ac.cult.cultac.checks.impl.prediction.pipeline.java.JavaAutoJump.class)
                        .reset();
                player.packetStateData.sentPositionCache.onNewLocalPlayer();
            }
            if (worldChange || player.isBedrockMovement()) player.compensatedEntities.resetClientTickOrder();
            else player.compensatedEntities.appendSelfToClientTickOrder();
            player.compensatedEntities.displays.replaceSelf(
                    new TrackerData(0, 0, 0, 0, 0, EntityTypeIds.PLAYER, player.lastTransactionSent.get()));

            // ClientPacketListener#handleRespawn gives the new LocalPlayer the old sprint flag as
            // wasSprinting, and copies the old shared flags, only for KEEP_ENTITY_DATA.
            // ClientPacketListener#handleRespawn clears clientLoaded until ServerboundPlayerLoadedPacket.
            player.packetStateData.playerLoadedIntoLevel = false;
            player.packetStateData.lastSentTickPosition = null;
            player.packetStateData.lastSentTickYaw = Float.NaN;
            player.packetStateData.lastSentTickPitch = Float.NaN;
            player.packetStateData.lastSendPositionYaw = Float.NaN;
            player.packetStateData.lastSendPositionPitch = Float.NaN;
            player.checkManager.getSimulationProcessor().getUnsentLook().localPlayerCreated();
            if (!player.isBedrockMovement()) player.onLocalPlayerCreated(spawnInfo.portalCooldown());
            player.sprintState.onRespawn(keepEntityData, keepAttributeModifiers);
            player.swimState.onRespawn(keepEntityData);
            player.attackStrength.reset();
            // The new LocalPlayer's autoSpinAttackDmg starts at 0.
            player.riptideSpinDamage = false;
            player.combatAttributes.onRespawn(keepAttributeModifiers);
            player.isSprinting = !player.isBedrockMovement() && player.sprintState.flag();
            player.vehicleData.camelSprintingState = SprintingState.STOPPED;
            badPacketsF.lastSprinting = player.isSprinting;
            if (player.isBedrockMovement()) {
                if (!keepEntityData) player.pose = Pose.STANDING;
                player.refreshPlayerPose();
            } else {
                // KEEP_ENTITY_DATA copies the old pose; a fresh LocalPlayer starts STANDING. Player#updatePlayerPose
                // replaces it only after the first aiStep, so a kept FALL_FLYING pose without fall flying still
                // makes LocalPlayer#isMovingSlowly crawl for that tick.
                player.refreshPlayerPose(keepEntityData ? player.pose : Pose.STANDING);
            }
            player.gamemode = ac.cult.cultac.protocol.value.GameMode.valueOf(
                    spawnInfo.gameMode().name());
            player.canInstabuild = player.gamemode == ac.cult.cultac.protocol.value.GameMode.CREATIVE;
            player.isInvulnerable = player.gamemode == ac.cult.cultac.protocol.value.GameMode.CREATIVE
                    || player.gamemode == ac.cult.cultac.protocol.value.GameMode.SPECTATOR;
            // ClientPacketListener#handleRespawn runs MultiPlayerGameMode#setLocalMode on its new LocalPlayer.
            if (!player.isBedrockMovement()) {
                PacketChangeGameState.applyGameModeAbilities(player, player.gamemode, true);
                // A new LocalPlayer's Abilities start at the default flying speed.
                player.flySpeed = 0.05F;
            }
            respawnedSelf.onRespawn(
                    keepAttributeModifiers, player.gamemode == ac.cult.cultac.protocol.value.GameMode.CREATIVE);
            if (dimensionType != null) player.compensatedWorld.setDimension(worldName, dimensionType);
            else player.compensatedWorld.setUnresolvedDimension(worldName);
            // ClientPacketListener creates a new ClientLevel only when the dimension key changes.
            if (worldChange) {
                player.compensatedWorld.clientSeaLevel(spawnInfo.seaLevel());
                player.compensatedWorld.clientBiomeZoomSeed(spawnInfo.biomeZoomSeed());
            }
        };
        // The respawned LocalPlayer carries no passengers.
        player.compensatedEntities.markSelfPassengersChange(player.lastTransactionSent.get() + 1);
        // ClientPacketListener#handleRespawn creates a LocalPlayer.
        player.checkManager
                .getListener(BadPacketsU.class)
                .localPlayerMayBeReplaced(player.lastTransactionSent.get() + 1);
        player.openWindow.onRespawnSent(player.lastTransactionSent.get() + 1);
        player.latencyUtils.addRealTimeTaskNext(applyRespawnState);
    }
}
