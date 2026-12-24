package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection.RollbackBank;

/**
 * What the steps of a solve with the regular engine ask for, in bytes and before any terrain is sampled. The formulas are those of the
 * account that runs with the solve. The counts come from a mask of the land. What the terrain puts into the rows, the layers and the
 * network has an allowance instead of its largest size: a step that meets more counts it and asks before it allocates, so an
 * allowance that is too small ends in a wait or a refusal and never in a full heap.
 *
 * @param routing the graph while it routes, with its census and masks
 * @param routes the graph behind the last epoch, when only its routes are left
 * @param corridor the index of the corridors, inside the graph calls of an epoch
 * @param epochs the routing before the first epoch, and the largest epoch
 * @param waiting what waits behind the last epoch for the network and the pack, beside the input and {@link SolverColumns#SETTLED}
 * @param network the steps behind the last epoch
 * @param published what the survey of the publication meets, beside the input and {@link SolverColumns#PUBLISHED}
 */
public record RegularMemoryProjection(long routing, long routes, long corridor, EpochEnvelope epochs, long waiting,
                                      NetworkWorkspace network, long published) {
    /** Land nodes for each one that the network draws. Four recorded landmasses had 160 to 230. */
    private static final int NODES_PER_DRAWN = 64;

    /**
     * The land of a lattice.
     *
     * @param reach nodes that drain or take drainage
     * @param terminals those of them that only take it, beside the sea or foreign land
     * @param pages pages of {@link EpochEnvelope#PAGE_NODES} nodes, counted from the first node of the lattice, that hold such nodes
     * @param donors nodes that can have a row of material
     */
    public record Land(int reach, int terminals, int pages, int donors) {
        public Land {
            if (reach < 0 || terminals < 0 || terminals > reach || pages < 0 || donors < 0 || donors > reach) {
                throw new IllegalArgumentException("Invalid counts of land");
            }
        }
    }

    /** Census and masks belong to the grid. Each simultaneously pinned
     * routing arena owns its layout, optional ports and its own allowance. */
    public static long arenaBytes(int width, int height, int capacity, int ports, HeapRegions regions) {
        int nodes = Math.multiplyExact(width, height);
        if (width <= 0 || height <= 0 || capacity < 0 || ports < 0) throw new IllegalArgumentException("Invalid arena");
        return Math.addExact(RegularFlow.Storage.payload(nodes, capacity, width, height, nodes, regions), 8192L + 12L * ports);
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

    /**
     * @param controls as in {@link DriverLoan#expectedBytes}
     * @param saddlePages as in {@link EpochEnvelope#of}
     * @param belt false when every node of the lattice can have a corridor of its own
     * @param regions of the heap that the solve will run in
     */
    public static RegularMemoryProjection estimate(int width, int height, int spacing, int controls, int workers, Land land,
            int saddlePages, boolean belt, HeapRegions regions) {
        int nodes = Math.multiplyExact(width, height);
        long routing = RegularGrid.payloadBound(nodes, width, spacing, land.terminals, regions) + arenaBytes(width, height, land.reach, 0, regions)
            + RegularGrid.masks(nodes, workers, regions) + 4096;
        // The packed rock, a changed node kind, the marks of four kinds of fixed nodes, and the drivers.
        long own = 2 * regions.bytes(nodes) + 4 * RollbackBank.touchedBits(nodes)
            + DriverLoan.expectedBytes(width, height, spacing, controls, regions);
        var epochs = EpochEnvelope.expected(new EpochEnvelope.Counts(nodes, height, land.reach, land.pages, own, regions), land.donors,
            saddlePages);
        int filled = EpochEnvelope.filledPages(land.pages), lakes = EpochEnvelope.lakes(land.reach);
        // The columns that the steps lent to the flow go on to the pack, and the stack keeps its scratch.
        long waiting = epochs.epochs().live() - ErosionState.maximumLayers(nodes, land.pages) + ErosionState.layers(nodes, filled, filled)
            + EpochColumns.lentBytes(nodes, regions) + epochs.epochs().stack();
        return new RegularMemoryProjection(routing, routing - RegularFlow.Storage.facesPayload(nodes, land.reach, nodes, regions),
            EpochPlanformCorridor.Workspace.bytes(land.reach, belt ? 0 : nodes, regions), epochs, waiting,
            NetworkWorkspace.bound(width, height, lakes, Math.ceilDiv(land.reach, NODES_PER_DRAWN), regions),
            ErosionState.settledBytes(nodes, filled, lakes, regions) + NetworkWorkspace.raster(width, height));
    }
}
