package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static java.lang.Double.doubleToRawLongBits;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.*;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Fixed, already certified sites. This exercises the real seed renderer, not a new island solve.
 * The historical trace is a separate arm. Report its agreement per page, never infer a lake
 * decision from a page hit or a missing candidate from an omitted log row. */
class NativeShorePrefetchTest {
	private record Tile(int x, int z) {
		static Tile of(WetColumn c) { return new Tile(Math.floorDiv(c.x(), 128), Math.floorDiv(c.z(), 128)); }
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_F11_GATE42", matches = ".+")
	void replayCertifiedSitesAgainstTheUnrefinedSeedRenderer(@TempDir Path temporary) throws Exception {
		TestContexts.bootstrapMinecraft();
		var owner = Path.of(System.getenv("RTF_OWNER_PRESET"));
		var preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(Files.readString(owner))).getOrThrow();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		var identity = FluvialRepository.Identity.of(preset, 42);
		var key = new ArtifactKey(ArtifactKind.MANIFEST, WorldFluvialManifest.V3.SEMANTIC_VERSION,
			ArtifactFingerprint.parse("d177825e90caaffc37bfebe513bf476b07ca580b83b23f3024fe5811eecae788"));
		var root = Path.of(System.getenv("RTF_F11_GATE42")).resolve("store");
		try (var store = FluvialRepository.open(root, key, identity, 96)) {
			var island = store.overlay().islands().getFirst();
			var reader = island.reader();
			var wet = reader.adaptiveFacts().lakeShore().columns();
			assertEquals(265, wet.size());
			assertSensitiveTiles(wet, reader.header().read.lakeStrip);
			var sites = wet.stream().filter(c -> c.lake() == 19 || c.lake() == 39).toList();
			assertEquals(19, sites.stream().filter(c -> c.lake() == 19).count());
			assertEquals(18, sites.stream().filter(c -> c.lake() == 39).count());
			assertEquals(19, sites.stream().map(Tile::of).distinct().count());

			// The raster includes the certified joins. Omit all facts and rills added after SHORE.
			var h = reader.header();
			try (var joined = new FluvialReader(h, island.tiles(), reader.vectors())) {
				var bare = new RealisticFluvialOverlay.Island(joined, (int) h.originX, (int) h.originZ,
					(int) (h.originX + (h.width - 1) * h.spacing), (int) (h.originZ + (h.height - 1) * h.spacing),
					island.riverContinents());
				var placement = new RealisticFluvialOverlay(List.of(bare), identity.unitsPerNormalized());
				render(preset, joined, reader, placement, sites, temporary);
			}
			matchPages(temporary, sites);
		}
	}

	private static void assertSensitiveTiles(List<WetColumn> wet, double radius) {
		var grid = HybridPublication.ShoreGrid.enclosing(wet, radius, 128, SolveControl.NONE);
		var bits = new long[grid.words()];
		grid.index(wet, radius, 128, bits, SolveControl.NONE);
		Set<Tile> expected = new HashSet<>();
		int reach = Math.max(1, (int) Math.ceil(radius));
		for (var c : wet) {
			for (int dz = -reach; dz <= reach; dz++) {
				for (int dx = -reach; dx <= reach; dx++) {
					if (dx * dx + dz * dz <= Math.max(1, radius * radius)) {
						expected.add(new Tile(Math.floorDiv(c.x() + dx, 128), Math.floorDiv(c.z() + dz, 128)));
					}
				}
			}
		}
		assertEquals(153, expected.size());
		for (var tile : expected) assertTrue(grid.contains(bits, tile.x, tile.z));
		assertEquals(expected.size(), java.util.Arrays.stream(bits).map(Long::bitCount).sum());
	}

	private static void render(Preset preset, FluvialReader joined, FluvialReader finalReader,
			RealisticFluvialOverlay overlay, List<WetColumn> sites, Path temporary) {
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 2, 4, null);
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 4);
		// Only the ownership classification is consumed at these certified sites.
		// No claim about other epoch cells or reconstructed runoff.
		var source = new Source() {
			@Override public Site exactSample(int x, int z) {
				assertTrue(joined.owned(x, z));
				return new Site(x, z, new Sample(Float.NaN, Double.NaN), Kind.OWNED,
					Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
			}
			@Override public Coverage coverage(Bounds support) { throw new AssertionError(); }
			@Override public Crossing crossing(Leaf from, Leaf to) { throw new AssertionError(); }
		};
		try (var price = new UnitPriceTrace(BlockCompositionAssembly.Lease.none(), "42\tgate42\twitness\t22",
					layout, 2, "fast", temporary);
				var rows = new RowParallel(2);
				var survey = new NativePublicationSurvey(terrain, overlay, layout, source, bounds -> {
					for (int z = bounds.z0(); z < bounds.z1(); z++) {
						for (int x = bounds.x0(); x < bounds.x1(); x++) if (!joined.owned(x, z)) return false;
					}
					return true;
				}, rows, SolveControl.NONE, bytes -> true, price.view("SHORE_BATCH"))) {
			var plan = survey.shoreline();
			for (var site : sites) plan.seed(site.x(), site.z(), site.level());
			plan.renderSeeds();
			var expected = new BlockSample();
			var actual = new BlockSample();
			for (var site : sites) {
				double base = plan.height(site.x(), site.z());
				assertEquals(doubleToRawLongBits(site.base()), doubleToRawLongBits(base), site::toString);
				finalReader.sample(site.x(), site.z(), site.base(), expected);
				finalReader.sample(site.x(), site.z(), base, actual);
				assertEquals(site.lake(), actual.lake);
				assertEquals(BlockSample.LAKE, actual.landform);
				assertEquals(doubleToRawLongBits(site.level()), doubleToRawLongBits(actual.water));
				assertEquals(doubleToRawLongBits(expected.height), doubleToRawLongBits(actual.height));
				assertEquals(doubleToRawLongBits(site.bed()),
					doubleToRawLongBits(Math.min(base, site.level() - joined.header().read.edgeDepth)));
			}
		} finally {
			terrain.close();
		}
	}

	private static Map<Tile, List<String>> hashes(Path file, Set<Tile> tiles) throws IOException {
		Map<Tile, List<String>> found = new HashMap<>();
		try (var rows = Files.newBufferedReader(file)) {
			rows.readLine();
			for (String row; (row = rows.readLine()) != null;) {
				String[] fields = row.split("\t", 24);
				if (!fields[5].equals("SHORE_BATCH")) break;
				var tile = new Tile(Integer.parseInt(fields[13]), Integer.parseInt(fields[14]));
				if (!tiles.contains(tile)) continue;
				assertEquals("1", fields[6]);
				assertEquals("1", fields[7]);
				assertEquals("SHORE", fields[8]);
				assertEquals("PLAN", fields[10]);
				assertEquals("fast", fields[11]);
				assertEquals("FULL", fields[12]);
				assertEquals("128", fields[15]);
				assertEquals("32", fields[16]);
				assertNull(found.put(tile, List.of(fields[18], fields[19], fields[21], fields[22])));
			}
		}
		assertEquals(tiles, found.keySet());
		return found;
	}

	private static void matchPages(Path temporary, List<WetColumn> sites) throws IOException {
		Set<Tile> tiles = new HashSet<>();
		for (var site : sites) tiles.add(Tile.of(site));
		var old = hashes(Path.of(System.getenv("RTF_F11_HISTORY")), tiles);
		var current = hashes(temporary.resolve("unitprice-tiles.tsv"), tiles);
		var results = new ArrayList<String>();
		results.add("tileX\ttileZ\tarm\tinput\tmarks\theight\toutput");
		int same = 0;
		for (var tile : sites.stream().map(Tile::of).distinct().toList()) {
			var prefix = tile.x + "\t" + tile.z + "\t";
			results.add(prefix + "Combo3N\t" + String.join("\t", old.get(tile)));
			results.add(prefix + "gate42\t" + String.join("\t", current.get(tile)));
			if (old.get(tile).equals(current.get(tile))) same++;
		}
		System.out.println("SHORE_HISTORY_MATCH " + same + "/" + tiles.size());
		String out = System.getenv("RTF_F11_OUT");
		if (out != null) Files.write(Path.of(out, "history.tsv"), results);
	}
}
