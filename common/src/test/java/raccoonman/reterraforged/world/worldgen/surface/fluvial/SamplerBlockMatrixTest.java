package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.ClampToNearestUnit;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.GenerationTileMeter;

/** Actual 1.21.1 block states. Only neighbouring BIOMES palettes are shared; no center noise, corners or blocks are reused. */
@EnabledIf("raccoonman.reterraforged.world.worldgen.surface.fluvial.A8ShoreFixture#enabled")
class SamplerBlockMatrixTest {
	private static final String PROPERTY = "rtf.fluvial.filteredSamplers";
	private static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
	private enum Heat { HOT, OWNER_ONLY, EMPTY }
	private enum Phase { NOISE, SURFACE, FEATURES }
	private record Point(int x, int z) {}
	private record Result(int[] blocks, int[] top) {}
	private record Arm(Map<Phase, Result> states, Map<BlockPos, String> decoration) {}

	// Readers and quart witnesses from round 3 cross-tile.tsv, in the published priority order.
	private static final int[][] CROSS = {
		{884, -1569, 14156, -25088}, {941, -1545, 15056, -24704}, {941, -1545, 15060, -24704},
		{942, -1545, 15084, -24704}, {985, -1537, 15772, -24576}, {875, -1569, 14000, -25088},
		{875, -1569, 14004, -25088}, {883, -1569, 14140, -25088}, {883, -1569, 14144, -25088},
		{884, -1521, 14148, -24320}
	};

	private static void restore(String saved) {
		if (saved == null) System.clearProperty(PROPERTY);
		else System.setProperty(PROPERTY, saved);
	}

	@Test
	void boundedBiomeSearchIgnoresTileHeat() throws Exception {
		String saved = System.clearProperty(PROPERTY);
		try (var f = A8ShoreFixture.open(); var worker = Executors.newSingleThreadExecutor()) {
			var c = f.context;
			c.generator.setExecutor(worker);
			var terrain = new StrataTerrainFixture(c);
			var source = terrain.generator.getBiomeSource();
			var climate = terrain.randomState.sampler();
			var origin = new BlockPos(14140, 64, -25096);
			int qx = QuartPos.fromBlock(origin.getX()), qy = QuartPos.fromBlock(origin.getY()), qz = QuartPos.fromBlock(origin.getZ());
			// Vanilla's search only asks the level for its vertical bounds.
			var level = (LevelReader) Proxy.newProxyInstance(LevelReader.class.getClassLoader(), new Class<?>[]{LevelReader.class},
				(proxy, method, args) -> switch (method.getName()) {
					case "getMinBuildHeight" -> terrain.generator.getMinY();
					case "getMaxBuildHeight" -> terrain.generator.getMinY() + terrain.generator.getGenDepth();
					default -> throw new AssertionError(method);
				});
			var tile = A8ShoreFixture.tileAt(origin.getX(), origin.getZ());
			assertNull(c.cache.provideIfPresent(tile.x, tile.z));
			for (String state : List.of("cold", "hot")) {
				try (var search = HydrologySearch.open(f.overlay, true)) {
					// /locate biome's actual steps, restricted to the origin column.
					var found = source.findClosestBiome3d(origin, 0, 32, 64, b -> b.is(Biomes.DRIPSTONE_CAVES), climate, level);
					assertNotNull(found, state);
					assertEquals(origin, found.getFirst(), state);
					assertEquals(Biomes.DRIPSTONE_CAVES, found.getSecond().unwrapKey().orElseThrow(), state);
					assertFalse(HydrologySearch.incomplete());
				}
				if (state.equals("cold")) assertNull(c.cache.provideIfPresent(tile.x, tile.z), "search generated the tile");
				// A formal read between searches builds the tile; its filtered result must survive both.
				assertEquals(Biomes.FOREST, source.getNoiseBiome(qx, qy, qz, climate).unwrapKey().orElseThrow());
				assertNotNull(c.cache.provideIfPresent(tile.x, tile.z));
			}
		} finally {
			restore(saved);
		}
	}

	@Test
	void coldSearchCannotSupplyTheNextGenerationRead() throws Exception {
		String saved = System.clearProperty(PROPERTY);
		try (var f = A8ShoreFixture.open(); var worker = Executors.newSingleThreadExecutor()) {
			var c = f.context;
			c.generator.setExecutor(worker);
			// First CROSS witness in the v25 NOISE trace. The old (15056,-24704)
			// is 312 on both paths now, so it could not detect a leaked search value.
			var owner = new ChunkPos(884, -1569);
			int x = 14156, z = owner.getMinBlockZ() + 16;
			int rawHeight = 142, filteredHeight = 138;
			var tile = A8ShoreFixture.tileAt(x, z);
			var held = c.cache.provideAtChunk(owner.x, owner.z).getChunkReader(owner.x, owner.z);
			var sampler = new CellSampler(() -> c.lookup, CellSampler.Field.HEIGHT);
			var edge = sampler.new CacheChunk(held, new CellSampler.Cache2d(), owner.x, owner.z);
			var height = new ClampToNearestUnit(edge, 256);
			var point = new SinglePointContext(x, 64, z);
			var explicit = new ClampToNearestUnit(sampler.new CacheChunk(null, FluvialWaterPlacement.tileCells(), 0, 0), 256);
			assertNull(c.cache.provideIfPresent(tile.x, tile.z));
			try (var search = HydrologySearch.open(f.overlay, true)) {
				assertEquals(rawHeight, 256 * height.compute(point));
				assertFalse(HydrologySearch.incomplete());
				assertThrows(HydrologySearch.Unavailable.class, () -> explicit.compute(point));
				assertTrue(HydrologySearch.incomplete());
			}
			assertNull(c.cache.provideIfPresent(tile.x, tile.z), "the search must not start a cold tile");
			assertEquals(filteredHeight, 256 * height.compute(point), "generation needs the filtered neighbour at +16");
			var neighbour = c.cache.provideIfPresent(tile.x, tile.z);
			assertNotNull(neighbour);
			var next = neighbour.getChunkReader(owner.x, owner.z + 1);
			var local = new ClampToNearestUnit(sampler.new CacheChunk(next, null, owner.x, owner.z + 1), 256);
			// getAndUpdate uses load=false on both sides of the search boundary.
			var shared = new CellSampler.Cache2d();
			float formal = shared.getAndUpdate(c.lookup, x, z, false).height;
			assertEquals(filteredHeight, 256 * local.compute(point));
			try (var search = HydrologySearch.open(f.overlay, false)) {
				assertEquals(rawHeight, 256 * height.compute(point), "hot neighbour");
				assertEquals(rawHeight, 256 * local.compute(point), "held reader");
				assertEquals(rawHeight, (int) (256 * shared.getAndUpdate(c.lookup, x, z, false).height) + 1, "warm 2D cache");
				assertEquals(filteredHeight, 256 * explicit.compute(point), "explicit reads still require a tile");
				assertFalse(HydrologySearch.incomplete());
			}
			assertEquals(formal, shared.getAndUpdate(c.lookup, x, z, false).height);
			assertEquals(filteredHeight, 256 * local.compute(point));
			assertEquals(filteredHeight, 256 * height.compute(point));
		} finally {
			restore(saved);
		}
	}

	private static final class Reads {
		int resident, generated, raw;
		int unitY;
		void add(boolean filtered, boolean built, Cell cell) {
			if (!filtered) raw++;
			else if (built) generated++;
			else resident++;
			unitY = (int) (cell.height * 256) + 1;
		}
		String values() {
			return resident + "\t" + generated + "\t" + raw;
		}
	}

	private static final class Trace extends WorldLookup {
		final GenerationTileMeter meter;
		final Map<Point, Reads> sites = new LinkedHashMap<>();
		Reads samples, other;

		void begin(List<Point> points) {
			samples = new Reads();
			other = new Reads();
			for (Point point : points) sites.put(point, new Reads());
		}

		Trace(GeneratorContext context, GenerationTileMeter meter) {
			super(context);
			this.meter = meter;
		}

		@Override
		public boolean applyCell(Cell cell, int x, int z, boolean load, boolean climate) {
			int start = meter.built();
			boolean filtered = super.applyCell(cell, x, z, load, climate);
			boolean built = start != meter.built();
			if (cell instanceof Cell.BiomeSample) {
				samples.add(filtered, built, cell);
				Reads target = sites.get(new Point(x, z));
				if (target != null) target.add(filtered, built, cell);
			} else {
				other.add(filtered, built, cell);
			}
			return filtered;
		}
	}

	// Count CPU actually used by the caller, Minecraft workers and RTF workers. Exclude setup, snapshots,
	// JIT and GC. Thread CPU on Windows can be coarse; aggregate across all readers.
	private record Cpu(long caller, long minecraft, long rtf) {
		static Cpu now() {
			long workers = 0, tiles = 0;
			for (var thread : CPU.getThreadInfo(CPU.getAllThreadIds(), 0)) {
				if (thread == null || thread.getThreadId() == Thread.currentThread().threadId()) continue;
				String name = thread.getThreadName();
				long time = Math.max(0, CPU.getThreadCpuTime(thread.getThreadId()));
				if (name.startsWith("RTF worker #")) tiles += time;
				if (name.startsWith("Worker-") || name.startsWith("ForkJoinPool")) workers += time;
			}
			return new Cpu(CPU.getCurrentThreadCpuTime(), workers, tiles);
		}

		String delta(Cpu start) {
			return (caller - start.caller) + "\t" + (minecraft - start.minecraft) + "\t" + (rtf - start.rtf);
		}
	}

	private static Result snapshot(ProtoChunk chunk) {
		var p = chunk.getPos();
		int[] states = new int[chunk.getHeight() * 256], top = new int[256];
		Arrays.fill(top, chunk.getMinBuildHeight() - 1);
		var pos = new BlockPos.MutableBlockPos();
		int i = 0;
		for (int y = chunk.getMinBuildHeight(); y < chunk.getMaxBuildHeight(); y++) {
			for (int col = 0; col < 256; col++) {
				BlockState state = chunk.getBlockState(pos.set(p.getBlockX(col & 15), y, p.getBlockZ(col >> 4)));
				states[i++] = Block.getId(state);
				if (!state.isAir()) top[col] = y;
			}
		}
		return new Result(states, top);
	}

	private static final class Run implements AutoCloseable {
		final GeneratorContext ctx;
		final GenerationTileMeter tiles;
		final StrataTerrainFixture terrain;
		final StrataInputs inputs;
		final CacheBlockStages stages;
		final BufferedWriter costs, points, totals, changes, features;
		final Path directory;
		int fixedDiff, hotDiff, rawReads, coldWitnesses;
		int unfilteredAfterFix;

		Run(GeneratorContext context) throws Exception {
			directory = A8ShoreFixture.reportDirectory();
			ctx = context;
			tiles = new GenerationTileMeter(ctx, A8ShoreFixture.TILE_SIZE, A8ShoreFixture.BATCH_COUNT);
			ctx.cache.close();
			ctx.cache = tiles;
			ctx.lookup = new WorldLookup(ctx);
			terrain = new StrataTerrainFixture(ctx);
			inputs = new StrataInputs(ctx, terrain.randomState);
			stages = new CacheBlockStages(ctx, terrain, inputs);
			costs = writer("costs", "cx\tcz\tfixed\tstate\tstage\tbefore\tafter\tgenerated\tevicted\tcallerNs\tmcNs\trtfNs"
				+ "\tresident\tbuilt\tunfiltered\totherResident\totherBuilt\totherRaw\ttiles");
			points = writer("lookups", "cx\tcz\tfixed\tstate\tstage\tx\tz\tresident\tbuilt\tunfiltered\tlastUnitY");
			totals = writer("stages", "cx\tcz\tcomparison\tstage\tdifferent\tcolumns\ttopChanged\tmaxTopDelta\tedge4\tinterior");
			changes = writer("blocks", "cx\tcz\tcomparison\tstage\tx\ty\tz\tleft\tright\tleftTop\trightTop");
			features = writer("decorators", "cx\tcz\tcomparison\tx\ty\tz\tleft\tright");
		}

		private BufferedWriter writer(String name, String header) throws IOException {
			var output = Files.newBufferedWriter(directory.resolve(name + ".tsv"));
			output.write(header + "\n");
			return output;
		}

		@Override public void close() throws IOException {
			try {
				for (var file : List.of(costs, points, totals, changes, features)) file.close();
			} finally {
				inputs.close();
			}
		}

		Arm generate(ProtoChunk chunk, Heat heat, boolean fixed, List<Point> targets) throws Exception {
			if (fixed) System.clearProperty(PROPERTY);
			else System.setProperty(PROPERTY, "false");
			var p = chunk.getPos();
			if (heat != Heat.HOT) {
				tiles.resetForTrial();
				if (heat == Heat.OWNER_ONLY) tiles.provideAtChunk(p.x, p.z);
			}
			assertEquals(heat == Heat.HOT ? 9 : heat == Heat.OWNER_ONLY ? 1 : 0, tiles.resident());
			Map<Phase, Result> states = new EnumMap<>(Phase.class);
			Map<BlockPos, String> decor = new HashMap<>();
			var trace = new Trace(ctx, tiles);
			ctx.lookup = trace;
			for (Phase phase : Phase.values()) {
				trace.begin(targets);
				int prior = tiles.built(), start = tiles.resident();
				Cpu before = Cpu.now();
				switch (phase) {
					case NOISE -> terrain.noise(chunk);
					case SURFACE -> stages.surface(chunk);
					case FEATURES -> stages.features(chunk, (x,y,z,feature,block) ->
						decor.put(new BlockPos(x,y,z), feature + "/" + block));
				}
				Cpu after = Cpu.now();
				int end = tiles.resident(), made = tiles.built() - prior;
				String key = p.x + "\t" + p.z + "\t" + fixed + "\t" + heat + "\t" + phase + "\t";
				costs.write(key + start + "\t" + end + "\t" + made + "\t" + (start + made - end) + "\t"
					+ after.delta(before) + "\t" + trace.samples.values() + "\t" + trace.other.values() + "\t" + tiles.since(prior) + "\n");
				if (fixed) unfilteredAfterFix += trace.samples.raw;
				if (!fixed && heat != Heat.HOT && phase == Phase.NOISE) rawReads += trace.samples.raw;
				for (var item : trace.sites.entrySet()) {
					var s = item.getValue();
					if (!fixed && heat != Heat.HOT && s.raw != 0) coldWitnesses++;
					points.write(key + item.getKey().x + "\t" + item.getKey().z + "\t" + s.values() + "\t"
						+ (s.resident + s.generated + s.raw == 0 ? "-" : Integer.toString(s.unitY)) + "\n");
				}
				states.put(phase, snapshot(chunk));
			}
			return new Arm(states, decor);
		}

		int compare(ChunkPos p, String comparison, Arm left, Arm right) throws IOException {
			String key = p.x + "\t" + p.z + "\t" + comparison + "\t";
			int different = 0;
			for (Phase phase : Phase.values()) {
				var a = left.states.get(phase);
				var b = right.states.get(phase);
				int count = 0, edge = 0, max = 0, tops = 0;
				BitSet columns = new BitSet();
				for (int i = 0; i < a.blocks.length; i++) {
					if (a.blocks[i] == b.blocks[i]) continue;
					int x = i & 15, z = (i >> 4) & 15, y = terrain.generator.getMinY() + (i >> 8);
					count++;
					if (x >= 12 || z >= 12) edge++;
					columns.set(i & 255);
					changes.write(key + phase + "\t" + p.getBlockX(x) + "\t" + y + "\t" + p.getBlockZ(z) + "\t"
						+ Block.stateById(a.blocks[i]) + "\t" + Block.stateById(b.blocks[i]) + "\t" + a.top[i & 255] + "\t" + b.top[i & 255] + "\n");
				}
				for (int i = 0; i < 256; i++) {
					if (a.top[i] == b.top[i]) continue;
					tops++;
					max = Math.max(max, Math.abs(a.top[i] - b.top[i]));
				}
				totals.write(key + phase + "\t" + count + "\t" + columns.cardinality() + "\t" + tops + "\t" + max + "\t" + edge + "\t" + (count-edge) + "\n");
				different += count;
			}
			var positions = new TreeSet<>(left.decoration.keySet());
			positions.addAll(right.decoration.keySet());
			for (var at : positions) {
				String a = left.decoration.getOrDefault(at, "-"), b = right.decoration.getOrDefault(at, "-");
				if (a.equals(b)) continue;
				different++;
				features.write(key + at.getX() + "\t" + at.getY() + "\t" + at.getZ() + "\t" + a + "\t" + b + "\n");
			}
			return different;
		}

		void measure(ChunkPos p, List<Point> targets, boolean fixedFirst) throws Exception {
			tiles.resetForTrial();
			for (int z = -1; z <= 1; z++) for (int x = -1; x <= 1; x++) {
				tiles.provide((p.x >> A8ShoreFixture.TILE_SIZE) + x, (p.z >> A8ShoreFixture.TILE_SIZE) + z);
			}
			// Only the surrounding biome palettes are conditioned. No center NoiseChunk exists at this point.
			ctx.lookup = new WorldLookup(ctx);
			var chunks = new ArrayList<ProtoChunk>();
			for (int i = 0; i < 6; i++) chunks.add(terrain.prepare(p));
			var legacy = new EnumMap<Heat, Arm>(Heat.class);
			var filtered = new EnumMap<Heat, Arm>(Heat.class);
			int next = 0;
			for (Heat heat : Heat.values()) {
				for (boolean on : new boolean[]{fixedFirst, !fixedFirst}) {
					(on ? filtered : legacy).put(heat, generate(chunks.get(next++), heat, on, targets));
				}
				fixedFirst = !fixedFirst;
			}
			hotDiff += compare(p, "off-hot_vs_on-hot", legacy.get(Heat.HOT), filtered.get(Heat.HOT));
			for (Heat heat : List.of(Heat.OWNER_ONLY, Heat.EMPTY)) {
				compare(p, "off-hot_vs_off-" + heat, legacy.get(Heat.HOT), legacy.get(heat));
				fixedDiff += compare(p, "on-hot_vs_on-" + heat, filtered.get(Heat.HOT), filtered.get(heat));
			}
			for (var file : List.of(costs, points, totals, changes, features)) file.flush();
		}
	}

	@Test
	void compareIndependentlyGeneratedChunks() throws Exception {
		String saved = System.clearProperty(PROPERTY);
		try (var f = A8ShoreFixture.open(); var run = new Run(f.context)) {
			Map<ChunkPos, List<Point>> targets = new LinkedHashMap<>();
			for (int[] row : CROSS) {
				targets.computeIfAbsent(new ChunkPos(row[0], row[1]), k -> new ArrayList<>()).add(new Point(row[2], row[3]));
			}
			int i = 0;
			for (var entry : targets.entrySet()) run.measure(entry.getKey(), entry.getValue(), (i++ & 1) != 0);
			assertTrue(run.rawReads > 0, "no unfiltered NOISE reads on the old path");
			assertTrue(run.coldWitnesses > 0, "none of the selected positions took the cold path");
			assertEquals(0, run.unfilteredAfterFix, "a generator sampler still fell through to raw terrain");
			assertEquals(0, run.hotDiff, "the fix changed a hot block or decorator write");
			assertEquals(0, run.fixedDiff, "cache-dependent blocks or decorator writes remain");
		} finally {
			restore(saved);
		}
	}
}
