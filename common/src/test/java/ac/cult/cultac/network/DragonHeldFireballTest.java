package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.*;

import ac.cult.cultac.CultAPI;
import ac.cult.cultac.checks.impl.visibility.AttackEntityVisibility;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.player.PlatformPlayer;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityMotion;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPing;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundInteract;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.InteractAction;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.collisions.datatypes.SimpleCollisionBox;
import ac.cult.cultac.utils.data.packetentity.PacketEntityEnderDragon;
import ac.cult.cultac.utils.latency.ClientComponentRegistries;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.GetBoundingBox;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import ac.cult.cultac.utils.visibility.ClientVisibilityProcessor;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mockito;

/**
 * AbstractHurtingProjectile#tick on the client ends its move at the first pickable entity on it, and Level#getEntities
 * adds the EnderDragonParts: a fireball the rider of a flying dragon launches stays on the dragon that flies after it.
 */
class DragonHeldFireballTest {
    private static final int DRAGON = 42;
    private static final int FIREBALL = 60;

    /**
     * What 1.21.11 clients received while their player rode a diving dragon and launched a fireball, up to each client
     * tick, moved by whole chunks. After the last of it the client hit the fireball.
     */
    private static final List<String> DIVES = List.of("""
        dragon 11.0395986 72.718301 5.3170342 13; tick
        dragon 11.3062002 72.049844 4.5592217 10; dragon 11.5591299 71.3772366 3.8004327 9
        fireball 11.5591299 75.3972366 3.8004327; tick
        tick
        motion 0.646768 -1.8207898 -1.8966001; position 12.1603204 73.7048147 2.037475
        motion 0.646768 -1.8207898 -1.8966001; motion 0.6371238 -1.7935665 -1.8682781
        position 12.39909 73.0324515 1.3372797; tick
        tick
        dragon 12.3176748 69.3601467 1.5238213 9; dragon 12.5703603 68.6875393 0.7647881 9; tick
        tick
        dragon 12.8230459 68.015176 0.0059991 9; motion 0.9503754 -1.4656656 -2.6647134
        position 13.06242 71.1650198 -0.6080328; dragon 13.0757314 67.3428128 -0.7530341 9; tick
        tick
        tick
        dragon 13.8457509 65.3494046 -3.0477119 9; tick
        tick
        dragon 14.1455556 64.799844 -3.8912177 10; tick
        motion 0.8487457 -1.3089178 -2.3796008; position 15.3180353 67.6862601 -6.9324957
        dragon 14.6133291 64.1362698 -5.8311591 4; tick
        tick
        dragon 14.7578603 63.9971096 -6.8711982 2; motion 1.2871879 -1.2410425 -3.1110297
        position 15.5704767 67.2968558 -7.6405035; tick
        dragon 14.9023916 63.8647854 -7.9122138 2; dragon 15.0469228 63.7327053 -8.9532294 2
        """, """
        dragon 16.0862996 82.6869008 16.9274309 -19; dragon 15.6407429 82.4642446 15.9933489 -19; tick
        tick
        dragon 15.1954304 82.2415883 15.0592668 -19; dragon 14.7672078 82.0103871 14.1193254 -18; tick
        tick
        tick
        dragon 14.1365926 81.2274282 12.2699602 -13; tick
        dragon 13.9417683 80.6488149 11.4164446 -10; tick
        dragon 13.7879597 80.0030629 10.6076067 -9; tick
        tick
        dragon 13.5284383 78.6429555 9.0436418 -8; dragon 13.4285847 77.9288442 8.2907122 -7; tick
        tick
        dragon 13.3358113 77.2083852 7.5433977 -7; tick
        dragon 13.2440144 76.4879262 6.7958391 -7; tick
        tick
        tick
        dragon 12.942989 74.3302114 4.5529192 -7; dragon 12.8485066 73.6436879 3.7716692 -7; tick
        tick
        tick
        dragon 12.6463582 72.4295766 2.075136 -7; tick
        tick
        tick
        dragon 12.3367879 70.6126821 -0.4724714 -7; tick
        tick
        fireball 12.1257879 73.4216821 -2.1704714; tick
        dragon 12.0196492 68.7957875 -3.0188582 -7; motion -0.260575 -1.6409083 -2.1378868
        position 11.8675566 71.7960367 -4.288498; motion -0.260575 -1.6409083 -2.1378868; tick
        dragon 11.9171101 68.1900746 -3.8682234 -7; motion -0.2567295 -1.6163706 -2.1060245
        position 11.7711211 71.1903238 -5.0775605; tick
        dragon 11.7117879 66.9786489 -5.5664656 -7; tick
        tick
        motion -0.3568943 -1.0748947 -2.8632119; position 11.5064727 69.5233316 -7.2494355
        dragon 11.6090047 66.372936 -6.4158308 -7; dragon 11.5062215 65.7674672 -7.2649519 -7; tick
        tick
        dragon 11.4036824 65.1617543 -8.114073 -7; tick
        """);

    static Stream<ProtocolVersion> clients() {
        return Stream.of(ProtocolVersion.V1_21_11, ProtocolVersion.V26_2, ProtocolVersion.V26_3);
    }

    static Stream<String> dives() {
        return DIVES.stream();
    }

    @ParameterizedTest
    @MethodSource("dives")
    void aFireballTheDivingDragonHoldsIsWithinTheRidersReach(String dive) throws Exception {
        assertEquals(0, hitAfter(dive, 0));
    }

    @ParameterizedTest
    @MethodSource("dives")
    void theSameFireballFliesOutOfReachPastADragonBesideItsWay(String dive) throws Exception {
        assertEquals(1, hitAfter(dive, 12));
        assertEquals(1, hitAfter(dive, -12));
    }

    /** The violations of the rider's hit after {@code dive}, whose dragon flies {@code beside} its place along x. */
    private static int hitAfter(String dive, double beside) throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            // Away from the fireball until the hit.
            setup.place(0, 200, 0);
            boolean spawned = false;
            for (String step : dive.lines()
                    .flatMap(line -> Stream.of(line.split(";")))
                    .map(String::trim)
                    .toList()) {
                String[] f = step.split(" ");
                if (f[0].equals("tick")) {
                    setup.clientTick();
                    continue;
                }
                Vec3d at = new Vec3d(Double.parseDouble(f[1]), Double.parseDouble(f[2]), Double.parseDouble(f[3]));
                switch (f[0]) {
                    case "dragon" -> {
                        Vec3d shown = new Vec3d(at.x() + beside, at.y(), at.z());
                        float yaw = Integer.parseInt(f[4]) * 360 / 256.0F;
                        if (spawned) {
                            setup.sync(DRAGON, shown, yaw);
                        } else {
                            setup.spawn(DRAGON, "minecraft:ender_dragon", shown, Vec3d.ZERO, yaw);
                            // HOLDING_PATTERN, as both dragons were sent to the client.
                            setup.metadata(DRAGON, WatchableIndexUtil.ENDER_DRAGON_PHASE, 0);
                        }
                        spawned = true;
                    }
                    case "fireball" -> setup.spawn(FIREBALL, "minecraft:fireball", at, Vec3d.ZERO, 0);
                    case "motion" -> setup.motion(FIREBALL, at);
                    case "position" -> setup.sync(FIREBALL, at, 0);
                    default -> throw new IllegalArgumentException(step);
                }
            }
            Vec3 seat = setup.dragon().clientPhysicalPosition;
            // EntityType.ENDER_DRAGON's passenger attachment is 3 up, Player's vehicle attachment .6.
            setup.place(seat.x - beside, seat.y + 2.4, seat.z);
            return setup.hit(FIREBALL);
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aFireballStopsWhereItEntersThePartsGrownByItsMargin(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            // At yaw 0 the body spans 5 blocks around z = 0 and ends at y = 67.
            setup.spawn(DRAGON, "minecraft:ender_dragon", new Vec3d(.5, 64, .5), Vec3d.ZERO, 0);
            setup.spawn(FIREBALL, "minecraft:fireball", new Vec3d(.5, 70, 0), new Vec3d(0, -1, 0), 0);
            // In front of the tail and off both wings.
            setup.spawn(FIREBALL + 1, "minecraft:fireball", new Vec3d(2.8, 70, 3.2), new Vec3d(0, -1, 0), 0);
            // Beside a cow, whose box ends .45 from its centre.
            setup.spawn(43, "minecraft:cow", new Vec3d(12.5, 66, .5), Vec3d.ZERO, 0);
            setup.spawn(FIREBALL + 2, "minecraft:fireball", new Vec3d(13.4, 70, .5), new Vec3d(0, -1, 0), 0);
            for (int tick = 0; tick < 4; tick++) {
                setup.clientTick();
                // ProjectileUtil#computeMargin is .05 in the third tick. From inside the grown box nothing is entered.
                assertEquals(tick < 2 ? FREE[tick] : tick == 2 ? 67.05 : 65.88305563, setup.height(FIREBALL), 1.0E-6);
                assertEquals(FREE[tick], setup.height(FIREBALL + 1), 1.0E-6);
                assertEquals(FREE[tick], setup.height(FIREBALL + 2), 1.0E-6);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("clients")
    void aFireballMeetsTheDragonWhereItsPlaceInTheTickOrderFindsIt(ProtocolVersion version) throws Exception {
        for (int dragonId : new int[] {41, 42, 43, 77, 300}) {
            for (boolean dragonFirst : new boolean[] {true, false}) {
                try (var setup = new Setup(version)) {
                    if (dragonFirst) setup.spawn(dragonId, "minecraft:ender_dragon", LOW, Vec3d.ZERO, 0);
                    setup.spawn(FIREBALL, "minecraft:fireball", new Vec3d(.5, 70, 0), new Vec3d(0, -1, 0), 0);
                    if (!dragonFirst) setup.spawn(dragonId, "minecraft:ender_dragon", LOW, Vec3d.ZERO, 0);
                    setup.clientTick();
                    setup.clientTick();
                    // The dragon's next tick raises its body around the fireball, which then enters nothing.
                    setup.sync(dragonId, new Vec3d(.5, 67, .5), 0);
                    setup.clientTick();
                    assertEquals(
                            dragonFirst ? 66.7388875 : 67.05,
                            setup.height(FIREBALL),
                            1.0E-6,
                            dragonId + " " + dragonFirst);
                }
            }
        }
    }

    private static final Vec3d LOW = new Vec3d(.5, 64, .5);

    /** EnderDragon#aiStep on the client, from the positions and yaws its interpolation gives the dragon. */
    @ParameterizedTest
    @MethodSource("clients")
    void thePartsFollowTheDragonsFlightHistory(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.spawn(DRAGON, "minecraft:ender_dragon", LOW, Vec3d.ZERO, 0);
            // From 26.3 Entity#commonTick interpolates before aiStep records the flight.
            boolean interpolatesFirst = version.atLeast(ProtocolVersion.V26_3);
            var heights = new ArrayList<Double>();
            var yaws = new ArrayList<Double>();
            double y = 64;
            for (int tick = 0; tick < 60; tick++) {
                // DragonHoverPhase#isSitting is true, and a client starts in it.
                boolean sitting = tick < 15 || tick >= 45;
                if (tick == 15) setup.metadata(DRAGON, WatchableIndexUtil.ENDER_DRAGON_PHASE, 0);
                if (tick == 45) setup.metadata(DRAGON, WatchableIndexUtil.ENDER_DRAGON_PHASE, 6);
                if (tick == 52) setup.metadata(DRAGON, WatchableIndexUtil.ENDER_DRAGON_PHASE, 10);
                if (tick < 50) {
                    y += .9 * Math.sin(tick * .2);
                    setup.sync(DRAGON, new Vec3d(.5 + tick * .3, y, .5), tick * 7 % 360);
                }
                var dragon = setup.dragon();
                double beforeY = dragon.clientPhysicalPosition.y, beforeYaw = dragon.clientPhysicalYaw;
                setup.clientTick();
                Vec3 at = dragon.clientPhysicalPosition;
                double yaw = Math.toRadians(dragon.clientPhysicalYaw);
                heights.addFirst(interpolatesFirst ? at.y : beforeY);
                yaws.addFirst(interpolatesFirst ? dragon.clientPhysicalYaw : beforeYaw);
                double tilt = Math.toRadians((sample(heights, 5) - sample(heights, 10)) * 10);
                double head = sitting ? -1 : sample(heights, 5) - sample(heights, 0);
                double sin = Math.sin(yaw), cos = Math.cos(yaw), level = Math.cos(tilt), climb = Math.sin(tilt);
                assertPart(dragon, 0, 1, 1, at, sin * 6.5 * level, head + climb * 6.5, -cos * 6.5 * level);
                assertPart(dragon, 1, 3, 3, at, sin * 5.5 * level, head + climb * 5.5, -cos * 5.5 * level);
                assertPart(dragon, 2, 5, 3, at, sin * .5, 0, -cos * .5);
                for (int tail = 0; tail < 3; tail++) {
                    double turn = yaw + Math.toRadians(sample(yaws, 12 + tail * 2) - sample(yaws, 5));
                    double length = 2 + tail * 2;
                    assertPart(
                            dragon,
                            3 + tail,
                            2,
                            2,
                            at,
                            -(sin * 1.5 + Math.sin(turn) * length) * level,
                            sample(heights, 12 + tail * 2) - sample(heights, 5) - (length + 1.5) * climb + 1.5,
                            (cos * 1.5 + Math.cos(turn) * length) * level);
                }
                assertPart(dragon, 6, 4, 2, at, cos * 4.5, 2, sin * 4.5);
                assertPart(dragon, 7, 4, 2, at, -cos * 4.5, 2, -sin * 4.5);
            }
        }
    }

    private static double sample(List<Double> newestFirst, int delay) {
        return newestFirst.get(Math.min(delay, newestFirst.size() - 1));
    }

    private static void assertPart(
            PacketEntityEnderDragon dragon,
            int part,
            double width,
            double height,
            Vec3 at,
            double x,
            double y,
            double z) {
        SimpleCollisionBox box = dragon.part(part, false);
        assertNotNull(box, "part " + part);
        // Mth#sin is a table of 65536 steps.
        assertEquals(at.x + x - width / 2, box.minX, 2.0E-3, "part " + part);
        assertEquals(at.y + y, box.minY, 2.0E-3, "part " + part);
        assertEquals(at.z + z - width / 2, box.minZ, 2.0E-3, "part " + part);
        assertEquals(width, box.maxX - box.minX, 1.0E-9);
        assertEquals(height, box.maxY - box.minY, 1.0E-9);
        assertEquals(width, box.maxZ - box.minZ, 1.0E-9);
    }

    /** aiStep leaves the parts of a dragon without AI where they are. */
    @Test
    void aDragonWithoutAiLeavesItsPartsBehind() throws Exception {
        try (var setup = new Setup(ProtocolVersion.V1_21_11)) {
            setup.spawn(DRAGON, "minecraft:ender_dragon", LOW, Vec3d.ZERO, 0);
            setup.clientTick();
            setup.metadata(DRAGON, WatchableIndexUtil.MOB_FLAGS, (byte) 1);
            setup.sync(DRAGON, new Vec3d(.5, 90, .5), 0);
            setup.clientTick();
            assertEquals(64, setup.dragon().part(2, false).minY, 1.0E-9);
        }
    }

    /** Up to 26.2 it does not interpolate either, so a client still owes the lerps once the AI is back. */
    @ParameterizedTest
    @MethodSource("clients")
    void aDragonThatGetsItsAiBackIsUnknownUntilItsInterpolationEnds(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.spawn(DRAGON, "minecraft:ender_dragon", LOW, Vec3d.ZERO, 0);
            setup.metadata(DRAGON, WatchableIndexUtil.MOB_FLAGS, (byte) 1);
            setup.sync(DRAGON, new Vec3d(.5, 90, .5), 0);
            for (int tick = 0; tick < 6; tick++) setup.clientTick();
            setup.metadata(DRAGON, WatchableIndexUtil.MOB_FLAGS, (byte) 0);
            for (int tick = 0; tick < 2; tick++) {
                setup.clientTick();
                if (version.atLeast(ProtocolVersion.V26_3))
                    assertEquals(90, setup.dragon().part(2, false).minY, 1.0E-9);
                else assertNull(setup.dragon().part(2, false));
            }
            setup.clientTick();
            assertEquals(90, setup.dragon().part(2, false).minY, 1.0E-9);
        }
    }

    /** EnderDragon#tickDeath raises the parts of a dead dragon each tick, until the server removes it. */
    @ParameterizedTest
    @MethodSource("clients")
    void aFireballFliesThroughThePlaceADragonDiedIn(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.spawn(DRAGON, "minecraft:ender_dragon", LOW, Vec3d.ZERO, 0);
            setup.clientTick();
            assertNotNull(setup.dragon().part(2, false));
            setup.metadata(DRAGON, WatchableIndexUtil.LIVING_HEALTH, 0F);
            for (int tick = 0; tick < 20; tick++) setup.clientTick();
            setup.spawn(FIREBALL, "minecraft:fireball", new Vec3d(.5, 70, 0), new Vec3d(0, -1, 0), 0);
            for (double height : FREE) {
                setup.clientTick();
                assertEquals(height, setup.height(FIREBALL), 1.0E-6);
            }
        }
    }

    /** The client handles a packet between ticks, with its ping: until then its dragon stands where it stood. */
    @ParameterizedTest
    @MethodSource("clients")
    void aMoveTheClientHasNotAnsweredLeavesThePartsWhereTheyAre(ProtocolVersion version) throws Exception {
        try (var setup = new Setup(version)) {
            setup.spawn(DRAGON, "minecraft:ender_dragon", LOW, Vec3d.ZERO, 0);
            setup.spawn(FIREBALL, "minecraft:fireball", new Vec3d(.5, 70, 0), new Vec3d(0, -1, 0), 0);
            setup.clientTick();
            setup.clientTick();
            var pings = setup.sendSync(DRAGON, new Vec3d(.5, 80, .5), 0);
            setup.clientTick();
            assertEquals(67.05, setup.height(FIREBALL), 1.0E-6);
            for (int ping : pings) assertTrue(setup.player.addTransactionResponse(ping));
            for (int tick = 0; tick < 4; tick++) setup.clientTick();
            assertEquals(80, setup.dragon().part(2, false).minY, 1.0E-9);
        }
    }

    // The heights of a fireball launched down from 70 at 1 block a tick that meets nothing.
    private static final double[] FREE = {68.955, 67.86725, 66.7388875, 65.57194313};

    private static final class Setup implements AutoCloseable {
        final RecordConsumerServices services = new RecordConsumerServices();
        final RecordReceiveFixture fixture;
        final CultPlayer player;
        final AttackEntityVisibility check;

        Setup(ProtocolVersion version) throws Exception {
            fixture = RecordReceiveFixture.olderHost(version, false);
            services.useNetwork(fixture.manager);
            CultAPI.INSTANCE.getPlayerDataManager().addUser(fixture.user);
            fixture.user.bind(Mockito.mock(PlatformPlayer.class));
            player = fixture.user.getCultPlayer();
            JavaTickFixture.setField(
                    CultPlayer.class,
                    player,
                    "resolvedClientVersion",
                    ClientVersion.fromProtocolVersion(version.protocol()));
            player.checkManager.allChecks.values().forEach(check -> check.setEnabled(false));
            check = player.checkManager.getCheck(AttackEntityVisibility.class);
            check.setEnabled(true);
            player.gamemode = GameMode.SURVIVAL;
            player.registryState = new ClientComponentRegistries();
            var world = player.compensatedWorld;
            var dimension = player.getWorldRegistries().dimension("minecraft:overworld");
            world.setLastClientboundDimension("minecraft:overworld", dimension.dimension());
            world.setDimension("minecraft:overworld", dimension);
            for (int x = -1; x <= 1; x++) for (int z = -2; z <= 2; z++) world.ensureValidationChunkLoaded(x, z);
            fixture.registrar.register(routes -> new CheckManagerListener()
                    .registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW));
            place(.5, 64, -8);
        }

        PacketEntityEnderDragon dragon() {
            return (PacketEntityEnderDragon) player.compensatedEntities.getEntity(DRAGON);
        }

        double height(int id) {
            return player.compensatedEntities.getEntity(id).clientPhysicalPosition.y;
        }

        void spawn(int id, String type, Vec3d position, Vec3d velocity, float yaw) {
            var packet = new ClientboundAddEntity(id, type, position, yaw, 0, 0, new UUID(0, id), velocity);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ADD_ENTITY, packet, false);
            player.packetEntityReplication.onAddEntity(event, player, packet);
            acknowledge(event);
        }

        void motion(int id, Vec3d velocity) {
            var packet = new ClientboundEntityMotion(id, velocity);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_MOTION, packet, false);
            player.packetEntityReplication.onSetEntityMotion(event, player, packet);
            acknowledge(event);
        }

        void sync(int id, Vec3d position, float yaw) {
            for (int ping : sendSync(id, position, yaw)) assertTrue(player.addTransactionResponse(ping));
        }

        /** Sends a position; returns its pings, which the client has yet to answer. */
        List<Integer> sendSync(int id, Vec3d position, float yaw) {
            var packet = new ClientboundEntityPositionSync(id, new PositionPath.Linear(position), yaw, 0, false);
            var event = new PacketSendEvent<>(
                    fixture.user, ConnectionPhase.PLAY, ClientboundPackets.ENTITY_POSITION_SYNC, packet, false);
            player.packetEntityReplication.onEntityPositionSync(event, player, packet);
            event.tasksAfter().forEach(Runnable::run);
            return event.writesAfter().stream()
                    .filter(write -> write.packet() instanceof ClientboundPing)
                    .map(write -> ((ClientboundPing) write.packet()).id())
                    .toList();
        }

        void metadata(int id, int index, Object value) {
            player.compensatedEntities.updateEntityMetadata(
                    id, List.of(new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0))));
        }

        private void acknowledge(PacketSendEvent<?> event) {
            event.tasksAfter().forEach(Runnable::run);
            for (var write : event.writesAfter()) {
                if (write.packet() instanceof ClientboundPing ping)
                    assertTrue(player.addTransactionResponse(ping.id()));
            }
        }

        void place(double x, double y, double z) {
            player.x = x;
            player.y = y;
            player.z = z;
            player.boundingBox = GetBoundingBox.getCollisionBoxForPlayer(player, x, y, z);
        }

        void clientTick() {
            player.packetEntityReplication.onPlayerTickEnd(null);
            player.checkManager.getListener(ClientVisibilityProcessor.class).onPlayerTickEnd(null);
        }

        int hit(int id) {
            var packet = new ServerboundInteract(id, InteractAction.ATTACK, Hand.MAIN_HAND, Optional.empty(), false);
            player.checkManager.dispatchEarlyReceive(
                    new PacketReceiveEvent<>(fixture.user, ConnectionPhase.PLAY, ServerboundPackets.INTERACT, packet));
            return (int) check.violations;
        }

        @Override
        public void close() throws Exception {
            try {
                fixture.close();
            } finally {
                services.close();
            }
        }
    }
}
