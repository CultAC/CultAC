package ac.cult.cultac.network.codec;

import ac.cult.blocksim.data.MerchantPrices;
import ac.cult.blocksim.engine.SimItemStack;
import ac.cult.cultac.network.packet.InventoryPackets;
import ac.cult.cultac.network.packet.InventoryPackets.EquipmentEntry;
import ac.cult.cultac.protocol.*;
import ac.cult.cultac.protocol.value.EquipmentSlot;
import ac.cult.cultac.protocol.wire.Wire;
import ac.cult.cultac.utils.inventory.ClaimedItem;
import ac.cult.cultac.utils.inventory.InventoryClick;
import ac.cult.cultac.utils.inventory.ItemUtil;
import ac.cult.cultac.utils.inventory.inventory.WindowClickType;
import io.netty.buffer.ByteBuf;
import java.util.*;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/** Versioned inventory framing around the isolated item value readers. */
final class ModelInventoryValues {
    private final ModelItemValues values;
    private final ProtocolVersion version;
    private final IntPredicate sentEntity;

    ModelInventoryValues(WireValueDecoder decoder, ProtocolVersion version, WireValueDecoder.Registries registries) {
        this(decoder, version, registries, null, null, entityId -> false);
    }

    /**
     * Sent stacks reuse {@code cache} while {@code generation} names the same registry answers. {@code sentEntity}
     * tells an entity the server sent from the client's own player.
     */
    ModelInventoryValues(
            WireValueDecoder decoder,
            ProtocolVersion version,
            WireValueDecoder.Registries registries,
            ItemStackCache cache,
            Supplier<?> generation,
            IntPredicate sentEntity) {
        this.version = version;
        this.sentEntity = sentEntity;
        values = new ModelItemValues(decoder, version, registries, ItemUtil.modelItems(), cache, generation);
    }

    Object read(ByteBuf input, String name) {
        return switch (name) {
            case "minecraft:set_creative_mode_slot" ->
                new InventoryPackets.CreativeSlot(input.readShort(), values.item(input, true));
            case "minecraft:container_set_content" -> {
                int window = Wire.readVarInt(input), state = Wire.readVarInt(input);
                int count = Wire.readLength(input, input.readableBytes());
                var items = new ArrayList<SimItemStack>(count);
                for (int slot = 0; slot < count; slot++) items.add(values.sentItem(input));
                yield new InventoryPackets.Content(window, state, items, values.sentItem(input));
            }
            case "minecraft:container_set_slot" ->
                new InventoryPackets.Slot(
                        Wire.readVarInt(input), Wire.readVarInt(input), input.readShort(), values.sentItem(input));
            case "minecraft:set_player_inventory" ->
                new InventoryPackets.PlayerInventory(Wire.readVarInt(input), values.sentItem(input));
            case "minecraft:set_cursor_item" -> new InventoryPackets.Cursor(values.sentItem(input));
            case "minecraft:set_equipment" -> equipment(input);
            case "minecraft:container_click" -> click(input);
            case "minecraft:merchant_offers" -> offers(input);
            default -> throw new ProtocolResolutionException("No observed value reader for " + name);
        };
    }

    /** ClientboundSetCursorItemPacket: one optional item. */
    void writeCursor(ByteBuf output, InventoryPackets.Cursor packet) {
        values.write(output, packet.item());
    }

    /** ClientboundContainerSetSlotPacket: container/state VarInts, slot short, optional item. */
    void writeSlot(ByteBuf output, InventoryPackets.Slot packet) {
        Wire.writeVarInt(output, packet.windowId());
        Wire.writeVarInt(output, packet.stateId());
        output.writeShort(packet.slot());
        values.write(output, packet.item());
    }

    private InventoryPackets.Equipment equipment(ByteBuf input) {
        if (values.convertsLater()) return sentEquipment(input);
        int id = Wire.readVarInt(input), slot;
        var entries = new ArrayList<EquipmentEntry>();
        do {
            slot = input.readUnsignedByte();
            entries.add(new EquipmentEntry(EquipmentSlot.VALUES.get(slot & 127), values.sentItem(input)));
        } while ((slot & 128) != 0);
        return new InventoryPackets.Equipment(id, entries);
    }

    /**
     * As the eager read; the deferred task that consumes an entry decides whether its stack is ever read. Of a sent
     * entity's stacks only a saddle and body armour are read past their item, so every other one has no components.
     */
    @SuppressWarnings("unchecked")
    private InventoryPackets.Equipment sentEquipment(ByteBuf input) {
        int id = Wire.readVarInt(input), slot, count = 0;
        boolean sent = sentEntity.test(id);
        var slots = new EquipmentSlot[2];
        Supplier<SimItemStack>[] items = new Supplier[2];
        do {
            slot = input.readUnsignedByte();
            var equipment = EquipmentSlot.VALUES.get(slot & 127);
            if (count == slots.length) {
                slots = Arrays.copyOf(slots, count * 2);
                items = Arrays.copyOf(items, count * 2);
            }
            slots[count] = equipment;
            items[count++] = sent && equipment != EquipmentSlot.SADDLE && equipment != EquipmentSlot.BODY
                    ? values.sentItemOnly(input)
                    : values.sentLater(input);
        } while ((slot & 128) != 0);
        if (count != slots.length) slots = Arrays.copyOf(slots, count);
        return new InventoryPackets.Equipment(id, new InventoryPackets.SentEquipment(slots, items));
    }

    private InventoryClick click(ByteBuf input) {
        int window = Wire.readVarInt(input), state = Wire.readVarInt(input);
        int slot = input.readShort(), button = input.readByte(), mode = Wire.readVarInt(input);
        if (mode < 0 || mode >= WindowClickType.VALUES.length)
            throw new MalformedPacketException("Unknown click mode " + mode);
        int count = Wire.readLength(input, 128);
        var changed = new HashMap<Integer, SimItemStack>();
        var claims = new HashMap<Integer, ClaimedItem>();
        for (int index = 0; index < count; index++) {
            int changedSlot = input.readShort();
            ClaimedItem claim = clickItem(input);
            changed.put(changedSlot, claim.stack());
            claims.put(changedSlot, claim);
        }
        ClaimedItem carried = clickItem(input);
        return new InventoryClick(
                window, state, slot, button, WindowClickType.VALUES[mode], changed, carried.stack(), (index, stack) -> {
                    ClaimedItem claim = index == InventoryClick.CARRIED ? carried : claims.get(index);
                    return claim == null || claim.patchTypesMatch(stack);
                });
    }

    private ClaimedItem clickItem(ByteBuf input) {
        return version.atLeast(ProtocolVersion.V1_21_5)
                ? values.hashedItem(input)
                : ClaimedItem.untyped(values.item(input, false));
    }

    private InventoryPackets.Offers offers(ByteBuf input) {
        int window = Wire.readVarInt(input), count = Wire.readLength(input, input.readableBytes());
        var offers = new ArrayList<InventoryPackets.MerchantOffer>(count);
        for (int index = 0; index < count; index++) {
            var costA = values.itemCost(input, false);
            var result = values.item(input, false);
            var costB = values.itemCost(input, true);
            boolean exhausted = input.readBoolean();
            int uses = input.readInt(), maxUses = input.readInt();
            input.readInt(); // XP
            int special = input.readInt();
            float multiplier = input.readFloat();
            int demand = input.readInt();
            costA = costA.copyWithCount(
                    MerchantPrices.count(costA.getCount(), demand, multiplier, special, costA.getMaxStackSize()));
            offers.add(new InventoryPackets.MerchantOffer(costA, costB, result, exhausted || uses >= maxUses));
        }
        // Level, XP and UI/restock flags are not consumed by the anticheat.
        return new InventoryPackets.Offers(window, offers);
    }
}
