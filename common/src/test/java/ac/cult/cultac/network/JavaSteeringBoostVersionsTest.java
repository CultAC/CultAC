package ac.cult.cultac.network;

import static ac.cult.cultac.network.JavaTickFixture.FLOOR_Y;
import static ac.cult.cultac.network.JavaTickFixture.assertVehicleExact;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import ac.cult.blocksim.entity.EntityTypeIds;
import ac.cult.cultac.network.event.PacketSendEvent;
import ac.cult.cultac.network.packet.EntityMetadata;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.protocol.ClientVersion;
import ac.cult.cultac.protocol.ConnectionPhase;
import ac.cult.cultac.protocol.PacketType;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.packet.serverbound.ServerboundPlayerInput;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.utils.data.packetentity.PacketEntityRideable;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.math.VanillaMath;
import ac.cult.cultac.utils.math.Vec3;
import ac.cult.cultac.utils.nmsutil.WatchableIndexUtil;
import java.nio.ByteBuffer;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * A boost time of zero synced to the pig a player steers. Through 26.3 ItemBasedSteering#onSynced starts a boost of
 * that length, which tickBoost ends two ticks later; from 26.4 the server writes the zero when its boost ends, and
 * onSynced stops the client's.
 */
class JavaSteeringBoostVersionsTest {
    private static final int PIG = 100;
    private static final Vec3 AT = new Vec3(0.5, FLOOR_Y, 0.5);
    private static final ServerboundPlayerInput NONE =
            new ServerboundPlayerInput(false, false, false, false, false, false, false);

    @ParameterizedTest
    @EnumSource(
            value = ClientVersion.class,
            names = {"V_26_3", "V_26_4"})
    void aSyncedZeroStopsTheBoostFromTwentySixFour(ClientVersion version) throws Exception {
        try (var f = new JavaTickFixture(ProtocolVersion.MODEL, version)) {
            f.place(AT, Vec3.ZERO);
            f.player.compensatedEntities.addEntity(PIG, EntityTypeIds.PIG, AT, 0, 0, 0);
            var pig = (PacketEntityRideable) f.player.compensatedEntities.getEntity(PIG);
            pig.onGround = true;
            equip(f, "minecraft:saddle");
            f.player
                    .getInventory()
                    .inventory
                    .setHeldItem(ItemUtil.modelItems().stack("minecraft:carrot_on_a_stick", 1));
            f.setPassengers(PIG, List.of(f.player.entityID));
            f.pongThrough(f.player.lastTransactionSent.get());
            int boostIndex = WatchableIndexUtil.forModel(f.player.user.getCultConnection())
                    .pigBoostTime();
            sync(f, boostIndex, 200);
            assertNotEquals(1.0F, boosted(version, 200, 1));
            sync(f, boostIndex, 0);
            f.input(NONE);

            // Pig#tickRidden's tickBoost runs before Pig#getRiddenSpeed reads boostFactor.
            float boost = version == ClientVersion.V_26_4 ? 1.0F : boosted(version, 0, 1);
            assertEquals(version == ClientVersion.V_26_4, boost == 1.0F);
            double move = (float) (0.25D * 0.225D * (double) boost) * (0.21600002F / (0.6F * 0.6F * 0.6F));
            var ridden = f.rideTick(AT.add(0, 0, move), false);
            assertEquals(boost, pig.boost.factor(version));
            assertVehicleExact(ridden, 0);
        }
    }

    /** ItemBasedSteering#boostFactor of a boost synced as {@code total} once tickBoost has run {@code ticks} times. */
    private static float boosted(ClientVersion version, int total, int ticks) {
        return 1.0F + 1.15F * VanillaMath.sin(version, (float) ticks / total * (float) Math.PI);
    }

    private static void sync(JavaTickFixture f, int index, int value) {
        f.player.compensatedEntities.updateEntityMetadata(
                PIG, List.of(new EntityMetadata.Entry(index, value, ByteBuffer.allocate(0))));
    }

    /** The server's set_equipment putting {@code item} in the pig's saddle slot. */
    @SuppressWarnings("unchecked")
    private static void equip(JavaTickFixture f, String item) {
        var packet = new InventoryPackets.Equipment(
                PIG,
                List.of(new InventoryPackets.EquipmentEntry(
                        EquipmentSlot.SADDLE, ItemUtil.modelItems().stack(item, 1))));
        var type = (PacketType<InventoryPackets.Equipment>) TestProtocolRuntime.catalog().stream()
                .filter(candidate -> candidate.recordClass() == InventoryPackets.Equipment.class)
                .findFirst()
                .orElseThrow();
        var event = new PacketSendEvent<>(f.fixture.user, ConnectionPhase.PLAY, type, packet, false);
        f.player.packetEntityReplication.onSetEquipment(event, f.player, packet);
        event.tasksAfter().forEach(Runnable::run);
        f.pongThrough(f.player.lastTransactionSent.get());
    }
}
