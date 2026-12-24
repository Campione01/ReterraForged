package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/**
 * Simultaneous RegionalSpill workspace. The preparation owner maps the first
 * three terms to JOIN_CERTIFY's OLD_LEVELS, NEW_LEVELS, OLD_PANELS. The other
 * terms include the single physical queue, not two version-local heaps.
 * Output maps, the leased height source and any caller's graph are separate.
 */
public record SpillWorkspacePlan(long oldLevels, long newLevels, long oldPanels, long mutable,
                                 long workers, long queue, long proof, long trace) {
    /** Inventory of the carry at a drained barrier, not a prediction or process commit.
     * Payload counts primitive elements. Charges include aligned arrays and directories.
     * The stored form, caller's source and temporary solve leases are separate owners. */
    public record Retained(int workers, int rawFrames, int routePanels, int plates,
                           long poolBytes, long forestBytes, long payloadBytes) {
        public long bytes() { return poolBytes + forestBytes; }
    }

    private static long array(long bytes, boolean charged) {
        return charged ? Lease.array(bytes) : bytes;
    }

    static long panelBytes(long cells, boolean charged) {
        // ground/water/type select an existing side. The queue borrows a level array.
        return (charged ? 256L : 0) + 6 * array(4 * cells, charged) + 2 * array(cells, charged);
    }

    /** Shapes fixed by Scratch, SpillPerimeter and SpillQueue. Count a slot only
     * if it exists. Samplers and separately allocated raw frames are not slots. */
    static long slotBytes(long cells, long perimeter, boolean charged) {
        long compressor = array(8 * cells, charged) + 2 * array(4 * (cells + 1), charged);
        long words = Math.ceilDiv(cells, 64L), groups = Math.ceilDiv(words, 64L);
        long flood = 2 * array(4 * cells, charged) + array(33 * 4L, charged)
            + array(8 * words, charged) + array(8 * groups, charged) + array(8 * Math.ceilDiv(groups, 64L), charged);
        long connectors = charged ? 4 * Lease.array(4 * (perimeter + 1)) : 16 * perimeter + 4;
        return panelBytes(cells, charged) + compressor + flood + connectors;
    }

    private static long levelBytes(RegionalSpill.Grid grid) { return Lease.array(4L * grid.portCount()); }

    /** Of one panel on one surface: at most P edges, each either two directed links or one sink. */
    private static long plateBytes(int perimeter) { return Math.max(40960L, 512L + 18L * perimeter); }

    /** Masks, plate references (including carry), lists during growth and
     * replacement, result slots, port-to-cell tables and coordinator objects. */
    private static long directoryBytes(RegionalSpill.Grid grid) {
        return 16384L + 512L * grid.panels() + 3L * Lease.array(16L * grid.stride());
    }

    /** Both samplers of one worker. */
    private static long samplerBytes(long edge) { return 320 * edge + 8192; }

    private static long proofBytes(int panels, int perimeter, long parallel) {
        return Lease.array(panels) + Lease.array(4L * panels) + Lease.array(8 * parallel)
            + parallel * (Lease.array(8L * perimeter) + 4 * Lease.array(4) + 512);
    }

    /**
     * What a certification needs that lets {@code workers} take scratch at once and has read {@code panels} panels, on top of
     * what its carry holds. The queue opens only for a panel that differs and asks for itself, so the plan has none.
     */
    static SpillWorkspacePlan soFar(RegionalSpill.Grid grid, Retained carried, int lanes, int workers, int panels,
                                    boolean local, boolean tracing) {
        int perimeter = 4 * grid.stride();
        long edge = grid.edge(), cells = edge * edge, window = SeamCompare.window(grid);
        long plates = panels * plateBytes(perimeter);
        // Only the border between a panel that is read and one that is not is searched. The answers last for one wave. The
        // two lists of lowered columns grow by doubling, one at a time.
        long cut = Math.min(panels, grid.panels() - panels);
        long cuts = cut * 20 * perimeter + Math.min(cut, SeamCuts.PANELS_PER_WAVE) * 4 * Lease.array(4L * perimeter);
        long compare = local ? lanes * (panelBytes(window * window, true) + samplerBytes(window)) : 0;
        long scratch = carried.poolBytes() + Math.max(0, workers - carried.workers()) * slotBytes(cells, perimeter, true)
            + Math.max(0, workers - carried.rawFrames()) * Lease.array(4 * cells) + workers * samplerBytes(edge);
        return new SpillWorkspacePlan(levelBytes(grid), levelBytes(grid), carried.forestBytes() + plates,
            directoryBytes(grid) + compare + plates + cuts, scratch, 0,
            local ? proofBytes(grid.panels(), perimeter, lanes) : 0, tracing ? SeamDemand.workspaceBytes(grid) : 0);
    }

    /** For one worker of a certification that begins with an empty carry and finds differences in {@code panels} panels. */
    public static SpillWorkspacePlan locally(int stride, int tilesX, int tilesZ, int slots, int panels, boolean tracing) {
        var grid = new RegionalSpill.Grid(0, 0, stride, tilesX, tilesZ);
        int lanes = Math.min(RegionalSpill.BATCH, Math.max(1, slots));
        return soFar(grid, new Retained(0, 0, 0, 0, 0, 0, 0), lanes, 1, panels, true, tracing).withQueue(grid);
    }

    /** The same with the queue that opens for a panel that differs. */
    SpillWorkspacePlan withQueue(RegionalSpill.Grid grid) {
        return new SpillWorkspacePlan(oldLevels, newLevels, oldPanels, mutable, workers, SpillQueuePages.bytes(grid.portCount()), proof, trace);
    }

    /** Use the largest pool size retained by the carry. A renewal keeps the old
     * formed levels and every replaced plate until the last reader returns. */
    public static SpillWorkspacePlan forGrid(int stride, int tilesX, int tilesZ, int slots,
                                              boolean again, boolean local, boolean tracing) {
        var grid = new RegionalSpill.Grid(0, 0, stride, tilesX, tilesZ);
        int ports = grid.portCount(), panels = grid.panels(), perimeter = 4 * stride;
        long edge = grid.edge(), cells = edge * edge;
        long parallel = Math.min(RegionalSpill.BATCH, Math.max(1, slots));
        long level = levelBytes(grid);
        long forest = panels * plateBytes(perimeter);
        long directory = directoryBytes(grid);
        long panel = panelBytes(cells, true);
        // Prim borrows the panel and compression arrays. Samplers are measure-local.
        long scratch = slotBytes(cells, perimeter, true) + Lease.array(4 * cells) + (again ? 2 : 1) * samplerBytes(edge);
        long proof = local ? proofBytes(panels, perimeter, parallel) : 0;
        long trace = tracing ? SeamDemand.workspaceBytes(grid) : 0;
        // The raise-cap route walk can keep eight recovered panels in the carry.
        return new SpillWorkspacePlan(again ? 2 * level : level, level, again ? 2 * forest : forest,
            forest + directory, parallel * scratch + 8 * panel, SpillQueuePages.bytes(ports), proof, trace);
    }

    /** These are disjoint capacities, including directory and short-page costs.
     * The queue, proof and trace already have named reservations at runtime. */
    public WorkspacePlan.PhaseFootprint footprint() {
        return new WorkspacePlan.PhaseFootprint(0, mutable + queue + proof + trace,
            newLevels, oldLevels + oldPanels, workers);
    }
}
