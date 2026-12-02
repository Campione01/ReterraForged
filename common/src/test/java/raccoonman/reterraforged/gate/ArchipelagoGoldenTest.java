package raccoonman.reterraforged.gate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;

/**
 * Pinned cells of the archipelago, which the G0 presets leave switched off. "islands-legacy" was written at 8571e88, before
 * the island generation mode existed: every archipelago preset that keeps the LEGACY mode must stay bit-identical to it.
 * "islands-enhanced" pins the ENHANCED mode over the same windows. Windows: a coarse overview around the continent centre nearest the origin, and the close windows of pictures 270, 272 and
 * 274, through Heightmap.apply and through zoomed tiles.
 */
class ArchipelagoGoldenTest {
	static final int[] SEEDS = { 0, 1, 2, 42 };
	/** Origins of the close windows of pictures 270, 272 and 274 (seeds 0, 1, 2); seed 42 uses its overview centre. */
	static final int[][] CLOSE = { { 7310, 3600 }, { -10038, -5220 }, { -7280, -5738 }, null };
	static final int OVERVIEW_SPACING = 192;
	static final int OVERVIEW_SIZE = 128;
	static final int CLOSE_SPACING = 8;
	static final int CLOSE_SIZE = 256;

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void legacyArchipelagoMatchesTheReference() throws Exception {
		Map<String, String> entries = new LinkedHashMap<>();
		for (Variant variant : legacyVariants()) {
			for (int i = 0; i < SEEDS.length; i++) {
				sample(variant, SEEDS[i], CLOSE[i], entries);
			}
		}
		GateGolden.check("islands-legacy", entries);
	}

	/** Pins the ENHANCED archipelago, including its transition to the continent. */
	@Test
	void enhancedArchipelagoMatchesThePinnedPort() throws Exception {
		Map<String, String> entries = new LinkedHashMap<>();
		for (Variant variant : enhancedVariants()) {
			for (int i = 0; i < SEEDS.length; i++) {
				sample(variant, SEEDS[i], CLOSE[i], entries);
			}
		}
		GateGolden.check("islands-enhanced", entries);
	}

	static List<Variant> enhancedVariants() {
		return List.of(
			new Variant("default", island -> {
				island.enableArchipelago = true;
				island.generationMode = IslandGenerationMode.ENHANCED;
			}),
			new Variant("tuned", island -> {
				tune(island);
				island.generationMode = IslandGenerationMode.ENHANCED;
				island.mushroomIslandChance = 0.3F;
			})
		);
	}

	static List<Variant> legacyVariants() {
		return List.of(
			new Variant("default", island -> {
				island.enableArchipelago = true;
				island.generationMode = IslandGenerationMode.LEGACY;
			}),
			new Variant("tuned", island -> {
				tune(island);
				island.generationMode = IslandGenerationMode.LEGACY;
			})
		);
	}

	/** Moves every island slider off its default so each branch of the populator runs. */
	static void tune(IslandSettings island) {
		island.enableArchipelago = true;
		island.islandDensity = 0.8F;
		island.islandSize = 320.0F;
		island.islandHeight = 0.7F;
		island.islandBaseScale = 0.6F;
		island.islandVerticalScale = 1.6F;
		island.islandHorizontalScale = 1.3F;
		island.mountainChance = 0.7F;
		island.volcanoChance = 0.4F;
		island.offshoreDepth = 0.8F;
		island.beachWidth = 0.3F;
		island.beachCoverage = 0.6F;
	}

	static void sample(Variant variant, int seed, int[] close, Map<String, String> entries) {
		String key = variant.name() + "/" + seed + "/";
		Preset preset = Presets.makeRTFDefault();
		// The island goldens are references of the island populators from before the shore slope existed.
		TestContexts.legacyTerrain(preset, 0);
		variant.change().accept(preset.island());
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), seed, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false);
		try {
			Heightmap heightmap = context.generator.getHeightmap();
			long center = heightmap.continent().getNearestCenter(0, 0);
			int centerX = PosUtil.unpackLeft(center);
			int centerZ = PosUtil.unpackRight(center);
			int half = OVERVIEW_SIZE * OVERVIEW_SPACING / 2;
			entries.put(key + "overview", grid(heightmap, centerX - half, centerZ - half, OVERVIEW_SPACING, OVERVIEW_SIZE));

			int closeX = close != null ? close[0] : centerX;
			int closeZ = close != null ? close[1] : centerZ;
			entries.put(key + "close", grid(heightmap, closeX, closeZ, CLOSE_SPACING, CLOSE_SIZE));

			int middle = CLOSE_SIZE * CLOSE_SPACING / 2;
			CellHashes zoomed = new CellHashes();
			for (float zoom : new float[] { 2.0F, 16.0F }) {
				try (Tile tile = context.generator.generateZoomed(closeX + middle, closeZ + middle, zoom, true).join()) {
					tile.iterate((cell, x, z) -> zoomed.add(cell));
				}
			}
			entries.put(key + "zoomed", zoomed.describe());
		} finally {
			context.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	static String grid(Heightmap heightmap, int originX, int originZ, int spacing, int size) {
		CellHashes hashes = new CellHashes();
		Cell cell = new Cell();
		int islands = 0;
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				heightmap.apply(cell.reset(), originX + x * spacing, originZ + z * spacing, true);
				hashes.add(cell);
				if (cell.terrain.getName().startsWith("island") || cell.terrain.getName().equals("mushroom_fields")) {
					islands++;
				}
			}
		}
		return "islandCells=" + islands + " " + hashes.describe();
	}

	record Variant(String name, Consumer<IslandSettings> change) {
	}
}
