package raccoonman.reterraforged.world.worldgen.hydrology.v2;

/** Pre-census estimate, in the same units as RegularDrainage. The real census and
 * every later growth still require their own admission before allocation. */
public record RegularMemoryProjection(long routing, long corridor, long validation) {
    public static RegularMemoryProjection estimate(int width, int height, int spacing, int workers,
            int land, int fringe, boolean belt) {
        int nodes = Math.multiplyExact(width, height);
        int capacity = Math.toIntExact(Math.min(nodes, (long) land + fringe));
        long routing = RegularGrid.payload(nodes, spacing, fringe)
            + RegularFlow.Storage.payload(nodes, capacity, width, height, nodes)
            + RegularGrid.masks(nodes, workers) + 12288;
        int donors = Math.min(land, (width - 2) * (height - 2));
        return new RegularMemoryProjection(routing, EpochPlanformCorridor.Workspace.bytes(capacity, belt ? 0 : nodes),
            ErosionSolver.validationIncrement(nodes, donors, true));
    }
}
