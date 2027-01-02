package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The solver and both readers take their switches from the same landmass recipe. */
final class FallRules {
    private FallRules() {}

    static boolean enabled(ReadParameters read) {
        return read != null && read.waterfalls;
    }

    static boolean tall(ReadParameters read) {
        return enabled(read) && read.tallFalls;
    }
}
