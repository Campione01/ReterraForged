package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.filter.DropletWitness;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileCost;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileFilterWitness;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView.Stage;

/** External S5P fixture. Use the original producer's settings in the test process only.
 * Neither arm runs a solver or changes any file in the world store. */
class FilterTileWitnessTest {
	private static final String MANIFEST = "d177825e90caaffc37bfebe513bf476b07ca580b83b23f3024fe5811eecae788";

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_F5_GATE42", matches = ".+")
	void originalPaddedTilesThroughGenerationAndShorePlacement() throws Exception {
		TestContexts.bootstrapMinecraft();
		Path presetFile = Path.of(System.getenv("RTF_OWNER_PRESET"));
		Path root = Path.of(System.getenv("RTF_F5_GATE42"));
		pin(presetFile, "2a5fe3a820d61702724ca81d0b15b7b67155315bc6f38fe63971ed3fd4c75556");
		var preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(Files.readString(presetFile))).getOrThrow();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		assertEquals(2, preset.filters().smoothing.iterations);
		assertEquals(0.0F, preset.filters().erosion.depositeRate);
		var id = FluvialRepository.Identity.of(preset, 42);
		assertEquals("91ebf6a1d8dd8d19871c9be81da0f4bb3c12c7a97a70681864f94e2e3439e5ae", id.inputFingerprint().value());
		assertEquals("f3a0d6061d86d2da0021844ceeb2f3cd7d3ca40e7f4864172a64e94ed3bc775f", id.settingsFingerprint().value());
		var key = new ArtifactKey(ArtifactKind.MANIFEST, WorldFluvialManifest.V3.SEMANTIC_VERSION, ArtifactFingerprint.parse(MANIFEST));
		var files = root.resolve("store/v2");
		pin(files.resolve(key.fileName()), "2dec19b105e8d1de82d36a1b8254e1f986c0c12436d82454256f6feb647370c0");
		var receipt = JsonParser.parseString(Files.readString(root.resolve("ready.json"))).getAsJsonObject();
		assertEquals(key.fileName(), receipt.get("manifest").getAsString());
		assertEquals("1668575963913437114", receipt.get("worldHash").getAsString());
		var products = receipt.getAsJsonObject("files");
		assertEquals(5, products.size());
		for (var entry : products.entrySet()) {
			assertTrue(ArtifactKey.isFileName(entry.getKey()));
			if (!entry.getKey().equals(key.fileName())) {
				pin(files.resolve(entry.getKey()), entry.getValue().getAsJsonObject().get("sha256").getAsString());
			}
		}

		try (var store = FluvialRepository.open(root.resolve("store"), key, id, 96)) {
			var island = store.overlay().islands().getFirst();
			var h = island.reader().header();
			// Keep the full original lattice bounds. Shore placement precedes adaptive
			// facts and rills, while the game is entitled to the published overlay.
			try (var raw = new FluvialReader(h, island.tiles(), island.reader().vectors())) {
				var before = new RealisticFluvialOverlay.Island(raw, (int) h.originX, (int) h.originZ,
					(int) (h.originX + (h.width - 1) * h.spacing), (int) (h.originZ + (h.height - 1) * h.spacing),
					island.riverContinents());
				var rows = compare(preset, store.overlay(), new RealisticFluvialOverlay(List.of(before), id.unitsPerNormalized()));
				assertEquals(32, rows.size());
				String prior = System.getenv("RTF_F5_PRIOR");
				if (prior != null) {
					var point = Files.readAllLines(Path.of(prior));
					assertEquals(rows.size(), point.size());
					for (int i = 0; i < rows.size(); i++) assertEquals(point.get(i), rows.get(i), "tile row " + i);
				}
				String out = System.getenv("RTF_F5_OUT");
				if (out != null) Files.write(Path.of(out, "tiles.tsv"), rows);
			}
		}
	}

	private static void pin(Path path, String expected) throws IOException {
		try (var stream = new DigestInputStream(Files.newInputStream(path), ArtifactFingerprint.sha256())) {
			stream.transferTo(OutputStream.nullOutputStream());
			assertEquals(expected, HexFormat.of().formatHex(stream.getMessageDigest().digest()), path::toString);
		}
	}

	// Hide just the concrete recipe class from the batch planner. Its unrecognized
	// recipe path calls applyTerrainForFilters for each original coordinate.
	private static Heightmap point(Heightmap map) {
		return new Heightmap(map.terrain()::apply, map.region(), map.continent(), map.climate(), map.levels(),
			map.controlPoints(), map.terrainFrequency(), map.beachNoise(), map.fakeWaterBiomeResolver(),
			map.skipsIslandRivers(), map.shoreDepth(), map.unclampedSeabed(), map.coastalProfile(), map.oceanCoverage());
	}

	private static List<String> compare(Preset preset, RealisticFluvialOverlay published, RealisticFluvialOverlay unrefined)
			throws ReflectiveOperationException {
		var rows = new ArrayList<String>();
		var noise = TestContexts.noise(preset);
		var game = GeneratorContext.makeUncached(preset, noise, 42, 3, 2, 2, published);
		var terrain = GeneratorContext.makeUncached(preset, noise, 42, 3, 2, 2, null);
		var reference = new DropletWitness(game, Size.blocks(3, 2));
		var shore = new ShoreFilters(terrain);
		try {
			var gameBase = new TileGenerator(point(game.generator.getHeightmap()), reference, 3, 2, 2, published);
			var gameA = new TileFilterWitness(game, gameBase);
			var gameB = new TileFilterWitness(game, game.generator);
			var shoreA = new TileGenerator(point(terrain.generator.getHeightmap()), reference, 3, 2, 2);
			var shoreB = new TileGenerator(terrain.generator.getHeightmap(), shore, 3, 2, 2);
			for (int z = 146; z <= 149; z++) {
				for (int x = 154; x <= 157; x++) {
					String at = x + "," + z;
					try (var expected = gameA.generate(x, z); var actual = gameB.generate(x, z)) {
						TileFilterWitness.compare(gameA.sample(), gameB.sample(), "game " + at);
						String composed = TileFilterWitness.composed(actual);
						assertEquals(TileFilterWitness.composed(expected), composed, "composed " + at);
						rows.add(recordTile(Stage.PUBLISHED, x, z, reference, gameB.sample(), composed,
							TileFilterWitness.retainedBytes(gameB.selected())));
					}

					var a = new TileCost();
					var b = new TileCost();
					try (var expected = shoreA.generatePlacementBase(x, z, unrefined, () -> {}, a);
							var actual = shoreB.generatePlacementBase(x, z, unrefined, () -> {}, b)) {
						TileFilterWitness.compare(a, b, "placement " + at);
						rows.add(recordTile(Stage.FINAL, x, z, reference, b, "NA", TileFilterWitness.retainedBytes(shore)));
					}
				}
			}
			TileFilterWitness.assertTerrainPath(gameBase, false);
			TileFilterWitness.assertTerrainPath(shoreA, false);
			TileFilterWitness.assertTerrainPath(game.generator, true);
			TileFilterWitness.assertTerrainPath(shoreB, true);
			return rows;
		} finally {
			shore.close();
			reference.close();
			game.close();
			terrain.close();
		}
	}

	// One physical generation per entry/coordinate. Exclude timing from byte comparisons.
	private static String recordTile(Stage stage, int x, int z, DropletWitness witness, TileCost cost,
			String composed, long retainedBytes) {
		assertEquals(36_000, witness.drops());
		return String.join("\t", stage.name(), Integer.toString(x), Integer.toString(z),
			Integer.toString(witness.drops()), Integer.toString(witness.steps()), Integer.toString(witness.uphill()),
			cost.inputHash(), cost.markHash(), cost.heightHash(), cost.outputHash(), composed, Long.toString(retainedBytes));
	}
}
