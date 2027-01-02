package ac.cult.cultac.utils.latency;

import ac.cult.blocksim.data.Components;
import ac.cult.blocksim.data.nbt.NbtJson;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.BlockEntityData;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Only packet fields read by client action, signal or collision prediction. */
final class ClientBlockEntityFields {
    private record Fields(String type, NbtValue.Compound saved) {}

    /** Signs, whose fields are three flags, and each type's fields of an empty tag. */
    private static final Map<Fields, BlockEntityData> COMMON = new ConcurrentHashMap<>();

    private ClientBlockEntityFields() {}

    static BlockEntityData load(String type, NbtValue.Compound tag) {
        var fields = new Fields(type, savedFields(type, tag));
        var common = COMMON.get(fields);
        if (common != null) return common;
        return isSign(type) || tag.values().isEmpty()
                ? COMMON.computeIfAbsent(fields, ClientBlockEntityFields::data)
                : data(fields);
    }

    private static boolean isSign(String type) {
        return type.equals("minecraft:sign") || type.equals("minecraft:hanging_sign");
    }

    private static NbtValue.Compound savedFields(String type, NbtValue.Compound tag) {
        var saved = new HashMap<String, NbtValue>();
        switch (type) {
            case "minecraft:comparator" -> saveInteger(saved, tag, "OutputSignal");
            case "minecraft:potent_sulfur" -> saveInteger(saved, tag, "countdown");
            case "minecraft:command_block" -> saveInteger(saved, tag, "SuccessCount");
            case "minecraft:sculk_sensor", "minecraft:calibrated_sculk_sensor" ->
                saveInteger(saved, tag, "last_vibration_frequency");
            case "minecraft:lectern" ->
                saved.putAll(ClientBookFields.lectern(tag).values());
            case "minecraft:sign", "minecraft:hanging_sign" ->
                saved.putAll(ClientSignFields.load(tag).values());
            case "minecraft:test_block" ->
                saved.put("powered", new NbtValue.Numeric(NbtValue.Kind.BYTE, (byte)
                        (bool(tag.values().get("powered")) ? 1 : 0)));
            default -> saved.putAll(ClientContainerFields.load(type, tag).values());
        }
        return new NbtValue.Compound(saved);
    }

    private static BlockEntityData data(Fields loaded) {
        String type = loaded.type();
        var nbt = loaded.saved();
        var fields = NbtJson.encode(nbt).getAsJsonObject();
        if (isSign(type)) {
            for (String key : List.of("is_waxed", "front_has_commands", "back_has_commands"))
                fields.addProperty(key, bool(nbt.values().get(key)));
        }
        if (type.equals("minecraft:shulker_box")) {
            fields.addProperty("animation_status", "CLOSED");
            fields.addProperty("progress", 0.0F);
            fields.addProperty("progress_old", 0.0F);
        }
        return new BlockEntityData(type, new Components(fields.asMap()), nbt);
    }

    private static void saveInteger(Map<String, NbtValue> saved, NbtValue.Compound tag, String field) {
        saved.put(
                field,
                new NbtValue.Numeric(NbtValue.Kind.INT, integer(tag.values().get(field))));
    }

    /** TagValueInput uses NumericTag conversions, including floor for floating-point ints. */
    static int integer(NbtValue value) {
        if (!(value instanceof NbtValue.Numeric number)) return 0;
        if (number.kind() != NbtValue.Kind.FLOAT && number.kind() != NbtValue.Kind.DOUBLE)
            return number.value().intValue();
        return (int) Math.floor(number.value().doubleValue());
    }

    static boolean bool(NbtValue value) {
        return (byte) integer(value) != 0;
    }
}
