package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/**
 * Exact heights of one band's fixed land pins, read by the workers before the coordinator registers the pins in row order.
 * The coordinator still compares, counts and publishes each of them; a height missing here is one it reads itself.
 */
final class CensusPinHeights {
	private static final int CHUNK = CensusProofLane.AREA;

	@FunctionalInterface interface Foreign { boolean at(int x, int z); }

	private final PreparationLattice grid;
	private final byte[] nodeKind;
	private final float[] heights;
	private int firstRow, rows;

	CensusPinHeights(PreparationLattice grid, byte[] nodeKind, int bandRows) {
		this.grid = grid;
		this.nodeKind = nodeKind;
		this.heights = new float[gridRows(grid, bandRows) * grid.width()];
	}

	static long bytes(PreparationLattice grid, int bandRows) {
		return 64L + (long) Float.BYTES * gridRows(grid, bandRows) * grid.width();
	}

	private static int gridRows(PreparationLattice grid, int bandRows) {
		return Math.min(grid.height(), Math.ceilDiv(bandRows, grid.spacing()));
	}

	/** After the band's ownership is complete. The lanes are idle between two bands. */
	void read(RowParallel parallel, SolveControl control, CensusProofLane[] lanes, int fromZ, int toZ, Foreign foreign) {
		int step = this.grid.spacing(), width = this.grid.width(), chunks = Math.ceilDiv(width, CHUNK);
		this.firstRow = Math.ceilDiv(fromZ - this.grid.originZ(), step);
		this.rows = Math.min(this.grid.height(), Math.ceilDiv(toZ - this.grid.originZ(), step)) - this.firstRow;
		if (this.rows <= 0) return;
		Arrays.fill(this.heights, 0, this.rows * width, Float.NaN);
		CensusBandPlan.dispatch(parallel, control, lanes.length, this.rows * chunks,
			(slot, i) -> this.read(lanes[slot], i / chunks, i % chunks * CHUNK, foreign));
	}

	private void read(CensusProofLane lane, int row, int first, Foreign foreign) {
		int width = this.grid.width(), z = this.grid.blockZ(this.firstRow + row), count = 0;
		for (int column = first; column < Math.min(width, first + CHUNK); column++) {
			byte kind = this.nodeKind[(this.firstRow + row) * width + column];
			if (kind != HydrologyInput.FOREIGN_LAND && kind != HydrologyInput.UNOWNED_LAND) continue;
			int x = this.grid.blockX(column);
			if (foreign.at(x, z)) lane.queuePin(count++, row * width + column, x, z);
		}
		if (count != 0) lane.readPins(count, this.heights);
	}

	/** NaN for a column that is no pin of the band or could not be read. */
	float at(int x, int z) {
		int step = this.grid.spacing(), dx = x - this.grid.originX(), dz = z - this.grid.originZ();
		if (dx % step != 0 || dz % step != 0) return Float.NaN;
		int row = dz / step - this.firstRow;
		return row < 0 || row >= this.rows ? Float.NaN : this.heights[row * this.grid.width() + dx / step];
	}
}
