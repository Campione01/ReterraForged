package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Bit flags per node. BASE and LAKE nodes have a fixed elevation; LAKE_OUTLET nodes erode only down to their floor. */
public final class NodeFlags {
    /** Ocean, other land, or the lattice border: a base-level outlet with no receiver. */
    public static final byte BASE = 1;
    public static final byte LAKE = 2;
    public static final byte LAKE_OUTLET = 4;
    /** Closed depression filled to its spill surface (alluvial flat). */
    public static final byte FILLED = 8;
    public static final byte FLOODPLAIN = 16;
    public static final byte CHANNEL = 32;
    /** Cut by a breach at conditioning. */
    public static final byte BREACHED = 64;
    /**
     * Not solved and never a receiver (OUTSIDE land, and land within the B-spline support of it); always set together with
     * BASE, with the working elevation at +MAX so no flow enters it.
     */
    public static final byte WALL = (byte) 0x80;

    public static final int FIXED = BASE | LAKE;

    private NodeFlags() {
    }

    public static boolean fixed(byte flags) {
        return (flags & FIXED) != 0;
    }
}
