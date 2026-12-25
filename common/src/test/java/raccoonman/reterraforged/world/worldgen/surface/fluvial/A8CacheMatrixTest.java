package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.surface.fluvial.A8ShoreFixture.tile;
import static raccoonman.reterraforged.world.worldgen.surface.fluvial.A8ShoreFixture.tileAt;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIf;

import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSamples;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TestTiles;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.feature.ErodeFeatureDesertTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CertifiedShorePlacementTest.RowReads;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;
import raccoonman.reterraforged.world.worldgen.structure.rule.CacheMatrixStructureProbe;

/**
 * Outside the delivery gate run with RTF_A8_RUN pointing at the v25 seed-14 run (parent of product),
 * RTF_OWNER_PRESET at its editor JSON, and RTF_CACHE_REPORT at a writable result directory.
 * RTF_A8_REFERENCE_CLASSES is optional and requires a compatible overlay and treasure predicate.
 * The archived afee9157 classes predate v25 and are not a reference for this release.
 * Both tests share one traversal. The two sampler paths each start in the named cache state.
 * No solver, game, fake lookup results, or change to the production cache. Drop real entries, retaining the same
 * Tile.Chunk as a live NoiseChunk would. The carver ground is held at the original filtered floors.
 */
@EnabledIf("raccoonman.reterraforged.world.worldgen.surface.fluvial.A8ShoreFixture#enabled")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class A8CacheMatrixTest {
	enum State { HOT, OWNER_ONLY, EMPTY }

	/** Observe the production path, including every conditional lookup made inside plan. */
	private static final class Trace extends WorldLookup {
		final A8ShoreFixture fixture;
		final GeneratorContext context;
		final Set<ChunkPos> tiles = new HashSet<>();
		final Map<Long, String> reads = new LinkedHashMap<>();
		ChunkPos owner;
		State state;
		boolean planning;
		boolean sampling;
		CellSamples samples;
		final Set<Long> acquired = new HashSet<>();

		Trace(A8ShoreFixture fixture, GeneratorContext context) {
			super(context);
			this.fixture = fixture;
			this.context = context;
		}

		@Override
		public boolean applyCell(Cell cell, int x, int z, boolean load, boolean climate) {
			// Only the reference forces its reads hot. Every candidate read uses the original load argument.
			boolean hit = super.applyCell(cell, x, z, context != fixture.context || load, climate);
			ChunkPos t = tileAt(x, z);
			boolean present = state == State.HOT || state == State.OWNER_ONLY && owner.equals(t);
			if (sampling) {
				if (!hit) throw new AssertionError("Unfiltered generator sample at " + x + "," + z + " in " + state);
				if (!present) acquired.add(t.toLong());
			} else if (hit != present) {
				throw new AssertionError("Unexpected cache state " + state + " at " + x + "," + z + " hit=" + hit);
			}
			if (planning) {
				tiles.add(t);
				if (fixture.refined.contains(ChunkPos.asLong(x, z))) {
					reads.put(ChunkPos.asLong(x, z), water(fixture.context, cell));
				}
			}
			return hit;
		}

		// The direct samplers start in the named cache state too, without what they read in the last one.
		void beginSampling() {
			samples = new CellSamples(true, null);
			sampling = true;
		}

		@Override
		public CellSamples samples() {
			return samples;
		}

		void restoreState() {
			// A forced lookup returns true even on first acquisition. Remove only the tiles
			// acquired by this grid so the next consumer still sees the original misses.
			RealIslandCacheMatrixTest.dropAll(context.cache, acquired);
			acquired.clear();
		}
	}

	private record Key(String metric, int x, Integer y, int z) {}

	private static final class Snapshot implements CacheMatrixSamplers.Output {
		final Map<Key, Object> values = new LinkedHashMap<>();
		int water, seals, wetted;

		@Override
		public void put(String metric, int x, int z, Object value) {
			values.put(new Key(metric, x, null, z), value);
		}

		void plan(WaterPlan plan) {
			for (int i = 0; i < WaterPlan.COLUMNS; i++) {
				int x = plan.minBlockX() + i % 16, z = plan.minBlockZ() + i / 16;
				if (plan.hasWater(i)) {
					put("column", x, z, plan.type(i) + "/" + plan.landform(i) + "/" + plan.bed(i) + "/" + plan.surface(i)
						+ "/" + plan.keepsLiquid(i));
					int y = plan.bed(i);
					for (byte code : plan.profile(i)) {
						values.put(new Key("water", x, ++y, z), code + "/level=" + WaterPlan.level(code));
						water++;
					}
				}
				for (int y = plan.sealBottom(i); y <= plan.sealTop(i); y++) {
					values.put(new Key("seal", x, y, z), true);
					seals++;
				}
			}
		}
	}

	private A8ShoreFixture fixture;
	private Trace trace;
	private CacheMatrixStructureProbe rules;
	private Climate.ParameterList<ResourceKey<Biome>> table;
	private int waterDifferences, samplerDifferences, hotDifferences, wetControls;
	private int referenceChunks, referenceColumns, crossReaders;
	private final Map<String, Integer> compared = new java.util.TreeMap<>();
	private Trace previous;
	private final Map<WetColumn, String> hotShore = new HashMap<>();

	@BeforeAll
	void runMatrix() throws Exception {
		Path directory = A8ShoreFixture.reportDirectory();
		String original = System.getenv("RTF_A8_REFERENCE_CLASSES");
		try (var island = A8ShoreFixture.open(); var report = new Report(directory)) {
			fixture = island;
			String sites = System.getenv("RTF_A8_READ_SITES");
			if (sites != null) countShoreReads(Path.of(sites), directory.resolve("shore-reads.tsv"));
			table = RealIslandFreezerCacheTest.overworld();
			island.overlay.bindLandTemperature(FluvialBiomeTableTest.vanillaLand(table));
			rules = new CacheMatrixStructureProbe();
			island.select(directory);
			trace = new Trace(island, island.context);
			island.context.lookup = trace;
			Map<ChunkPos, List<ChunkPos>> groups = new LinkedHashMap<>();
			for (ChunkPos p : island.chunks.keySet()) groups.computeIfAbsent(tile(p), k -> new ArrayList<>()).add(p);
			// The full shore census also covers columns whose owner chunks are not in the two comparison cohorts.
			for (WetColumn s : island.shores) groups.computeIfAbsent(tileAt(s.x(), s.z()), k -> new ArrayList<>());
			try (var reference = original == null ? null : new A8HotReference(island, Path.of(original))) {
				if (reference != null) {
					previous = new Trace(island, reference.context);
					previous.state = State.HOT;
					reference.context.lookup = previous;
				}
				for (var group : groups.entrySet()) measure(group.getKey(), group.getValue(), report, reference);
			}
			assertEquals(island.shores.size(), hotShore.size());
			assertEquals(A8ShoreFixture.PER_COHORT, wetControls, "Each control must actually contain settled water");
			assertEquals(A8ShoreFixture.PER_COHORT, crossReaders, "Every shore chunk must read refined columns across a tile seam");
			if (previous != null) {
				assertEquals(island.chunks.size(), referenceChunks);
				assertEquals(island.shores.size(), referenceColumns);
				try (var out = Files.newBufferedWriter(directory.resolve("hot-comparison.tsv"))) {
					out.write("metric\titems\n");
					for (var entry : compared.entrySet()) out.write(entry.getKey() + "\t" + entry.getValue() + "\n");
					out.write("shoreColumns\t" + referenceColumns + "\nchunks\t" + referenceChunks + "\ndifferences\t" + hotDifferences + "\n");
				}
			}
		}
	}

	// One untimed pass over the fixed ReadArm inputs, before any concurrent generation.
	// Compare its substituted base to the actual placement API and detach the probe before the matrix.
	private void countShoreReads(Path sites, Path output) throws Exception {
		Map<Long, WetColumn> certified = new HashMap<>();
		for (WetColumn wet : fixture.shores) certified.put(ChunkPos.asLong(wet.x(), wet.z()), wet);
		var reader = fixture.reader;
		var map = fixture.context.generator.getHeightmap();
		Cell terrain = new Cell();
		BlockSample ordinary = new BlockSample(), placement = new BlockSample();
		try (var probe = new RowReads(reader.adaptiveFacts().lakeShore()); var out = Files.newBufferedWriter(output)) {
			out.write("group\tchunkX\tchunkZ\towned\tunattached\trefined\tchangedBase\tordinaryRowReads\tplacementRowReads\n");
			var lines = Files.readAllLines(sites);
			for (String line : lines.subList(1, lines.size())) {
				String[] fields = line.split("\t");
				int cx = Integer.parseInt(fields[1]), cz = Integer.parseInt(fields[2]);
				int owned = 0, unattached = 0, refined = 0, changedBase = 0, a = 0, b = 0;
				for (int k = 0; k < 256; k++) {
					int x = 16 * cx + k % 16, z = 16 * cz + k / 16;
					map.applyLatticeTerrain(terrain.reset(), x, z);
					double raw = terrain.height * fixture.context.levels.worldHeight;
					WetColumn wet = certified.get(ChunkPos.asLong(x, z));
					double base = wet == null ? raw : wet.base();
					if (wet != null) refined++;
					if (Double.doubleToRawLongBits(base) != Double.doubleToRawLongBits(raw)) changedBase++;
					reader.sample(x, z, base, ordinary);
					a += probe.take();
					double used = reader.sampleForPlacement(x, z, raw, placement);
					b += probe.take();
					if (ordinary.owned) owned++;
					if (reader.unattachedAt(x, z)) unattached++;
					assertEquals(Double.doubleToRawLongBits(base), Double.doubleToRawLongBits(used));
					assertEquals(ordinary.landform, placement.landform);
					assertEquals(ordinary.height, placement.height);
					assertEquals(ordinary.bed, placement.bed);
					assertEquals(ordinary.water, placement.water);
				}
				out.write(fields[0] + "\t" + cx + "\t" + cz + "\t" + owned + "\t" + unattached + "\t" + refined
					+ "\t" + changedBase + "\t" + a + "\t" + b + "\n");
			}
		}
	}

	@Test
	void publishedShoreAndOrdinaryWaterAreCacheIndependent() {
		assertEquals(0, hotDifferences, "HOT changed compared with the reference overlay");
		assertEquals(0, waterDifferences, "Shore, water plan, shield, guard or structure reads differ. See differences.tsv and shore.tsv");
	}

	@Test
	void vanillaSamplerInputsAreCacheIndependent() {
		assertEquals(0, samplerDifferences, "CellSampler and CacheChunk differences. See differences.tsv");
	}

	private void measure(ChunkPos owner, List<ChunkPos> chunks, Report report, A8HotReference reference) throws Exception {
		var context = fixture.context;
		trace.owner = owner;
		var neighbors = new HashSet<Long>();
		int radius = chunks.isEmpty() ? 0 : 1; // 73 blocks cannot reach past the next 128-block tile.
		var cpu = ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class);
		for (int z = owner.z - radius; z <= owner.z + radius; z++) {
			for (int x = owner.x - radius; x <= owner.x + radius; x++) {
				long start = cpu.getProcessCpuTime();
				context.cache.provide(x, z);
				report.tiles.write(owner.x + "\t" + owner.z + "\t" + x + "\t" + z + "\t" + (cpu.getProcessCpuTime() - start) + "\n");
				if (x != owner.x || z != owner.z) neighbors.add(ChunkPos.asLong(x, z));
			}
		}
		Tile local = context.cache.provide(owner.x, owner.z);
		Map<ChunkPos, Tile.Chunk> held = new HashMap<>();
		for (ChunkPos p : chunks) held.put(p, local.getChunkReader(p.x, p.z));
		// Begin the treasure operation while the center tile is available. Apply the retained
		// predicate after each eviction, with vanilla rejecting so that the shore rule actually runs.
		Map<ChunkPos, Predicate<Holder<Biome>>> treasure = new HashMap<>();
		for (ChunkPos p : chunks) treasure.put(p, rules.treasureBiomes(context, p, biome -> false));
		Map<ChunkPos, Snapshot> baseline = new HashMap<>();
		for (State state : State.values()) {
			if (state == State.OWNER_ONLY) RealIslandCacheMatrixTest.dropAll(context.cache, neighbors);
			if (state == State.EMPTY) {
				var readers = TestTiles.readers(owner.x, owner.z);
				for (ChunkPos reader : readers) {
					if (reader == readers.getLast()) assertSame(local, context.cache.provideIfPresent(owner.x, owner.z));
					context.cache.dropAtChunk(reader.x, reader.z);
				}
				assertNull(context.cache.provideIfPresent(owner.x, owner.z));
			}
			trace.state = state;
			if (state != State.OWNER_ONLY) census(owner, report.shore);
			for (ChunkPos p : chunks) {
				Snapshot row = sample(p, held.get(p), trace, report, treasure.get(p).test(null));
				if (state == State.HOT) {
					if (previous != null) {
						previous.owner = owner;
						Tile old = previous.context.cache.provide(owner.x, owner.z);
						Snapshot original = sample(p, old.getChunkReader(p.x, p.z), previous, report, reference.treasureShore(p));
						compare(p, original, row, report.diff);
						referenceChunks++;
					}
					baseline.put(p, row);
					if (fixture.chunks.get(p).equals("control") && row.water > 0) wetControls++;
				} else {
					compare(p, baseline.get(p), row, report.diff);
				}
			}
		}
		report.flush();
	}

	private void census(ChunkPos owner, BufferedWriter out) throws IOException {
		GeneratorContext context = fixture.context;
		for (WetColumn s : fixture.shores) {
			int x = s.x(), z = s.z();
			if (!owner.equals(tileAt(x, z))) continue;
			Cell result = new Cell();
			boolean wet = FluvialFeatureGuard.wetted(context, result, x, z);
			String side = water(context, result) + "\t" + wet;
			if (trace.state == State.HOT) {
				hotShore.put(s, side);
				if (previous != null) {
					Cell original = new Cell();
					boolean wasWet = FluvialFeatureGuard.wetted(previous.context, original, x, z);
					String old = water(previous.context, original) + "\t" + wasWet;
					if (!old.equals(side)) hotDifferences++;
					referenceColumns++;
				}
				continue;
			}
			Cell base = new Cell();
			context.lookup.getHeightmap().applyTerrain(base.reset(), x, z);
			double raw = base.height * (double) context.levels.worldHeight;
			fixture.overlay.mark(base, x, z);
			var before = new BlockSample();
			fixture.reader.sampleWithoutBlockOverrides(x, z, raw, before);
			out.write(x + "\t" + z + "\t" + s.lake() + "\t" + A8ShoreFixture.edge(x, z) + "\t" + s.base() + "\t" + raw + "\t"
				+ (Double.doubleToRawLongBits(s.base()) == Double.doubleToRawLongBits(raw)) + "\t" + base.erosionMask + "\t"
				+ before.landform + "\t" + (result.fluvialBlock != null && result.fluvialBlock.overridesPlacement()) + "\t"
				+ (result.fluvialRill != null) + "\t" + hotShore.get(s) + "\t" + side + "\n");
			assertTrue(wet, "Dry certified shore at " + x + "," + z + " in " + trace.state);
			assertEquals(hotShore.get(s), side, "Certified shore at " + x + "," + z + " in " + trace.state);
		}
	}

	private static String water(GeneratorContext context, Cell cell) {
		int top = WaterSurfaceResolver.surfaceY(cell, context.levels);
		return cell.fluvialLandform + "/" + WaterSurfaceResolver.floorY(cell, context.levels) + "/"
			+ (top == WaterSurfaceResolver.NO_WATER ? "dry" : top);
	}

	private Snapshot sample(ChunkPos p, Tile.Chunk local, Trace trace, Report report, boolean treasureShore) throws Exception {
		Snapshot row = new Snapshot();
		GeneratorContext context = trace.context;
		int x0 = p.getMinBlockX(), z0 = p.getMinBlockZ();
		trace.tiles.clear();
		trace.reads.clear();
		trace.planning = true;
		WaterPlan plan = FluvialWaterPlacement.plan(context, x0, z0);
		trace.planning = false;
		row.plan(plan);
		int crossCount = 0;
		for (var entry : trace.reads.entrySet()) {
			int x = ChunkPos.getX(entry.getKey()), z = ChunkPos.getZ(entry.getKey());
			boolean cross = !trace.owner.equals(tileAt(x, z));
			if (cross) crossCount++;
			if (trace != previous) report.reads.write(prefix(p) + x + "\t" + z + "\t" + cross + "\t" + entry.getValue() + "\n");
		}
		if (fixture.chunks.get(p).equals("shore")) {
			assertTrue(crossCount > 0, "No cross-tile refined read for " + p + " in " + trace.state);
			if (trace != previous && trace.state == State.HOT) crossReaders++;
		} else {
			assertTrue(row.water > 0, "No settled water for control " + p + " in " + trace.state);
		}
		var shield = FluvialCarverShield.plan(context, x0, z0,
			(x, z) -> WaterSurfaceResolver.floorY(local.getCell(x0 + x, z0 + z), context.levels),
			context.fluvialOverlay()::owns, FluvialCarverShield.surfaces(context.fluvialOverlay()));
		var cell = new Cell();
		// Include the icebergs' full 11-block reach. Separate local and outside targets.
		for (int z = z0 - 11; z <= z0 + 26; z++) {
			for (int x = x0 - 11; x <= x0 + 26; x++) {
				boolean inside = x >= x0 && x < x0 + 16 && z >= z0 && z < z0 + 16;
				boolean wet = FluvialFeatureGuard.wetted(context, cell, x, z);
				row.put(inside ? "wetted" : "wettedHalo", x, z, wet);
				if (!inside) continue;
				row.put("heldHeight", x, z, local.getCell(x, z).height);
				// The old desert check re-read this column through the guard. Compare its HOT
				// verdict to the cell already held by the feature, including after eviction.
				row.put("desertWetted", x, z, trace == previous ? wet : ErodeFeatureDesertTest.desertWetted(context, local.getCell(x, z)));
				if (wet) row.wetted++;
				int bottom = shield.bottom(WaterPlan.column(x - x0, z - z0));
				row.put("shield", x, z, bottom == FluvialCarverShield.OPEN ? "open" : Integer.toString(bottom));
				row.put("cellTest", x, z, rules.allowed(context, x, z));
				row.put("clear", x, z, rules.clear(context, x, z));
			}
		}
		row.put("treasure", p.getMiddleBlockX(), p.getMiddleBlockZ(), treasureShore);
		trace.beginSampling();
		CacheMatrixSamplers.read(context, p, local, table, row, trace::restoreState);
		trace.sampling = false;
		assertTrue(trace.tiles.contains(trace.owner));
		if (trace != previous) report.matrix.write(prefix(p) + row.water + "\t" + row.seals + "\t" + row.wetted + "\t" + trace.reads.size() + "\t"
			+ crossCount + "\t" + (trace.tiles.size() - 1) + "\n");
		return row;
	}

	private String prefix(ChunkPos p) {
		return fixture.chunks.get(p) + "\t" + p.x + "\t" + p.z + "\t" + trace.state + "\t";
	}

	private void compare(ChunkPos p, Snapshot hot, Snapshot other, BufferedWriter out) throws IOException {
		// Union includes added and removed voxels. Water is indexed by absolute Y even if the bed moved.
		var keys = new HashSet<>(hot.values.keySet());
		keys.addAll(other.values.keySet());
		for (Key key : keys) {
			if (trace.state == State.HOT) compared.merge(key.metric, 1, Integer::sum);
			Object a = hot.values.get(key), b = other.values.get(key);
			if (a instanceof Float u && b instanceof Float v
					? Float.floatToRawIntBits(u) == Float.floatToRawIntBits(v) : Objects.equals(a, b)) continue;
			if (trace.state == State.HOT) hotDifferences++;
			else if (key.metric.startsWith("direct.") || key.metric.startsWith("chunk.") || key.metric.endsWith("Model")) samplerDifferences++;
			else waterDifferences++;
			out.write(prefix(p) + key.metric + "\t" + key.x + "\t" + (key.y == null ? "-" : key.y) + "\t" + key.z + "\t"
				+ value(a) + "\t" + value(b) + "\n");
		}
	}

	private static String value(Object value) {
		return value == null ? "absent" : value instanceof Float f && Float.isNaN(f)
			? "NaN/" + Integer.toHexString(Float.floatToRawIntBits(f)) : value.toString();
	}

	private static final class Report implements AutoCloseable {
		final BufferedWriter diff, matrix, reads, tiles, shore;

		Report(Path dir) throws IOException {
			String prefix = "cohort\tchunkX\tchunkZ\tstate\t";
			diff = Files.newBufferedWriter(dir.resolve("differences.tsv"));
			diff.write(prefix + "metric\tx\ty\tz\thot\tother\n");
			matrix = Files.newBufferedWriter(dir.resolve("matrix.tsv"));
			matrix.write(prefix + "water\tseals\twetted\trefined\tcrossRefined\tneighborTiles\n");
			reads = Files.newBufferedWriter(dir.resolve("reads.tsv"));
			reads.write(prefix + "x\tz\tcross\tformFloorTop\n");
			tiles = Files.newBufferedWriter(dir.resolve("tiles.tsv"));
			tiles.write("ownerX\townerZ\ttileX\ttileZ\tprocessCpuNanos\n");
			shore = Files.newBufferedWriter(dir.resolve("shore.tsv"));
			shore.write("x\tz\tlake\tedge\tcertifiedBase\trawBase\tbitsEqual\tmask\trawReaderForm\toverride\trill\thot\thotWet\tempty\temptyWet\n");
		}

		void flush() throws IOException {
			for (var file : List.of(diff, matrix, reads, tiles, shore)) file.flush();
		}

		@Override
		public void close() throws IOException {
			for (var file : List.of(diff, matrix, reads, tiles, shore)) file.close();
		}
	}
}
