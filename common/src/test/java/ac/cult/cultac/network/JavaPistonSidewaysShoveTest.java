package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.describe;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.checks.impl.prediction.PredictionResult;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.utils.math.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * A piston at head height shoves a client sideways, also around ticks that send no movement. Entity#move with
 * MoverType.PISTON moves the position, clears Entity#onGround where nothing below ends it, zeroes the deltaMovement of
 * an axis it collides on and leaves the rest of deltaMovement alone.
 */
class JavaPistonSidewaysShoveTest {
    private static final double HALF = 0.6F / 2.0F;
    private static final double EPSILON = 1.0E-7;
    private static final double GROUND_FRICTION = 0.6F * 0.91F;
    private static final ServerboundPlayerInput NONE = keys(false, false, false, false);
    private static float yaw;

    private static ServerboundPlayerInput keys(boolean forward, boolean left, boolean right, boolean shift) {
        return new ServerboundPlayerInput(forward, false, left, right, false, shift, false);
    }

    /** The client: Entity, LivingEntity and LocalPlayer as far as these scenes use them. */
    private static final class Client {
        final JavaTickFixture f;
        final boolean sendsAfterPass;
        final List<double[]> boxes = new ArrayList<>();
        final StringBuilder log = new StringBuilder();
        double[] at;
        double[] v = {0, -0.08 * (double) 0.98F, 0};
        double[] sent;
        boolean ground = true;
        boolean wall;
        boolean sentGround = true;
        boolean sentWall;
        int bad;

        Client(JavaTickFixture f, ClientVersion version, Vec3 at) {
            this.f = f;
            this.sendsAfterPass = version.isNewerThanOrEquals(ClientVersion.V_26_3);
            this.at = new double[] {at.x, at.y, at.z};
            this.sent = this.at.clone();
        }

        double clip(double[] pos, int axis, double move) {
            double[] min = {pos[0] - HALF, pos[1], pos[2] - HALF};
            double[] max = {pos[0] + HALF, pos[1] + 1.5, pos[2] + HALF};
            for (double[] b : boxes) {
                boolean beside = true;
                for (int other = 0; other < 3; other++) {
                    if (other != axis && (max[other] <= b[other] + EPSILON || min[other] >= b[other + 3] - EPSILON))
                        beside = false;
                }
                if (!beside) continue;
                if (move > 0 && max[axis] <= b[axis] + EPSILON) move = Math.min(move, b[axis] - max[axis]);
                if (move < 0 && min[axis] >= b[axis + 3] - EPSILON) move = Math.max(move, b[axis + 3] - min[axis]);
            }
            return Math.abs(move) < EPSILON ? 0 : move;
        }

        /** Entity#move: y, then the longer horizontal axis, then the other. */
        void move(double[] by) {
            double[] pos = at.clone();
            double[] moved = new double[3];
            int[] order = Math.abs(by[0]) < Math.abs(by[2]) ? new int[] {1, 2, 0} : new int[] {1, 0, 2};
            for (int axis : order) {
                moved[axis] = by[axis] == 0 ? 0 : clip(pos, axis, by[axis]);
                pos[axis] += moved[axis];
            }
            at = pos;
            boolean x = Math.abs(by[0] - moved[0]) >= 1.0E-5F;
            boolean z = Math.abs(by[2] - moved[2]) >= 1.0E-5F;
            wall = x || z;
            boolean vertical = by[1] != moved[1];
            ground = vertical && by[1] < 0;
            if (x) v[0] = 0;
            if (z) v[2] = 0;
            if (vertical) v[1] = 0;
        }

        /** LivingEntity#aiStep's cutoff and LivingEntity#travelInAir. */
        void travel(ServerboundPlayerInput held) {
            if (v[0] * v[0] + v[2] * v[2] < 9.0E-6) v[0] = v[2] = 0;
            if (Math.abs(v[1]) < 0.003) v[1] = 0;
            Vec3 input = ClientMoveInput.of(f, held, held.shift() ? 0.3F : 1.0F, ground ? 0.1F : 0.02F, yaw);
            double friction = ground ? GROUND_FRICTION : 0.91F;
            v[0] += input.x;
            v[2] += input.z;
            move(v.clone());
            v[0] *= friction;
            v[2] *= friction;
            v[1] = (v[1] - 0.08) * (double) 0.98F;
        }

        /** LocalPlayer#sendPosition and the tick end. */
        void send(String name) {
            double dx = at[0] - sent[0];
            double dy = at[1] - sent[1];
            double dz = at[2] - sent[2];
            PredictionResult before = last();
            String kind = "silent";
            if (dx * dx + dy * dy + dz * dz > 2.0E-4 * 2.0E-4) {
                var packet = new ServerboundMovePlayer(at[0], at[1], at[2], yaw, 0, ground, wall, true, false);
                f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
                sent = at.clone();
                kind = "moved";
            } else if (ground != sentGround || wall != sentWall) {
                var packet = new ServerboundMovePlayer(0, 0, 0, yaw, 0, ground, wall, false, false);
                f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
                kind = "status";
            }
            sentGround = ground;
            sentWall = wall;
            f.tickEnd();
            PredictionResult result = last();
            boolean exact = result != before
                    && !result.isExempt()
                    && result.getFlags().isEmpty()
                    && result.getOffset() < 1.0E-9;
            if (!exact) bad++;
            log.append(name)
                    .append(' ')
                    .append(kind)
                    .append(result == before ? " unjudged" : "")
                    .append(' ')
                    .append(describe(result))
                    .append("; ");
        }

        PredictionResult last() {
            return f.player.checkManager.getSimulationProcessor().getLastPrediction();
        }

        ServerboundPlayerInput held = NONE;

        /** One client tick; {@code shove} is the piston pass that ends it, or null. */
        void tick(String name, ServerboundPlayerInput now, double[] shove) {
            if (!now.equals(held)) f.input(now);
            held = now;
            travel(now);
            if (!sendsAfterPass) send(name);
            if (shove != null) move(shove);
            if (sendsAfterPass) send(name);
        }
    }

    /** World coordinate of {@code along} on the piston's axis, measured from the block at the origin. */
    private static double world(int sign, double along) {
        return 0.5 + sign * (along - 0.5);
    }

    private static BlockPos cell(Direction d, int along, int y, int across) {
        boolean x = d.getModX() != 0;
        int a = (x ? d.getModX() : d.getModZ()) > 0 ? along : -along;
        return x ? new BlockPos(a, y, across) : new BlockPos(across, y, a);
    }

    private static double[] box(Direction d, double from, double to, double y0, double y1, double c0, double c1) {
        boolean x = d.getModX() != 0;
        int sign = x ? d.getModX() : d.getModZ();
        double a = Math.min(world(sign, from), world(sign, to));
        double b = Math.max(world(sign, from), world(sign, to));
        return x ? new double[] {a, y0, c0, b, y1, c1} : new double[] {c0, y0, a, c1, y1, b};
    }

    private static double[] push(Direction d, double by) {
        return new double[] {by * d.getModX(), 0, by * d.getModZ()};
    }

    private static Vec3 stand(Direction d, double along) {
        boolean x = d.getModX() != 0;
        double a = world(x ? d.getModX() : d.getModZ(), along);
        return x ? new Vec3(a, FLOOR_Y, 0.5) : new Vec3(0.5, FLOOR_Y, a);
    }

    private static final Direction[] SIDES = {Direction.SOUTH, Direction.NORTH, Direction.EAST, Direction.WEST};
    // Forward is south, left east and right west at yaw 0.
    private static final ServerboundPlayerInput[][] AFTER = {
        {NONE, NONE},
        {keys(true, false, false, false), keys(false, false, true, false)},
        {keys(true, false, false, false), keys(false, true, false, false)},
        {keys(false, true, false, false), keys(true, false, false, false)},
        {keys(false, false, true, false), NONE},
        {keys(true, false, false, true), keys(false, true, false, true)},
    };

    private static JavaTickFixture scene(ClientVersion version, Direction d, int base, int pushed) throws Exception {
        var f = new JavaTickFixture(ProtocolVersion.MODEL, version);
        f.player.xRot = yaw;
        f.player.compensatedWorld.updateBlock(cell(d, base, FLOOR_Y + 1, 0), piston(d));
        f.player.compensatedWorld.updateBlock(cell(d, base + 1, FLOOR_Y + 1, 0), pushed);
        return f;
    }

    private static int piston(Direction d) {
        var registry = DataTables.defaults().registry();
        return registry.with(
                registry.block("minecraft:piston").defaultState(),
                "facing",
                d.name().toLowerCase(Locale.ROOT));
    }

    private static void settle(JavaTickFixture f) {
        for (int tick = 0; tick < 3; tick++) f.player.compensatedWorld.removeInvalidPistonLikeStuff(0);
    }

    private static void removeFloor(JavaTickFixture f, Direction d, int from, int to) {
        for (int along = from; along <= to; along++) {
            for (int across = -2; across <= 2; across++)
                f.player.compensatedWorld.updateBlock(cell(d, along, FLOOR_Y - 1, across), 0);
        }
    }

    private static void run(String scene, ClientVersion version, Scene body) throws Exception {
        int bad = 0;
        StringBuilder out = new StringBuilder();
        for (Direction d : SIDES) {
            for (int k = 0; k < AFTER.length; k++) {
                for (int silent = 0; silent <= 2; silent++) {
                    Client c = body.play(d, AFTER[k], silent);
                    c.f.close();
                    if (c.bad > 0) {
                        bad++;
                        if (bad <= 6)
                            out.append("\n  ")
                                    .append(d)
                                    .append(" keys ")
                                    .append(k)
                                    .append(" silent ")
                                    .append(silent)
                                    .append(": ")
                                    .append(c.log);
                    }
                }
            }
        }
        assertEquals(0, bad, scene + ' ' + version + out);
    }

    private interface Scene {
        Client play(Direction d, ServerboundPlayerInput[] after, int silent) throws Exception;
    }

    private static final double OVERLAP = 0.07;
    private static final double EDGE = 1.0 + HALF - OVERLAP;

    /** Silent ticks, a shove off the edge the client stands on, then its fall. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aShoveOffAnEdgeAfterSilentTicks(ClientVersion version) throws Exception {
        run("edge", version, (d, after, silent) -> {
            var f = scene(version, d, -2, BlockIds.STONE.defaultState());
            removeFloor(f, d, 1, 5);
            settle(f);
            Client c = start(f, version, stand(d, EDGE), after[0].shift());
            c.boxes.add(box(d, -8, 1, FLOOR_Y - 1, FLOOR_Y, -8, 9));
            ServerboundPlayerInput idle = keys(false, false, false, after[0].shift());
            for (int i = 0; i < silent; i++) c.tick("idle", idle, null);
            JavaPistonSlimeLaunchTest.blockEvent(f, cell(d, -2, FLOOR_Y + 1, 0), 0, d.get3DDataValue(), piston(d));
            c.tick("first pass", idle, null);
            c.tick("second pass", idle, push(d, OVERLAP + 0.01));
            c.boxes.add(box(d, 0, 1, FLOOR_Y + 1, FLOOR_Y + 2, 0, 1));
            c.tick("falls", after[0], null);
            for (int i = 0; i < 4; i++) c.tick("steers", after[1], null);
            return c;
        });
    }

    /** The shove ends on the floor and is reported; silent ticks follow, then the floor goes. */
    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_1_21_11", "V_26_1", "V_26_2", "V_26_3"})
    void aReportedShoveBeforeSilentTicks(ClientVersion version) throws Exception {
        run("later", version, (d, after, silent) -> {
            var f = scene(version, d, -2, BlockIds.STONE.defaultState());
            settle(f);
            Client c = start(f, version, stand(d, EDGE), false);
            double[] floor = {-8, FLOOR_Y - 1, -8, 9, FLOOR_Y, 9};
            c.boxes.add(floor);
            JavaPistonSlimeLaunchTest.blockEvent(f, cell(d, -2, FLOOR_Y + 1, 0), 0, d.get3DDataValue(), piston(d));
            c.tick("first pass", NONE, null);
            c.tick("second pass", NONE, push(d, OVERLAP + 0.01));
            c.boxes.add(box(d, 0, 1, FLOOR_Y + 1, FLOOR_Y + 2, 0, 1));
            c.tick("reports", NONE, null);
            for (int i = 0; i < silent; i++) c.tick("idle", NONE, null);
            removeFloor(f, d, -4, 5);
            c.boxes.remove(floor);
            c.tick("falls", after[0].shift() ? NONE : after[0], null);
            for (int i = 0; i < 3; i++) c.tick("steers", after[1].shift() ? NONE : after[1], null);
            return c;
        });
    }

    static List<Arguments> looks() {
        List<Arguments> all = new ArrayList<>();
        for (ClientVersion version : new ClientVersion[] {
            ClientVersion.V_1_21_11, ClientVersion.V_26_1, ClientVersion.V_26_2, ClientVersion.V_26_3
        }) {
            for (float look : new float[] {20F, 35F, 67.5F, -70F, 160F}) all.add(Arguments.of(version, look));
        }
        return all;
    }

    /** The server's finished blocks arrive before the client reports the shove, and it holds a key at any angle to it. */
    @ParameterizedTest
    @MethodSource("looks")
    void aShoveWithAKeyAtAnAngle(ClientVersion version, float look) throws Exception {
        yaw = look;
        try {
            run("angle " + look, version, (d, after, silent) -> {
                var f = scene(version, d, -2, BlockIds.STONE.defaultState());
                removeFloor(f, d, 1, 5);
                settle(f);
                Client c = start(f, version, stand(d, EDGE), after[0].shift());
                c.boxes.add(box(d, -8, 1, FLOOR_Y - 1, FLOOR_Y, -8, 9));
                ServerboundPlayerInput idle = keys(false, false, false, after[0].shift());
                for (int i = 0; i < silent; i++) c.tick("idle", idle, null);
                JavaPistonSlimeLaunchTest.blockEvent(f, cell(d, -2, FLOOR_Y + 1, 0), 0, d.get3DDataValue(), piston(d));
                c.tick("first pass", idle, null);
                c.tick("second pass", idle, push(d, OVERLAP + 0.01));
                c.boxes.add(box(d, 0, 1, FLOOR_Y + 1, FLOOR_Y + 2, 0, 1));
                finish(f, d);
                c.tick("falls", after[0], null);
                for (int i = 0; i < 4; i++) c.tick("steers", after[1], null);
                return c;
            });
        } finally {
            yaw = 0;
        }
    }

    /** The blocks the piston at -2 leaves, as the server sends them. */
    private static void finish(JavaTickFixture f, Direction d) {
        var registry = DataTables.defaults().registry();
        f.player.compensatedWorld.updateBlock(cell(d, 0, FLOOR_Y + 1, 0), BlockIds.STONE.defaultState());
        f.player.compensatedWorld.updateBlock(
                cell(d, -1, FLOOR_Y + 1, 0),
                registry.with(
                        registry.block("minecraft:piston_head").defaultState(),
                        "facing",
                        d.name().toLowerCase(Locale.ROOT)));
    }

    private static Client start(JavaTickFixture f, ClientVersion version, Vec3 at, boolean shift) {
        f.place(at, new Vec3(0, -0.08 * (double) 0.98F, 0));
        f.player.onGround = f.player.lastOnGround = true;
        if (shift) f.input(keys(false, false, false, true));
        for (int i = 0; i < 3; i++) {
            PredictionResult still = f.tick(at, true);
            assertTrue(!still.isExempt() && still.getFlags().isEmpty(), "still " + describe(still));
        }
        Client c = new Client(f, version, at);
        c.held = keys(false, false, false, shift);
        return c;
    }
}
