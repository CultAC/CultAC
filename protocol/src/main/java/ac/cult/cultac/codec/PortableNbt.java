package ac.cult.cultac.codec;

import ac.cult.cultac.protocol.WireValueDecoder.NbtFactory;
import ac.cult.shaded.vialib.nbt.tag.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Matches the existing unnamed-NBT read, including zero normalization and list unwrapping. */
final class PortableNbt {
    private PortableNbt() {}

    static <T> T read(Tag tag, NbtFactory<T> factory) {
        return read(tag, factory, 0);
    }

    private static <T> T read(Tag tag, NbtFactory<T> factory, int depth) {
        if (tag instanceof NumberTag number) {
            Number value = number.getValue();
            if (value instanceof Float && value.floatValue() == 0F) value = 0F;
            else if (value instanceof Double && value.doubleValue() == 0D) value = 0D;
            return factory.number(tag.getTagId(), value);
        }
        if (tag instanceof StringTag text) return factory.text(text.getValue());
        if (tag instanceof ByteArrayTag array) {
            byte[] raw = array.getValue();
            if (raw.length == 0) return factory.array(7, List.of());
            var values = new ArrayList<Long>(raw.length);
            for (byte value : raw) values.add((long) value);
            return factory.array(7, values);
        }
        if (tag instanceof IntArrayTag array) {
            int[] raw = array.getValue();
            if (raw.length == 0) return factory.array(11, List.of());
            var values = new ArrayList<Long>(raw.length);
            for (int value : raw) values.add((long) value);
            return factory.array(11, values);
        }
        if (tag instanceof LongArrayTag array) {
            long[] raw = array.getValue();
            if (raw.length == 0) return factory.array(12, List.of());
            var values = new ArrayList<Long>(raw.length);
            for (long value : raw) values.add(value);
            return factory.array(12, values);
        }
        if (depth >= 512) throw new IllegalArgumentException("NBT depth exceeds 512");
        if (tag instanceof CompoundTag compound) {
            int size = compound.size();
            if (size == 0) return factory.compound(Map.of());
            if (size == 1) {
                var only = compound.getValue().entrySet().iterator().next();
                return factory.compound(
                        Collections.singletonMap(only.getKey(), read(only.getValue(), factory, depth + 1)));
            }
            var values = new HashMap<String, T>();
            compound.getValue().forEach((key, value) -> values.put(key, read(value, factory, depth + 1)));
            return factory.compound(values);
        }
        if (tag instanceof ListTag<?> sequence) {
            if (sequence.isEmpty()) return factory.sequence(List.of());
            var values = new ArrayList<T>(sequence.size());
            for (Tag child : sequence) {
                // ListTag.TYPE.load unwraps one marker compound at the list boundary.
                if (child instanceof CompoundTag compound && compound.size() == 1 && compound.contains("")) {
                    if (depth + 1 >= 512) throw new IllegalArgumentException("NBT depth exceeds 512");
                    values.add(read(compound.get(""), factory, depth + 2));
                } else values.add(read(child, factory, depth + 1));
            }
            return factory.sequence(values);
        }
        throw new IllegalArgumentException("Invalid NBT tag type " + tag.getTagId());
    }
}
