package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** When a dry column counts as a closed hollow, and which closures the formed surface added. */
final class SpillClosure {
    static final float CLOSED_DEPTH = 0.5f;

    private SpillClosure() {}

    static boolean fresh(byte oldType, float oldHeight, float oldSpill,
                         byte newType, float newHeight, float newSpill) {
        return newType == RegionalSpill.DRY && newSpill - newHeight > CLOSED_DEPTH
            && (oldType != RegionalSpill.DRY || oldSpill - oldHeight <= CLOSED_DEPTH);
    }

    /** An old dry hollow whose closure grew by more than the closure depth. */
    static boolean deepened(byte oldType, float oldHeight, float oldSpill,
                            byte newType, float newHeight, float newSpill) {
        return oldType == RegionalSpill.DRY && newType == RegionalSpill.DRY && oldSpill - oldHeight > CLOSED_DEPTH
            && (newSpill - newHeight) - (oldSpill - oldHeight) > CLOSED_DEPTH;
    }

    /** The height at which a column lies as deep below the new spill level as it lay below the old one. */
    static float kept(float oldHeight, float oldSpill, float newSpill) {
        return newSpill - (oldSpill - oldHeight);
    }
}
