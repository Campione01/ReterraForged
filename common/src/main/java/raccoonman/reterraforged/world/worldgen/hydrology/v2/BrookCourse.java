package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** The banks of a brook under five blocks. Its bends are those of the stored line. */
final class BrookCourse {
    /** Share of the half width by which the deep line must leave the middle before one bank is the inner one. */
    private static final double INNER = 0.1;

    private BrookCourse() {}

    /** Whether this bank is the inner one, away from the deep line of the river table: low, with the fine soil that settles there. */
    static boolean low(RiverTable table, int stream, double row, boolean right) {
        int i = (int) row, j = Math.min(i + 1, table.start[stream + 1] - 1);
        double deep = RiverEdges.mix(table.deepAt[i], table.deepAt[j], row - i) * RiverTable.DEEP_AT_SHARE;
        return right ? deep < -INNER : deep > INNER;
    }
}
