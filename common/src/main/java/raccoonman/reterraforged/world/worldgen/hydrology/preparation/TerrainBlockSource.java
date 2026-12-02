package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.concurrent.ThreadFactory;

import raccoonman.reterraforged.concurrent.Resource;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage;

/** Exact block terrain on the sampled ownership mask. The solve coordinator owns this source. */
final class TerrainBlockSource implements TerraceDrainage.HeightSource, AutoCloseable {
	private final Heightmap heightmap;
	private final PreparationLattice lattice;
	private final byte[] kind;
	private final byte[] owned;
	private final int units;
	private final RowParallel rows;
	private final SolveControl control;
	private final TerrainFrameCache frames = new TerrainFrameCache();
	private final boolean coastal;
	private final Cell point;
	private boolean closed;

	TerrainBlockSource(Heightmap heightmap, PreparationLattice lattice, LatticeSampler.Sampled sampled,
		int workers, SolveControl control, ThreadFactory threads) {
		this.heightmap = heightmap;
		this.lattice = lattice;
		this.kind = sampled.nodeKind();
		this.owned = sampled.owned();
		this.units = sampled.unitsPerNormalized();
		this.rows = new RowParallel(workers, threads, control);
		this.control = control;
		this.coastal = heightmap.coastalProfile() != null;
		this.point = this.coastal ? new Cell.GeometrySample() : new Cell();
	}

	@Override
	public float height(int x, int z) {
		this.requireOpen();
		int j = this.nearestNode(z, this.lattice.originZ(), this.lattice.height());
		return j < 0 ? Float.NaN : this.height(this.point, x, z, j * this.lattice.width());
	}

	@Override
	public void loadFrame(int x0, int z0, int edge, float[] destination) {
		this.requireOpen();
		if (edge < 0 || (long) edge * edge > destination.length) {
			throw new IllegalArgumentException("Frame does not fit destination");
		}
		int count = edge * edge;
		if (this.control != null) this.control.check();
		if (this.frames.read(x0, z0, edge, count, destination)) return;
		// Fill disjoint row bands in the caller's buffer and join them before returning.
		this.rows.forRows(edge, (from, to) -> {
			try (var scratch = this.coastal ? Resource.<Cell>empty() : Cell.getResource()) {
				Cell cell = this.coastal ? new Cell.GeometrySample() : scratch.get();
				for (int z = from; z < to; z++) {
					int worldZ = z0 + z;
					int j = this.nearestNode(worldZ, this.lattice.originZ(), this.lattice.height());
					int start = z * edge;
					if (j < 0) {
						Arrays.fill(destination, start, start + edge, Float.NaN);
						continue;
					}
					int row = j * this.lattice.width();
					for (int x = 0; x < edge; x++) {
						destination[start + x] = this.height(cell, x0 + x, worldZ, row);
					}
				}
			}
		});
		this.frames.remember(x0, z0, edge, count, destination);
	}

	private float height(Cell cell, int x, int z, int row) {
		int i = this.nearestNode(x, this.lattice.originX(), this.lattice.width());
		if (i < 0 || this.owned[row + i] == 0 || this.kind[row + i] == HydrologyInput.OUTSIDE) return Float.NaN;
		this.heightmap.applyLatticeTerrain(cell.reset(), x, z);
		return cell.height * this.units;
	}

	private int nearestNode(int coordinate, int origin, int count) {
		long delta = (long) coordinate - origin;
		if (delta < 0) return -1;
		// The containing cell starts inside the lattice and the nearest node exists. Ties round up.
		long node = (delta + this.lattice.spacing() / 2) / this.lattice.spacing();
		return node < count ? (int) node : -1;
	}

	private void requireOpen() {
		if (this.closed) throw new IllegalStateException("Terrain block source is closed");
	}

	@Override
	public void close() {
		this.closed = true;
		try {
			this.rows.close();
		} finally {
			this.frames.close();
		}
	}
}
