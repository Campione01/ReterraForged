package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.config.PerformanceConfig;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeightColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.EpochKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SurfaceView;

class TerrainBlockSourceTest {
	@Test
	void frameIsExactRowMajorWithinTheNearestNodeOwnershipMask(@TempDir Path scratch) {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		try {
			var original = context.generator.getHeightmap();
			var columns = new AtomicInteger();
			var heightmap = new Heightmap((cell, x, z) -> {
				columns.incrementAndGet();
				cell.height = terrainHeight((int) x, (int) z);
			}, (cell, x, z) -> {}, original.continent(), original.climate(), original.levels(), original.controlPoints(),
				1.0F, original.beachNoise(), original.fakeWaterBiomeResolver());
			var lattice = new PreparationLattice(-13, 7, 4, 3, 3, true);
			byte land = HydrologyInput.LAND, ocean = HydrologyInput.OCEAN, outside = HydrologyInput.OUTSIDE;
			byte[] kinds = {land, outside, land, ocean, land, ocean, outside, land, land};
			byte[] owned = {1, 1, 0, 1, 1, 0, 1, 0, 1};
			var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9], new long[0], 5, 62.0F, 96);
			boolean[][] available = {{true, false, false}, {true, true, false}, {false, false, true}};
			// Start one block before each lattice origin. Halfway ties advance to the next node.
			int[] nearest = {-1, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, -1, -1, -1, -1, -1, -1};
			int edge = nearest.length, x0 = -14, z0 = 6;
			float[] frame = new float[edge * edge + 2];
			Arrays.fill(frame, -1.0F);
			List<Thread> workers = new ArrayList<>();
			var cancelled = new AtomicBoolean();
			var control = new SolveControl() {
				@Override public boolean cancelled() { return cancelled.get(); }
				@Override public void progress(String stage, double fraction) {}
			};
			try (var source = new TerrainBlockSource(heightmap, lattice, sampled, 4, control, task -> {
				var thread = new Thread(task, "terrain-block-source-test");
				thread.setDaemon(true);
				workers.add(thread);
				return thread;
			}, options(scratch, false, Long.MAX_VALUE))) {
				assertEquals(0, columns.get(), "construction leaves all columns unsampled");
				assertThrows(IllegalArgumentException.class, () -> source.loadFrame(x0, z0, edge, new float[edge * edge - 1]));
				source.loadFrame(x0, z0, edge, frame);
				int frameColumns = columns.get();
				int finite = 0;
				for (int z = 0; z < edge; z++) {
					for (int x = 0; x < edge; x++) {
						int i = nearest[x], j = nearest[z];
						boolean present = i >= 0 && j >= 0 && available[j][i];
						if (present) finite++;
						float raw = present ? terrainHeight(x0 + x, z0 + z) * 96 : Float.NaN;
						int expected = Float.floatToRawIntBits(raw);
						assertEquals(expected, Float.floatToRawIntBits(frame[z * edge + x]), "frame at " + x + "," + z);
						assertEquals(expected, Float.floatToRawIntBits(source.height(x0 + x, z0 + z)), "point at " + x + "," + z);
					}
				}
				assertEquals(finite, frameColumns, "the frame samples only in-mask columns");
				assertEquals(-1.0F, frame[edge * edge]);
				assertEquals(-1.0F, frame[edge * edge + 1]);

				float[] first = frame.clone();
				int beforeRepeat = columns.get();
				Arrays.fill(frame, 123.0F);
				cancelled.set(true);
				assertThrows(CancellationException.class, () -> source.loadFrame(x0, z0, edge, frame));
				cancelled.set(false);
				source.loadFrame(x0, z0, edge, frame);
				assertEquals(beforeRepeat, columns.get(), "same frame needs no new terrain evaluations");
				for (int i = 0; i < edge * edge; i++) {
					assertEquals(Float.floatToRawIntBits(first[i]), Float.floatToRawIntBits(frame[i]));
				}
				assertEquals(123.0F, frame[edge * edge]);
				assertEquals(123.0F, frame[edge * edge + 1]);

				source.loadFrame(x0, z0, edge - 1, frame);
				assertTrue(columns.get() > beforeRepeat, "a different edge describes a different frame");
				int beforeSmallHit = columns.get();
				Arrays.fill(frame, 123.0F);
				source.loadFrame(x0, z0, edge - 1, frame);
				assertEquals(beforeSmallHit, columns.get(), "the smaller frame is also cached");
				assertEquals(123.0F, frame[(edge - 1) * (edge - 1)]);
				for (int z = 0; z < edge - 1; z++) {
					for (int x = 0; x < edge - 1; x++) {
						assertEquals(Float.floatToRawIntBits(first[z * edge + x]),
							Float.floatToRawIntBits(frame[z * (edge - 1) + x]));
					}
				}

				source.loadFrame(x0, z0, edge, frame);
				assertEquals(beforeSmallHit, columns.get(), "the smaller frame did not replace the larger one");
				for (int i = 0; i < edge * edge; i++) {
					assertEquals(Float.floatToRawIntBits(first[i]), Float.floatToRawIntBits(frame[i]));
				}
			}
			assertFalse(workers.isEmpty(), "multiple row bands use solve workers");
			assertFalse(workers.stream().anyMatch(Thread::isAlive), "closing drains all frame workers");
			int beforeNewSource = columns.get();
			try (var source = new TerrainBlockSource(heightmap, lattice, sampled, 1, SolveControl.NONE, Thread::new)) {
				source.loadFrame(x0, z0, edge, frame);
				assertTrue(columns.get() > beforeNewSource, "a new solve has a fresh frame cache");
			}
		} finally {
			context.close();
		}
	}

	@Test
	void coastalPointAndFrameMatchFullTerrainHeights() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.island().generationMode = IslandGenerationMode.ENHANCED;
		preset.world().properties.shoreProfile = ShoreProfileMode.COASTAL;
		preset.world().properties.seabedMode = SeabedMode.UNCLAMPED;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), -39796458, 3, 1, 2, null);
		try {
			var map = context.generator.getHeightmap();
			assertNotNull(map.coastalProfile());
			int x0 = 52796, z0 = -42692, edge = 11, units = map.levels().worldHeight;
			var lattice = new PreparationLattice(x0, z0, 4, 3, 3, true);
			byte[] kinds = new byte[9], owned = new byte[9];
			Arrays.fill(kinds, HydrologyInput.OCEAN);
			Arrays.fill(owned, (byte) 1);
			var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9],
				new long[0], 9, map.levels().water * units, units);
			float[] frame = new float[edge * edge];
			Cell full = new Cell();
			try (var source = new TerrainBlockSource(map, lattice, sampled, 4, SolveControl.NONE, Thread::new)) {
				source.loadFrame(x0, z0, edge, frame);
				for (int z = 0; z < edge; z++) {
					for (int x = 0; x < edge; x++) {
						float raw = Float.NaN;
						if (x < 10 && z < 10) {
							map.applyTerrain(full.reset(), x0 + x, z0 + z);
							raw = full.height * units;
						}
						int expected = Float.floatToRawIntBits(raw);
						assertEquals(expected, Float.floatToRawIntBits(frame[z * edge + x]));
						assertEquals(expected, Float.floatToRawIntBits(source.height(x0 + x, z0 + z)));
					}
				}
			}
		} finally {
			context.close();
		}
	}

	private static float terrainHeight(int x, int z) {
		return (120 + 3 * x - 5 * z) / 1024.0F;
	}

	@Test
	void pageBatchesMatchScalarLatticeBitsAndCosts() throws IOException {
		TestContexts.bootstrapMinecraft();
		// Same bay and deep-ocean recipes as CensusTerrainBatchTest.
		var json = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, TestContexts.preset()).getOrThrow().getAsJsonObject();
		try (var input = TerrainBlockSourceTest.class.getResourceAsStream("/gates/islands-d207-terrain.json")) {
			assertNotNull(input);
			var terrain = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
			terrain.entrySet().forEach(field -> json.add(field.getKey(), field.getValue()));
		}
		var bay = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		bay.island().generationMode = IslandGenerationMode.ENHANCED;
		bay.world().properties.seabedMode = SeabedMode.UNCLAMPED;
		bay.world().properties.shoreProfile = ShoreProfileMode.COASTAL;
		assertPageBatches(bay, 42, -57008, 64144);

		var ocean = TestContexts.preset();
		ocean.world().properties.oceanDepth = 160;
		ocean.island().enableArchipelago = true;
		ocean.island().generationMode = IslandGenerationMode.ENHANCED;
		ocean.island().islandDensity = 0.9F;
		assertPageBatches(ocean, 29, -32016, -31280);
	}

	private static GeneratorContext batchContext(Preset preset, int seed) {
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed,
			TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT, null);
	}

	private static void assertPageBatches(Preset preset, int seed, int x0, int z0) {
		// Both axes cross a page boundary at offset 16. Leave the first 16x16 dense.
		int edge = 20, count = edge * edge;
		var lattice = new PreparationLattice(x0, z0, 1, edge, edge, true);
		byte[] kinds = new byte[count], owned = new byte[count];
		Arrays.fill(kinds, HydrologyInput.LAND);
		Arrays.fill(owned, (byte) 1);
		float[] expected = new float[count];
		int requested = 0;
		var oracle = batchContext(preset, seed);
		try {
			var map = oracle.generator.getHeightmap();
			Cell cell = map.coastalProfile() == null ? new Cell() : new Cell.GeometrySample();
			for (int i = 0; i < count; i++) {
				int x = i % edge, z = i / edge;
				if (x == 17) kinds[i] = HydrologyInput.OUTSIDE;
				if (x == 18) owned[i] = 0;
				if (x == 17 || x == 18) {
					expected[i] = Float.NaN;
					continue;
				}
				map.applyLatticeTerrain(cell.reset(), x0 + x, z0 + z);
				assertTrue(Float.isFinite(cell.height));
				expected[i] = cell.height;
				requested++;
			}
		} finally {
			oracle.close();
		}

		var world = batchContext(preset.copy(), seed);
		try {
			var map = world.generator.getHeightmap();
			int units = map.levels().worldHeight;
			var sampled = new LatticeSampler.Sampled(new float[count], kinds, owned, new float[count], new float[count],
				new long[0], requested, map.levels().water * units, units);
			var terrain = new ChangeSet.Terrain(seed, "overworld", FluvialInputFingerprint.from(preset).value(),
				"TestContexts.noise", preset.world().properties.shoreProfile.name(), "lattice", Double.doubleToRawLongBits(units));
			var identity = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, "frame", "settings", 1, 1, 1, 1);
			var revision = new ChangeSet.Revision(identity, new EpochKey("frame", 30, 0), 0, 0, 0, 0, 0, 0, 0);
			var work = new WorkspacePlan.WorkKey("frame", seed, identity, "pages", 1, false);
			var pages = new RawHeightPages(work, 1, new RawHeightPages.Capacity(4, 4, 4, 0, 0), null, true, null);
			try (var epoch = new ChangeSet.Lease(revision)) {
				var raw = pages.bind(epoch, RawHeightPagesTest.key(epoch, SurfaceView.Layer.RAW, SurfaceView.Unit.NORMALIZED_FLOAT));
				// The south-east page lies in the last band only. All but one of its columns are warm.
				int[] warm = {16, 2 * edge + 19, 16 * edge + 1, 16 * edge + 5, 16 * edge + 14, 16 * edge + 16, 16 * edge + 19,
					17 * edge + 16, 17 * edge + 19, 18 * edge + 16, 18 * edge + 19, 19 * edge + 16};
				for (int i : warm) raw.raw(x0 + i % edge, z0 + i / edge, false, (x, z) -> expected[i]);
				var timing = new PreparationMetrics.Timing(1, 1, -1, -1, -1, -1);
				var warmup = new PreparationMetrics.WorkSample(work, "warm", 1, "warm", "raw", 0, timing, false, null);
				assertEquals(warm.length, pages.drain(warmup, null, null).costs().rawNewlyEvaluated());

				float[] frame = new float[count];
				var batches = new ArrayList<Integer>();
				var duplicates = new ArrayList<Long>();
				var singles = new AtomicInteger();
				try (var source = new TerrainBlockSource(map, lattice, sampled, 1, SolveControl.NONE, Thread::new,
						TerrainBlockSource.Options.NONE.withPages(raw))) {
					source.traceBatches(new TerrainBlockSource.BatchTrace() {
						@Override public void sampled(int columns, long repeated) {
							batches.add(columns);
							duplicates.add(repeated);
						}
						@Override public void scalar() { singles.incrementAndGet(); }
					});
					source.loadFrame(x0, z0, edge, frame);
				}

				// A view read is itself a raw hit. Close the frame interval before consuming any bits.
				var sample = new PreparationMetrics.WorkSample(work, "frame", 1, "frame", "loadFrame", 0, timing, false, null);
				var invoice = pages.drain(sample, null, null);
				var costs = invoice.costs();
				assertEquals(requested, invoice.volumes().rawRequests());
				assertEquals(warm.length, costs.rawAlreadyPresent());
				assertEquals(requested - warm.length, costs.rawNewlyEvaluated());
				assertEquals(0, costs.rawRecomputed());
				assertEquals(1, singles.get(), "one page has exactly one missing column in its band");
				assertEquals(5, batches.size(), "every other page takes one batch in each band of eight rows");
				assertTrue(batches.stream().allMatch(n -> n > 1 && n <= 256));
				assertFalse(batches.isEmpty());
				assertEquals(requested - warm.length, batches.stream().mapToInt(Integer::intValue).sum() + singles.get());
				assertTrue(duplicates.stream().allMatch(n -> n == 0));
				assertFrameBits(raw, lattice, seed, units, expected, frame);
				assertPoints(map, lattice, sampled, work, epoch, expected, frame);
				assertLists(map, lattice, sampled, work, epoch, requested, frame);
				assertLaneFrames(map, lattice, sampled, work, epoch, requested, frame);
				System.out.printf("TERRAIN_BATCH seed=%d batches=%s duplicates=%s rawRequests=%d rawAlreadyPresent=%d "
						+ "rawNewlyEvaluated=%d rawRecomputed=%d scalar=%d%n", seed, batches.toString().replace(" ", ""),
					duplicates.toString().replace(" ", ""), invoice.volumes().rawRequests(), costs.rawAlreadyPresent(),
					costs.rawNewlyEvaluated(), costs.rawRecomputed(), singles.get());
			} finally {
				pages.release(new WorkspacePlan.WorkState(work, 0, Thread.NORM_PRIORITY, false, true));
			}
		} finally {
			world.close();
		}
	}

	private static void assertPoints(Heightmap map, PreparationLattice grid, LatticeSampler.Sampled sampled,
			WorkspacePlan.WorkKey work, ChangeSet.Lease epoch, float[] expected, float[] frame) {
		var pages = new RawHeightPages(work, 2, new RawHeightPages.Capacity(2, 2, 4, 0, 0), null, true, null);
		var raw = pages.bind(epoch, RawHeightPagesTest.key(epoch, SurfaceView.Layer.RAW, SurfaceView.Unit.NORMALIZED_FLOAT));
		int x = grid.originX(), z = grid.originZ();
		var probes = new AtomicInteger();
		var cancelled = new AtomicBoolean();
		var options = TerrainBlockSource.Options.NONE.withPointCancellation(() -> {
			probes.incrementAndGet();
			return cancelled.get();
		}).withPages(raw);
		try (var source = new TerrainBlockSource(map, grid, sampled, 1, SolveControl.NONE, Thread::new, options);
		     var held = raw.pin(RawHeightKey.address(x, z))) {
			assertNotNull(held);
			source.traceBatches((n, duplicates) -> { throw new AssertionError("point entered batch kernel"); });
			var point = source.pointSampler();
			var view = held.view(x, z);
			assertFalse(view.valid(view.key(), x, z));
			assertTrue(Float.isNaN(point.height(x + 17, z)));
			assertTrue(Float.isNaN(point.height(x + 18, z)));
			assertEquals(0, probes.get());
			// The NW page remains pinned. Each switch between the other three
			// pages evicts the previous one, so the second NE access is cold.
			for (int i : new int[]{0, 19, 320, 19, 359, 0}) {
				int wx = x + i % grid.width(), wz = z + i / grid.width();
				float value = point.height(wx, wz);
				assertEquals(Float.floatToRawIntBits(frame[i]), Float.floatToRawIntBits(value));
				try (var read = raw.pin(RawHeightKey.address(wx, wz))) {
					var page = read.view(wx, wz);
					assertRawBits(expected[i], page.bitsAt(page.key(), wx, wz), "point " + i);
				}
			}
			assertEquals(5, probes.get(), "every successful point miss polls once");
			assertEquals(Double.doubleToRawLongBits(expected[0] * (double) sampled.unitsPerNormalized()),
				Double.doubleToRawLongBits(source.rillBaseHeight(x, z)));
			assertTrue(view.valid(view.key(), x, z));
			assertFalse(view.valid(view.key(), x + 1, z));
			cancelled.set(true);
			assertThrows(CancellationException.class, () -> point.height(x + 1, z));
			assertEquals(6, probes.get());
			assertFalse(view.valid(view.key(), x + 1, z));
		}
		var sample = new PreparationMetrics.WorkSample(work, "points", 2, "points", "pointSampler", 0,
			new PreparationMetrics.Timing(1, 1, -1, -1, -1, -1), false, null);
		var bill = pages.drain(sample, null, null);
		assertEquals(4, bill.costs().rawNewlyEvaluated());
		assertEquals(1, bill.costs().rawRecomputed());
		assertEquals(8, bill.costs().rawAlreadyPresent()); // six view reads, the final NW point and the rill
		pages.release(new WorkspacePlan.WorkState(work, 0, Thread.NORM_PRIORITY, false, true));
	}

	private static void assertLaneFrames(Heightmap map, PreparationLattice grid, LatticeSampler.Sampled sampled,
			WorkspacePlan.WorkKey work, ChangeSet.Lease epoch, int present, float[] frame) {
		var pages = new RawHeightPages(work, 4, new RawHeightPages.Capacity(1, 1, 4, 0, 0), null, true, null);
		var raw = pages.bind(epoch, RawHeightPagesTest.key(epoch, SurfaceView.Layer.RAW, SurfaceView.Unit.NORMALIZED_FLOAT));
		int width = grid.width(), edge = width + 2;
		float[] heights = new float[edge * edge + 1];
		try (var direct = new TerrainBlockSource(map, grid, sampled, 1, SolveControl.NONE, Thread::new);
		     var paged = new TerrainBlockSource(map, grid, sampled, 1, SolveControl.NONE, Thread::new,
			     TerrainBlockSource.Options.NONE.withPages(raw))) {
			for (var source : List.of(direct, paged)) {
				var lane = source.pointSampler();
				assertThrows(IllegalArgumentException.class, () -> lane.loadFrame(0, 0, edge, new float[edge * edge - 1]));
				Arrays.fill(heights, -1.0F);
				lane.loadFrame(grid.originX() - 1, grid.originZ() - 1, edge, heights);
				for (int i = 0; i < edge * edge; i++) {
					int column = i % edge - 1, row = i / edge - 1;
					boolean inside = column >= 0 && row >= 0 && column < width && row < width;
					float value = inside ? frame[row * width + column] : Float.NaN;
					assertEquals(Float.floatToRawIntBits(value), Float.floatToRawIntBits(heights[i]), column + "," + row);
				}
				assertEquals(-1.0F, heights[edge * edge]);
			}
		}
		var sample = new PreparationMetrics.WorkSample(work, "lanes", 4, "lanes", "loadFrame", 0,
			new PreparationMetrics.Timing(1, 1, -1, -1, -1, -1), false, null);
		var bill = pages.drain(sample, null, null).costs();
		assertEquals(present, bill.rawNewlyEvaluated());
		assertEquals(0, bill.rawRecomputed(), "one resident page is enough, because no page is left before it is finished");
		pages.release(new WorkspacePlan.WorkState(work, 0, Thread.NORM_PRIORITY, false, true));
	}

	// One column more than the grid on every side, scattered so that page runs are short, and row by row.
	private static void assertLists(Heightmap map, PreparationLattice grid, LatticeSampler.Sampled sampled,
			WorkspacePlan.WorkKey work, ChangeSet.Lease epoch, int present, float[] frame) {
		var pages = new RawHeightPages(work, 3, new RawHeightPages.Capacity(4, 4, 4, 0, 0), null, true, null);
		var raw = pages.bind(epoch, RawHeightPagesTest.key(epoch, SurfaceView.Layer.RAW, SurfaceView.Unit.NORMALIZED_FLOAT));
		int width = grid.width(), edge = width + 2, count = edge * edge;
		int[] x = new int[count], z = new int[count], at = new int[count];
		float[] heights = new float[count];
		try (var direct = new TerrainBlockSource(map, grid, sampled, 1, SolveControl.NONE, Thread::new);
		     var paged = new TerrainBlockSource(map, grid, sampled, 1, SolveControl.NONE, Thread::new,
			     TerrainBlockSource.Options.NONE.withPages(raw))) {
			for (var source : List.of(direct, paged, paged)) {
				var lane = assertInstanceOf(HeightColumns.class, source.pointSampler());
				for (int step : new int[]{83, 1}) {
					for (int i = 0; i < count; i++) {
						at[i] = (int) ((long) i * step % count);
						x[i] = grid.originX() - 1 + at[i] % edge;
						z[i] = grid.originZ() - 1 + at[i] / edge;
					}
					lane.heights(x, z, count, heights);
					for (int i = 0; i < count; i++) {
						int column = at[i] % edge - 1, row = at[i] / edge - 1;
						boolean inside = column >= 0 && row >= 0 && column < width && row < width;
						float value = inside ? frame[row * width + column] : Float.NaN;
						assertEquals(Float.floatToRawIntBits(value), Float.floatToRawIntBits(heights[i]), column + "," + row);
					}
				}
			}
		}
		var sample = new PreparationMetrics.WorkSample(work, "lists", 3, "lists", "heights", 0,
			new PreparationMetrics.Timing(1, 1, -1, -1, -1, -1), false, null);
		var bill = pages.drain(sample, null, null).costs();
		assertEquals(present, bill.rawNewlyEvaluated());
		assertEquals(0, bill.rawRecomputed());
		assertEquals(3L * present, bill.rawAlreadyPresent());
		pages.release(new WorkspacePlan.WorkState(work, 0, Thread.NORM_PRIORITY, false, true));
	}

	@Test
	void mixedPageAddressesAndRevisionChecksSurviveTheResidentFastPath() {
		try (var pool = new RawHeightPagesTest.Pool(2, 2, null);
		     var equal = new ChangeSet.Lease(RawHeightPagesTest.revision(0, 96));
		     var newer = new ChangeSet.Lease(RawHeightPagesTest.revision(1, 96))) {
			long first = RawHeightKey.address(-1, -1), second = RawHeightKey.address(-33, -33);
			assertEquals(Long.hashCode(first), Long.hashCode(second));
			assertTrue(RawHeightKey.of(pool.raw.source, first).hashCode() != RawHeightKey.of(pool.raw.source, second).hashCode());
			var same = pool.pages.bind(equal, pool.raw.source);
			assertEquals(1f, same.raw(-1, -1, true, (x, z) -> 1f));
			assertEquals(2f, same.raw(-33, -33, true, (x, z) -> 2f));
			// Mutation: dropping the full comparison for a different revision would accept this binding.
			assertThrows(IllegalStateException.class, () -> pool.pages.bind(newer, pool.raw.source));
			equal.close();
			assertThrows(IllegalStateException.class, () -> same.raw(-33, -33, true, (x, z) -> 3f));
			var bill = pool.pages.drain(pool.sample("diagonal"), null, null);
			assertEquals(2, bill.costs().rawNewlyEvaluated());
			assertEquals(0, bill.costs().rawRecomputed());
		}
	}

	private static void assertFrameBits(RawHeightPages.Access raw, PreparationLattice lattice, int seed, int units,
			float[] expected, float[] frame) {
		int x0 = lattice.originX(), z0 = lattice.originZ(), edge = lattice.width();
		try (var held = raw.pin(RawHeightKey.address(x0, z0), RawHeightKey.address(lattice.maxX(), z0),
				RawHeightKey.address(x0, lattice.maxZ()), RawHeightKey.address(lattice.maxX(), lattice.maxZ()))) {
			assertNotNull(held);
			for (int i = 0; i < expected.length; i++) {
				int x = x0 + i % edge, z = z0 + i / edge;
				String where = "seed " + seed + " at " + x + "," + z;
				var view = held.view(x, z);
				boolean present = Float.isFinite(expected[i]);
				assertEquals(present, view.valid(view.key(), x, z), "valid " + where);
				assertEquals(Float.floatToRawIntBits(expected[i] * units), Float.floatToRawIntBits(frame[i]), "scaled " + where);
				if (!present) continue;
				long bits = view.bitsAt(view.key(), x, z);
				float scalar = expected[i];
				assertRawBits(scalar, bits, where);
				if (seed == 42 && i == edge) { // The cold bay sample at -57008,64145.
					assertThrows(AssertionError.class, () -> assertRawBits(scalar, bits ^ 1L, where));
				}
			}
		}
	}

	private static void assertRawBits(float expected, long bits, String where) {
		assertEquals(Integer.toUnsignedLong(Float.floatToRawIntBits(expected)), bits, "raw " + where);
	}

	@Test
	void savingAndReloadingAPresetPreservesItsCodecBytes() {
		var plain = TestContexts.preset();
		var encoded = Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, plain).getOrThrow();
		var decoded = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
		assertEquals(encoded.toString(), Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow().toString());
		assertEquals(FluvialInputFingerprint.from(plain), FluvialInputFingerprint.from(decoded));
		assertEquals(CanonicalSettingsFingerprint.of(plain.fluvialErosion()),
			CanonicalSettingsFingerprint.of(decoded.fluvialErosion()));
	}

	@Test
	void prefetchReadsTheInstallationPerformanceConfig() throws IOException {
		Path file = PerformanceConfig.DEFAULT_FILE_PATH;
		Files.createDirectories(file.getParent());
		var identity = ArtifactFingerprint.hashUtf8("local-config-test");
		var reservations = new HeapReservations(AdmissionCollector.shared());
		Files.writeString(file, "threadCount=6\n");
		assertFalse(TerrainBlockSource.Options.configured(42, identity, reservations, () -> 0L).prefetch());
		try {
			Files.writeString(file, "threadCount=6\nprefetchExactHeights=true\n");
			assertTrue(TerrainBlockSource.Options.configured(42, identity, reservations, () -> 0L).prefetch());
		} finally {
			Files.writeString(file, "threadCount=6\nprefetchExactHeights=false\n");
		}
		assertFalse(TerrainBlockSource.Options.configured(42, identity, reservations, () -> 0L).prefetch());
	}

	@Test
	void oldPrefetchPresetKeyLoadsAndIsDroppedOnSave() {
		var codec = Preset.DIRECT_CODEC;
		var plain = TestContexts.preset().copy();
		plain.fluvialErosion().lakeAmount = 0.25;
		var baseline = codec.encodeStart(JsonOps.INSTANCE, plain).getOrThrow();
		var obsolete = baseline.deepCopy().getAsJsonObject();
		var fluvial = obsolete.getAsJsonObject("fluvialErosion");
		fluvial.addProperty("prefetchExactHeights", true);
		var decoded = codec.parse(JsonOps.INSTANCE, obsolete).getOrThrow();
		assertEquals(baseline, codec.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow());
		fluvial.addProperty("unrecognizedFluvialSetting", true);
		assertTrue(codec.parse(JsonOps.INSTANCE, obsolete).error().isPresent());
	}

	@Test
	void lowHeapUsesTheExactDemandPath(@TempDir Path dir) {
		try (var fixture = fixture(dir, 287L << 20, false)) {
			fixture.source.prefillFrames(0, 0, 8, 1, 1);
			assertEquals(0, fixture.samples.get(), "prefill must honor the heap margin");
			assertExact(fixture.source);
			assertEquals(81, fixture.samples.get());
		}
	}

	@Test
	void failedCacheReadRecomputesTheExactFrame(@TempDir Path dir) throws ReflectiveOperationException, IOException {
		try (var fixture = fixture(dir, Long.MAX_VALUE, false)) {
			fixture.source.prefillFrames(0, 0, 8, 1, 1);
			assertEquals(81, fixture.samples.get());
			assertExact(fixture.source);
			assertEquals(81, fixture.samples.get(), "the prefetched frame was used");
			var frames = TerrainBlockSource.class.getDeclaredField("frames");
			frames.setAccessible(true);
			var lease = TerrainFrameCache.class.getDeclaredField("lease");
			lease.setAccessible(true);
			((TerrainScratch.Lease) lease.get(frames.get(fixture.source))).file.truncate(0);
			assertExact(fixture.source);
			assertEquals(162, fixture.samples.get(), "short cached reads must trigger an exact resample");
		}
	}

	@Test
	void cancellationDuringPrefillClosesAttempt(@TempDir Path dir) throws IOException {
		try (var fixture = fixture(dir, Long.MAX_VALUE, true)) {
			assertThrows(CancellationException.class, () -> fixture.source.prefillFrames(0, 0, 8, 1, 1));
			assertTrue(fixture.samples.get() > 0, "cancellation arrived after sampling started");
		}
		try (var files = Files.newDirectoryStream(dir.resolve("cache/reterraforged/hydrology-scratch"), "*.frames")) {
			assertFalse(files.iterator().hasNext(), "cancellation leaves no frame file or live attempt");
		}
	}

	@Test
	void liveCancellationStopsPrefillBeforeTheNextBandAndReleasesAttempt(@TempDir Path dir) throws IOException {
		try (var fixture = fixture(dir, Long.MAX_VALUE, true)) {
			assertThrows(CancellationException.class, () -> fixture.source.prefillFrames(0, 0, 8, 1, 1));
			int samples = fixture.samples.get();
			assertTrue(samples > 0 && samples <= 8 * 9, "the cancelled request never samples a second band");
			try (var files = Files.newDirectoryStream(dir.resolve("cache/reterraforged/hydrology-scratch"), "*.frames")) {
				assertFalse(files.iterator().hasNext(), "prefill releases its attempt before returning cancellation");
			}
		}
	}

	private static void assertExact(TerrainBlockSource source) {
		float[] frame = new float[81];
		source.loadFrame(0, 0, 9, frame);
		for (int z = 0; z < 9; z++) {
			for (int x = 0; x < 9; x++) {
				assertEquals(Float.floatToRawIntBits(96 * terrainHeight(x, z)), Float.floatToRawIntBits(frame[z * 9 + x]),
					"fallback height bits");
			}
		}
	}

	private static TerrainBlockSource.Options options(Path dir, boolean prefetch, long heap) {
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("frame-test"), ignored -> 32L << 30);
		return new TerrainBlockSource.Options(scratch, prefetch, new HeapReservations(AdmissionCollector.shared()), () -> heap);
	}

	@Test
	void borrowedRawPagesJoinPointsFramesAndRillsWithoutChangingUnitsOrOwnership(@TempDir Path dir) {
		try (var pool = new RawHeightPagesTest.Pool(2, 2, null);
		     var fixture = fixture(dir, Long.MAX_VALUE, false, pool.raw)) {
			float raw = Float.intBitsToFloat(0x3eaaaaab);
			pool.raw.raw(0, 0, false, (x, z) -> raw);
			pool.raw.raw(-1, 0, false, (x, z) -> raw);
			var source = fixture.source;
			assertTrue(Float.isNaN(source.pointSampler().height(-1, 0)));
			assertEquals(Float.floatToRawIntBits(raw * 96), Float.floatToRawIntBits(source.height(0, 0)));
			assertEquals(Double.doubleToRawLongBits(raw * 96.0), Double.doubleToRawLongBits(source.rillBaseHeight(0, 0)));
			var rill = source.rillSampler();
			assertTrue(Double.isNaN(rill.at(-1, 0)));
			assertEquals(Double.doubleToRawLongBits(raw * 96.0), Double.doubleToRawLongBits(rill.at(0, 0)));
			float[] frame = new float[81];
			source.prefillFrames(0, 0, 8, 1, 1);
			source.loadFrame(0, 0, 9, frame);
			assertEquals(raw * 96, frame[0]);
			assertEquals(terrainHeight(8, 8) * 96, frame[80]);
			assertEquals(80, fixture.samples.get());
			assertEquals(84 + 1, pool.pages.drain(pool.sample("consumers"), null, null).costs().rawAlreadyPresent(),
				"one extra hit from the lane's rill sampler");
			// A delta can claim the offshore column. Neither ownership nor the ordinary raw page supplies its seabed.
			var sea = new float[2];
			source.pointSampler().seaHeights(new int[] {-1, 0}, new int[] {0, 0}, 2, sea);
			assertEquals(source.seaHeight(-1, 0), sea[0]);
			assertEquals(source.seaHeight(0, 0), sea[1]);
		}
	}

	@Test
	void cancelledBatchLeavesOnlyThePriorHit(@TempDir Path dir) {
		try (var pool = new RawHeightPagesTest.Pool(1, 1, null);
		     var fixture = fixture(dir, Long.MAX_VALUE, true, pool.raw)) {
			pool.raw.raw(0, 0, false, (x, z) -> -0.0f);
			assertThrows(CancellationException.class, () -> fixture.source.loadFrame(0, 0, 4, new float[16]));
			assertTrue(fixture.samples.get() > 0);
			var invoice = pool.pages.drain(pool.sample("cancel"), null, null);
			assertEquals(1, invoice.costs().rawNewlyEvaluated());
			assertEquals(1, invoice.costs().rawAlreadyPresent());
			try (var held = pool.raw.pin(RawHeightKey.address(0, 0))) {
				var view = held.view(0, 0);
				assertEquals(0x80000000L, view.bitsAt(view.key(), 0, 0));
				for (int i = 1; i < 16; i++) assertFalse(view.valid(view.key(), i % 4, i / 4));
			}
		}
	}

	@Test
	void pinnedCapacityBillsDirectBatchAndLaterPointRecomputation(@TempDir Path dir) {
		try (var pool = new RawHeightPagesTest.Pool(1, 1, null);
		     var fixture = fixture(dir, Long.MAX_VALUE, false, pool.raw)) {
			var sizes = new ArrayList<Integer>();
			var duplicates = new ArrayList<Long>();
			fixture.source.traceBatches((n, repeated) -> {
				sizes.add(n);
				duplicates.add(repeated);
			});
			float[] frame = new float[64];
			try (var busy = pool.raw.pin(RawHeightKey.address(-1, 0))) {
				assertNotNull(busy);
				fixture.source.loadFrame(0, 0, 8, frame);
			}
			for (int i = 0; i < frame.length; i++) {
				assertEquals(Float.floatToRawIntBits(96 * terrainHeight(i % 8, i / 8)), Float.floatToRawIntBits(frame[i]));
			}
			assertEquals(frame[0], fixture.source.pointSampler().height(0, 0));
			assertEquals(terrainHeight(0, 0) * 96.0, fixture.source.rillBaseHeight(0, 0));
			assertEquals(List.of(64), sizes, "the subsequent point must not enter the batch kernel");
			assertEquals(List.of(0L), duplicates);
			var invoice = pool.pages.drain(pool.sample("pressure"), null, null);
			assertEquals(66, invoice.volumes().rawRequests());
			assertEquals(1, invoice.costs().rawAlreadyPresent());
			assertEquals(64, invoice.costs().rawNewlyEvaluated());
			assertEquals(1, invoice.costs().rawRecomputed());
			System.out.println("PRESSURE_BATCH batches=" + sizes + " duplicates=" + duplicates);
		}
	}

	@Test
	void heightScaleMustMatchTheProducer(@TempDir Path dir) {
		try (var pool = new RawHeightPagesTest.Pool(1, 1, null)) {
			assertThrows(IllegalArgumentException.class, () -> fixture(dir, Long.MAX_VALUE, false, pool.raw, 64));
		}
	}

	@Test
	void cancelledEvaluationCannotLeaveAValidColumn(@TempDir Path dir) {
		try (var pool = new RawHeightPagesTest.Pool(1, 1, null);
		     var fixture = fixture(dir, Long.MAX_VALUE, true, pool.raw)) {
			assertThrows(CancellationException.class, () -> fixture.source.height(0, 0));
			try (var held = pool.raw.pin(RawHeightKey.address(0, 0))) {
				var view = held.view(0, 0);
				assertFalse(view.valid(view.key(), 0, 0));
			}
		}
	}

	private static Fixture fixture(Path dir, long heap, boolean cancelDuringSample) {
		return fixture(dir, heap, cancelDuringSample, null);
	}

	private static Fixture fixture(Path dir, long heap, boolean cancelDuringSample, RawHeightPages.Access pages) {
		return fixture(dir, heap, cancelDuringSample, pages, 96);
	}

	private static Fixture fixture(Path dir, long heap, boolean cancelDuringSample, RawHeightPages.Access pages, int scale) {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var original = context.generator.getHeightmap();
		var samples = new AtomicInteger();
		var cancelled = new AtomicBoolean();
		var map = new Heightmap((cell, x, z) -> {
			samples.incrementAndGet();
			if (cancelDuringSample) cancelled.set(true);
			cell.height = terrainHeight((int) x, (int) z);
		}, (cell, x, z) -> {}, original.continent(), original.climate(), original.levels(), original.controlPoints(),
			1.0F, original.beachNoise(), original.fakeWaterBiomeResolver());
		var lattice = new PreparationLattice(0, 0, 4, 3, 3, true);
		byte[] kinds = new byte[9], owned = new byte[9];
		Arrays.fill(kinds, HydrologyInput.LAND);
		Arrays.fill(owned, (byte) 1);
		var sampled = new LatticeSampler.Sampled(new float[9], kinds, owned, new float[9], new float[9], new long[0], 9, 62.0F, scale);
		var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY, cancelled::get);
		var control = new SolveControlAdapter(cancelled::get, (stage, fraction) -> {}).controlled(work);
		var threads = SharedRowBatches.factory(control, Thread::new);
		try {
			return new Fixture(context, new TerrainBlockSource(map, lattice, sampled, 4, control, threads,
				options(dir, true, heap).withPages(pages)), samples);
		} catch (RuntimeException failure) {
			context.close();
			throw failure;
		}
	}

	private record Fixture(GeneratorContext context, TerrainBlockSource source, AtomicInteger samples) implements AutoCloseable {
		@Override public void close() {
			try {
				this.source.close();
			} finally {
				this.context.close();
			}
		}
	}
}
