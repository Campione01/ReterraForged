package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.climate.ClimateModule;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationMetrics;
import raccoonman.reterraforged.world.worldgen.noise.module.CensusNoiseBatch;

/**
 * One reusable sampling slot for a single Heightmap. The first n cells must
 * be distinct and reset. Positions are read-only block coordinates, in caller
 * order, including sparse, repeated and zoomed positions. No unit conversion
 * or publication of a partial batch takes place here.
 */
public final class TerrainBatch {
    /**
     * The most heap one batch of 256 keeps, with its plan and its list of repeated nodes. Every lease counts this much, and
     * 320 bytes for each of the 256 cells. A cell with its reference takes at most 208 of them. The 28 KB left over hold
     * the scratch of a map that cross-fades its regions.
     */
    public static final int MAX_BYTES = 84 * 1024;

    private final CensusTerrainBatch kernel;
    private final CensusNoiseBatch.Counts counts;

    public TerrainBatch(Heightmap map, int capacity) {
        this(map, capacity, false);
    }

    /** Enable per-call attribution only when the caller has an active trace. */
    public TerrainBatch(Heightmap map, int capacity, boolean collect) {
        counts = collect ? new CensusNoiseBatch.Counts() : null;
        kernel = new CensusTerrainBatch(map, capacity, counts);
    }

    /** Matches applyLatticeTerrain, including final seabed and shore. */
    public void lattice(Cell[] cells, float[] x, float[] z, int n) {
        kernel.lattice(cells, x, z, n);
    }

    /**
     * Matches applyTerrainForFilters on ordinary cells, including beach noise,
     * erosion, weirdness and the retained deep floor. The tile owner still
     * applies its markers, rivers, climate, filters and final shore in order.
     */
    public void filters(Cell[] cells, float[] x, float[] z, int n) {
        kernel.sample(cells, x, z, n, false, true);
    }

    /** Same as filters for a complete row-major chunk. The two corners bound all block coordinates. */
    public void chunkFilters(Cell[] cells, float[] x, float[] z) {
        kernel.sample(cells, x, z, cells.length, false, true, null, false, true);
    }

    /** Reuse the sampling scratch once the terrain has been written back. */
    public boolean locate(ClimateModule.Batch climate, float[] x, float[] z, int n) {
        return kernel.locate(climate, x, z, n);
    }

    /**
     * The inputs to the placement height filters. The locks and coast test need the terrain tag and region edge,
     * including the ordinary island classification, but never the climate axes or beach noise.
     */
    public void placement(Cell[] cells, float[] x, float[] z, int n) {
        kernel.sample(cells, x, z, n, false, false, null, true);
    }

    /**
     * filters without the beach noise, for callers that read only the ground.
     * On a GeometrySample erosion and weirdness are left out as well.
     */
    public void surface(Cell[] cells, float[] x, float[] z, int n) {
        kernel.sample(cells, x, z, n, false, false);
    }

    /** Raw LAND bits before shore shaping. Cells are reset scratch and their heights must not be reused. */
    public void ownership(Cell[] cells, float[] x, float[] z, int n, boolean[] dry) {
        kernel.ownership(cells, x, z, n, dry);
    }

    /** Release borrowed arrays and invalidate lane-local data, keeping the allocated scratch. */
    public void reset() {
        kernel.reset();
    }

	int scalarColumns() {
		return counts == null ? -1 : counts.scalarColumns();
	}

    /** Octaves of the last batch whose lanes all shared the gradients of one cell, or -1 if disabled. */
    public long rowCacheHits() {
        return counts == null ? -1 : counts.rowCacheHits();
    }

    /** Repeated raw coordinate pairs within this call only. Page history belongs to the page owner. */
    public long duplicateEvaluations() {
        return counts == null ? -1 : counts.duplicates();
    }

    /**
     * Attribute the last completed batch before the next call. The owner
     * supplies the matching interval and actual live bytes (-1 if unknown).
     * Scalar fallbacks count whole columns sent to the point sampler.
     */
    public PreparationMetrics.BatchCost cost(PreparationMetrics.WorkSample sample, long liveBytes) {
        if (counts == null) throw new IllegalStateException("Batch counters disabled");
        return new PreparationMetrics.BatchCost(sample, counts.columns(), 1, counts.duplicates(),
            counts.rowCacheHits(), counts.selectorHits(), counts.scalarColumns(), liveBytes);
    }
}
