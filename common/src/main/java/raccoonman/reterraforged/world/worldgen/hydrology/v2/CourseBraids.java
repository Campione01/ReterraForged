package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Spread one wet section across the gravel floor. RiverIslands divides it at the same level. */
final class CourseBraids {
    private CourseBraids() {}

    static boolean present(RiverKinds kinds) {
        if (kinds == null) return false;
        for (int i = 0; i < kinds.pieces(); i++) if (kinds.pieceType(i) == RiverTypes.BRAIDED) return true;
        return false;
    }

    static double width(RiverKinds kinds, double param, double base, double ordinary, double slope, double roll) {
        double strength = kinds.bandAt(param);
        if (strength <= 0 || kinds.gorgeAt(param) || base < RiverKinds.BAND_LEAST_WIDTH_BLOCKS || slope >= 0.025) return ordinary;
        double multiple = base < 24 ? 2 + 0.6 * roll : 2.4 + roll;
        double want = Math.min(WidthLaw.MAX_WIDTH_BLOCKS, multiple * base);
        return Math.min(WidthLaw.MAX_WIDTH_BLOCKS, ordinary + strength * Math.max(0, want - ordinary));
    }
}
