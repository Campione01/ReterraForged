package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.util.ArrayList;
import java.util.Arrays;

/** Adapters from the stored readers and the block base to the regional spill inputs. */
final class StitchedJoinInputs {
    private static final int STRIDE = 512;

    record Extent(int minX, int minZ, int maxX, int maxZ) {
        int width() { return Math.addExact(Math.subtractExact(maxX, minX), 1); }
        int height() { return Math.addExact(Math.subtractExact(maxZ, minZ), 1); }
    }

    private StitchedJoinInputs() {}

    static Extent extent(StoredForm.Header a, StoredForm.Header b) {
        // The reader uses lattice cell indices in [0,width) and [0,height). The extra sample
        // includes the neighbouring unowned columns at the outer edges of the observable region.
        int minX = Math.subtractExact((int) Math.floor(Math.min(a.originX, b.originX)), 1);
        int minZ = Math.subtractExact((int) Math.floor(Math.min(a.originZ, b.originZ)), 1);
        int maxX = Math.addExact((int) Math.ceil(Math.max(a.originX + a.width * a.spacing,
            b.originX + b.width * b.spacing)), 1);
        int maxZ = Math.addExact((int) Math.ceil(Math.max(a.originZ + a.height * a.spacing,
            b.originZ + b.height * b.spacing)), 1);
        return new Extent(minX, minZ, maxX, maxZ);
    }

    static RegionalSpill.Grid grid(StoredForm.Header a, StoredForm.Header b,
                                           TerraceDrainage.BlockBase blockBase) {
        var extent = extent(a, b);
        int tx0 = Math.floorDiv(Math.subtractExact(extent.minX, blockBase.originX()), STRIDE);
        int tz0 = Math.floorDiv(Math.subtractExact(extent.minZ, blockBase.originZ()), STRIDE);
        int tx1 = Math.floorDiv(Math.subtractExact(extent.maxX, blockBase.originX()), STRIDE);
        int tz1 = Math.floorDiv(Math.subtractExact(extent.maxZ, blockBase.originZ()), STRIDE);
        return new RegionalSpill.Grid(Math.addExact(blockBase.originX(), Math.multiplyExact(tx0, STRIDE)),
            Math.addExact(blockBase.originZ(), Math.multiplyExact(tz0, STRIDE)), STRIDE, tx1 - tx0 + 1, tz1 - tz0 + 1);
    }

    /** Panels of the frames, keyed like DrainageFootprint relative to the block base origin. */
    static boolean[] panels(RegionalSpill.Grid grid, TerraceDrainage.BlockBase base, Iterable<Long> frames) {
        var changed = new boolean[grid.panels()];
        for (long frame : frames) {
            int p = panel(grid, base, frame);
            if (p >= 0) changed[p] = true;
        }
        return changed;
    }

    /** The frame of each panel, or null where the two forms read the same in the whole panel. */
    static DrainageFootprint.Frame[] footprint(RegionalSpill.Grid grid, TerraceDrainage.BlockBase base,
                                               Iterable<DrainageFootprint.Frame> frames) {
        var out = new DrainageFootprint.Frame[grid.panels()];
        for (var frame : frames) {
            int p = panel(grid, base, frame.key());
            if (p >= 0) out[p] = frame;
        }
        return out;
    }

    /** Negative for a frame outside the grid, which holds no owned column of either form. */
    private static int panel(RegionalSpill.Grid grid, TerraceDrainage.BlockBase base, long frame) {
        int tx = (int) frame - Math.floorDiv(Math.subtractExact(grid.x0(), base.originX()), STRIDE);
        int tz = (int) (frame >> 32) - Math.floorDiv(Math.subtractExact(grid.z0(), base.originZ()), STRIDE);
        return tx < 0 || tz < 0 || tx >= grid.tilesX() || tz >= grid.tilesZ() ? -1 : tz * grid.tilesX() + tx;
    }

    /**
     * The perimeter plates of the last base surface, with the stored form they were read from. The
     * finishing stages hand it on, so a panel that still reads the same is read once.
     */
    static final class Carry {
        final RegionalSpill.Cache cache = new RegionalSpill.Cache();
        private StoredForm form;

        /** Makes this form the base of the next stage and drops the plates of panels it may read differently. */
        void rebase(StoredForm next, RegionalSpill.Grid grid, TerraceDrainage.BlockBase base) {
            if (form != null && form != next) {
                var frames = new ArrayList<Long>();
                for (var frame : DrainageFootprint.select(form, next, base).frames()) frames.add(frame.key());
                cache.stale(grid, panels(grid, base, frames));
            }
            form = next;
        }
    }

    /** Dry ground, wet level and ownership as drainage certification reads them. */
    static final class ReaderSurface implements RegionalSpill.Surface {
        final SpillReader reader;

        ReaderSurface(StoredForm form) {
            this(form, true);
        }

        ReaderSurface(StoredForm form, boolean terraces) {
            reader = new SpillReader(form, false, terraces);
        }

        @Override
        public RegionalSpill.Sampler sampler() {
            var window = new SpillReader.Window();
            var block = new BlockSample();
            return (x0, z0, edge, raw, ground, water, type) -> {
                Arrays.fill(type, RegionalSpill.MISSING);
                window.open(reader, x0, z0, edge);
                for (int z = 0, p = 0; z < edge; z++) {
                    for (int x = 0; x < edge; x++, p++) {
                        if (!Float.isFinite(raw[p])) continue;
                        window.sample(x, z, raw[p], block);
                        if (!block.owned) continue;
                        float h = (float) block.height;
                        float w = (float) block.water;
                        if (!Float.isFinite(h) || Float.isInfinite(w))
                            throw new IllegalStateException("Nonfinite owned spill sample");
                        ground[p] = h;
                        water[p] = w;
                        type[p] = Float.isNaN(w) ? RegionalSpill.DRY : RegionalSpill.WET;
                    }
                }
            };
        }
    }
}
