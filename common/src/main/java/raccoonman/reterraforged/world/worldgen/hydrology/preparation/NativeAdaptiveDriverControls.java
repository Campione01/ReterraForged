package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.DriverControlSource;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Overlay-free material controls sampled at exact canonical owner coordinates. */
final class NativeAdaptiveDriverControls {
	private static final int SPACING = 64;
	private static final byte[] HASH_DOMAIN = "raccoonman.reterraforged/fluvial/native-material-controls/v1"
		.getBytes(StandardCharsets.US_ASCII);

	private NativeAdaptiveDriverControls() {
	}

	static long workspaceBytes(PreparationLattice lattice) {
		long count = Grid.enclosing(lattice).size();
		// Raw classes and moisture overlap with the cloned moisture and new erodibility in Controls.
		// The captured and cloned ownership bitsets each round up to a whole long.
		return 4096L + 4L * Integer.BYTES * count + 2L * Long.BYTES * Math.ceilDiv(count, Long.SIZE);
	}

	static long retainedFloatBytes(PreparationLattice lattice) {
		// Drivers.Controls owns one moisture and one erodibility value per control.
		return 2L * Float.BYTES * Grid.enclosing(lattice).size();
	}

	static DriverControlSource build(PreparationLattice lattice, NativeAdaptiveTerrain terrain, long worldSeed,
		ArtifactFingerprint presetFingerprint, SolveControl control) {
		Grid grid = Grid.enclosing(lattice);
		int count = grid.size();
		int[] terrainClasses = new int[count];
		float[] moisture = new float[count];
		BitSet owned = new BitSet(count);
		var digest = ArtifactFingerprint.sha256();
		var bytes = ByteBuffer.allocate(Long.BYTES + 6 * Integer.BYTES);
		byte[] domainKey = terrain.domainKey().getBytes(StandardCharsets.UTF_8);
		digest.update(HASH_DOMAIN);
		digest.update(presetFingerprint.bytes());
		bytes.putLong(worldSeed).putInt(SPACING).putInt(grid.x.origin).putInt(grid.z.origin)
			.putInt(grid.x.count).putInt(grid.z.count).putInt(domainKey.length);
		digest.update(bytes.array(), 0, bytes.position());
		digest.update(domainKey);

		var sample = new FluvialDriverSampler.Sample();
		var heightmap = terrain.heightmap();
		try (var resource = Cell.getResource()) {
			Cell cell = resource.get();
			for (int row = 0; row < grid.z.count; row++) {
				control.check();
				int z = grid.z.at(row);
				for (int column = 0; column < grid.x.count; column++) {
					int x = grid.x.at(column);
					int slot = row * grid.x.count + column;
					boolean belongs = terrain.sample(x, z).owned();
					if (belongs) {
						FluvialDriverSampler.sample(heightmap, cell, x, z, sample);
						terrainClasses[slot] = sample.terrainClass();
						moisture[slot] = sample.moisture();
						owned.set(slot);
					}
					bytes.clear();
					bytes.put((byte) (belongs ? 1 : 0)).putInt(terrainClasses[slot])
						.putInt(Float.floatToRawIntBits(moisture[slot]));
					digest.update(bytes.array(), 0, bytes.position());
				}
			}
		}
		control.check();
		if (owned.isEmpty()) {
			throw new Refusal(Reason.MISSING_SURFACE, "native material grid contains no owned controls");
		}
		var controls = new Drivers.Controls(grid.x.origin, grid.z.origin, grid.x.count, grid.z.count,
			terrainClasses, moisture, owned);
		return new DriverControlSource(controls, ArtifactFingerprint.ofBytes(digest.digest()).value());
	}

	private record Grid(Axis x, Axis z, int size) {
		static Grid enclosing(PreparationLattice lattice) {
			Axis x = Axis.enclosing(lattice.originX(), lattice.maxX());
			Axis z = Axis.enclosing(lattice.originZ(), lattice.maxZ());
			long size = (long) x.count * z.count;
			if (size > Integer.MAX_VALUE - 8) {
				throw new Refusal(Reason.NODE_LIMIT, "native material control grid has too many nodes");
			}
			return new Grid(x, z, (int) size);
		}
	}

	private record Axis(int origin, int count) {
		static Axis enclosing(int min, int max) {
			long first = Math.floorDiv(min, SPACING);
			long last = Math.max(first + 1, Math.ceilDiv((long) max, SPACING));
			if (last * SPACING > Integer.MAX_VALUE) {
				throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native material controls exceed world coordinates");
			}
			return new Axis((int) (first * SPACING), (int) (last - first + 1));
		}

		int at(int index) {
			return (int) (this.origin + (long) index * SPACING);
		}
	}
}
