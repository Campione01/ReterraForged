package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls.Biome;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls.ControlBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LiveSolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

@FunctionalInterface
public interface FluvialDriverSampler {
	void sample(int blockX, int blockZ, Sample output);

	static FluvialDriverSampler heightmap(Heightmap heightmap) {
		if (heightmap == null) throw new IllegalArgumentException("Heightmap is required");
		return (blockX, blockZ, output) -> {
			try (var resource = Cell.getResource()) {
				sample(heightmap, resource.get(), blockX, blockZ, output);
			}
		};
	}

	/** Samples the unmasked, world-aligned environment around the final solve lattice. */
	static ClimateRunoffControls climateRunoff(Heightmap heightmap, PreparationLattice lattice, long worldSeed,
		ArtifactFingerprint presetFingerprint, SolveControl control) {
		return climateRunoff(heightmap, lattice, worldSeed, presetFingerprint, control, null);
	}

	static ClimateRunoffControls climateRunoff(Heightmap heightmap, PreparationLattice lattice, long worldSeed,
		ArtifactFingerprint presetFingerprint, SolveControl control, LatticeClimateSamples staged) {
		var bounds = ControlBounds.enclosing(lattice.originX(), lattice.originZ(), lattice.spacing(),
			lattice.width(), lattice.height());
		String producer = "rtf-native-fluvial-heightmap-v1";
		if (control instanceof LiveSolveControl live) {
			var apron = bounds.withApron();
			int slots = Batch.apronSlots(lattice, apron, staged);
			if (slots > 0) {
				live.check();
				try (var rows = new SharedRowBatches(slots, live)) {
					var source = new Batch.Apron(lattice, apron, staged);
					source.fill(heightmap, rows, slots);
					return ClimateRunoffControls.buildParallel(worldSeed, presetFingerprint.value(), producer,
						bounds, source, live, rows);
				}
			}
		}
		// Ordinary callers and small workspaces keep the streaming scalar path.
		var levels = heightmap.levels();
		int units = levels.worldHeight;
		int seaLevel = levels.waterY;
		try (var resource = Cell.getResource()) {
			Cell cell = resource.get();
			return ClimateRunoffControls.build(worldSeed, presetFingerprint.value(), producer,
				bounds, (x, z, output) -> {
					if (staged != null && staged.read(x, z, output)) return;
					sampleTerrain(heightmap, cell, x, z);
					float heightAboveSea = cell.height * units - seaLevel;
					heightmap.applyClimate(cell, x, z, true);
					output.set(cell.temperature, cell.moisture, heightAboveSea, ClimateRunoffControls.Biome.valueOf(cell.biome.name()));
				}, control);
		}
	}

	/** Call after the heightmap has registered its terrain composites. */
	static void requireFrozenTerrainTable() throws FluvialPreparationRefusedException {
		List<String> byId = new ArrayList<>();
		TerrainType.forEach(terrain -> {
			if (terrain.getId() != byId.size()) throw new IllegalStateException("Unexpected RTF terrain id: " + terrain.getId());
			byId.add(terrain.getName());
		});
		if (!Drivers.terrainTableMatches(byId.toArray(String[]::new))) {
			throw new FluvialPreparationRefusedException(FluvialPreparationRefusedException.Kind.UNSUPPORTED_TERRAIN_TYPES,
				"REALISTIC cannot sample drivers: RTF terrain types do not match the frozen erosion table");
		}
	}

	// The terrain class, temperature and moisture compare a column's height only with the water (VolcanoPopulator, the climate),
	// and the region temperature that reads it is not taken, so the shore profile cannot change them.
	static void sample(Heightmap heightmap, Cell cell, int blockX, int blockZ, Sample output) {
		sampleTerrain(heightmap, cell, blockX, blockZ);
		output.terrainHeight = cell.height;
		int terrainClass = cell.terrain.getId();
		heightmap.applyClimate(cell, blockX, blockZ, true);
		output.set(cell.temperature, cell.moisture, terrainClass);
	}

	private static void sampleTerrain(Heightmap heightmap, Cell cell, int blockX, int blockZ) {
		cell.reset();
		heightmap.applyTerrainAboveWater(cell, blockX, blockZ);
		VolcanoPopulator.modifyVolcanoType(cell, heightmap.levels());
	}

	/** One exclusive sampling slot. Only the caller owns the coarse arrays and staged outputs. */
	final class Batch {
		private static final int SIDE = 16, SIZE = SIDE * SIDE;
		private static final int STEP = ClimateRunoffControls.STEP;
		// Same Cell, kernel and coordinate allowance as CensusProofLane, without its affine query.
		static final long BYTES = 320L * SIZE + 96L * 1024;

		private final Heightmap map;
		private final TerrainBatch terrain;
		private final Cell[] cells = new Cell[SIZE];
		private final float[] xs = new float[SIZE], zs = new float[SIZE];
		private final Sample sample = new Sample();

		Batch(Heightmap map) {
			this.map = map;
			this.terrain = map.terrainBatch(SIZE);
			for (int i = 0; i < SIZE; i++) this.cells[i] = new Cell();
		}

		void reset() {
			this.terrain.reset();
		}

		private void aboveWater(int count) {
			for (int i = 0; i < count; i++) this.cells[i].reset();
			this.terrain.filters(this.cells, this.xs, this.zs, count);
			// Only revealSeabed is part of applyTerrainAboveWater. Do not apply the shore profile.
			this.map.finishSeabed(this.cells, count);
		}

		/** The origin is the tile's first world column. The output stride belongs to the whole driver grid. */
		void grid(int originX, int originZ, int step, int width, int height, int offset, int stride,
				float[] coarseErodibility, float[] coarseRain, LatticeClimateSamples staged) {
			if (width < 1 || width > SIDE || height < 1 || height > SIDE || step < 1 || stride < width) {
				throw new IllegalArgumentException("Invalid driver tile");
			}
			int count = 0;
			for (int j = 0; j < height; j++) {
				int z = Math.toIntExact(originZ + (long) j * step);
				for (int i = 0; i < width; i++) {
					this.xs[count] = Math.toIntExact(originX + (long) i * step);
					this.zs[count++] = z;
				}
			}
			this.aboveWater(count);
			var levels = this.map.levels();
			for (int i = 0; i < count; i++) {
				Cell cell = this.cells[i];
				VolcanoPopulator.modifyVolcanoType(cell, levels);
				this.sample.terrainHeight = cell.height;
				int type = cell.terrain.getId();
				this.map.applyClimate(cell, this.xs[i], this.zs[i], true);
				this.sample.set(cell.temperature, cell.moisture, type);
				int site = offset + (i / width) * stride + i % width;
				coarseErodibility[site] = Drivers.erodibility(type);
				coarseRain[site] = Drivers.rain(this.sample.moisture(), Drivers.MOISTURE_LOW, Drivers.MOISTURE_HIGH);
				if (staged != null) staged.store(site, this.sample, cell.biome, levels.worldHeight, levels.waterY);
			}
		}

		private static int driverSize(int min, int max) {
			return (int) (((long) max - min) / STEP + 1);
		}

		static int apronSlots(PreparationLattice lattice, ControlBounds apron, LatticeClimateSamples staged) {
			long sites = (long) apron.width() * apron.height();
			long hits = staged == null ? 0 : (long) driverSize(lattice.originX(), lattice.maxX())
				* driverSize(lattice.originZ(), lattice.maxZ());
			long missing = sites - hits;
			if (sites > Integer.MAX_VALUE || missing > (Integer.MAX_VALUE - 8) / 4) return 0;
			// Preserve dense weight space. Charge all six filter arrays, packed misses, row headers
			// and hash scratch even though the sampling slots drain before the filter pass.
			long room = NativeAdaptivePreparation.climateWorkspace(lattice) - (long) lattice.nodes() * Float.BYTES
				- 24L * sites - 16L * missing - 160L * apron.height() - 16L * 1024;
			return (int) Math.clamp(room / BYTES, 0, HydrologyWorkers.capacity());
		}

		/** Only unstaged sites are materialized. The coordinator consumes them in native hash order. */
		private static final class Apron implements ClimateRunoffControls.Source {
			private final ControlBounds outer;
			private final LatticeClimateSamples staged;
			private final int first, width, height;
			private final float[] values;
			private final Biome[] biomes = Biome.values();

			Apron(PreparationLattice lattice, ControlBounds outer, LatticeClimateSamples staged) {
				this.outer = outer;
				this.staged = staged;
				this.width = staged == null ? 0 : driverSize(lattice.originX(), lattice.maxX());
				this.height = staged == null ? 0 : driverSize(lattice.originZ(), lattice.maxZ());
				int left = Math.toIntExact(((long) lattice.originX() - outer.originX()) / STEP);
				int top = Math.toIntExact(((long) lattice.originZ() - outer.originZ()) / STEP);
				this.first = top * outer.width() + left;
				int missing = Math.multiplyExact(outer.width(), outer.height()) - this.width * this.height;
				this.values = new float[Math.multiplyExact(4, missing)];
			}

			// In the compact sequence, successive skipped driver rows start outer.width - width sites apart.
			private int index(int k) {
				if (k < this.first || this.width == 0) return k;
				int skipped = Math.min(this.height, 1 + (k - this.first) / (this.outer.width() - this.width));
				return k + skipped * this.width;
			}

			void fill(Heightmap map, SharedRowBatches rows, int slots) {
				int blocks = Math.ceilDiv(this.values.length / 4, SIZE);
				Batch[] lanes = new Batch[Math.min(slots, blocks)];
				try {
					// A changed live allowance cannot assign the same slot to two concurrent tasks.
					for (int firstBlock = 0; firstBlock < blocks;) {
						int start = firstBlock, count = Math.min(4 * lanes.length, blocks - start);
						rows.forTasks(Math.min(lanes.length, count), slot -> {
							if (lanes[slot] == null) lanes[slot] = new Batch(map);
							for (int offset = slot; offset < count; offset += lanes.length) {
								this.fillBlock(lanes[slot], (start + offset) * SIZE);
							}
						});
						firstBlock += count;
					}
				} finally {
					for (var lane : lanes) if (lane != null) lane.reset();
				}
			}

			private void fillBlock(Batch batch, int start) {
				int count = Math.min(SIZE, this.values.length / 4 - start);
				for (int i = 0; i < count; i++) {
					int site = this.index(start + i);
					batch.xs[i] = this.outer.originX() + site % this.outer.width() * STEP;
					batch.zs[i] = this.outer.originZ() + site / this.outer.width() * STEP;
				}
				batch.aboveWater(count);
				var levels = batch.map.levels();
				for (int i = 0; i < count; i++) {
					Cell cell = batch.cells[i];
					VolcanoPopulator.modifyVolcanoType(cell, levels);
					float heightAboveSea = cell.height * levels.worldHeight - levels.waterY;
					batch.map.applyClimate(cell, batch.xs[i], batch.zs[i], true);
					int at = (start + i) * 4;
					this.values[at] = cell.temperature;
					this.values[at + 1] = cell.moisture;
					this.values[at + 2] = heightAboveSea;
					this.values[at + 3] = Biome.valueOf(cell.biome.name()).ordinal();
				}
			}

			@Override
			public void sample(int x, int z, ClimateRunoffControls.Sample output) {
				if (this.staged != null && this.staged.read(x, z, output)) return;
				int i = (int) (((long) x - this.outer.originX()) / STEP);
				int j = (int) (((long) z - this.outer.originZ()) / STEP);
				int site = j * this.outer.width() + i;
				// An unstaged site after a driver row skips its entire compacted interval.
				int skipped = site < this.first ? 0 : Math.min(this.height, 1 + (site - this.first) / this.outer.width());
				int at = 4 * (site - skipped * this.width);
				output.set(this.values[at], this.values[at + 1], this.values[at + 2], this.biomes[(int) this.values[at + 3]]);
			}
		}
	}

	final class Sample {
		private float terrainHeight;
		private float temperature;
		private float moisture;
		private int terrainClass;

		public Sample set(float temperature, float moisture, int terrainClass) {
			if (!Float.isFinite(temperature) || !Float.isFinite(moisture)) {
				throw new IllegalArgumentException("Fluvial driver sample is non-finite");
			}
			this.temperature = temperature;
			this.moisture = moisture;
			this.terrainClass = terrainClass;
			return this;
		}

		public float temperature() { return this.temperature; }
		float terrainHeight() { return this.terrainHeight; }
		public float moisture() { return this.moisture; }
		public int terrainClass() { return this.terrainClass; }
	}
}
