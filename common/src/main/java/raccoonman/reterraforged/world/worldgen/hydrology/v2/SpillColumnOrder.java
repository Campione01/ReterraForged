package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Order shared by the scalar spill frontier and the equal-escape witness pass. */
final class SpillColumnOrder {
    private SpillColumnOrder() {}

    /** Signed long order is signed Z, then signed X. Only the low word needs a sign flip. */
    static long key(int worldX, int worldZ) {
        return (long) worldZ << 32 | Integer.toUnsignedLong(worldX ^ Integer.MIN_VALUE);
    }

    /** Queue sentinels may be infinite. Comparing the two zeros never rewrites either height. */
    static int compareHeight(float a, float b) {
        if (Float.isNaN(a) || Float.isNaN(b)) throw new IllegalArgumentException("NaN spill height");
        return a == b ? 0 : a < b ? -1 : 1;
    }
}
