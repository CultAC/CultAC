package ac.cult.cultac.bedrock.replay.offline;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

import ac.cult.blocksim.data.Box;
import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.bedrock.MovementPlatform;
import ac.cult.cultac.bedrock.player.BedrockPlayerState;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsG;
import ac.cult.cultac.checks.impl.badpackets.BadPacketsM;
import ac.cult.cultac.checks.impl.chat.ChatE;
import ac.cult.cultac.checks.impl.combat.FairReach;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.SimulationContext;
import ac.cult.cultac.events.packets.listeners.PacketPlayerRespawn;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.network.codec.ModelRegistryNamesState;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.protocol.player.User;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundLogin;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundRespawn;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetHealth;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundChatCommand;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.PlayerSpawnInfo;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.anticheat.update.BlockPlace;
import ac.cult.cultac.utils.anticheat.update.PredictionComplete;
import ac.cult.cultac.utils.data.KnownInput;
import ac.cult.cultac.utils.data.TrackerData;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class PacketPlayerRespawnLifecycleTest {
    @Test
    public void configurationReplacementWaitsForLoginReceiptAndPreservesAccounting() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            player.packetStateData.javaLocalPlayerPresent = true;
            player.onGround = player.lastOnGround = player.packetStateData.packetPlayerOnGround = true;
            player.isSneaking = player.isGliding = player.isInBed = true;
            player.clientItemUse.start(
                    ac.cult.cultac.protocol.value.Hand.MAIN_HAND,
                    OfflineCultTestBootstrap.item("minecraft:shield"),
                    72000,
                    true);
            player.packetStateData.setSlowedByUsingItem(true);
            var history = player.getItemUseDesync().history();
            history.add(true);
            history.add(false);
            Field balanceField = player.itemUseBurst.getClass().getDeclaredField("balance");
            balanceField.setAccessible(true);
            var balance = (ac.cult.cultac.utils.data.ItemUseBurstBalance) balanceField.get(player.itemUseBurst);
            assertFalse(balance.add(5));
            Field viewField = player.itemUseBurst.getClass().getDeclaredField("view");
            viewField.setAccessible(true);
            var view = (ac.cult.cultac.utils.data.ServerItemUseView) viewField.get(player.itemUseBurst);
            long start = System.nanoTime();
            view.use(false, 1, start, java.util.List.of(OfflineCultTestBootstrap.item("minecraft:shield")));
            view.serverFlags(true, false, 1, start);
            assertTrue(view.tracking());
            player.compensatedEntities.entityMap.put(
                    99, mock(ac.cult.cultac.utils.data.packetentity.PacketEntity.class));
            player.compensatedEntities.serverPositionsMap.put(
                    99,
                    new ac.cult.cultac.utils.data.TrackerData(
                            0, 64, 0, 0, 0, ac.cult.blocksim.entity.EntityTypeIds.PLAYER, 0));

            var type = ClientboundPackets.FINISH_CONFIGURATION;
            var terminal = new ac.cult.cultac.protocol.packet.Opaque(type);
            var finish = new PacketSendEvent<>(player.user, ConnectionPhase.CONFIGURATION, type, terminal, false);
            var registries = new ac.cult.cultac.events.packets.PacketServerRegistries();
            registries.onFinishConfiguration(finish, player, terminal);
            assertTrue(
                    "Unwritten server packets cannot authorize replacement",
                    player.packetStateData.javaLocalPlayerPresent);
            finish.tasksAfter().forEach(Runnable::run);
            assertFalse(player.packetStateData.javaLocalPlayerPresent);

            var login = loginPacket(true);
            var loginEvent = sendEvent(player, ClientboundPackets.LOGIN, login);
            new PacketPlayerRespawn().onLogin(loginEvent, player, login);
            assertTrue(player.compensatedEntities.serverPositionsMap.isEmpty());
            assertTrue(
                    "Old client entities remain until receipt", player.compensatedEntities.entityMap.containsKey(99));
            assertTrue("LOGIN send is not proof of receipt", player.onGround);
            assertTrue(player.clientItemUse.definitelyUsing());
            assertTrue("The old server use remains until LOGIN is written", view.tracking());
            loginEvent.tasksAfter().forEach(Runnable::run);
            assertFalse("LOGIN send replaces the server-view player", view.tracking());
            player.lastTransactionReceived.set(1);
            player.latencyUtils.handleNettySyncTransaction(1);
            assertFalse(player.onGround);
            assertFalse(player.lastOnGround);
            assertFalse(player.packetStateData.packetPlayerOnGround);
            assertFalse(player.isSneaking);
            assertFalse(player.isGliding);
            assertFalse(player.isInBed);
            assertFalse(player.clientItemUse.definitelyUsing());
            assertFalse(player.clientItemUse.hasObligation());
            assertFalse("The new player cannot inherit the old server use", view.tracking());
            assertFalse(player.packetStateData.isSlowedByUsingItem());
            assertTrue(player.compensatedEntities.entityMap.isEmpty());
            assertEquals(2, history.size());
            assertEquals(1, history.desynced());
            assertEquals(5, balance.balance(), 0);
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void newServerUseSentAfterLoginSurvivesLoginReceipt() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            Field viewField = player.itemUseBurst.getClass().getDeclaredField("view");
            viewField.setAccessible(true);
            var view = (ac.cult.cultac.utils.data.ServerItemUseView) viewField.get(player.itemUseBurst);
            var login = loginPacket(true);
            var event = sendEvent(player, ClientboundPackets.LOGIN, login);
            new PacketPlayerRespawn().onLogin(event, player, login);
            event.tasksAfter().forEach(Runnable::run);
            long start = System.nanoTime();
            view.use(false, 1, start, java.util.List.of(OfflineCultTestBootstrap.item("minecraft:shield")));
            view.serverFlags(true, false, 2, start);
            assertTrue(view.tracking());
            player.lastTransactionReceived.set(1);
            player.latencyUtils.handleNettySyncTransaction(1);
            assertTrue("A new server use is ordered after LOGIN", view.tracking());
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void clientConfigurationAcknowledgementsCannotAuthorizeReplacement() {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            player.packetStateData.javaLocalPlayerPresent = true;
            var connection = player.user.getCultConnection();
            for (int i = 0; i < 3; i++) {
                connection.forwarded(
                        ac.cult.cultac.protocol.packet.ServerboundPackets.CONFIGURATION_ACKNOWLEDGED, null);
                connection.forwarded(ac.cult.cultac.protocol.packet.ServerboundPackets.FINISH_CONFIGURATION, null);
            }
            assertTrue(player.packetStateData.javaLocalPlayerPresent);
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void loginSeedsClientVisibleDeathScreenOption() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            PacketPlayerRespawn listener = new PacketPlayerRespawn();
            BadPacketsM badPacketsM = player.checkManager.getListener(BadPacketsM.class);

            ClientboundLogin hiddenDeathScreen = loginPacket(false);
            listener.onLogin(sendEvent(player, ClientboundPackets.LOGIN, hiddenDeathScreen), player, hiddenDeathScreen);
            assertFalse(player.packetStateData.showsDeathScreen);
            badPacketsM.onDeath();
            assertFalse(booleanField(badPacketsM, "menu"));

            ClientboundLogin visibleDeathScreen = loginPacket(true);
            listener.onLogin(
                    sendEvent(player, ClientboundPackets.LOGIN, visibleDeathScreen), player, visibleDeathScreen);
            assertTrue(player.packetStateData.showsDeathScreen);
            badPacketsM.onDeath();
            assertTrue(booleanField(badPacketsM, "menu"));
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void repeatedLethalHealthPacketsReopenBadPacketsMDeathState() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            PacketPlayerRespawn listener = new PacketPlayerRespawn();
            ClientboundSetHealth lethal = new ClientboundSetHealth(0.0F, 20, 5.0F);

            listener.onSetHealth(sendEvent(player, ClientboundPackets.SET_HEALTH, lethal), player, lethal);
            assertTrue(player.compensatedEntities.getSelf().isDead);
            assertTrue(booleanField(player.checkManager.getListener(BadPacketsM.class), "menu"));

            player.checkManager.getListener(BadPacketsM.class).onRespawn();
            assertFalse(booleanField(player.checkManager.getListener(BadPacketsM.class), "menu"));

            // The native server is newer than 1.9, so the old PacketEvents listener did not
            // suppress an identical health packet. It must reapply death-screen state.
            listener.onSetHealth(sendEvent(player, ClientboundPackets.SET_HEALTH, lethal), player, lethal);
            assertTrue(booleanField(player.checkManager.getListener(BadPacketsM.class), "menu"));
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void respawnCallbacksRunOnlyWhenTheRespawnTransactionIsAcknowledged() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            PacketPlayerRespawn listener = new PacketPlayerRespawn();
            BadPacketsM badPacketsM = player.checkManager.getListener(BadPacketsM.class);
            BadPacketsG badPacketsG = player.checkManager.getListener(BadPacketsG.class);
            badPacketsM.onDeath();

            ClientboundRespawn respawn = respawnPacket();
            listener.onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, respawn), player, respawn);

            assertTrue(booleanField(badPacketsM, "menu"));
            assertFalse(booleanField(badPacketsG, "respawn"));

            player.lastTransactionReceived.set(1);
            player.latencyUtils.handleNettySyncTransaction(1);

            assertFalse(booleanField(badPacketsM, "menu"));
            assertTrue(booleanField(badPacketsG, "respawn"));
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    /**
     * ClientPacketListener#handleRespawn always creates a LocalPlayer, whose autoSpinAttackDmg starts at 0; only
     * KEEP_ENTITY_DATA copies the old living flags, the spin bit among them.
     */
    @Test
    public void respawnStartsANewLocalPlayerWithoutSpinAttackDamage() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        for (byte kept : new byte[] {0, ClientboundRespawn.KEEP_ENTITY_DATA}) {
            CultPlayer player = offlineJavaPlayer();
            try {
                player.isRiptidePose = true;
                player.riptideSpinDamage = true;
                ClientboundRespawn respawn = respawnPacket(kept);
                new PacketPlayerRespawn()
                        .onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, respawn), player, respawn);
                assertTrue("before the proof", player.riptideSpinDamage);
                player.lastTransactionReceived.set(1);
                player.latencyUtils.handleNettySyncTransaction(1);

                assertFalse("kept " + kept, player.riptideSpinDamage);
                assertEquals("kept " + kept, kept != 0, player.isRiptidePose);
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    /** ClientPacketListener#handleLogin creates a LocalPlayer only where none exists, and keeps one that does. */
    @Test
    public void loginResetsTheSpinAttackDamageOnlyOfANewLocalPlayer() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        for (boolean present : new boolean[] {false, true}) {
            CultPlayer player = offlineJavaPlayer();
            try {
                player.packetStateData.javaLocalPlayerPresent = present;
                player.isRiptidePose = true;
                player.riptideSpinDamage = true;
                ClientboundLogin login = loginPacket(true);
                var event = sendEvent(player, ClientboundPackets.LOGIN, login);
                new PacketPlayerRespawn().onLogin(event, player, login);
                event.tasksAfter().forEach(Runnable::run);
                player.lastTransactionReceived.set(1);
                player.latencyUtils.handleNettySyncTransaction(1);

                assertEquals("present " + present, present, player.riptideSpinDamage);
                assertEquals("present " + present, present, player.isRiptidePose);
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    @Test
    public void respawnKeepsTheSentKeysOnlyWithKeptEntityData() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        KnownInput held = new KnownInput(true, false, true, false, false, true, false);
        for (byte kept = 0; kept < 4; kept++) {
            CultPlayer player = offlineJavaPlayer();
            try {
                player.packetStateData.knownInput = held;
                ClientboundRespawn respawn = respawnPacket(kept);
                new PacketPlayerRespawn()
                        .onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, respawn), player, respawn);
                player.lastTransactionReceived.set(1);
                player.latencyUtils.handleNettySyncTransaction(1);

                assertEquals(
                        "kept " + kept,
                        (kept & ClientboundRespawn.KEEP_ENTITY_DATA) != 0 ? held : KnownInput.DEFAULT,
                        player.packetStateData.knownInput);
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    /**
     * ClientPacketListener#handleRespawn copies a dead Java player's zero health to the new LocalPlayer only with
     * KEEP_ENTITY_DATA. Geyser's JavaRespawnTranslator restores a Bedrock player's health on every respawn.
     */
    @Test
    public void onlyAJavaRespawnKeepingEntityDataKeepsTheDeadPlayersHealth() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        for (boolean bedrock : new boolean[] {false, true}) {
            for (byte kept = 0; kept < 4; kept++) {
                CultPlayer player = offlinePlayer(bedrock);
                String label = (bedrock ? "bedrock" : "java") + " kept " + kept;
                try {
                    PacketPlayerRespawn listener = new PacketPlayerRespawn();
                    ClientboundSetHealth lethal = new ClientboundSetHealth(0.0F, 20, 5.0F);
                    listener.onSetHealth(sendEvent(player, ClientboundPackets.SET_HEALTH, lethal), player, lethal);
                    acknowledge(player, player.lastTransactionSent.get() + 1);
                    assertFalse(label, player.compensatedEntities.getSelf().actionAlive);

                    ClientboundRespawn respawn = respawnPacket(kept);
                    listener.onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, respawn), player, respawn);
                    acknowledge(player, player.lastTransactionSent.get() + 1);

                    boolean dead = !bedrock && (kept & ClientboundRespawn.KEEP_ENTITY_DATA) != 0;
                    var self = player.compensatedEntities.getSelf();
                    assertEquals(label, !dead, self.actionAlive);
                    assertEquals(label, dead, self.isDead);
                } finally {
                    OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
                }
            }
        }
    }

    @Test
    public void seaLevelAndBiomeSeedChangeOnlyWhenAnAcknowledgedRespawnCreatesANewClientLevel() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        for (boolean worldChange : new boolean[] {false, true}) {
            CultPlayer player = offlineJavaPlayer();
            try {
                var listener = new PacketPlayerRespawn();
                var initial = respawnPacket().spawnInfo();
                var login = new ClientboundLogin(
                        1,
                        true,
                        new PlayerSpawnInfo(initial.dimensionTypeId(), initial.dimension(), GameMode.SURVIVAL, 81, 55));
                listener.onLogin(sendEvent(player, ClientboundPackets.LOGIN, login), player, login);
                assertEquals(81, player.compensatedWorld.clientSeaLevel());
                assertEquals(55L, player.compensatedWorld.clientBiomeZoomSeed());
                int dimensionType = worldChange
                        ? ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:the_nether")
                        : initial.dimensionTypeId();
                var respawn = new ClientboundRespawn(
                        new PlayerSpawnInfo(
                                dimensionType,
                                worldChange ? "minecraft:the_nether" : initial.dimension(),
                                GameMode.SURVIVAL,
                                19,
                                -99),
                        (byte) 0);
                listener.onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, respawn), player, respawn);
                assertEquals(81, player.compensatedWorld.clientSeaLevel());
                assertEquals(55L, player.compensatedWorld.clientBiomeZoomSeed());
                player.lastTransactionReceived.set(1);
                player.latencyUtils.handleNettySyncTransaction(1);
                assertEquals(worldChange ? 19 : 81, player.compensatedWorld.clientSeaLevel());
                assertEquals(worldChange ? -99L : 55L, player.compensatedWorld.clientBiomeZoomSeed());
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    @Test
    public void javaLoginStartsAnEmptyLevelWithoutPreviousEntities() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            var entities = player.compensatedEntities;
            entities.addEntity(7, EntityTypeIds.SHULKER, new Vec3(1, 64, 1), 0, 0, 0);
            entities.serverPositionsMap.put(
                    7, new TrackerData(1, 64, 1, 0, 0, EntityTypeIds.SHULKER, player.lastTransactionSent.get()));
            player.compensatedWorld.isRaining = true;
            ClientboundLogin login = loginPacket(true);
            var loginEvent = sendEvent(player, ClientboundPackets.LOGIN, login);
            // The ping sent after LOGIN proves its receipt.
            int receipt = player.lastTransactionSent.get() + 1;
            new PacketPlayerRespawn().onLogin(loginEvent, player, login);
            assertNotNull("The old level remains until LOGIN receipt", entities.getEntity(7));
            loginEvent.tasksAfter().forEach(Runnable::run);
            player.lastTransactionReceived.set(receipt);
            player.latencyUtils.handleNettySyncTransaction(receipt);
            assertNull(entities.getEntity(7));
            assertTrue(entities.entityMap.isEmpty());
            assertTrue(entities.serverPositionsMap.isEmpty());
            assertFalse(player.compensatedWorld.isRaining);
            assertSame(entities.getSelf(), entities.playerEntity);
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    /** Geyser's login dimension switch runs EntityCache#removeAllEntities, items the Java server never removed too. */
    @Test
    public void aBedrockLoginDropsTheDroppedItemsOfTheOldLevelAtItsPing() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlinePlayer(true);
        try {
            var items = player.compensatedEntities.clientItems;
            var near = new Box(0, 64, 0, 2, 66, 2);
            items.addSent(9, 1, 64, 1);
            items.handled(9);
            items.moveSent(9, 1, 64, 1, true);
            items.handled(9);
            assertTrue(items.mayIntersect(near));
            ClientboundLogin login = loginPacket(true);
            var loginEvent = sendEvent(player, ClientboundPackets.LOGIN, login);
            int receipt = player.lastTransactionSent.get() + 1;
            new PacketPlayerRespawn().onLogin(loginEvent, player, login);
            loginEvent.tasksAfter().forEach(Runnable::run);
            assertTrue("The client holds the item until the ping after LOGIN", items.mayIntersect(near));
            player.lastTransactionReceived.set(receipt);
            player.latencyUtils.handleNettySyncTransaction(receipt);
            assertFalse(items.mayIntersect(near));
            assertFalse(items.mayIntersect(new Box(1000, 0, 1000, 1001, 1, 1001)));
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void loginSendDropsFairReachTargetsOfTheOldLevel() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            Map<?, ?> targets = fairReachTargets(player);
            addFairReachTarget(player, 42);
            assertEquals(1, targets.size());

            ClientboundLogin login = loginPacket(true);
            new PacketPlayerRespawn().onLogin(sendEvent(player, ClientboundPackets.LOGIN, login), player, login);

            assertTrue(targets.isEmpty());
            addFairReachTarget(player, 43);
            assertEquals("A player spawned after the LOGIN belongs to the new level", 1, targets.size());
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void loginSendDropsTeleportsTheOldLevelWithheld() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            var teleports = player.getSetbackTeleportUtil();
            teleports.javaTeleports().addSentTeleport(new Vec3(1, 64, 1), 5, new RelativeFlag(0), true, 1);
            teleports.javaTeleports().addSentTeleport(new Vec3(2, 64, 2), 6, new RelativeFlag(0), true, 2);
            // Only ID teleports are dropped; an entity-to-self teleport leaves as before.
            teleports
                    .javaTeleports()
                    .addImmediatePlayerTeleport(new Vec3(0, 64, 0), Vec3.ZERO, new RelativeFlag(0), 4, 0, 0, 0, 0);

            ClientboundLogin login = loginPacket(true);
            new PacketPlayerRespawn().onLogin(sendEvent(player, ClientboundPackets.LOGIN, login), player, login);

            assertEquals(1, teleports.pendingTeleports.size());
            assertTrue(teleports.pendingTeleports.peekFirst().isPositionOnly());
            // The new backend numbers its teleports from the start again.
            teleports.javaTeleports().addSentTeleport(new Vec3(3, 64, 3), 7, new RelativeFlag(0), true, 1);
            assertEquals(
                    "A teleport sent after the LOGIN belongs to the new level", 2, teleports.pendingTeleports.size());
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void worldChangeRespawnSendDropsFairReachTargetsOfTheOldLevel() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            var listener = new PacketPlayerRespawn();
            ClientboundLogin login = loginPacket(true);
            listener.onLogin(sendEvent(player, ClientboundPackets.LOGIN, login), player, login);
            Map<?, ?> targets = fairReachTargets(player);
            addFairReachTarget(player, 42);

            ClientboundRespawn sameDimension = respawnPacket();
            listener.onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, sameDimension), player, sameDimension);
            assertEquals("A same-dimension respawn keeps the level", 1, targets.size());

            var nether = new ClientboundRespawn(
                    new PlayerSpawnInfo(
                            ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:the_nether"),
                            "minecraft:the_nether",
                            GameMode.SURVIVAL),
                    (byte) 0);
            listener.onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, nether), player, nether);
            assertTrue(targets.isEmpty());
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    /** ClientPacketListener#handleRespawn copies the boosted delta movement into the new level with KEEP_ENTITY_DATA. */
    @Test
    public void aDimensionChangeKeepsTheLastBoostOnlyWithKeptEntityData() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        for (byte kept : new byte[] {ClientboundRespawn.KEEP_ENTITY_DATA, 0}) {
            CultPlayer player = offlineJavaPlayer();
            try {
                player.compensatedFireworks.attachmentChanged(
                        7, OptionalInt.of(player.entityID), player.lastTransactionSent.get() + 1);
                SimulationContext gliding = mock(SimulationContext.class);
                when(gliding.isGliding()).thenReturn(true);
                PredictionResult tick = mock(PredictionResult.class);
                when(tick.getSimulationContext()).thenReturn(gliding);
                player.compensatedFireworks.onPredictionComplete(new PredictionComplete(tick));
                assertEquals(1, player.compensatedFireworks.getMaxFireworksAppliedPossible());

                var nether = new ClientboundRespawn(
                        new PlayerSpawnInfo(
                                ModelRegistryNamesState.defaults()
                                        .id("minecraft:dimension_type", "minecraft:the_nether"),
                                "minecraft:the_nether",
                                GameMode.SURVIVAL),
                        kept);
                new PacketPlayerRespawn()
                        .onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, nether), player, nether);
                player.lastTransactionReceived.set(1);
                player.latencyUtils.handleNettySyncTransaction(1);

                assertEquals(
                        "kept " + kept,
                        kept != 0 ? 1 : 0,
                        player.compensatedFireworks.getMaxFireworksAppliedPossible());
                player.compensatedFireworks.onPredictionComplete(new PredictionComplete(tick));
                assertEquals(0, player.compensatedFireworks.getMaxFireworksAppliedPossible());
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    @Test
    public void loginReceiptDropsRocketsOfTheOldLevel() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            int attachedAt = player.lastTransactionSent.get() + 1;
            player.compensatedFireworks.attachmentChanged(7, OptionalInt.of(player.entityID), attachedAt);
            player.compensatedFireworks.attachmentChanged(8, OptionalInt.of(player.entityID), attachedAt);
            SimulationContext gliding = mock(SimulationContext.class);
            when(gliding.isGliding()).thenReturn(true);
            PredictionResult tick = mock(PredictionResult.class);
            when(tick.getSimulationContext()).thenReturn(gliding);
            player.compensatedFireworks.onPredictionComplete(new PredictionComplete(tick));
            player.compensatedFireworks.removalHandled(List.of(8), player.lastTransactionSent.get() + 1);
            ClientboundLogin login = loginPacket(true);
            var loginEvent = sendEvent(player, ClientboundPackets.LOGIN, login);
            int receipt = player.lastTransactionSent.get() + 1;
            new PacketPlayerRespawn().onLogin(loginEvent, player, login);
            assertEquals(
                    "Rockets stay until LOGIN receipt",
                    2,
                    player.compensatedFireworks.getMaxFireworksAppliedPossible());

            loginEvent.tasksAfter().forEach(Runnable::run);
            player.lastTransactionReceived.set(receipt);
            player.latencyUtils.handleNettySyncTransaction(receipt);

            assertEquals(0, player.compensatedFireworks.getMaxFireworksAppliedPossible());
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void bedrockLoginKeepsActorsUntilTheirNativeRemoval() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlinePlayer(true);
        try {
            var entities = player.compensatedEntities;
            entities.addEntity(7, EntityTypeIds.SHULKER, new Vec3(1, 64, 1), 0, 0, 0);
            ClientboundLogin login = loginPacket(true);
            new PacketPlayerRespawn().onLogin(sendEvent(player, ClientboundPackets.LOGIN, login), player, login);
            assertNotNull(entities.getEntity(7));
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    @Test
    public void onlyAJavaRespawnInTheSameLevelTicksThePlayerAfterKeptEntities() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        for (boolean bedrock : new boolean[] {false, true}) {
            CultPlayer player = offlinePlayer(bedrock);
            try {
                var entities = player.compensatedEntities;
                entities.addEntity(7, EntityTypeIds.ZOMBIE, new Vec3(1, 64, 1), 0, 0, 0);
                ClientboundRespawn respawn = respawnPacket();
                new PacketPlayerRespawn()
                        .onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, respawn), player, respawn);
                player.lastTransactionReceived.set(1);
                player.latencyUtils.handleNettySyncTransaction(1);

                long kept = entities.getEntity(7).getClientTickOrder();
                assertEquals("bedrock " + bedrock, !bedrock, entities.getSelf().getClientTickOrder() > kept);
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    @Test
    public void unacknowledgedPlacementsDoNotSurviveALevelReplacement() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        for (String replacement : new String[] {"login", "configuration", "world change", "same world"}) {
            CultPlayer player = offlineJavaPlayer();
            try {
                var listener = new PacketPlayerRespawn();
                var mitigator = player.getGhostBlockMitigator();
                BlockPos pos = new BlockPos(3, 64, 3);
                BlockPlace place = mock(BlockPlace.class);
                when(place.isUseItem()).thenReturn(true);
                when(place.getPlacedBlockPos()).thenReturn(pos);
                when(place.getPlacedAgainstBlockLocation()).thenReturn(pos);
                mitigator.handleBlockPlace(pos, 0, 1, place);
                mitigator.unknownStuff.get(pos).setReverted(true);
                assertTrue(mitigator.isDesyncPos(pos));

                switch (replacement) {
                    case "login" -> {
                        ClientboundLogin login = loginPacket(true);
                        listener.onLogin(sendEvent(player, ClientboundPackets.LOGIN, login), player, login);
                    }
                    case "configuration" -> listener.onStartConfiguration(null, player, null);
                    default -> {
                        boolean worldChange = replacement.equals("world change");
                        var respawn = new ClientboundRespawn(
                                new PlayerSpawnInfo(
                                        ModelRegistryNamesState.defaults()
                                                .id(
                                                        "minecraft:dimension_type",
                                                        worldChange ? "minecraft:the_nether" : "minecraft:overworld"),
                                        worldChange ? "minecraft:the_nether" : "minecraft:overworld",
                                        GameMode.SURVIVAL),
                                (byte) 0);
                        listener.onRespawn(sendEvent(player, ClientboundPackets.RESPAWN, respawn), player, respawn);
                        player.lastTransactionReceived.set(1);
                        player.latencyUtils.handleNettySyncTransaction(1);
                    }
                }

                boolean kept = replacement.equals("same world");
                assertEquals(replacement, kept, mitigator.isDesyncPos(pos));
                assertEquals(replacement, !kept, mitigator.unknownStuff.isEmpty());
                assertEquals(
                        replacement,
                        !kept,
                        mapField(mitigator, "bucketUseLocations").isEmpty());
            } finally {
                OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
            }
        }
    }

    @Test
    public void aBackendSwitchClosesTheScreenOfTheOldLevelButNotOneOpenedAfterTheLogin() throws Exception {
        OfflineCultTestBootstrap.installConfig();
        CultPlayer player = offlineJavaPlayer();
        try {
            player.user.bind(mock(PlatformPlayer.class));
            openScreen(player, 7);
            assertTrue(player.openWindow.mustBeOpen());

            var listener = new PacketPlayerRespawn();
            listener.onStartConfiguration(null, player, null);
            ClientboundLogin login = loginPacket(true);
            var loginEvent = sendEvent(player, ClientboundPackets.LOGIN, login);
            int receipt = player.lastTransactionSent.get() + 1;
            listener.onLogin(loginEvent, player, login);
            loginEvent.tasksAfter().forEach(Runnable::run);
            acknowledge(player, receipt);

            ChatE chat = spy(new ChatE(player));
            var flags = new AtomicInteger();
            player.setFlagArbiter((flagged, verbose, violations, outcome) -> flags.incrementAndGet() > 0);
            doReturn(true).when(chat).shouldModifyPackets();
            var command = new ServerboundChatCommand("spawn");
            chat.onCommand(
                    new PacketReceiveEvent<>(
                            player.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT_COMMAND, command),
                    player,
                    command);
            assertEquals(0, flags.get());
            assertEquals(0, player.openWindow.getTicksOpen());

            openScreen(player, 1);
            chat.onCommand(
                    new PacketReceiveEvent<>(
                            player.user, ConnectionPhase.PLAY, ServerboundPackets.CHAT_COMMAND, command),
                    player,
                    command);
            assertEquals(1, flags.get());
        } finally {
            OfflineBedrockReplayRunnerTest.closeOfflinePlayer(player);
        }
    }

    private static void openScreen(CultPlayer player, int id) {
        int sent = player.lastTransactionSent.get();
        var packet = new ClientboundOpenScreen(id, "minecraft:generic_9x1");
        var event = sendEvent(player, ClientboundPackets.OPEN_SCREEN, packet);
        new PacketPlayerWindow().onOpenScreen(event, player, packet);
        event.tasksAfter().forEach(Runnable::run);
        acknowledge(player, sent + 1);
        acknowledge(player, sent + 2);
    }

    private static void acknowledge(CultPlayer player, int transaction) {
        player.lastTransactionReceived.set(transaction);
        player.latencyUtils.handleNettySyncTransaction(transaction);
    }

    private static ClientboundRespawn respawnPacket() {
        return respawnPacket((byte) 0);
    }

    private static ClientboundRespawn respawnPacket(byte kept) {
        int id = ModelRegistryNamesState.defaults().id("minecraft:dimension_type", "minecraft:overworld");
        return new ClientboundRespawn(new PlayerSpawnInfo(id, "minecraft:overworld", GameMode.SURVIVAL), kept);
    }

    private static ClientboundLogin loginPacket(boolean showDeathScreen) {
        return new ClientboundLogin(1, showDeathScreen, respawnPacket().spawnInfo());
    }

    private static <R extends ac.cult.cultac.protocol.packet.clientbound.ClientboundPacket>
            PacketSendEvent<R> sendEvent(CultPlayer player, PacketType<R> type, R packet) {
        return new PacketSendEvent<>(player.user, ConnectionPhase.PLAY, type, packet, false);
    }

    private static Map<?, ?> fairReachTargets(CultPlayer player) throws Exception {
        Field field = FairReach.class.getDeclaredField("targetPlayers");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(player.checkManager.getListener(FairReach.class));
    }

    private static void addFairReachTarget(CultPlayer player, int entityId) {
        var spawn = new ClientboundAddEntity(entityId, "minecraft:player", new Vec3d(0, 64, 0), 0, 0, 0);
        player.checkManager
                .getListener(FairReach.class)
                .onAddEntity(sendEvent(player, ClientboundPackets.ADD_ENTITY, spawn), player, spawn);
    }

    private static boolean booleanField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getBoolean(target);
    }

    private static Map<?, ?> mapField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (Map<?, ?>) field.get(target);
    }

    private static CultPlayer offlineJavaPlayer() {
        return offlinePlayer(false);
    }

    private static CultPlayer offlinePlayer(boolean bedrock) {
        UUID playerId = UUID.fromString("9c5e440b-265d-435f-98f1-1f539659c002");
        var platform = mock(ac.cult.cultac.network.PlatformConnection.class);
        when(platform.initialWorldData())
                .thenReturn(ac.cult.cultac.utils.latency.ClientWorldRegistries.modelDefaults());
        var connection = new ac.cult.cultac.network.CultConnection(
                platform,
                new EmbeddedChannel(),
                ac.cult.cultac.CultAPI.INSTANCE.getNetworkManager().dispatcher(),
                ignored -> null);
        for (var direction : ac.cult.cultac.protocol.PacketDirection.values())
            connection.phase(direction, ConnectionPhase.PLAY);
        User user = new User(new User.Profile(playerId, ".Respawn_Test"), connection);
        return bedrock
                ? new CultPlayer(user, MovementPlatform.BEDROCK, new BedrockPlayerState(playerId))
                : new CultPlayer(user);
    }
}
