package raccoonman.reterraforged.gate;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.cell.continent.advanced.SkippedCells;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * Gate G0: the cells RTF computes with REALISTIC off, through every path the world reads them, must stay bit-identical to
 * the reference commit. Paths: direct Heightmap.apply (with and without climate), cached tiles, zoomed preview tiles,
 * WorldLookup with the tile present and absent, and the CellSampler fields the biome source reads.
 */
class CellTileGateTest {
	static final List<Fixture> PRESETS = List.of(
		new Fixture("rtf_default", Presets::makeRTFDefault, 16),
		new Fixture("legacy_default", Presets::makeLegacyDefault, 0),
		new Fixture("legacy_vanillaish", Presets::makeLegacyVanillaish, 0),
		new Fixture("legacy_beautiful", Presets::makeLegacyBeautiful, 0),
		new Fixture("legacy_lite", Presets::makeLegacyLite, 0),
		new Fixture("legacy_huge_biomes", Presets::makeLegacyHugeBiomes, 0)
		// Presets.makeLegacy1_18 throws UnsupportedOperationException("TODO") at the reference commit.
	);
	static final int[] SEEDS = { 0, -1640531527 };
	/** Extra seeds run on the default preset only. */
	static final int[] DEFAULT_PRESET_SEEDS = { 42, Integer.MIN_VALUE };

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void cellsMatchTheReferenceWithRealisticOff() throws Exception {
		Map<String, String> entries = new LinkedHashMap<>();
		for (Fixture fixture : PRESETS) {
			for (int seed : SEEDS) {
				sample(fixture, seed, entries);
			}
		}
		for (int seed : DEFAULT_PRESET_SEEDS) {
			sample(PRESETS.get(0), seed, entries);
		}
		GateGolden.check("g0-cells", entries);
	}

	/**
	 * Second golden of the cell gate: Heightmap.apply over several continent cells in every direction, hashing only the
	 * points whose continent cell is not skipped. Skipped continents are ocean, and whatever the world builds on them is
	 * not part of this reference; every kept continent must stay bit-identical.
	 */
	@Test
	void cellsOnContinentsThatAreNotSkippedMatchTheReference() throws Exception {
		Map<String, String> entries = new LinkedHashMap<>();
		for (Fixture fixture : PRESETS) {
			for (int seed : SEEDS) {
				sampleKept(fixture, seed, entries);
			}
		}
		for (int seed : DEFAULT_PRESET_SEEDS) {
			sampleKept(PRESETS.get(0), seed, entries);
		}
		GateGolden.check("g0-cells-kept-continents", entries);
	}

	/** Half the width of the sampled square, in tectonic cells (one cell is four continent scales wide). */
	static final int KEPT_RADIUS_CELLS = 5;

	static void sampleKept(Fixture fixture, int seed, Map<String, String> entries) {
		String key = fixture.name() + "/" + seed + "/";
		Preset preset = TestContexts.legacyTerrain(fixture.preset().get(), fixture.legacyShoreDepth());
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), seed, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false);
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			Continent continent = heightmap.continent();
			int step = preset.world().continent.continentScale;
			int steps = KEPT_RADIUS_CELLS * 4;
			CellHashes kept = new CellHashes();
			Set<Long> keptContinents = new HashSet<>();
			Set<Long> skippedContinents = new HashSet<>();
			int skippedPoints = 0;
			Cell cell = new Cell();
			for (int z = -steps; z <= steps; z++) {
				for (int x = -steps; x <= steps; x++) {
					float worldX = x * step + 7;
					float worldZ = z * step + 3;
					heightmap.apply(cell.reset(), worldX, worldZ, true);
					long center = PosUtil.pack(cell.continentX, cell.continentZ);
					if (SkippedCells.isSkipped(continent, worldX, worldZ)) {
						skippedPoints++;
						skippedContinents.add(center);
					} else {
						kept.add(cell);
						keptContinents.add(center);
					}
				}
			}
			entries.put(key + "sampled", "canSkip=" + SkippedCells.canSkip(continent) + " keptPoints=" + kept.count + " skippedPoints=" + skippedPoints
				+ " keptContinents=" + keptContinents.size() + " skippedContinents=" + skippedContinents.size());
			entries.put(key + "kept", kept.describe());
		} finally {
			context.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	static void sample(Fixture fixture, int seed, Map<String, String> entries) {
		String key = fixture.name() + "/" + seed + "/";
		Preset preset = TestContexts.legacyTerrain(fixture.preset().get(), fixture.legacyShoreDepth());
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), seed, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false);
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			long center = heightmap.continent().getNearestCenter(0, 0);
			int centerX = PosUtil.unpackLeft(center);
			int centerZ = PosUtil.unpackRight(center);

			entries.put(key + "apply", direct(heightmap, centerX, centerZ).describe());

			int centerTileX = context.cache.chunkToTile(centerX >> 4);
			int centerTileZ = context.cache.chunkToTile(centerZ >> 4);
			CellHashes tiles = new CellHashes();
			for (int dz = -1; dz <= 1; dz++) {
				for (int dx = -1; dx <= 1; dx++) {
					context.cache.provide(centerTileX + dx, centerTileZ + dz).iterate((cell, x, z) -> tiles.add(cell));
				}
			}
			entries.put(key + "tile", tiles.describe());

			CellHashes zoomed = new CellHashes();
			for (float zoom : new float[] { 1.0F, 32.0F }) {
				try (Tile tile = context.generator.generateZoomed(centerX, centerZ, zoom, zoom == 1.0F).join()) {
					tile.iterate((cell, x, z) -> zoomed.add(cell));
				}
			}
			entries.put(key + "zoomed", zoomed.describe());

			WorldLookup lookup = context.lookup;
			Tile centerTile = context.cache.provide(centerTileX, centerTileZ);
			int tileSize = centerTile.getBlockSize().size();
			int tileMinX = centerTileX * tileSize;
			int tileMinZ = centerTileZ * tileSize;
			CellHashes cached = new CellHashes();
			CellHashes uncached = new CellHashes();
			Cell cell = new Cell();
			for (int z = 0; z < tileSize; z += 4) {
				for (int x = 0; x < tileSize; x += 4) {
					lookup.applyCell(cell.reset(), tileMinX + x, tileMinZ + z, false, true);
					cached.add(cell);
				}
			}
			// Tiles far from the generated ones are never present: these lookups take the uncached path.
			int farX = centerX + 40_000;
			int farZ = centerZ - 40_000;
			for (int z = 0; z < 24; z++) {
				for (int x = 0; x < 24; x++) {
					lookup.applyCell(cell.reset(), farX + x * 97, farZ + z * 97, false, true);
					uncached.add(cell);
				}
			}
			entries.put(key + "lookup_cached", cached.describe());
			entries.put(key + "lookup_uncached", uncached.describe());

			StringBuilder fields = new StringBuilder();
			for (CellSampler.Field field : CellSampler.Field.values()) {
				// The reference commit does not have the fields of the biome management.
				if (field.ordinal() >= CellSampler.Field.TERRITORY.ordinal()) continue;
				CellSampler sampler = new CellSampler(() -> lookup, field);
				long hash = CellHashes.FNV_OFFSET;
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						hash = CellHashes.mix(hash, Double.doubleToRawLongBits(sampler.compute(new DensityFunction.SinglePointContext(tileMinX + x * 8, 64, tileMinZ + z * 8))));
						hash = CellHashes.mix(hash, Double.doubleToRawLongBits(sampler.compute(new DensityFunction.SinglePointContext(farX + x * 131, 64, farZ + z * 131))));
					}
				}
				fields.append(fields.length() == 0 ? "" : " ").append(field.getSerializedName()).append('=').append(String.format("%016x", hash));
			}
			entries.put(key + "sampler", fields.toString());
		} finally {
			context.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	private static CellHashes direct(Heightmap heightmap, int centerX, int centerZ) {
		CellHashes hashes = new CellHashes();
		Cell cell = new Cell();
		for (int z = -8; z <= 8; z++) {
			for (int x = -8; x <= 8; x++) {
				heightmap.apply(cell.reset(), centerX + x * 1024 + 7, centerZ + z * 1024 + 3, true);
				hashes.add(cell);
			}
		}
		return hashes;
	}

	record Fixture(String name, Supplier<Preset> preset, int legacyShoreDepth) {
	}
}
