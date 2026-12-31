package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static ac.cult.cultac.network.JavaTickFixture.exact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.checks.impl.prediction.checks.psuedo.VehicleOffset;
import ac.cult.cultac.events.packets.listeners.PacketPlayerWindow;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.event.PacketReceiveEvent;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.platform.api.world.PlatformWorld;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundAddEntity;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMountScreenOpen;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundPlayerPosition;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundSetPlayerTeam;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Relative;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.data.packetentity.PacketEntity;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import ac.cult.cultac.utils.math.Vec3;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

/**
 * The push a riderless horse's LivingEntity#pushEntities takes from the local player, which its delta keeps until a
 * saddled travel moves the horse by it: from a walk-in before a saddle, an ejection's dismount spot, and a vehicle's
 * seat.
 */
class HorsePushedBeforeSaddleTest {
    private static final int HORSE = 1236;
    private static final int MINECART = 1237;
    private static final Vec3 HORSE_AT = new Vec3(0.5, FLOOR_Y, 3.5);
    /** The rider's walk toward the horse, one client tick each; the last is the tick it sends the interact. */
    private static final double[] WALK = {
        0.59800000336766,
        0.749508014789164,
        0.9302314020015,
        1.126906386248464,
        1.33229094348796,
        1.54243092813375,
        1.755167376444945,
        1.96932149408213,
        2.184249659261205,
        2.399600454447246,
        2.615182005643895,
        2.78385716662468,
        2.93164120655519,
        3.07263651731491,
        3.21493344702238,
        3.36393177056002,
        3.42684115072536
    };
    /** Passive riding ticks between the mount and the click. */
    private static final int RIDDEN_TICKS = 10;
    /** The capture's first MoveVehicle after the click. */
    private static final Vec3 FIRST_TRAVEL = new Vec3(0.5, FLOOR_Y, 3.6656049194146);

    private static final int HOTBAR_0 = 2 + 27;
    private static final int WINDOW = 10;

    /** Clients whose saddle is the one the mount screen's click puts in EquipmentSlot.SADDLE. */
    enum Client {
        V_1_21_11(ClientVersion.V_1_21_11),
        V_26_1(ClientVersion.V_26_1),
        V_26_2(ClientVersion.V_26_2),
        V_26_3(ClientVersion.V_26_3),
        V_26_4(ClientVersion.V_26_4),
        V_26_4_1(ClientVersion.V_26_4_1);

        final ClientVersion version;

        Client(ClientVersion version) {
            this.version = version;
        }
    }

    /** Every client version the engine tracks: PlatformConnection#disconnectOutdatedClient drops older ones. */
    enum Tracked {
        V_1_21_2(ClientVersion.V_1_21_2),
        V_1_21_4(ClientVersion.V_1_21_4),
        V_1_21_5(ClientVersion.V_1_21_5),
        V_1_21_6(ClientVersion.V_1_21_6),
        V_1_21_7(ClientVersion.V_1_21_7),
        V_1_21_9(ClientVersion.V_1_21_9),
        V_1_21_11(ClientVersion.V_1_21_11),
        V_26_1(ClientVersion.V_26_1),
        V_26_2(ClientVersion.V_26_2),
        V_26_3(ClientVersion.V_26_3),
        V_26_4(ClientVersion.V_26_4),
        V_26_4_1(ClientVersion.V_26_4_1);

        final ClientVersion version;

        Tracked(ClientVersion version) {
            this.version = version;
        }
    }

    @ParameterizedTest
    @EnumSource(Client.class)
    void thePushedDeltaCarriesIntoTheFirstSaddledTravel(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true)) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL, false);
            assertTrue(exact(first), describe(first));
            assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations);
        }
    }

    /** The horse has no rider until the client handles the set_passengers, so the ticks before that still push it. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void pushesBeforeTheClientHandlesTheMountCarryToo(Client client) throws Exception {
        try (var f = pushedAndMounted(client.version, true, null, 3)) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL, false);
            assertTrue(exact(first), describe(first));
            assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations);
        }
    }

    /**
     * pushEntities, Entity#push, AbstractHorse#isPushable and the riderless decay read the same from 1.21.2 through
     * 26.4.1, so the walk-in leaves every tracked client's horse the delta a 1.21.11 client's holds.
     */
    @ParameterizedTest
    @EnumSource(Tracked.class)
    void theWalkInPushesTheHorseAlikeOnEveryTrackedClient(Tracked client) throws Exception {
        Vec3 reference;
        try (var f = pushedAndMounted(ClientVersion.V_1_21_11, true, null)) {
            reference = f.player.compensatedEntities.getEntity(HORSE).deltaMovement;
        }
        assertTrue(reference.horizontalDistanceSqr() > 0.0, reference::toString);
        try (var f = pushedAndMounted(client.version, true, null)) {
            assertEquals(reference, f.player.compensatedEntities.getEntity(HORSE).deltaMovement);
        }
    }

    /** With no push, the client's horse holds no delta, so a drift on the saddled tick has no vanilla source. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aDriftWithoutAPushFlags(Client client) throws Exception {
        try (var f = pushedAndMounted(client, false)) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL, false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /** The pushes bound the drift: farther than they carry flags. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aDriftBeyondThePushesFlags(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true)) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL.add(0, 0, 0.05), false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /** Without a team the pushes reach the horse, so a horse left at rest on the saddled tick flags. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aPushedHorseLeftAtRestFlags(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true)) {
            saddle(f);
            PredictionResult first = f.rideTick(HORSE_AT, false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /** A rider on a team whose collision rule is never stays out of the horse's pushable entities. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aNeverTeamLeavesTheHorseAtRest(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true, "never")) {
            saddle(f);
            PredictionResult first = f.rideTick(HORSE_AT, false);
            assertTrue(exact(first), describe(first));
            assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations);
        }
    }

    /** A never team keeps the push from the horse, so the pushed drift has no vanilla source. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void aDriftThroughANeverTeamFlags(Client client) throws Exception {
        try (var f = pushedAndMounted(client, true, "never")) {
            saddle(f);
            PredictionResult first = f.rideTick(FIRST_TRAVEL, false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /**
     * An untamed horse throwing its rider, as the server sends it in one bundle: the set_passengers that empties it, a
     * player_position to the seat the rider held, then one to the dismount spot beside the horse. The client takes
     * both before it ticks and echoes each, so the horse's first riderless pushEntities finds the rider at the
     * dismount spot. Positions and pushes come from two 1.21.11 captures shifted onto the fixture's floor; in each the
     * rider's next move is the mirror of the push, which Entity#push gives both entities.
     */
    enum Ejection {
        THROWN_SOUTHWEST(
                new Vec3(0.89073350694445, FLOOR_Y, 1.21025933159723),
                new Vec3(0.862630208333336, FLOOR_Y + 0.84375002384186, 0.7301432291667),
                new Vec3(-0.09174366414063, FLOOR_Y, 1.5362238142883),
                new Vec3(0.04955999395594145, 0.0, -0.016442924342128767)),
        THROWN_WEST(
                new Vec3(0.9934895833333, FLOOR_Y, 0.9924587673612),
                new Vec3(1.001708984375, FLOOR_Y + 0.84375002384186, 0.771240234375),
                new Vec3(0.00328123224364, FLOOR_Y, 1.0582804338577),
                new Vec3(0.049754607339426014, 0.0, -0.0033073152406322345));

        final Vec3 horse;
        final Vec3 seat;
        final Vec3 spot;
        final Vec3 push;

        Ejection(Vec3 horse, Vec3 seat, Vec3 spot, Vec3 push) {
            this.horse = horse;
            this.seat = seat;
            this.spot = spot;
            this.push = push;
        }
    }

    @ParameterizedTest
    @EnumSource(Ejection.class)
    void anEjectedRiderPushesTheHorseFromTheDismountSpot(Ejection ejection) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.place(ejection.spot, Vec3.ZERO);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            send(
                    f,
                    ClientboundPackets.ADD_ENTITY,
                    new ClientboundAddEntity(
                            HORSE,
                            "minecraft:horse",
                            new Vec3d(ejection.horse.x, ejection.horse.y, ejection.horse.z),
                            0,
                            0,
                            0));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.setPassengers(HORSE, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            for (int tick = 0; tick < 2; tick++) f.rideTick();

            f.setPassengers(HORSE, List.of());
            int seat = playerPosition(f, 1, ejection.seat, Set.of());
            int spot = playerPosition(
                    f,
                    2,
                    ejection.spot,
                    Set.of(
                            Relative.Y_ROT,
                            Relative.X_ROT,
                            Relative.DELTA_X,
                            Relative.DELTA_Y,
                            Relative.DELTA_Z,
                            Relative.ROTATE_DELTA));
            f.pongThrough(seat - 1);
            f.acceptTeleport(1);
            f.move(ejection.seat, false);
            f.pongThrough(spot - 1);
            f.acceptTeleport(2);
            f.move(ejection.spot, false);
            f.pongThrough(spot);
            f.move(ejection.spot, false);
            f.tickEnd();

            PacketEntity horse = f.player.compensatedEntities.getEntity(HORSE);
            assertEquals(ejection.push.x, horse.deltaMovement.x, 1.0E-12, horse.deltaMovement::toString);
            assertEquals(ejection.push.z, horse.deltaMovement.z, 1.0E-12, horse.deltaMovement::toString);
        }
    }

    /**
     * A local player seated in a minecart beside a riderless horse. Entity#push skips only a pair sharing a root
     * vehicle, so each tick the horse's pushEntities takes the push from the seat, which Entity#positionRider puts at
     * the minecart's x and z, after aiStep has scaled the delta it holds by 0.98.
     */
    @Test
    void aSeatedPlayerPushesARiderlessHorse() throws Exception {
        Vec3 cart = new Vec3(0.5, FLOOR_Y, 0.5);
        Vec3 horseAt = new Vec3(1.3, FLOOR_Y, 0.9);
        try (var f = new JavaTickFixture(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11)) {
            Mockito.when(f.fixture.user.getPlayer().getWorld()).thenReturn(Mockito.mock(PlatformWorld.class));
            f.place(cart, Vec3.ZERO);
            f.player.xRot = 0.0F;
            f.player.yRot = 0.0F;
            send(
                    f,
                    ClientboundPackets.ADD_ENTITY,
                    new ClientboundAddEntity(MINECART, "minecraft:minecart", new Vec3d(cart.x, cart.y, cart.z), 0, 0, 0));
            send(
                    f,
                    ClientboundPackets.ADD_ENTITY,
                    new ClientboundAddEntity(HORSE, "minecraft:horse", new Vec3d(horseAt.x, horseAt.y, horseAt.z), 0, 0, 0));
            f.pongThrough(f.player.lastTransactionSent.get());
            f.setPassengers(MINECART, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());

            Vec3 push = push(cart, horseAt);
            Vec3 expected = Vec3.ZERO;
            for (int tick = 0; tick < 3; tick++) {
                f.rideTick();
                expected = expected.scale(0.98).add(push);
            }
            PacketEntity horse = f.player.compensatedEntities.getEntity(HORSE);
            assertEquals(expected.x, horse.deltaMovement.x, 1.0E-12, horse.deltaMovement::toString);
            assertEquals(expected.z, horse.deltaMovement.z, 1.0E-12, horse.deltaMovement::toString);
        }
    }

    /**
     * A player standing in a riderless horse's box is pushed 0.0487 back, onto a wall 0.0485 behind it, and stands
     * there out of the box. LocalPlayer#sendPosition then sends its look or its ground alone, so the last position it
     * reported a move from stays inside the box while the player does not.
     */
    enum Standing {
        LOOK_ONLY,
        STATUS_ONLY;

        void tick(JavaTickFixture f, int tick) {
            if (this == STATUS_ONLY) {
                f.statusTick(true, true);
                return;
            }
            var look = new ServerboundMovePlayer(0, 0, 0, 5.0F * (tick + 1), 0.0F, true, true, false, true);
            f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, look), f.player, look);
            f.tickEnd();
        }
    }

    private static final Vec3 IN_CONTACT = new Vec3(0.5, FLOOR_Y, 1.3485);
    private static final Vec3 AT_WALL = new Vec3(0.5, FLOOR_Y, 1.0 + 0.6F / 2.0F);
    private static final Vec3 WALL_HORSE = new Vec3(0.5, FLOOR_Y, IN_CONTACT.z + 0.95);
    private static final int STANDING_TICKS = 10;

    @ParameterizedTest
    @CsvSource({"LOOK_ONLY,true", "STATUS_ONLY,true", "LOOK_ONLY,false", "STATUS_ONLY,false"})
    void aPlayerStandingClearOfTheHorseDoesNotPushIt(Standing standing, boolean horseFirst) throws Exception {
        try (var f = pushedOntoTheWall(standing, horseFirst)) {
            Vec3 kept = push(IN_CONTACT, WALL_HORSE).scale(Math.pow(0.98, STANDING_TICKS));
            Vec3 delta = f.player.compensatedEntities.getEntity(HORSE).deltaMovement;
            assertEquals(kept.x, delta.x, 1.0E-12, delta::toString);
            assertEquals(kept.z, delta.z, 1.0E-12, delta::toString);
        }
    }

    /** The one push is what the horse travels by once saddled, whichever of the two ticks first. */
    @ParameterizedTest
    @CsvSource({"LOOK_ONLY,true", "STATUS_ONLY,true", "LOOK_ONLY,false", "STATUS_ONLY,false"})
    void aHorsePushedOnceBeforeThePlayerStandsTravelsByThatPush(Standing standing, boolean horseFirst)
            throws Exception {
        try (var f = pushedOntoTheWall(standing, horseFirst)) {
            mountAndSaddle(f);
            Vec3 kept = push(IN_CONTACT, WALL_HORSE).scale(Math.pow(0.98, STANDING_TICKS + RIDDEN_TICKS));
            PredictionResult first = f.rideTick(WALL_HORSE.add(kept.x, 0, kept.z), false);
            assertTrue(exact(first), describe(first));
            assertEquals(0, f.player.checkManager.getCheck(VehicleOffset.class).violations);
        }
    }

    /** The horse kept that push, so one left at rest on the saddled tick flags. */
    @ParameterizedTest
    @CsvSource({"LOOK_ONLY,true", "STATUS_ONLY,true", "LOOK_ONLY,false", "STATUS_ONLY,false"})
    void aHorsePushedOnceLeftAtRestFlags(Standing standing, boolean horseFirst) throws Exception {
        try (var f = pushedOntoTheWall(standing, horseFirst)) {
            mountAndSaddle(f);
            PredictionResult first = f.rideTick(WALL_HORSE, false);
            assertTrue(first.hasFlag(VehicleOffset.class), describe(first));
        }
    }

    /**
     * Player#tick assigns noPhysics from isSpectator, so on the tick after the game mode leaves spectator a horse
     * ticking before the player still finds it set and Entity#push returns. One ticking after it pushes.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aHorseTickingFirstSkipsAPlayerLeavingSpectator(boolean horseFirst) throws Exception {
        try (var f = besideTheWall(horseFirst)) {
            f.player.gamemode = GameMode.SPECTATOR;
            f.statusTick(true, false);
            PacketEntity horse = f.player.compensatedEntities.getEntity(HORSE);
            assertEquals(Vec3.ZERO, horse.deltaMovement);
            f.player.gamemode = GameMode.SURVIVAL;
            f.statusTick(true, false);
            assertEquals(!horseFirst, horse.deltaMovement.horizontalDistanceSqr() > 0.0, horse.deltaMovement::toString);
        }
    }

    /** The push, the wall and the ticks that report no position; the horse then holds one push. */
    private static JavaTickFixture pushedOntoTheWall(Standing standing, boolean horseFirst) throws Exception {
        var f = besideTheWall(horseFirst);
        // The horse pushes a player that ticks after it into this tick's travel, else into the next one's.
        if (!horseFirst) f.statusTick(true, false);
        PredictionResult moved = f.tick(AT_WALL, true);
        assertTrue(moved.getFlags().isEmpty(), describe(moved));
        int standingTicks = horseFirst ? STANDING_TICKS : STANDING_TICKS - 1;
        for (int tick = 0; tick < standingTicks; tick++) standing.tick(f, tick);
        return f;
    }

    private static JavaTickFixture besideTheWall(boolean horseFirst) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, ClientVersion.V_1_21_11);
        f.player.setExperimentalChecks(true);
        var check = f.player.checkManager.getCheck(VehicleOffset.class);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        for (int y = FLOOR_Y; y < FLOOR_Y + 2; y++)
            f.player.compensatedWorld.updateBlock(new BlockPos(0, y, 0), BlockIds.STONE.defaultState());
        f.place(IN_CONTACT, Vec3.ZERO);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        f.addEntity(HORSE, "minecraft:horse", WALL_HORSE);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.player.compensatedEntities.updateEntityMetadata(
                HORSE, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        f.pongThrough(f.player.lastTransactionSent.get());
        // A respawn that keeps the level appends the new LocalPlayer after the entities already in it.
        if (horseFirst) f.player.compensatedEntities.appendSelfToClientTickOrder();
        return f;
    }

    private static void mountAndSaddle(JavaTickFixture f) {
        f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        for (int tick = 0; tick < RIDDEN_TICKS; tick++) f.rideTick();
        saddle(f);
    }

    /** Entity#push(Entity)'s impulse on the entity at {@code to} from one at {@code from}. */
    private static Vec3 push(Vec3 from, Vec3 to) {
        double x = to.x - from.x;
        double z = to.z - from.z;
        double max = Math.sqrt(Math.max(Math.abs(x), Math.abs(z)));
        double scale = Math.min(1.0, 1.0 / max);
        return new Vec3(x / max * scale * 0.05F, 0.0, z / max * scale * 0.05F);
    }

    /**
     * The walk, the interact tick that releases the forward key, then the set_passengers and the passive ticks. Without
     * {@code push} the rider walks the same path two blocks to the side of the horse.
     */
    private static JavaTickFixture pushedAndMounted(Client client, boolean push) throws Exception {
        return pushedAndMounted(client, push, null);
    }

    /** As {@link #pushedAndMounted(Client, boolean)}, with the rider alone on a team of {@code collisionRule}. */
    private static JavaTickFixture pushedAndMounted(Client client, boolean push, @Nullable String collisionRule)
            throws Exception {
        return pushedAndMounted(client.version, push, collisionRule);
    }

    private static JavaTickFixture pushedAndMounted(
            ClientVersion version, boolean push, @Nullable String collisionRule) throws Exception {
        return pushedAndMounted(version, push, collisionRule, 0);
    }

    /** As above, with the set_passengers sent {@code inFlight} ticks before its proof. */
    private static JavaTickFixture pushedAndMounted(
            ClientVersion version, boolean push, @Nullable String collisionRule, int inFlight) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        if (collisionRule != null) {
            f.player.compensatedEntities.teamCollision.apply(
                    new ClientboundSetPlayerTeam("rider", 0, collisionRule, List.of(f.player.getName())));
        }
        f.player.setExperimentalChecks(true);
        var check = f.player.checkManager.getCheck(VehicleOffset.class);
        check.setEnabled(true);
        check.reload();
        check.violations = 0;
        double x = push ? HORSE_AT.x : HORSE_AT.x + 2.0;
        f.place(new Vec3(x, FLOOR_Y, 0.5), Vec3.ZERO);
        f.player.xRot = 0.0F;
        f.player.yRot = 0.0F;
        send(
                f,
                ClientboundPackets.ADD_ENTITY,
                new ClientboundAddEntity(
                        HORSE, "minecraft:horse", new Vec3d(HORSE_AT.x, HORSE_AT.y, HORSE_AT.z), 0, 0, 0));
        f.pongThrough(f.player.lastTransactionSent.get());
        // AbstractHorse's DATA_ID_FLAGS with FLAG_TAME.
        f.player.compensatedEntities.updateEntityMetadata(
                HORSE, List.of(new EntityMetadata.Entry(18, (byte) 0x02, ByteBuffer.allocate(0))));
        f.pongThrough(f.player.lastTransactionSent.get());

        f.input(new ServerboundPlayerInput(true, false, false, false, false, false, false));
        for (int i = 0; i < WALK.length; i++) {
            if (inFlight > 0 && i == WALK.length - inFlight) f.setPassengers(HORSE, List.of(f.player.entityID));
            if (i == WALK.length - 1) {
                f.input(new ServerboundPlayerInput(false, false, false, false, false, false, false));
            }
            f.tick(new Vec3(x, FLOOR_Y, WALK[i]), true);
        }
        if (inFlight == 0) f.setPassengers(HORSE, List.of(f.player.entityID));
        f.pongThrough(f.player.lastTransactionSent.get());
        assertTrue(f.player.compensatedEntities.getSelf().inVehicle());
        for (int tick = 0; tick < RIDDEN_TICKS; tick++) f.rideTick();
        return f;
    }

    /** The mount screen with a saddle in the first hotbar slot, shift-clicked into the empty saddle slot. */
    private static void saddle(JavaTickFixture f) {
        var open = new ClientboundMountScreenOpen(WINDOW, 0, HORSE);
        var openEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.MOUNT_SCREEN_OPEN, open, false);
        new PacketPlayerWindow().onMountScreenOpen(openEvent, f.player, open);
        f.player.getInventory().onMountScreenOpen(openEvent, f.player, open);
        openEvent.tasksAfter().forEach(Runnable::run);
        var items = new ArrayList<SimItemStack>();
        for (int slot = 0; slot < 2 + 36; slot++) items.add(SimItemStack.EMPTY);
        items.set(HOTBAR_0, saddleItem());
        var content = new InventoryPackets.Content(WINDOW, 1, items, SimItemStack.EMPTY);
        var contentEvent = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, type(InventoryPackets.Content.class), content, false);
        f.player.getInventory().onContainerSetContent(contentEvent, f.player, content);
        contentEvent.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());

        var click = new InventoryClick(
                WINDOW,
                1,
                HOTBAR_0,
                0,
                WindowClickType.QUICK_MOVE,
                Map.of(0, saddleItem(), HOTBAR_0, SimItemStack.EMPTY),
                SimItemStack.EMPTY);
        var event = new PacketReceiveEvent<>(f.fixture.user, ConnectionPhase.PLAY, type(InventoryClick.class), click);
        f.player.getInventory().onContainerClick(event, f.player, click);
        assertFalse(event.isCancelled());
        f.player.getInventory().onClickForwarded(click);
    }

    /** A player_position the client takes once it answers the ping before the returned one. */
    private static int playerPosition(JavaTickFixture f, int id, Vec3 to, Set<Relative> relatives) {
        var teleport =
                new ClientboundPlayerPosition(id, new Vec3d(to.x, to.y, to.z), new Vec3d(0, 0, 0), 0, 0, relatives);
        var event = new PacketSendEvent<>(
                f.fixture.user, ConnectionPhase.PLAY, ClientboundPackets.PLAYER_POSITION, teleport, false);
        new PacketServerTeleport().onPlayerPosition(event, f.player, teleport);
        event.getTasksAfterSend().forEach(Runnable::run);
        return f.player.lastTransactionSent.get();
    }

    private static SimItemStack saddleItem() {
        return ItemUtil.modelItems().stack("minecraft:saddle", 1);
    }

    @SuppressWarnings("unchecked")
    private static <T> PacketType<T> type(Class<T> record) {
        return (PacketType<T>) TestProtocolRuntime.catalog().stream()
                .filter(type -> type.recordClass() == record)
                .findFirst()
                .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static <T> void send(JavaTickFixture f, PacketType<T> type, T packet) {
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        f.player.packetEntityReplication.onAddEntity(
                (PacketSendEvent<ClientboundAddEntity>) (PacketSendEvent<?>) event,
                f.player,
                (ClientboundAddEntity) packet);
        event.tasksAfter().forEach(Runnable::run);
    }
}
