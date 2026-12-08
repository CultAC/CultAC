package ac.cult.blocksim.entity;

import ac.cult.blocksim.data.Components;
import ac.cult.blocksim.data.nbt.NbtValue;
import ac.cult.blocksim.engine.BlockSimClientVersion;
import com.google.gson.JsonElement;
import java.util.HashMap;
import java.util.Map;

final class ComponentInput {
    final Components components;
    final Map<String, NbtValue> fields;
    final Map<String, JsonElement> internalFields = new HashMap<>();
    final BlockSimClientVersion version;
    ComponentInput(Components components, NbtValue.Compound saved, BlockSimClientVersion version) {
        this.components = components; this.fields = new HashMap<>(saved.values()); this.version = version;
    }
    JsonElement get(String key) { return components.get(key); }
    NbtValue nbt(String key) { return components.encodedNbt(key); }
}
