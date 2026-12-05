package ac.cult.blocksim.engine;

import ac.cult.blocksim.data.StateFacts;

/**
 * Fluid facts of one block state in the model version: one type per liquid, with {@code source} and {@code amount}.
 * Clients before 26.4 held a second, flowing type for every liquid that is not a source; {@link #legacyType()} names it.
 */
public record SimFluidState(String type, int amount, boolean falling, int legacyBlock, boolean source) {
    public static SimFluidState of(StateFacts facts) {
        return new SimFluidState(facts.fluid(), facts.fluidAmount(), facts.fallingFluid(), facts.fluidBlock(), facts.has(StateFacts.FLUID_SOURCE));
    }
    public boolean isEmpty() { return type.equals("minecraft:empty"); }
    public boolean is(String fluidType) { return type.equals(fluidType); }
    public boolean isSource() { return source; }
    public float ownHeight() { return isEmpty() ? 0.0F : amount / 9.0F; }
    public float height(SimFluidState above) { return isEmpty() ? 0.0F : isSame(above) ? 1.0F : ownHeight(); }
    public boolean isSourceOfType(String fluidType) { return is(fluidType) && isSource(); }
    /** Both states belong to one liquid. A flowing name of a client before 26.4 belongs to its source's liquid. */
    public boolean isSame(SimFluidState other) { return family(type).equals(family(other.type)); }
    private static String family(String type) {
        return switch (type) {
            case "minecraft:flowing_water" -> "minecraft:water";
            case "minecraft:flowing_lava" -> "minecraft:lava";
            default -> type;
        };
    }

    /** The fluid registry name a client before 26.4 holds for this state. */
    public String legacyType() {
        if (source) return type;
        return switch (type) {
            case "minecraft:water" -> "minecraft:flowing_water";
            case "minecraft:lava" -> "minecraft:flowing_lava";
            default -> type;
        };
    }

    /** The falling source a waterlogged WaterloggedTransparentBlock holds on a client before 26.4. */
    public SimFluidState fallingSource() {
        return falling || !source || isEmpty() ? this : new SimFluidState(type, amount, true, legacyBlock, true);
    }

    public int createLegacyBlock() { return legacyBlock; }
}
