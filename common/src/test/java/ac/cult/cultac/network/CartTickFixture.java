package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;

import ac.cult.blocksim.data.nbt.NbtJson;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.bedrock.replay.offline.OfflineCultTestBootstrap;
import ac.cult.cultac.checks.impl.movement.timer.AbstractTimerCheck;
import ac.cult.cultac.checks.impl.movement.timer.TimerCheck;
import ac.cult.cultac.events.packets.listeners.CheckManagerListener;
import ac.cult.cultac.events.packets.listeners.PacketServerTeleport;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.network.protocol.teleport.RelativeFlag;
import ac.cult.cultac.player.CultPlayer;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProjectedPackets;
import ac.cult.cultac.protocol.ProtocolRuntime;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.ServerboundPackets;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundAcceptTeleportation;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundMovePlayer;
import ac.cult.cultac.protocol.value.BlockPos;
import ac.cult.cultac.protocol.value.Direction;
import ac.cult.cultac.protocol.value.GameMode;
import ac.cult.cultac.protocol.value.Hand;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.utils.inventory.Inventory;
import ac.cult.cultac.utils.math.Vec3;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * A client standing on a stone floor with a rail in hotbar slot 0, TNT minecarts in slot 1 and a charged crossbow in
 * slot 2, slot 0 selected. It sends slot changes, block uses, crossbow uses and looks in the order a test gives.
 */
final class CartTickFixture implements AutoCloseable {
    static final String RAIL = "minecraft:rail";
    static final String CART = "minecraft:tnt_minecart";
    static final String CROSSBOW = "minecraft:crossbow";
    static final int RAIL_SLOT = 0;
    static final int CART_SLOT = 1;
    static final int CROSSBOW_SLOT = 2;
    /** The floor block the rail goes on; the cart goes on the rail above it. */
    static final BlockPos FLOOR = new BlockPos(0, FLOOR_Y - 1, 2);
    static final BlockPos ON_RAIL = new BlockPos(0, FLOOR_Y, 2);
    private static final Vec3 STAND = new Vec3(0.5, FLOOR_Y, 0.5);

    final JavaTickFixture f;
    private float yaw, pitch;
    private int teleports;

    /** A 1.21.11 client. */
    CartTickFixture() throws Exception {
        this(JavaTickFixture.olderHost(ProtocolVersion.V1_21_11, ClientVersion.V_1_21_11));
    }

    CartTickFixture(JavaTickFixture f) throws Exception {
        this.f = f;
        f.player.setExperimentalChecks(true);
        put(RAIL_SLOT, item(RAIL));
        put(CART_SLOT, item(CART));
        put(CROSSBOW_SLOT, chargedCrossbow());
        f.place(STAND, Vec3.ZERO);
        f.pongThrough(f.player.lastTransactionSent.get());
        f.tickEnd();
    }

    static SimItemStack item(String key) {
        return OfflineCultTestBootstrap.item(key, 64);
    }

    static SimItemStack chargedCrossbow() {
        SimItemStack crossbow = OfflineCultTestBootstrap.item(CROSSBOW, 1);
        NbtValue arrows = new NbtValue.Sequence(List.of(NbtValue.Compound.of(Map.of(
                "id", new NbtValue.Text("minecraft:arrow"), "count", new NbtValue.Numeric(NbtValue.Kind.INT, 1)))));
        crossbow.components(
                crossbow.components().with("minecraft:charged_projectiles", NbtJson.encode(arrows), arrows));
        return crossbow;
    }

    void put(int hotbarSlot, SimItemStack stack) {
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.HOTBAR_OFFSET + hotbarSlot, stack);
    }

    void holdOffHand(SimItemStack stack) {
        f.player.getInventory().inventory.getInventoryStorage().setItem(Inventory.SLOT_OFFHAND, stack);
    }

    void select(int hotbarSlot) {
        f.selectHotbarSlot(hotbarSlot);
    }

    /** The main hand's use_item_on of the top of the floor block. */
    void useOnFloor() {
        useOn(Hand.MAIN_HAND, FLOOR, Direction.UP);
    }

    /** The main hand's use_item_on of the top of the rail on the floor block. */
    void useOnRail() {
        useOn(Hand.MAIN_HAND, ON_RAIL, Direction.UP);
    }

    void useOn(Hand hand, BlockPos position, Direction face) {
        f.useItemOn(hand, position, face);
    }

    /** A use_item with the look the client last sent. */
    void useItem(Hand hand) {
        f.useItem(hand, yaw, pitch);
    }

    /** The tick's movement, turned to {@code yaw}/{@code pitch}. */
    void look(float yaw, float pitch) {
        this.yaw = yaw;
        this.pitch = pitch;
        var packet = new ServerboundMovePlayer(STAND.x, STAND.y, STAND.z, yaw, pitch, true, false, true, true);
        f.listener.onMovePlayer(f.event(ServerboundPackets.MOVE_PLAYER, packet), f.player, packet);
    }

    void tickEnd() {
        f.tickEnd();
    }

    /** {@code ticks} client ticks with no use. */
    void idle(int ticks) {
        for (int i = 0; i < ticks; i++) tickEnd();
    }

    /**
     * The client's tick end, which the timer rejects: TimerCheck, held, finds the client's clock a second ahead of the
     * wall clock. The balance is put back afterwards, so later tick ends are judged as before.
     */
    void rejectedTickEnd() throws Exception {
        TimerCheck timer = f.player.checkManager.getCheck(TimerCheck.class);
        timer.setEnabled(true);
        Field balanceField = AbstractTimerCheck.class.getDeclaredField("timerBalanceRealTime");
        balanceField.setAccessible(true);
        long balance = balanceField.getLong(timer);
        balanceField.setLong(timer, System.nanoTime() + 60_000_000_000L);
        var event = f.event(ServerboundPackets.CLIENT_TICK_END, ServerboundPackets.CLIENT_TICK_END.opaqueValue());
        CheckManagerListener.processClientTickEndReceive(event, f.player);
        balanceField.setLong(timer, balance);
        if (!event.isCancelled()) throw new IllegalStateException("the timer accepted the tick end");
    }

    /** ClientTickEndTimeout's synthetic tick end, a minute after the last tick end with none from the client. */
    void watchdogTickEnd() {
        f.player.nettyScheduler.removeScheduler();
        f.player.clientTickEndTimeout.onTickEnd(0);
        int ticks = f.player.packetStateData.acceptedClientTick;
        f.player.clientTickEndTimeout.poll(TimeUnit.MINUTES.toNanos(1));
        if (f.player.packetStateData.acceptedClientTick != ticks + 1) {
            throw new IllegalStateException("the watchdog closed no tick");
        }
    }

    /** A teleport to where the player stands, answered in the current client tick through both of its listeners. */
    void teleport() {
        int id = 1000 + ++teleports;
        int transaction = f.player.sendTrailingTransaction();
        f.player.getSetbackTeleportUtil()
                .javaTeleports()
                .addSentTeleport(STAND, Vec3.ZERO, transaction, new RelativeFlag(0), false, id, 0, 0, 0, 0);
        f.pongThrough(transaction);
        var packet = new ServerboundAcceptTeleportation(id, new Vec3d(STAND.x, STAND.y, STAND.z), 0, 0);
        var event = f.event(ServerboundPackets.ACCEPT_TELEPORTATION, packet);
        new PacketServerTeleport().onAcceptTeleportation(event, f.player, packet);
        f.listener.onAcceptTeleportation(event, f.player, packet);
    }

    /** A LOGIN the client handles: a new LocalPlayer in a new level, whose floor is laid again. */
    void login() {
        f.pongThrough(ItemUseTestSupport.login(f.player, GameMode.SURVIVAL));
        JavaTickFixture.floor(f.player);
    }

    /** A connection whose wire, as a host older than 1.21.2 has it, carries no ServerboundClientTickEnd. */
    void hostWithoutTickEnds() throws Exception {
        CultConnection connection = f.player.user.getCultConnection();
        ProtocolRuntime observed = connection.packets().observed();
        List<PacketType<?>> catalog = new ArrayList<>(observed.catalog());
        catalog.remove(ServerboundPackets.CLIENT_TICK_END);
        ProjectedPackets packets = new ProjectedPackets(
                ProtocolRuntime.create(observed.data(), catalog), connection.dispatcher().runtime(), () -> null);
        JavaTickFixture.setField(CultConnection.class, connection, "packets", packets);
    }

    void version(ClientVersion version) throws Exception {
        JavaTickFixture.setField(CultPlayer.class, f.player, "resolvedClientVersion", version);
    }

    @Override
    public void close() throws Exception {
        f.close();
    }
}
