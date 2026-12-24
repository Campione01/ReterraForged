package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.CoastalProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.DriverControlSource;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Overlay-free material controls sampled at exact canonical owner coordinates. */
final class NativeAdaptiveDriverControls {
	/** Distance in blocks of the samples that the drivers of a solve come from. */
	static final int SPACING = 64;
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

		new Fill(grid, terrain, control, terrainClasses, moisture, owned).run();
		for (int slot = 0; slot < count; slot++) {
			if (slot % grid.x.count == 0) control.check();
			bytes.clear();
			bytes.put((byte) (owned.get(slot) ? 1 : 0)).putInt(terrainClasses[slot])
				.putInt(Float.floatToRawIntBits(moisture[slot]));
			digest.update(bytes.array(), 0, bytes.position());
		}
		control.check();
		if (owned.isEmpty()) {
			throw new Refusal(Reason.MISSING_SURFACE, "native material grid contains no owned controls");
		}
		var controls = new Drivers.Controls(grid.x.origin, grid.z.origin, grid.x.count, grid.z.count,
			terrainClasses, moisture, owned);
		return new DriverControlSource(controls, ArtifactFingerprint.ofBytes(digest.digest()).value());
	}

	/**
	 * The workers read every height, the coordinator decides ownership in row order, the workers read the drivers of the owned
	 * controls. A worker only marks a control it could not read. The coordinator reads it again at its turn, so the first
	 * failure in row order is the one reported.
	 */
	private static final class Fill {
		/** LAND of the domain by its completed labels; the other marks are the raw kinds of NativeAdaptiveTerrain. */
		private static final int LOCAL = 3, UNREAD = -1;
		/** Controls along one coastal window, and windows in one task. */
		private static final int WINDOW = CoastalProfile.WINDOW_BLOCKS / SPACING, RUN = 16;

		private interface Visitor { void at(int slot, int x, int z); }

		private final Grid grid;
		private final NativeAdaptiveTerrain terrain;
		private final SolveControl control;
		/** Holds the marks until ownership is decided, then the terrain classes. */
		private final int[] classes;
		private final float[] moisture;
		private final BitSet owned;
		private boolean localConfirmed;
		/** The shared look-ahead ran out of tiles, so a region may still have unread land when its flood starts. */
		private boolean regionsCut;

		Fill(Grid grid, NativeAdaptiveTerrain terrain, SolveControl control, int[] classes, float[] moisture, BitSet owned) {
			this.grid = grid;
			this.terrain = terrain;
			this.control = control;
			this.classes = classes;
			this.moisture = moisture;
			this.owned = owned;
		}

		void run() {
			var primary = this.terrain.completedOwnership();
			this.walk(() -> {
				Cell cell = this.terrain.newCell();
				return (slot, x, z) -> this.classes[slot] = this.mark(primary, cell, x, z);
			});
			this.readAhead();

			int slot = 0;
			RuntimeException refused = null;
			try {
				for (; slot < this.classes.length; slot++) {
					if (slot % this.grid.x.count == 0) this.control.check();
					this.decide(slot);
				}
			} catch (CancellationException cancelled) {
				throw cancelled;
			} catch (RuntimeException failure) {
				refused = failure;
			}
			// A driver of an earlier control fails before this one's ownership.
			int decided = slot;
			var heightmap = this.terrain.heightmap();
			this.walk(() -> {
				Cell cell = new Cell();
				var sample = new FluvialDriverSampler.Sample();
				return (at, x, z) -> {
					if (at >= decided || !this.owned.get(at)) return;
					try {
						FluvialDriverSampler.sample(heightmap, cell, x, z, sample);
						this.classes[at] = sample.terrainClass();
						this.moisture[at] = sample.moisture();
					} catch (RuntimeException unread) {
						this.classes[at] = UNREAD;
					}
				};
			});
			var sample = new FluvialDriverSampler.Sample();
			for (int at = this.owned.nextSetBit(0); at >= 0; at = this.owned.nextSetBit(at + 1)) {
				if (this.classes[at] != UNREAD) continue;
				FluvialDriverSampler.sample(heightmap, new Cell(), this.x(at), this.z(at), sample);
				this.classes[at] = sample.terrainClass();
				this.moisture[at] = sample.moisture();
			}
			if (refused != null) throw refused;
		}

		private int mark(@Nullable GeodesicOwnership primary, Cell cell, int x, int z) {
			byte raw;
			try {
				raw = this.terrain.rawKind(cell, x, z);
			} catch (RuntimeException unread) {
				return UNREAD;
			}
			return raw == NativeAdaptiveTerrain.RAW_LAND && primary != null && this.terrain.isLocal(primary, x, z) ? LOCAL : raw;
		}

		private void readAhead() {
			var bits = this.terrain.landBits(LandBitPrefetch.SHARED_TILES);
			if (bits == null) return;
			for (int slot = 0; slot < this.classes.length; slot++) {
				if (this.classes[slot] != NativeAdaptiveTerrain.RAW_LAND) continue;
				int x = this.x(slot), z = this.z(slot);
				if (!this.terrain.regionKnown(x, z)) bits.start(x, z);
			}
			this.regionsCut = !bits.run(this.terrain.parallel());
		}

		/** One region alone, right before its flood: that flood reads the same land, so no other region's bits are admitted early. */
		private void readRegion(int x, int z) {
			if (this.terrain.regionKnown(x, z)) return;
			var bits = this.terrain.landBits(LandBitPrefetch.REGION_TILES);
			if (bits == null) return;
			bits.start(x, z);
			bits.run(this.terrain.parallel());
		}

		private void decide(int slot) {
			int mark = this.classes[slot];
			this.classes[slot] = 0;
			if (mark == NativeAdaptiveTerrain.RAW_SEA || mark == NativeAdaptiveTerrain.RAW_FOREIGN) return;
			if (this.regionsCut && mark == NativeAdaptiveTerrain.RAW_LAND) this.readRegion(this.x(slot), this.z(slot));
			// The scope answers once for the completed domain; its other controls read the same immutable labels.
			boolean belongs = mark == LOCAL && this.localConfirmed || (mark == UNREAD
				? this.terrain.sample(this.x(slot), this.z(slot)).owned()
				: this.terrain.ownsLand(this.x(slot), this.z(slot)));
			if (!belongs) return;
			this.localConfirmed |= mark == LOCAL;
			this.owned.set(slot);
		}

		private int x(int slot) { return this.grid.x.at(slot % this.grid.x.count); }
		private int z(int slot) { return this.grid.z.at(slot / this.grid.x.count); }

		/** Window by window, so that each coastal window is built once however many workers walk the grid. */
		private void walk(Supplier<Visitor> lane) {
			int leadX = Math.floorMod(this.grid.x.origin, CoastalProfile.WINDOW_BLOCKS) / SPACING;
			int leadZ = Math.floorMod(this.grid.z.origin, CoastalProfile.WINDOW_BLOCKS) / SPACING;
			int columns = this.grid.x.count, rows = this.grid.z.count;
			int across = Math.ceilDiv(columns + leadX, WINDOW), runs = Math.ceilDiv(across, RUN);
			this.terrain.parallel().forTasks(runs * Math.ceilDiv(rows + leadZ, WINDOW), task -> {
				var visitor = lane.get();
				int top = task / runs * WINDOW - leadZ, first = task % runs * RUN;
				for (int window = first; window < Math.min(across, first + RUN); window++) {
					int left = window * WINDOW - leadX;
					for (int row = Math.max(0, top); row < Math.min(rows, top + WINDOW); row++) {
						int z = this.grid.z.at(row);
						for (int column = Math.max(0, left); column < Math.min(columns, left + WINDOW); column++) {
							visitor.at(row * columns + column, this.grid.x.at(column), z);
						}
					}
				}
			});
		}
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
