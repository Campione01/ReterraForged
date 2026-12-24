package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.atomic.AtomicLong;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CoverageProbes;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

/**
 * Column checks beside a {@link NativeAdaptiveDrainage} whose outlets are all registered on the sampling lattice. Such a
 * source gives an owned column no terminal, and any other column only where a lattice point or the sea next to owned land
 * can carry a pin. Those few columns stay with the source, whose pin search and height frames belong to the solving thread.
 */
final class NativeCoverageProbes implements CoverageProbes {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	private static final AtomicLong WORKER_LEAVES = new AtomicLong();

	private final Heightmap heightmap;
	private final HydrologyInput input;
	private final PreparationLattice lattice;
	private final NativeAdaptiveDrainage domain;
	private final Bounds frame;

	NativeCoverageProbes(Heightmap heightmap, HydrologyInput input, PreparationLattice lattice, NativeAdaptiveDrainage domain, Bounds frame) {
		this.heightmap = heightmap;
		this.input = input;
		this.lattice = lattice;
		this.domain = domain;
		this.frame = frame;
	}

	// One terrain cell with its coastal inputs, a runoff sample and the box of a halo query.
	@Override public long probeBytes() { return 2048; }

	/** Coverage leaves the workers of any solve have published since the process started. Tests tell the two paths apart by it. */
	static long workerLeaves() { return WORKER_LEAVES.get(); }

	@Override public void published(int leaves) {
		WORKER_LEAVES.addAndGet(leaves);
		LOGGER.debug("REALISTIC coverage: {} leaves from the sampling workers", leaves);
	}

	@Override public int workers() { return Math.max(this.input.erosion.threads, HydrologyWorkers.capacity()); }

	@Override public Probe open() {
		Cell cell = this.heightmap.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
		double units = this.heightmap.levels().worldHeight;
		NativeAdaptivePasses.Height runoff = this.input.climateRunoff != null ? this.input.climateRunoff::weightAt
			: this.input.driverControls.grid().runoffSampler()::at;
		return (x, z, kind) -> {
			if (kind == Kind.OWNED) {
				float weight = runoff.at(x, z);
				if (!(weight >= 0) || !Float.isFinite(weight)) return false;
			} else if (kind == Kind.GUARD || this.onLattice(x, z) || kind == Kind.SEA && this.touchesOwned(x, z)) {
				return false;
			}
			this.heightmap.applyLatticeTerrain(cell.reset(), x, z);
			return Float.isFinite((float) (cell.height * units));
		};
	}

	private boolean onLattice(int x, int z) {
		int spacing = this.lattice.spacing();
		return Math.floorMod((long) x - this.lattice.originX(), spacing) == 0 && Math.floorMod((long) z - this.lattice.originZ(), spacing) == 0;
	}

	private boolean touchesOwned(int x, int z) {
		var halo = new Bounds(Math.max(this.frame.x0(), x - 1), Math.max(this.frame.z0(), z - 1),
			Math.min(this.frame.x1(), x + 2), Math.min(this.frame.z1(), z + 2));
		boolean[] owned = new boolean[1];
		this.domain.samplingRuns(halo, (row, x0, x1, kind) -> owned[0] |= kind == Kind.OWNED);
		return owned[0];
	}
}
