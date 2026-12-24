package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Pre-census estimate, in the same units as RegularDrainage. The real census and
 * every later growth still require their own admission before allocation. */
public record RegularMemoryProjection(long routing, long corridor, long validation) {
    /** Census and masks belong to the grid. Each simultaneously pinned
     * routing arena owns its layout, optional ports and its own allowance. */
    public static long arenaBytes(int width, int height, int capacity, int ports) {
        int nodes = Math.multiplyExact(width, height);
        if (width <= 0 || height <= 0 || capacity < 0 || ports < 0) throw new IllegalArgumentException("Invalid arena");
        return Math.addExact(RegularFlow.Storage.payload(nodes, capacity, width, height, nodes), 8192L + 12L * ports);
    }

    /** Candidates for a future split after the last routing and extraction.
     * This subset of Storage is not a credit until all references retire. */
    public static long packingScratch(int width, int height, int capacity) {
        int nodes = Math.multiplyExact(width, height);
        if (width <= 0 || height <= 0 || capacity < 0) throw new IllegalArgumentException("Invalid layout");
        long roots = (long) Math.ceilDiv(width, 2) * Math.ceilDiv(height, 2)
            + (long) Math.ceilDiv(width, 4) * Math.ceilDiv(height, 4);
        return 4L * nodes + 4L * capacity + 8L * height + 4L * roots;
    }

    public static RegularMemoryProjection estimate(int width, int height, int spacing, int workers,
            int land, int fringe, boolean belt) {
        int nodes = Math.multiplyExact(width, height);
        int capacity = Math.toIntExact(Math.min(nodes, (long) land + fringe));
        long routing = RegularGrid.payloadBound(nodes, width, spacing, fringe)
            + arenaBytes(width, height, capacity, 0)
            + RegularGrid.masks(nodes, workers) + 4096;
        int donors = Math.min(land, (width - 2) * (height - 2));
        return new RegularMemoryProjection(routing, EpochPlanformCorridor.Workspace.bytes(capacity, belt ? 0 : nodes),
            ErosionSolver.validationIncrement(nodes, donors, true));
    }
}
