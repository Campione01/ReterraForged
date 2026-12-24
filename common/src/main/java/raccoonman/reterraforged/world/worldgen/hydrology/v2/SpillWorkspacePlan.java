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

    /** Use the largest pool size retained by the carry. A renewal keeps the old
     * formed levels and every replaced plate until the last reader returns. */
    public static SpillWorkspacePlan forGrid(int stride, int tilesX, int tilesZ, int slots,
                                              boolean again, boolean local, boolean tracing) {
        var grid = new RegionalSpill.Grid(0, 0, stride, tilesX, tilesZ);
        int ports = grid.portCount(), panels = grid.panels(), perimeter = 4 * stride;
        long edge = grid.edge(), cells = edge * edge;
        long parallel = Math.min(RegionalSpill.BATCH, Math.max(1, slots));
        long level = Lease.array(4L * ports);
        // At most P edges, each either two directed links or one sink.
        long forest = panels * Math.max(40960L, 512L + 18L * perimeter);
        // Masks, plate references (including carry), lists during growth and
        // replacement, result slots, port-to-cell tables and coordinator objects.
        long directory = 16384L + 512L * panels + 3L * Lease.array(4L * perimeter);
        long panel = panelBytes(cells, true);
        // Prim borrows the panel and compression arrays. Samplers are measure-local.
        long scratch = slotBytes(cells, perimeter, true) + Lease.array(4 * cells)
            + (again ? 2 : 1) * (320 * edge + 8192);
        long proof = local ? Lease.array(panels) + Lease.array(4L * panels) + Lease.array(8 * parallel)
            + parallel * (Lease.array(8L * perimeter) + 4 * Lease.array(4) + 512) : 0;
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
