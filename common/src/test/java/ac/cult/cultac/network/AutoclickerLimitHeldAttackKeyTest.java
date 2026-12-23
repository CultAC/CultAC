package ac.cult.cultac.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ac.cult.blocksim.data.BlockIds;
import ac.cult.blocksim.data.DataTables;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.autoclicker.AutoclickerLimit;
import ac.cult.cultac.network.event.PacketListenerPriority;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.PlayerAction;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import io.netty.buffer.ByteBuf;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * KeyboardHandler#keyPress clicks the attack mapping on every key-repeat event of a held keyboard key, and
 * Minecraft#handleKeybinds runs startAttack once per click, which sends an attack and a swing on an entity.
 * Each tick is written as its clicks in order, sends a move and takes a tick of time: a is an attack and its swing, s a
 * swing alone, u a use that swings, d the start of a dig and c its abort.
 */
class AutoclickerLimitHeldAttackKeyTest {
    private static final int TARGET = 1050500;
    private static final Vec3 STANDING = new Vec3(.5, JavaTickFixture.FLOOR_Y, .5);
    private static final BlockPos CROP = new BlockPos(0, JavaTickFixture.FLOOR_Y, 2);
    private static final BlockPos STONE = new BlockPos(0, JavaTickFixture.FLOOR_Y - 1, -2);
    private static final int TICKS = 3000;
    private static final ProtocolVersion[] VERSIONS = {
        ProtocolVersion.V1_21_11, ProtocolVersion.V26_2, ProtocolVersion.V26_3
    };

    @Test
    void aHeldAttackKeyIsNotAnAutoclicker() throws Exception {
        for (int period : new int[] {31, 33, 37}) assertNoAutoclicker(held(60, period, 500, TICKS * 50, 0));
    }

    /**
     * Minecraft#startAttack that hits nothing swings and starts missTime, which ignores the clicks of the next ticks. On a
     * block, the first click starts the dig, each one swings, and Minecraft#continueAttack swings once more a tick.
     */
    @Test
    void aHeldAttackKeyWhoseAimLeavesTheTargetIsNotAnAutoclicker() throws Exception {
        String[] clicks = held(60, 33, 500, TICKS * 50, 0);
        for (int miss : new int[] {200, 500, 900}) {
            clicks[miss] = "s";
            Arrays.fill(clicks, miss + 1, miss + 10, "");
        }
        int dig = 700;
        for (int tick = dig; tick < dig + 4; tick++) clicks[tick] = clicks[tick].replace('a', 's') + "s";
        clicks[dig] = "d" + clicks[dig];
        clicks[dig + 4] += "c";
        assertNoAutoclicker(clicks);
    }

    /** A click of the use button between two repeats, which Minecraft#handleKeybinds runs after the tick's attacks. */
    @Test
    void aHeldAttackKeyBesideAClickOfTheUseButtonIsNotAnAutoclicker() throws Exception {
        String[] clicks = steady(1.5);
        clicks[TICKS / 2] += "u";
        assertNoAutoclicker(clicks);
    }

    /** A frame that takes several ticks polls their repeats at once, and its first tick handles them all. */
    @Test
    void aHeldAttackKeyThroughASlowFrameIsNotAnAutoclicker() throws Exception {
        String[] clicks = steady(1.5);
        int tick = TICKS / 2;
        clicks[tick] += clicks[tick + 1] + clicks[tick + 2];
        clicks[tick + 1] = clicks[tick + 2] = "";
        assertNoAutoclicker(clicks);
    }

    @Test
    void attacksFasterThanAKeyRepeatsStillCount() throws Exception {
        assertCounts(steady(4));
    }

    /** Minecraft#handleKeybinds handles every attack click before the tick's use clicks. */
    @Test
    void attacksBehindAUseInTheirTickStillCount() throws Exception {
        String[] clicks = steady(1.5);
        for (int tick = 0; tick < clicks.length; tick++) {
            if (clicks[tick].equals("aa")) clicks[tick] = "ua";
        }
        assertCounts(clicks);
    }

    private static void assertCounts(String[] ticks) throws Exception {
        for (ProtocolVersion version : VERSIONS) {
            assertTrue(violations(version, ticks) > 0, version + " " + start(ticks));
        }
    }

    private static void assertNoAutoclicker(String[] ticks) throws Exception {
        for (ProtocolVersion version : VERSIONS) {
            assertEquals(0, violations(version, ticks), version + " " + start(ticks));
        }
    }

    private static String start(String[] ticks) {
        return String.join(",", Arrays.copyOf(ticks, 60));
    }

    private static String[] steady(double perTick) {
        String[] ticks = new String[TICKS];
        Arrays.setAll(ticks, tick -> "a".repeat((int) ((tick + 1) * perTick) - (int) (tick * perTick)));
        return ticks;
    }

    /**
     * The attacks in each tick of a key held for {@code hold} milliseconds and up for {@code up}, over and over.
     * Minecraft#run polls the keyboard, then runs the frame's ticks, whose first takes the waiting clicks.
     */
    private static String[] held(int framesPerSecond, int period, int delay, int hold, int up) {
        String[] ticks = new String[TICKS];
        double frame = 1000.0 / framesPerSecond;
        double now = 0, press = 0, click = 0;
        int waiting = 0;
        for (int tick = 0; tick < TICKS; now += frame) {
            while (click <= now) {
                waiting++;
                click += click == press ? delay : period;
                if (click >= press + hold) click = press += hold + up;
            }
            while (tick < TICKS && now >= (tick + 1) * 50.0) {
                ticks[tick++] = "a".repeat(waiting);
                waiting = 0;
            }
        }
        return ticks;
    }

    private static double violations(ProtocolVersion version, String[] ticks) throws Exception {
        try (var f = fixture(version)) {
            var check = f.player.checkManager.getCheck(AutoclickerLimit.class);
            long start = System.nanoTime(), shifted = 0;
            for (int tick = 0; tick < ticks.length && check.violations == 0; tick++) {
                long early = tick * 50L - shifted - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                if (early > 0) {
                    AutoclickerLimitStalledConnectionTest.shift(f.player, check, early);
                    shifted += early;
                }
                JavaTickFixture.setField(CultPlayer.class, f.player, "playerClockAtLeast", System.nanoTime());
                f.resetTimerBalances();
                for (char click : ticks[tick].toCharArray()) send(f, click);
                f.move(STANDING, true);
                f.fixture.forward(f.fixture.id(ServerboundPackets.CLIENT_TICK_END, "client_tick_end"));
            }
            return check.violations;
        }
    }

    private static void send(JavaTickFixture f, char click) {
        switch (click) {
            case 'a' -> {
                attack(f);
                swing(f);
            }
            case 's' -> swing(f);
            case 'u' -> {
                f.player
                        .getInventory()
                        .inventory
                        .getInventoryStorage()
                        .setItem(Inventory.HOTBAR_OFFSET, OfflineCultTestBootstrap.item("minecraft:bone_meal", 64));
                f.useItemOn(CROP, Direction.UP);
                swing(f);
            }
            case 'd' -> dig(f, PlayerAction.START_DESTROY_BLOCK);
            case 'c' -> dig(f, PlayerAction.ABORT_DESTROY_BLOCK);
            default -> throw new IllegalArgumentException("" + click);
        }
    }

    private static void attack(JavaTickFixture f) {
        boolean split = f.fixture.data.version().atLeast(ProtocolVersion.V26_1);
        ByteBuf frame = f.fixture.id(ServerboundPackets.INTERACT, split ? "attack" : "interact");
        Wire.writeVarInt(frame, TARGET);
        if (!split) {
            Wire.writeVarInt(frame, 1);
            frame.writeBoolean(false);
        }
        f.fixture.forward(frame);
    }

    private static void swing(JavaTickFixture f) {
        boolean punch = f.fixture.data.version().atLeast(ProtocolVersion.V26_3);
        ByteBuf frame = f.fixture.id(ServerboundPackets.SWING, punch ? "punch" : "swing");
        if (!punch) Wire.writeVarInt(frame, 0);
        f.fixture.forward(frame);
    }

    private static void dig(JavaTickFixture f, PlayerAction action) {
        ByteBuf frame = f.fixture.id(ServerboundPackets.PLAYER_ACTION, "player_action");
        Wire.writeVarInt(frame, action.wireId(f.fixture.data.version()));
        Wire.writeBlockPos(frame, STONE);
        frame.writeByte(Direction.UP.ordinal());
        Wire.writeVarInt(frame, action == PlayerAction.START_DESTROY_BLOCK ? 1 : 0);
        f.fixture.forward(frame);
    }

    private static JavaTickFixture fixture(ProtocolVersion version) throws Exception {
        OfflineCultTestBootstrap.installConfig();
        var f = JavaTickFixture.olderHost(version, ClientVersion.valueOf(version.name().replace("V", "V_")));
        f.player.nettyScheduler.removeScheduler();
        f.fixture.channel.runPendingTasks();
        f.fixture.registrar.register(routes -> {
            f.listener.registerForwardingEarlyReceivePackets(routes, PacketListenerPriority.LOW);
            routes.registerReceiveListener(PacketListenerPriority.LOW, f.listener);
        });
        var registry = DataTables.defaults().registry();
        f.player.compensatedWorld.updateBlock(CROP.offset(0, -1, 0), BlockIds.FARMLAND.defaultState());
        f.player.compensatedWorld.updateBlock(CROP, registry.block("minecraft:wheat").defaultState());
        f.place(STANDING, Vec3.ZERO);
        f.pongThrough(f.player.lastTransactionSent.get());
        return f;
    }
}
