package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePlacementBase.Layout;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierBasins;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBandTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.LakeDivideTest;

class GlacierSurveyTest {
	@Test void exactHeightsFlowAndIceUseTheDivideBeforeSmoothing() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		var ctx = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		try (var reader = new FluvialReader(LakeDivideTest.shore(63))) {
			var land = ctx.generator.getHeightmap();
			var map = new Heightmap((cell, x, z) -> {
				assertEquals(0F, x);
				assertTrue(z == 5 || z == 14);
				cell.height = (z == 5 ? 100F : 100.25F) / ctx.levels.worldHeight;
			}, land.region(), land.continent(), land.climate(), ctx.levels, land.controlPoints(), 1,
				land.beachNoise(), land.fakeWaterBiomeResolver());
			var divides = FluvialMarks.lakeDivides(map);
			var identity = new PreviewProjection.Identity("lake", 1, "ice");
			var request = new PreviewProjection.Request(PreviewProjection.Status.READY, identity);
			var pixel = new PreviewProjection.Pixel();
			var flow = new Round6Contracts.PointFacts();
			var detail = new FluvialReader.PointDetail();
			var point = new BlockSample();
			var levels = new Round6Contracts.Quantizer() {
				@Override public int solidTopY(double y) { return (int) y; }
				@Override public int waterTopY(double y) { return (int) y; }
			};
			for (int z : new int[]{5, 14}) {
				boolean wet = z == 5;
				double filtered = wet ? 100.25 : 99.75;
				assertTrue(PreviewProjection.sample(identity, request, (x, row) -> filtered, reader, RillPlan.EMPTY,
					false, levels, 0, z, pixel, divides));
				assertEquals(filtered, pixel.facts().rawGround);
				assertEquals(wet ? 100 : Round6Contracts.NO_Y, pixel.waterY());
				reader.samplePreviewPoint(0, z, filtered, flow, detail, levels, RillPlan.EMPTY, false, divides);
				assertEquals(pixel.waterY(), flow.waterY);
				assertEquals(pixel.solidY(), flow.solidTopY);
				double dry = GlacierSurvey.dry(reader, RillPlan.EMPTY, divides, point, 0, z, filtered);
				assertEquals(wet, Double.isNaN(dry));
			}
			// Plain land and the lake interior have no need of the incoming height.
			assertTrue(Double.isFinite(GlacierSurvey.dry(reader, RillPlan.EMPTY, divides, point, -8, 5, 101)));
			assertTrue(Double.isNaN(GlacierSurvey.dry(reader, RillPlan.EMPTY, divides, point, 8, 5, 99)));
		} finally {
			ctx.close();
		}
	}

	private static final Layout LAYOUT = new Layout(3, 2, 2);

	private static final class Room implements Lease, SolveControl {
		final long minimum, limit;
		long held, peak;

		Room(GeneratorContext context, int granted) {
			long lane = (context.preset.filters().erosion.isPhacelle() ? 34L : 15L) * 192 * 192 + 4L * 128 * 128 + (512L << 10);
			this.minimum = NativeAdaptivePlacementBase.tileWorkspaceBytes(context, LAYOUT)
				+ NativeAdaptivePlacementBase.coastalWorkspaceBytes(context) + lane;
			this.limit = this.minimum + (granted - 1) * lane;
		}

		@Override public Lease riverLease() { return this; }
		@Override public boolean cancelled() { return false; }
		@Override public void progress(String stage, double fraction) {}
		@Override public void reserveRequired(String part, long bytes) {
			if (bytes > 0) assertEquals(this.minimum, bytes);
			this.held += bytes;
			this.peak = Math.max(this.peak, this.held);
		}
		@Override public boolean reserveIfFree(String part, long bytes) {
			assertTrue(this.held >= this.minimum);
			if (this.held + bytes > this.limit) return false;
			this.held += bytes;
			this.peak = this.held;
			return true;
		}
	}

	@Test void onlyTheFirstLaneIsRequiredAndEveryGrantReadsTheSameGround() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset().forNewWorld();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 2, 2, null);
		try (var reader = new FluvialReader(RiverBandTest.table(RiverBandTest.straight(16)))) {
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1016, 1016);
			var overlay = new RealisticFluvialOverlay(List.of(island), context.levels.worldHeight);
			var serial = read(context, overlay, reader, 1, 1);
			assertArrayEquals(serial, read(context, overlay, reader, 16, 1));
			assertArrayEquals(serial, read(context, overlay, reader, 16, 16));
		} finally {
			context.close();
		}
	}

	private static long[] read(GeneratorContext context, RealisticFluvialOverlay overlay, FluvialReader reader, int threads, int granted) {
		var room = new Room(context, granted);
		byte[] wanted = new byte[512 * 512];
		for (int z = 0; z < 512; z += 8) for (int x = 0; x < 512; x += 8) wanted[z * 512 + x] = 1;
		double[] heights = new double[wanted.length];
		try (var workers = new RowParallel(threads, null, room);
				var survey = new GlacierSurvey(context, overlay, LAYOUT, workers, reader, RillPlan.EMPTY, room)) {
			survey.read(0, 0, 512, wanted, heights);
			assertEquals(room.limit, room.peak);
			assertTrue(Double.isNaN(heights[200 * 512 + 144]));
			assertTrue(Arrays.stream(heights).anyMatch(y -> y > 0));
		}
		assertEquals(0, room.held);
		return Arrays.stream(heights).mapToLong(Double::doubleToRawLongBits).toArray();
	}

	@Test void aLakeReturnsItsNumberAndLevelThroughThePublicationCallbackInAnyLaneOrder() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.glaciers().enabled = true;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 2, 2, null);
		var form = LakeDivideTest.shore(63);
		form.header.read.glaciers = true;
		try (var reader = new FluvialReader(form)) {
			var island = new RealisticFluvialOverlay.Island(reader, -32, -32, 31, 31);
			var overlay = new RealisticFluvialOverlay(List.of(island), context.levels.worldHeight);
			assertArrayEquals(lake(context, overlay, reader, 1), lake(context, overlay, reader, 16));
		} finally {
			context.close();
		}
	}

	private static double[] lake(GeneratorContext context, RealisticFluvialOverlay overlay, FluvialReader reader, int threads) {
		var room = new Room(context, threads);
		byte[] wanted = new byte[512 * 512];
		for (int z = 0; z < 512; z += 8) for (int x = 0; x < 512; x += 8) wanted[z * 512 + x] = 1;
		double[] ground = new double[wanted.length];
		try (var workers = new RowParallel(threads, null, room);
				var survey = new GlacierSurvey(context, overlay, LAYOUT, workers, reader, RillPlan.EMPTY, room)) {
			GlacierBasins.Floor floor = survey::read;
			floor.read(-256, -256, 512, wanted, ground);
		}
		int inside = 264 * 512 + 264;
		assertEquals(GlacierBasins.Floor.LAKE, wanted[inside]);
		assertEquals((100 << 16) + 1, ground[inside]);
		assertNotEquals(GlacierBasins.Floor.LAKE, wanted[0]);
		assertTrue(Double.isNaN(ground[0]));
		return ground;
	}
}
