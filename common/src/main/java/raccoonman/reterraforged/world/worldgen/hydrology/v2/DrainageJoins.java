package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Sparse finishing heights at newly closed dry hollows and the gorge centreline. */
public final class DrainageJoins {
    public final int dryCuts, dryLifts, outlets, gorgeCentres, gorgeLinks, gorgeCuts;
    public final int selectedFrames, sampledFrames, differingFrames, rasterFrames, vectorFrames, bandFrames;
    public final int joinTiles;
    public final int localEscapeFrames;
    public final long referenceColumnsReused;
    public final Map<String, Integer> fallbackReasons;
    /** Old dry hollows that the formed surface deepened. They are part of dryLifts. */
    public final int deepenedLifts;
    /** Those of the deepened hollows that border no new closure and rise by their growth only. */
    public final int grownLifts;
    /** Columns up to the closure depth below the level of a new closure they are connected to. They are part of dryLifts. */
    public final int marginLifts;
    /** Columns of old hollows that the fills enclose and that no other rule fills. They are part of dryLifts. */
    public final int enclosedLifts;
    private final long payloadBytes;

    private DrainageJoins(StitchedFillPlan.Plan plan, GorgeGrade.Grades grade,
                          DrainageFootprint.Selection support, StoredForm.Tile[] tiles) {
        dryCuts = 0;
        dryLifts = plan.heights().size();
        deepenedLifts = plan.deepened();
        grownLifts = plan.grown();
        marginLifts = plan.margin();
        enclosedLifts = plan.enclosed();
        outlets = 0;
        this.gorgeCentres = grade.centres();
        this.gorgeLinks = grade.links();
        this.gorgeCuts = grade.cuts().size();
        selectedFrames = plan.panels().selected();
        sampledFrames = plan.panels().read();
        differingFrames = plan.panels().recovered();
        localEscapeFrames = 0;
        referenceColumnsReused = 0;
        fallbackReasons = Map.of("STITCHED", plan.panels().built());
        rasterFrames = support.rasterFrames();
        vectorFrames = support.vectorFrames();
        bandFrames = support.bandFrames();
        long bytes = 0;
        int present = 0;
        for (StoredForm.Tile tile : tiles) {
            if (tile == null || tile.joins == null) continue;
            bytes += tile.joins.bytes();
            present++;
        }
        payloadBytes = bytes;
        joinTiles = present;
    }

    public long bytes() {
        return payloadBytes;
    }

    static long key(int x, int z) {
        return ((long) z << 32) | (x & 0xffffffffL);
    }

    static boolean wanted(HydrologyInput in) {
        return in.blockBase != null && (in.network.entrenched || in.read.cliffBands > 0 || in.erosion.beltPlaneMax > 0);
    }

    static StoredForm certify(StoredForm before, StoredForm after, HydrologyInput in) {
        return certify(before, after, in, null, null);
    }

    static StoredForm certify(StoredForm before, StoredForm after, HydrologyInput in, StageTimer timer,
                              StitchedJoinInputs.Carry carry) {
        in.control.progress("drainage joins", 0.0);
        var formed = new StitchedJoinInputs.ReaderSurface(after);
        var grade = GorgeGrade.measure(formed.reader.reader(), in.blockBase.source(), in.control);
        var support = DrainageFootprint.select(before, after, in.blockBase);
        var frames = new ArrayList<Long>(support.frames().size());
        for (var frame : support.frames()) frames.add(frame.key());
        var grid = StitchedJoinInputs.grid(before.header, after.header, in.blockBase);
        if (carry != null) carry.rebase(after, grid, in.blockBase);
        StitchedFillPlan.Plan plan;
        try (var pool = new RowParallel(in.erosion.threads, in.threadFactory, in.control)) {
            plan = StitchedFillPlan.measure(grid, new StitchedJoinInputs.ReaderSurface(before), formed,
                StitchedJoinInputs.panels(grid, in.blockBase, frames),
                new RegionalSpill.Workers(pool, in.blockBase.source(), in.control, timer, "drainageJoins"),
                carry == null ? null : carry.cache);
        }
        var changes = new HashMap<>(grade.cuts());
        for (var edit : plan.heights().entrySet()) {
            if (changes.putIfAbsent(edit.getKey(), edit.getValue()) != null)
                throw new IllegalStateException("Wet centre and dry repair overlap");
        }
        in.control.progress("drainage joins", 1.0);
        if (changes.isEmpty()) return after;
        var joinedTiles = DrainageTile.pack(after, changes);
        StoredForm.Header h = after.header;
        var joins = new DrainageJoins(plan, grade, support, joinedTiles);
        var header = new StoredForm.Header(h.originX, h.originZ, h.spacing, h.width, h.height, h.seaLevel, h.read,
            h.terraceDrainage, joins);
        return new StoredForm(header, joinedTiles, after.vectors, after.captures);
    }
}
