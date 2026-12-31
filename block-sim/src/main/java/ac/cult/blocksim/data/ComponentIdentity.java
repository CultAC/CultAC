package ac.cult.blocksim.data;

import ac.cult.blocksim.data.nbt.NbtJson;
import ac.cult.blocksim.data.nbt.NbtValue;
import com.google.gson.JsonElement;
import java.util.HashSet;
import java.util.Set;

/** Semantic component values whose persistent list encoding has different equality. */
final class ComponentIdentity {
    static final String TOOLTIP_DISPLAY = "minecraft:tooltip_display";
    private ComponentIdentity() {}

    static Object tooltipDisplay(JsonElement value) {
        if (value == null) return null;
        var fields = value.getAsJsonObject();
        boolean hidden = fields.has("hide_tooltip") && NbtJson.booleanValue(fields.get("hide_tooltip"));
        var components = new HashSet<String>();
        if (fields.has("hidden_components")) fields.getAsJsonArray("hidden_components")
                .forEach(component -> components.add(HolderSets.identifier(component.getAsString())));
        return new TooltipDisplay(hidden, Set.copyOf(components));
    }

    static Object tooltipDisplay(NbtValue value) {
        if (value == null) return null;
        if (!(value instanceof NbtValue.Compound compound)) return tooltipDisplay(NbtJson.encode(value));
        var fields = compound.values();
        var hide = fields.get("hide_tooltip");
        boolean hidden;
        if (hide == null) hidden = false;
        else if (hide instanceof NbtValue.Numeric numeric) hidden = numeric.value().doubleValue() != 0.0;
        else return tooltipDisplay(NbtJson.encode(value));
        var hiddenList = fields.get("hidden_components");
        if (hiddenList == null) return new TooltipDisplay(hidden, Set.of());
        if (!(hiddenList instanceof NbtValue.Sequence sequence)) return tooltipDisplay(NbtJson.encode(value));
        var components = new HashSet<String>();
        for (var component : sequence.values()) {
            if (!(component instanceof NbtValue.Text text)) return tooltipDisplay(NbtJson.encode(value));
            components.add(HolderSets.identifier(text.value()));
        }
        return new TooltipDisplay(hidden, Set.copyOf(components));
    }
    private record TooltipDisplay(boolean hideTooltip, Set<String> hiddenComponents) {}
}
