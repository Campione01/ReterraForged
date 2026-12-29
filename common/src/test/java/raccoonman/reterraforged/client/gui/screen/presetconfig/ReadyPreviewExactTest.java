package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewFlowArea;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationLattice;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * On a stored READY island over real terrain, the progressive frame of a view ends equal to the frame the blocking pass reads
 * from exact heights, pixel for pixel, in a fact view, in the flow view and in a plain view's geometry. The plain view's first copy
 * holds the source's batch values at the centres of its blocks.
 */
class ReadyPreviewExactTest {
	private static final PreviewProjection.Identity IDENTITY = new PreviewProjection.Identity("hash", 1L, "hash");
	private static final int SIZE = 16;
	private static final float ORIGIN_X = -8, ORIGIN_Z = 0, STEP = 2;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theExactCopyUsesTheClimateOfEachBankAfterTheDraft() throws Exception {
		var read = new ReadParameters();
		read.valleySides = true;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 16, 16, 16, 63, read);
		int n = Math.ceilDiv(15 * 16, ChannelVectors.INDEX_CELL) + 1;
		var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[]{72}, new int[]{1}, 0, 0, n, n, new int[n * n + 1], new int[0]);
		var form = new StoredForm(header, new StoredForm.Tile[]{tile(header, 0)}, vectors);
		var plan = RillPlan.readOrdered(SIZE, true, true, i -> new RillPlan.Column(80, 64 + i, 89, 90));
		try (var reader = new FluvialReader(form)) {
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 240, 240).withRills(plan);
			var terrain = terrain();
			var overlay = new RealisticFluvialOverlay(List.of(island), terrain.levels.worldHeight);
			var base = new ReadyPreviewBase(terrain, overlay, () -> true);
			try (var source = new ReadyPreviewFacts(List.of(island), IDENTITY, () -> true, terrain, base, index -> null)) {
				var climate = new CompletableFuture<CellLookup>();
				var view = new ReadyPreviewBase.Viewport(72, 64, 1, SIZE, SIZE);
				var job = new ReadyPreviewJob(RenderMode.FLUVIAL_FLOW, false, view, IDENTITY, Runnable::run, 1, 0, 4, () -> true);
				job.begin(source, new Object(), climate);
				assertNotNull(job.first().get(10, TimeUnit.SECONDS));
				assertFalse(job.latest().complete());
				var cold = new Cell();
				cold.biome = BiomeType.TUNDRA;
				var warm = new Cell();
				warm.biome = BiomeType.GRASSLAND;
				climate.complete((column, row) -> column < 8 ? cold : warm);
				var grid = complete(job);
				assertEquals(89, grid.solid(8, 8));
				assertEquals(90, grid.fluid(8, 8));
				var placed = new BlockSample();
				for (int column : new int[]{7, 9}) {
					int x = view.blockX(column), z = view.blockZ(8);
					reader.sampleForPlacement(x, z, base.exactHeightIfReady(x, z), placed, column == 7, plan);
					assertEquals(column == 9, placed.creekSide());
					assertEquals(base.quantizer().solidTopY(placed.height), grid.solid(column, 8));
				}
			}
		}
	}

	@Test
	void theCompleteCopyEqualsTheBlockingFrame(@TempDir Path directory) throws Exception {
		int spacing = 16;
		int width = StoredForm.TILE + 2, height = 3;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, spacing, width, height, 63, new ReadParameters());
		int cellsX = Math.ceilDiv((width - 1) * spacing, ChannelVectors.INDEX_CELL) + 1;
		int cellsZ = Math.ceilDiv((height - 1) * spacing, ChannelVectors.INDEX_CELL) + 1;
		var vectors = ChannelVectors.of(new int[] {0}, new float[0], new float[0], new float[0], new float[0], new float[0],
			new int[0], new int[0], new byte[0], new float[] {72}, new int[] {1}, 0, 0, cellsX, cellsZ,
			new int[cellsX * cellsZ + 1], new int[0]);
		var stored = new StoredForm(header, new StoredForm.Tile[] { tile(header, 0), tile(header, 1) }, vectors);
		int units;
		var probe = terrain();
		try {
			units = probe.generator.getHeightmap().levels().worldHeight;
		} finally {
			probe.close();
		}
		var area = new float[width * height];
		area[width + 1] = 4096;
		var flow = new PreviewFlowArea(new PreparationLattice(0, 0, spacing, width, height, true), area);
		var codecs = HydrologyArtifactCodecs.production();
		var store = new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, codecs, CompressionCodec.DEFLATE);
		var identity = ArtifactFingerprint.hashUtf8("READY progressive fixture");
		var written = StoredFormFiles.write(store, 42, identity, identity, "1".repeat(32), units, identity, stored);
		ExecutorService pool = Executors.newFixedThreadPool(4, task -> new Thread(task, "test READY worker"));
		try (var raster = RasterContainer.open(store.directory().resolve(written.raster().fileName()), written.raster(), codecs, ArtifactLimits.PREVIEW)) {
			var tiles = new RasterTileCache(raster, 4);
			var decoded = StoredFormFiles.readReaderData(store, written.raster(), written.vectors(), raster.header(), header);
			var island = new RealisticFluvialOverlay.Island(decoded.reader(tiles), 0, 0, (width - 1) * spacing, (height - 1) * spacing,
				new long[0], tiles);
			var ready = ready(() -> facts(island, units, flow));
			for (RenderMode mode : new RenderMode[] { RenderMode.FLUVIAL_LANDFORM, RenderMode.FLUVIAL_EROSION, RenderMode.FLUVIAL_FLOW, RenderMode.HYPSOMETRIC }) {
				var blocking = ReadyPreviewFacts.render(ready, mode, ORIGIN_X, ORIGIN_Z, STEP, SIZE, () -> true);
				assertNotNull(blocking, mode.name());
				try (var source = facts(island, units, flow)) {
					var job = new ReadyPreviewJob(mode, mode != RenderMode.FLUVIAL_FLOW, new ReadyPreviewBase.Viewport(ORIGIN_X, ORIGIN_Z, STEP, SIZE, SIZE),
						IDENTITY, pool, 4, 0, Integer.MAX_VALUE, () -> true);
					job.begin(source, new Object());
					var first = job.first().get(60, TimeUnit.SECONDS);
					if (mode == RenderMode.HYPSOMETRIC) assertCentred(first, island, units);
					var complete = complete(job);
					assertArrayEquals(blocking.colors(), complete.colors(), mode + ": the complete copy has the blocking frame's colours");
					assertArrayEquals(blocking.solid(), complete.solid(), mode + ": and its solid tops");
					assertArrayEquals(blocking.fluid(), complete.fluid(), mode + ": and its water tops");
					assertArrayEquals(blocking.runoffArea(), complete.runoffArea(), mode + ": and its runoff areas");
					assertArrayEquals(blocking.reading(), complete.reading(), mode + ": and what the line under the map reads");
					int owned = 0, refined = 0;
					for (int at = 0; at < SIZE * SIZE; at++) {
						if (blocking.solid()[at] != Integer.MIN_VALUE) owned++;
						if (first.solid()[at] != complete.solid()[at]) refined++;
					}
					assertTrue(owned > 0 && owned < SIZE * SIZE, mode + ": the view holds owned and unowned ground");
					assertTrue(refined > 0, mode + ": the exact copy changed the coarse one");
				}
			}
		} finally {
			pool.shutdownNow();
		}
	}

	private static ReadyPreviewFacts.Grid complete(ReadyPreviewJob job) throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
		while (true) {
			var latest = job.latest();
			if (latest != null && latest.complete()) return latest.grid();
			assertFalse(job.first().isCompletedExceptionally(), "the job failed");
			if (job.first().isDone() && !job.refining()) fail("the job stopped before its exact copy");
			if (System.nanoTime() > deadline) fail("no exact copy within three minutes");
			Thread.sleep(20);
		}
	}

	// Each 8 by 8 block of the first copy holds what a point read at the block's centre gives.
	private static void assertCentred(ReadyPreviewFacts.Grid first, RealisticFluvialOverlay.Island island, int units) {
		var terrain = terrain();
		try (var base = new ReadyPreviewBase(terrain, new RealisticFluvialOverlay(List.of(island), units), () -> true)) {
			var view = new ReadyPreviewBase.Viewport(ORIGIN_X, ORIGIN_Z, STEP, SIZE, SIZE);
			var point = new ReadyPreviewBase.CoarsePoint();
			int owned = 0;
			for (int z = 0; z < SIZE; z++) {
				for (int x = 0; x < SIZE; x++) {
					int bx = view.blockX(x - x % 8 + 4), bz = view.blockZ(z - z % 8 + 4), at = z * SIZE + x;
					boolean ready = base.sampleCoarse(bx, bz, point);
					if (ready) owned++;
					assertEquals(ready ? point.solidTopY() : Round6Contracts.NO_Y, first.solid()[at], "the solid top at " + x + ", " + z);
					assertEquals(ready ? point.waterTopY() : Round6Contracts.NO_Y, first.fluid()[at], "the water top at " + x + ", " + z);
				}
			}
			assertTrue(owned > 0, "the first copy reads READY ground");
		} finally {
			GeneratorContext.closeQuietly(terrain);
		}
	}

	private static ReadyPreviewFacts facts(RealisticFluvialOverlay.Island island, int units, PreviewFlowArea flow) {
		var terrain = terrain();
		var base = new ReadyPreviewBase(terrain, new RealisticFluvialOverlay(List.of(island), units), () -> true);
		return new ReadyPreviewFacts(List.of(island), IDENTITY, () -> true, terrain, base, index -> flow);
	}

	private static GeneratorContext terrain() {
		var preset = TestContexts.preset();
		preset.filters().erosion.dropletsPerChunk = 4;
		preset.filters().smoothing.iterations = 0;
		return GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
	}

	private static FluvialPreviewCoordinator.ReadyFacts ready(java.util.function.Supplier<ReadyPreviewFacts> open) {
		FluvialResult result = new FluvialResult() {
			@Override
			public FluvialResultIdentity identity() {
				return new FluvialResultIdentity("hash", "hash", 42L, "input", "settings");
			}

			@Override
			public boolean ownsAnchor(int x, int z) {
				return true;
			}

			@Override
			public FluvialOverlay overlay() {
				return null;
			}

			@Override
			public FluvialBundle bundle() {
				return java.util.List::of;
			}

			@Override
			public void release() {
			}

			@Override
			public PreviewProjection.Frame previewFacts(PreviewProjection.Identity identity, BooleanSupplier current) {
				return open.get();
			}
		};
		return new FluvialPreviewCoordinator.ReadyFacts(result, IDENTITY);
	}

	// One row of lake at node (1, 1), ground 67 under a correction of 100 in the first stored tile, none stored in the second.
	private static StoredForm.Tile tile(StoredForm.Header header, int tx) {
		int nodes = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[nodes];
		short[] dz = new short[nodes];
		short[] elevation = tx == 0 ? new short[nodes] : null;
		short[] lakes = tx == 0 ? new short[nodes] : null;
		int origin = tx * StoredForm.TILE - StoredForm.APRON_LO;
		for (int z = 0; z < header.height; z++) {
			for (int x = Math.max(0, origin); x < Math.min(header.width, origin + StoredForm.EDGE); x++) {
				int at = (z + StoredForm.APRON_LO) * StoredForm.EDGE + x - origin;
				flags[at] = StoredForm.OWNED;
				dz[at] = (short) Math.round(100 / StoredForm.DZ_QUANTUM);
				if (elevation != null) elevation[at] = (short) Math.round(67 / StoredForm.Z_QUANTUM);
				if (x == 1 && z == 1) {
					flags[at] |= StoredForm.LAKE;
					lakes[at] = 1;
				}
			}
		}
		return new StoredForm.Tile(tx, 0, dz, elevation, flags, lakes);
	}
}
