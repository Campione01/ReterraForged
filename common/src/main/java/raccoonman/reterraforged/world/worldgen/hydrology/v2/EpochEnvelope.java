package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveMemoryProjection.RollbackBank;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionSolver.ProposalBudget;

/**
 * The most heap that the fixed epochs of one solve can take, known before the first one. It has the terms of the budget of a single
 * epoch, each at its largest over all epochs. The routing before the first epoch has no budget of its own and is granted by this. An
 * epoch asks for what it counts itself, which is less. All figures are bytes beside the input, {@link SolverColumns#SETTLED} and the
 * graph.
 *
 * @param bootstrap the routing before the first epoch, which has no bank
 * @param epochs any epoch, from its proposal to its commit
 */
public record EpochEnvelope(ProposalBudget bootstrap, ProposalBudget epochs) {
    // How many lakes there are, how many of their nodes have a bed of their own and how many nodes a step relaxes or planes follows
    // the terrain and has no useful bound by land alone. These shares of the land are allowances for small terms: the proposal of an
    // epoch counts all of them exactly and asks for more if it has to.
    private static final int NODES_PER_LAKE = 64, NODES_PER_OWN_BED = 16, NODES_PER_SLOT = 8;
    // The same for what the terrain puts into the rows and layers of one epoch, where a forecast needs more than the largest that
    // they can be. Four recorded landmasses had a row for 26 to 28 of 100 donors and 1 to 17 of 100 pages of a layer in use.
    private static final int DONORS_PER_ROW = 2, PAGES_PER_FILLED = 4;
    /** Nodes of one page of a sparse layer. */
    public static final int PAGE_NODES = SparseWords.PAGE;
    /** Bytes that a relaxed or planed node leaves in the lists of its step: four sums of a slope, and two drops of a floor. */
    private static final int SLOT_BYTES = 4 * Double.BYTES + 2 * Float.BYTES;
    /** Bytes for the lists that begin with a fixed length or have an entry for a lake. */
    static final long SHORT_LISTS = 1L << 20;

    /**
     * What decides the figures.
     *
     * @param nodes of the lattice
     * @param height its rows
     * @param reach land nodes and the fixed ones beside them, at most
     * @param landPages pages of 32 nodes, counted from the first node of the lattice, that hold land, at most
     * @param ownBytes heap bytes that this solve holds through the epochs and another may not: what its caller keeps with the packed
     *        rock, and copies of columns that others borrow
     * @param regions of the heap
     */
    public record Counts(int nodes, int height, int reach, int landPages, long ownBytes, HeapRegions regions) {
        /** When nothing is known but the number of nodes: land everywhere, and own copies of everything that can be lent. */
        public static Counts of(int nodes) {
            return new Counts(nodes, nodes, nodes, Math.ceilDiv(nodes, SparseWords.PAGE), 16L * nodes, HeapRegions.NONE);
        }
    }

    /** Slots of the arrays of the lakes, by the allowance for their number. */
    static int lakes(int reach) { return Math.toIntExact(RollbackBank.capacity(reach / NODES_PER_LAKE, 8)); }

    /** How many of the pages with land a layer has in use, by the allowance for them. */
    static int filledPages(int landPages) { return Math.ceilDiv(landPages, PAGES_PER_FILLED); }

    /**
     * @param donors at most how many nodes can have a row of material
     * @param saddlePages pages of saddle rows that one generation keeps in the heap
     */
    public static EpochEnvelope of(Counts counts, int donors, int saddlePages) {
        return of(counts, donors, saddlePages, donors, counts.landPages, Math.ceilDiv(counts.nodes, SparseWords.PAGE));
    }

    /**
     * What the epochs ask for where the terrain fills the rows and what is saved of the layers only as far as the allowances for them.
     * An epoch asks for the rows of all donors and for every page that a layer can open, so these stay at their largest.
     */
    public static EpochEnvelope expected(Counts counts, int donors, int saddlePages) {
        int filled = filledPages(counts.landPages);
        return of(counts, donors, saddlePages, Math.ceilDiv(donors, DONORS_PER_ROW), filled, filled);
    }

    /** @param found donors with a row
     * @param saved pages of a layer on land that the bank saves
     * @param wet the same with the sea */
    private static EpochEnvelope of(Counts counts, int donors, int saddlePages, int found, int saved, int wet) {
        int n = counts.nodes, reach = counts.reach, lakes = lakes(reach);
        var regions = counts.regions;
        long set = RollbackBank.touchedBits(n);
        // Of the columns of the epochs the flow has three in its payload. The packed rock is the caller's.
        long columns = counts.ownBytes + (long) (SolverColumns.EPOCHS - EpochDrainage.COLUMN_BYTES - EpochColumns.LENT_BYTES - Byte.BYTES) * n
            // These are the base level, the alluvium, two step columns and two marks.
            + 4 * regions.end((long) Float.BYTES * n) + 2 * regions.end(n)
            + EpochDrainage.maximumBytes(n, counts.height, reach, regions) + ErosionState.maximumLayers(n, counts.landPages)
            // The two arrays of the lakes and the corridors of the captures.
            + (long) (Float.BYTES + Integer.BYTES) * lakes + regions.bytes(n)
            // What the steps keep: the ranks of the slopes with three sets that double, three sets of the shoals, and lists.
            + NodeRanks.bytes(n) + (RollbackBank.PASS_SETS + 2 * 3 + 3) * set + BankCapacity.scratchBytes(n)
            + (long) SLOT_BYTES * Math.ceilDiv(reach, NODES_PER_SLOT) + SHORT_LISTS;
        long rows = AdaptiveMaterialRouting.projectionBytes(n, Math.min(n, donors));
        long previous = AdaptiveMaterialRouting.projectionBytes(n, Math.min(n, found));
        long mark = regions.array(n);
        long saddles = EpochDrainage.saddlePeakBytes(n, saddlePages), kept = RollbackBank.retainedSaddles(n, saddlePages);
        long stack = FlowRouting.stackGrowthBytes(n, reach), flood = RollbackBank.flood(reach, lakes, regions);
        // The slope of the base level goes with the first alluvium.
        var bootstrap = new ProposalBudget(columns + regions.bytes((long) Float.BYTES * n), 0, 0, 0, 0, rows, 0, 0, saddles, kept, stack,
            flood, mark, 0);
        var epochs = new ProposalBudget(columns, 0, 0, EpochTransaction.bank(n, saved, wet, lakes, reach / NODES_PER_OWN_BED, regions),
            previous, rows, AdaptiveMaterialRouting.snapshotBytes(found) + regions.end(8L * found), AdaptiveMaterialRouting.sedimentBytes(found),
            saddles, kept, stack, flood, 3 * mark, PitCheck.workspace(n, reach, regions));
        return new EpochEnvelope(bootstrap, epochs);
    }
}
