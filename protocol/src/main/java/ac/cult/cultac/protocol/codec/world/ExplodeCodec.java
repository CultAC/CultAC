/*
 * Layout adapted from PacketEvents WrapperPlayServerExplosion,
 * revision 5da85d7ad888f69732e0726aad8dde8f0e0ef4c1.
 * Copyright (C) 2022 retrooper and contributors; GPL-3.0-or-later.
 * https://github.com/retrooper/packetevents
 */
package ac.cult.cultac.protocol.codec.world;

import ac.cult.cultac.protocol.ProtocolContext;
import ac.cult.cultac.protocol.ProtocolVersion;
import ac.cult.cultac.protocol.UnsupportedOnVersionException;
import ac.cult.cultac.protocol.WritablePacketCodec;
import ac.cult.cultac.protocol.data.ModelRegistryData;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundExplode;
import ac.cult.cultac.protocol.value.Vec3d;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;

public final class ExplodeCodec implements WritablePacketCodec<ClientboundExplode> {
    @Override
    public ClientboundExplode read(ByteBuf input, ProtocolContext context) {
        Vec3d center = Wire.readVec3(input);
        if (context.version().atLeast(ProtocolVersion.V1_21_9)) {
            input.readFloat(); // Radius, introduced in V1_21_9.
            input.readInt(); // Block count.
        }
        // 26.4 has no player knockback here: ServerExplosion sends it as add_entity_motion.
        if (context.version().atLeast(ProtocolVersion.V26_4)) return new ClientboundExplode(center, Vec3d.ZERO);
        Vec3d knockback = input.readBoolean() ? Wire.readVec3(input) : Vec3d.ZERO;
        return new ClientboundExplode(center, knockback);
    }

    /** Authored explosions carry vanilla TNT effects; nothing beyond knockback affects movement. */
    @Override
    public void write(ByteBuf output, ProtocolContext context, ClientboundExplode packet) {
        boolean blockEffects = context.version().atLeast(ProtocolVersion.V1_21_9);
        boolean optionalEffects = context.version().atLeast(ProtocolVersion.V26_4);
        boolean knockback = !packet.knockback().equals(Vec3d.ZERO);
        if (optionalEffects && knockback)
            throw new UnsupportedOnVersionException(
                    "explode carries no knockback on " + context.version() + "; add_entity_motion does");
        Wire.writeVec3(output, packet.center());
        if (blockEffects) output.writeFloat(4).writeInt(0);
        if (!optionalEffects) {
            output.writeBoolean(knockback);
            if (knockback) Wire.writeVec3(output, packet.knockback());
        }
        if (optionalEffects) output.writeBoolean(true); // The particle is present.
        // ParticleTypes.STREAM_CODEC: minecraft:explosion is a simple particle without options.
        Wire.writeVarInt(
                output,
                ModelRegistryData.load(context.version())
                        .registry("minecraft:particle_type")
                        .id("minecraft:explosion"));
        if (optionalEffects) output.writeBoolean(true); // The sound is present.
        // SoundEvent.STREAM_CODEC holder: 0 selects a direct sound, then an absent fixed range.
        Wire.writeVarInt(output, 0);
        Wire.writeString(output, "minecraft:entity.generic.explode", 32767);
        output.writeBoolean(false);
        if (blockEffects) Wire.writeVarInt(output, 0); // Empty block particle WeightedList.
        // playSound exists on 26.3 alone; 26.4 leaves the sound absent instead.
        if (context.version().atLeast(ProtocolVersion.V26_3) && !optionalEffects) output.writeBoolean(true);
    }

    // The unconsumed suffix remains in the original forwarded packet.
    @Override
    public boolean readsEntirePayload() {
        return false;
    }
}
