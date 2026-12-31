package ac.cult.cultac.protocol.codec.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.cult.cultac.protocol.MalformedPacketException;
import ac.cult.cultac.protocol.ProtocolContext;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.data.ProtocolData;
import ac.cult.cultac.protocol.packet.ClientboundPackets;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundEntityPositionSync;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundMoveEntity;
import ac.cult.cultac.protocol.value.EntityDelta;
import ac.cult.cultac.protocol.value.PositionPath;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The 26.4 additions to entity movement: ClientboundEntityPositionSyncPacket's yHeadRot between xRot and onGround,
 * PositionPath.Stepped's startImmediately after its steps, and VecDelta.Stepped's ahead of its steps.
 */
class SteppedPathWireTest {
    private static final List<PositionPath.Step> STEPS = List.of(
            new PositionPath.Step(new Vec3d(1, 64, -2), 1), new PositionPath.Step(new Vec3d(1.5, 64.25, -2), 3));
    private static final List<EntityDelta.Step> DELTAS = List.of(
            new EntityDelta.Step((short) 4096, (short) 0, (short) -1, 1),
            new EntityDelta.Step((short) 2, (short) -8192, (short) 3, 2));

    @Test
    void aLinearSyncCarriesItsHeadYawFrom264() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            Wire.writeVarInt(bytes, 77);
            Wire.writeVarInt(bytes, 0); // PositionPath.Type.LINEAR
            bytes.writeDouble(1).writeDouble(64).writeDouble(-2);
            bytes.writeFloat(90).writeFloat(-15).writeFloat(120).writeBoolean(true);
            assertEquals(
                    new ClientboundEntityPositionSync(
                            77, new PositionPath.Linear(new Vec3d(1, 64, -2)), 90, -15, 120, true, true),
                    sync(ProtocolVersion.V26_4, bytes));

            // The same sync on 26.3 has no head yaw.
            bytes.clear();
            Wire.writeVarInt(bytes, 77);
            Wire.writeVarInt(bytes, 0);
            bytes.writeDouble(1).writeDouble(64).writeDouble(-2);
            bytes.writeFloat(90).writeFloat(-15).writeBoolean(true);
            assertEquals(
                    new ClientboundEntityPositionSync(77, new PositionPath.Linear(new Vec3d(1, 64, -2)), 90, -15, true),
                    sync(ProtocolVersion.V26_3, bytes));
        } finally {
            bytes.release();
        }
    }

    @Test
    void aSteppedSyncCarriesItsStartFlagAfterItsStepsFrom264() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            for (boolean startImmediately : new boolean[] {true, false}) {
                bytes.clear();
                Wire.writeVarInt(bytes, 77);
                Wire.writeVarInt(bytes, 1); // PositionPath.Type.STEPPED
                steps(bytes);
                bytes.writeBoolean(startImmediately);
                bytes.writeFloat(90).writeFloat(-15).writeFloat(120).writeBoolean(false);
                assertEquals(
                        new ClientboundEntityPositionSync(
                                77, new PositionPath.Stepped(STEPS, startImmediately), 90, -15, 120, true, false),
                        sync(ProtocolVersion.V26_4, bytes));
            }

            bytes.clear();
            Wire.writeVarInt(bytes, 77);
            Wire.writeVarInt(bytes, 1);
            steps(bytes);
            bytes.writeFloat(90).writeFloat(-15).writeBoolean(false);
            var packet = sync(ProtocolVersion.V26_3, bytes);
            assertEquals(
                    new ClientboundEntityPositionSync(77, new PositionPath.Stepped(STEPS), 90, -15, false), packet);
            assertEquals(new PositionPath.Stepped(STEPS, false), packet.position());
        } finally {
            bytes.release();
        }
    }

    @Test
    void aSteppedMoveCarriesItsStartFlagAheadOfItsStepsFrom264() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            for (boolean startImmediately : new boolean[] {true, false}) {
                bytes.clear();
                Wire.writeVarInt(bytes, 9);
                Wire.writeVarInt(bytes, DELTAS.size() << 1 | 1); // Two steps, on ground.
                bytes.writeBoolean(startImmediately);
                deltas(bytes);
                bytes.writeByte(64).writeByte(-32);
                assertEquals(
                        new ClientboundMoveEntity(
                                9, new EntityDelta.Stepped(DELTAS, startImmediately), 90, -45, true, true, true),
                        move(ProtocolVersion.V26_4, 1, bytes));
            }

            bytes.clear();
            Wire.writeVarInt(bytes, 9);
            Wire.writeVarInt(bytes, DELTAS.size() << 1 | 1);
            deltas(bytes);
            bytes.writeByte(64).writeByte(-32);
            assertEquals(
                    new ClientboundMoveEntity(9, new EntityDelta.Stepped(DELTAS), 90, -45, true, true, true),
                    move(ProtocolVersion.V26_3, 1, bytes));

            // The step bound counts the bytes after the flag, as VecDelta#read does.
            bytes.clear();
            Wire.writeVarInt(bytes, 9);
            Wire.writeVarInt(bytes, 1 << 1);
            bytes.writeBoolean(true).writeZero(6);
            assertThrows(MalformedPacketException.class, () -> move(ProtocolVersion.V26_4, 0, bytes));
        } finally {
            bytes.release();
        }
    }

    @Test
    void aLinearMoveIsUnchangedOn264() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            Wire.writeVarInt(bytes, 9);
            Wire.writeVarInt(bytes, 1); // No steps, on ground.
            bytes.writeShort(5).writeShort(-6).writeShort(7);
            var expected = new ClientboundMoveEntity(
                    9, new EntityDelta.Linear((short) 5, (short) -6, (short) 7), 0, 0, true, true, false);
            assertEquals(expected, move(ProtocolVersion.V26_4, 0, bytes));
            assertEquals(expected, move(ProtocolVersion.V26_3, 0, bytes));
        } finally {
            bytes.release();
        }
    }

    private static void steps(ByteBuf bytes) {
        Wire.writeVarInt(bytes, STEPS.size());
        for (var step : STEPS) {
            Wire.writeVec3(bytes, step.position());
            Wire.writeVarInt(bytes, step.tickOffset());
        }
    }

    private static void deltas(ByteBuf bytes) {
        for (var step : DELTAS) {
            Wire.writeVarInt(bytes, step.ticks());
            bytes.writeShort(step.x()).writeShort(step.y()).writeShort(step.z());
        }
    }

    /** The whole payload must be read. */
    private static ClientboundEntityPositionSync sync(ProtocolVersion version, ByteBuf bytes) {
        ProtocolContext context = EntityListCodecEquivalenceTest.context(
                ClientboundPackets.ENTITY_POSITION_SYNC, ProtocolData.load(version), 0);
        ByteBuf input = bytes.duplicate();
        var packet = new EntityPositionSyncCodec().read(input, context);
        assertEquals(0, input.readableBytes());
        return packet;
    }

    private static ClientboundMoveEntity move(ProtocolVersion version, int variant, ByteBuf bytes) {
        ProtocolContext context = EntityListCodecEquivalenceTest.context(
                ClientboundPackets.MOVE_ENTITY, ProtocolData.load(version), variant);
        ByteBuf input = bytes.duplicate();
        var packet = new MoveEntityCodec().read(input, context);
        assertEquals(0, input.readableBytes());
        return packet;
    }
}
