package ac.cult.cultac.codec;

import ac.cult.shaded.vialib.api.minecraft.data.version.StructuredDataKeys26_3;
import ac.cult.shaded.vialib.api.type.Types;
import ac.cult.shaded.vialib.api.type.types.version.VersionedTypesHolder;

/**
 * The item components whose 26.4 wire format differs from 26.3, and the one 26.4 adds. {@code dispense_behavior} has
 * no network codec of its own, so it is sent as its persistent NBT.
 */
final class StructuredDataKeys26_4 extends StructuredDataKeys26_3 {
    StructuredDataKeys26_4(VersionedTypesHolder types) {
        super(types);
        add("consumable", Components26_4.CONSUMABLE);
        add("equippable", Components26_4.EQUIPPABLE);
        add("tooltip_display", Components26_4.TOOLTIP_DISPLAY);
        add("dispense_behavior", Types.TAG);
    }
}
