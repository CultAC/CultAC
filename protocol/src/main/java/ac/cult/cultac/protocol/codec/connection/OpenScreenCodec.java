/*
 * 26.3 layout adapted from PacketEvents WrapperPlayServerOpenWindow,
 * revision 5da85d7ad888f69732e0726aad8dde8f0e0ef4c1.
 * Copyright (C) 2022 retrooper and contributors; GPL-3.0-or-later.
 * https://github.com/retrooper/packetevents
 */
package ac.cult.cultac.protocol.codec.connection;

import ac.cult.cultac.protocol.ProtocolContext;
import ac.cult.cultac.protocol.ProtocolResolutionException;
import ac.cult.cultac.protocol.WritablePacketCodec;
import ac.cult.cultac.protocol.packet.clientbound.ClientboundOpenScreen;
import ac.cult.cultac.protocol.wire.Wire;
import io.netty.buffer.ByteBuf;

public final class OpenScreenCodec implements WritablePacketCodec<ClientboundOpenScreen> {
    @Override
    public ClientboundOpenScreen read(ByteBuf input, ProtocolContext context) {
        return new ClientboundOpenScreen(
                Wire.readVarInt(input),
                context.data().registry("minecraft:menu").name(Wire.readVarInt(input)));
    }

    /** An authored screen has an empty title: the component's network NBT is one empty StringTag. */
    @Override
    public void write(ByteBuf output, ProtocolContext context, ClientboundOpenScreen packet) {
        int menu = context.data().registry("minecraft:menu").id(packet.menuType());
        if (menu < 0) throw new ProtocolResolutionException("Unknown wire menu " + packet.menuType());
        Wire.writeVarInt(output, packet.containerId());
        Wire.writeVarInt(output, menu);
        output.writeByte(8);
        output.writeShort(0);
    }

    // The title is unused; forwarding retains its original bytes without parsing a component.
    @Override
    public boolean readsEntirePayload() {
        return false;
    }
}
