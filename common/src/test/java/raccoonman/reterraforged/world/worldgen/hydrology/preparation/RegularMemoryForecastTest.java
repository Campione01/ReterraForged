package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ExactProfileAssemblyTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegularMemoryProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

import static org.junit.jupiter.api.Assertions.*;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class RegularMemoryForecastTest {
	private static final long CLIENT_USED = 400_886_680L;
	private static final long MAX = 8L << 30;
	private static final String ENGINE = "rtf.fluvial.evolutionEngine";

	@BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static Preset syntheticPreset() {
		var preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.fluvialErosion().fastMode = false;
		return preset;
	}

	private static HeapReservations account(long max, long used) {
		return new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime, max, () -> max - used);
	}

	private static JsonObject fixture(String name) throws Exception {
		try (var input = RegularMemoryForecastTest.class.getResourceAsStream("/gates/" + name + ".json")) {
			return JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
		}
	}

	@Test void editorDispatchesTheOwnerIslandAtThreeGiBButRefusesTwoAndAHalf(@TempDir Path directory) throws Exception {
		// K3 shares the owner's filters and vertical settings. Restore the owner's
		// continental field and terrain instead of using the 3,000-block factory island.
		var json = fixture("islands-d240-k3");
		var terrain = fixture("islands-d207-terrain");
		json.add("terrain", terrain.get("terrain"));
		for (String key : List.of("continent", "controlPoints")) {
			json.getAsJsonObject("world").add(key, terrain.getAsJsonObject("world").get(key));
		}
		var preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.fluvialErosion().fastMode = false;
		var request = FluvialPreparationRequest.forEditor(preset, TestContexts.noise(preset), 42);
		var service = new FluvialPreparationService(directory, 16);
		var captured = new AtomicReference<FullModeMemoryForecast.Input>();
		service.forecastForTest(account(MAX, CLIENT_USED), input -> {
			captured.set(input);
			return FullModeMemoryForecast.MODEL.estimate(input);
		});
		var dispatched = new AtomicReference<LandmassPreparation.Plan>();
		service.computeForTest((plan, index) -> {
			dispatched.set(plan);
			return new LandmassPreparation.Cancelled(FluvialPreparationProgress.Stage.LATTICE);
		});
		assertThrows(CancellationException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var input = captured.get();
		assertSame(input.plan(), dispatched.get());
		assertFalse(input.plan().profile().isFast());
		assertEquals(9_604_161, input.lattice().nodes());
		long peak = FullModeMemoryForecast.MODEL.estimate(input).bytes();
		// What the solver itself has live after a collection is 1,614 MiB at most, less a quiet game's 90 MiB.
		assertTrue(peak >= 1524L << 20 && peak <= (1614L << 20) * 3 / 2, "regular projection " + peak);
		var start = new FluvialPreparationService.StartWindow(input.plan(), () -> false);
		assertNull(FluvialPreparationService.editorMemory(List.of(input), account(3L << 30, CLIENT_USED), FullModeMemoryForecast.MODEL, start));
		var small = account(5L << 29, CLIENT_USED);
		var refusal = FluvialPreparationService.editorMemory(List.of(input), small, FullModeMemoryForecast.MODEL, start);
		assertNotNull(refusal);
		assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, refusal.kind());
		assertEquals(new FluvialPreparationRefusedException.Forecast(3072, 2560, false), refusal.forecast());
		var game = account(MAX, 1280L << 20);
		assertTrue(game.forecast(null, peak, MAX - (1280L << 20), game.snapshot(), Origin.OTHER, false).available() >= peak);
		assertTrue(peak > small.editorForecast(peak, false).available());
	}

	@Test void totalHeapIncludesResidentBytesAndReserveOnlyOnce() {
		long oldPeak = 7_457_439_472L;
		var reading = account(MAX, CLIENT_USED).editorForecast(oldPeak, true);
		assertEquals(7_330_054_452L, reading.available());
		assertEquals(Origin.EDITOR.heapFor(CLIENT_USED + oldPeak), reading.minimumHeap(Origin.EDITOR));
		assertEquals(8704, FluvialPreparationRefusedException.displayedHeapMiB(reading.minimumHeap(Origin.EDITOR)));
	}

	/** Heap bytes of the headroom, the allowance for the geometry and the mask of so many points, which a solve has beside everything else. */
	private static long surroundings(int points) { return (32L << 20) + (64L << 20) + 32L * points; }

	/**
	 * What two recorded solves asked for at most in each stage, without the height pool and the other grants that may be refused. Of the
	 * second, which is older, without the proof pages and the second coast that no solve asks for any more, and without what its joins asked
	 * for before they counted the panels that differ.
	 */
	@Test void theForecastCoversWhatRecordedSolvesAskedForAndIsClose() {
		var preset = syntheticPreset();
		var prep = new LandmassPreparation(preset, TestContexts.noise(preset), 42L, true);
		var plan = (LandmassPreparation.Plan) prep.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Named(FluvialQuality.BALANCED));
		var placement = new FullModeMemoryForecast.Placement(new NativeAdaptivePlacementBase.Layout(3, 2, 6), 27_000_832, 32L << 20, true);
		var first = stages(prep.memoryInput(plan, 16, placement, HeapRegions.NONE), new PreparationLattice(11904, -29376, 8, 1537, 1561, true),
			new RegularMemoryProjection.Land(1_319_199, 12_482, 41_225, 571_513));
		covers(first, 1274, new long[] {700_982_253L, 729_727_030L, 758_541_841L, 688_807_663L, 604_860_495L, 429_118_267L});
		var second = stages(prep.memoryInput(plan, 4, placement, HeapRegions.NONE), new PreparationLattice(39360, 38592, 12, 2849, 2529, true),
			new RegularMemoryProjection.Land(2_751_939, 46_552, 85_999, 483_244));
		covers(second, 5933, new long[] {0, 1_427_552_122L, 1_470_709_989L, 1_328_783_203L, 1_210_294_115L, 0});
	}

	/** Sampling, flow, proposal, packing, joins and publication. */
	private static long[] stages(FullModeMemoryForecast.Input input, PreparationLattice frame, RegularMemoryProjection.Land land) {
		long columns = (1L + frame.maxX() - frame.originX()) * (1L + frame.maxZ() - frame.originZ());
		var limits = input.plan().nativeLimits(frame, columns, input.quality().nodeBudget());
		long outside = input.plan().outsideHeapBytes();
		var stages = RegularForecast.stages(input, frame, limits, land, input.plan().heapBytes(frame.nodes()));
		return new long[] {stages.sampling() - outside, stages.flow() - outside, stages.proposal() - outside, stages.packing() - outside,
			stages.joins() - outside, stages.publication() - outside};
	}

	private static void covers(long[] forecast, int points, long[] recorded) {
		for (int i = 0; i < forecast.length; i++) {
			assertTrue(forecast[i] >= recorded[i] - surroundings(points), "stage " + i + ": " + forecast[i] + " for " + recorded[i]);
		}
		long most = java.util.Arrays.stream(recorded).max().orElseThrow() - surroundings(points);
		assertEquals(forecast[2], java.util.Arrays.stream(forecast).max().orElseThrow(), "an epoch asks for the most");
		assertTrue(forecast[2] <= most * 11 / 10, forecast[2] + " for " + most);
	}

	@Test void inWorldPressureUsesTheSharedForecastWithoutAProfileRefusal() {
		var preset = syntheticPreset();
		var free = new java.util.concurrent.atomic.AtomicLong();
		var prep = new LandmassPreparation(preset, TestContexts.noise(preset), 42, free::get,
			() -> fail("no terrain"), new AdmissionCollector(System::nanoTime, () -> {}), Origin.OTHER);
		var plan = (LandmassPreparation.Plan) prep.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Named(FluvialQuality.BALANCED));
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 6);
		var input = prep.memoryInput(plan, 16, new FullModeMemoryForecast.Placement(layout, 27_000_832, 32L << 20, true), HeapRegions.NONE);
		assertTrue(EvolutionEngine.regularSelected());
		var forecast = FullModeMemoryForecast.MODEL.estimate(input);
		long peak = forecast.bytes(), routing = forecast.routingBytes();
		assertTrue(plan.initialHeapBytes() < routing && routing < peak);
		String previous = System.setProperty(ENGINE, "native");
		try {
			assertNotNull(FullModeWorkspace.estimate(input).occupancy());
		} finally {
			if (previous == null) System.clearProperty(ENGINE);
			else System.setProperty(ENGINE, previous);
		}
		assertNull(FullModeWorkspace.estimate(input).occupancy());
		for (long room : new long[]{peak, peak - 1, routing, routing - 1}) {
			free.set(room + Origin.OTHER.headroom(MAX));
			var account = account(MAX, MAX - free.get());
			try (var heap = prep.new HeapAllowance(plan, account)) {
				heap.admit(plan.initialHeapBytes(), plan.initialHeapBytes() - (32L << 20));
				var background = new PreparationWork() {
					@Override public boolean background() { return true; }
					@Override public boolean cancelled() { return false; }
					@Override public int checkpoint(boolean await) { return 1; }
					@Override public int threadPriority() { return Thread.MIN_PRIORITY; }
				};
				if (room >= routing) {
					heap.planSurvey(input, background);
				} else {
					var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> heap.planSurvey(input, background)).outcome().memory();
					assertEquals(routing, refused.requiredBytes());
					assertEquals(routing - 1, refused.availableBytes());
					assertTrue(refused.need().forecast());
				}
				heap.planSurvey(input, PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
				assertEquals(Long.MAX_VALUE, heap.surveyLimit(), "shore recovery is unchanged");
				heap.handoff(1, () -> false);
				assertEquals(room == peak ? Long.MAX_VALUE : NativePublicationSurvey.boundedBytes(layout, 27_000_832, true),
					heap.surveyLimit());
				assertFalse(plan.profile().isFast());
				heap.handoff(0, () -> false);
			}
		}
	}

	@Test void aMandatoryPartEndsTheHeightPoolBeforeItIsRefused() {
		var preset = syntheticPreset();
		// The grant of 16,384 slots without a file, what stays of it for the readers, and its pages.
		long whole = 88_215_584L, rest = 135_200L, pages = 83_886_080L;
		long peak = 3_000_000_000L, workspace = peak - (32L << 20);
		var free = new AtomicLong(peak + Origin.OTHER.headroom(MAX) + whole + pages);
		var collector = new AdmissionCollector(System::nanoTime, () -> {});
		var prep = new LandmassPreparation(preset, TestContexts.noise(preset), 42, free::get,
			() -> fail("no terrain"), collector, Origin.OTHER);
		var plan = (LandmassPreparation.Plan) prep.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Named(FluvialQuality.BALANCED));
		var account = new HeapReservations(collector, System::nanoTime, MAX, free::get);
		try (var heap = prep.new HeapAllowance(plan, account)) {
			heap.planPages(peak);
			heap.openHeights(96, TerrainBlockSource.Options.NONE, 30);
			free.addAndGet(-pages);
			heap.admit(peak, workspace);
			// The solve fills a part of its window, which the account does not see.
			free.addAndGet(-(1L << 30));
			heap.reserveRequired("fits beside no pool", whole - rest);
			assertEquals(workspace + whole, account.reserved());
			assertThrows(LandmassPreparation.HeapRefusal.class, () -> heap.reserveRequired("one byte", 1));
			assertEquals(workspace + whole, account.reserved());
			heap.releaseReserved("fits beside no pool", whole - rest);
			assertEquals(workspace + rest, account.reserved());
			heap.reserveRequired("one byte", 1);
			heap.releaseReserved("one byte", 1);
		}
		assertEquals(0, account.reserved());
	}

	@Test void aPoolThatGarbageRefusedAtTheStartIsAskedForAgainAfterTheSampling() {
		var preset = syntheticPreset();
		var game = new PlayHeap(MAX);
		game.collection = () -> fail("no collection for background work");
		var prep = new LandmassPreparation(preset, TestContexts.noise(preset), 42, game.freeBytes::get,
			() -> fail("no terrain"), game.collector, Origin.OTHER);
		var plan = (LandmassPreparation.Plan) prep.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Named(FluvialQuality.BALANCED));
		var input = prep.memoryInput(plan, 2, new FullModeMemoryForecast.Placement(new NativeAdaptivePlacementBase.Layout(1, 1, 1),
			64L * 64 * 704 + 16L * 32 * 32 * 4, 32L << 20, true), HeapRegions.NONE);
		long headroom = Origin.OTHER.headroom(MAX), peak = FullModeMemoryForecast.MODEL.estimate(input).bytes();
		long required = plan.initialHeapBytes(), workspace = required - (32L << 20), whole = 88_215_584L, pages = 83_886_080L;
		long roomy = headroom + peak + whole + pages, garbage = headroom + required - 1;
		// Free at the start, before the admission, after its wait and after the sampling, what the last collection has left by then, and the pool.
		for (long[] row : new long[][] {{headroom + peak - 1, roomy, roomy, MAX, whole}, {peak - 1, garbage, roomy, MAX, whole},
				{peak - 1, roomy, roomy, MAX, whole}, {headroom + peak - 1, garbage, headroom + peak, MAX, 0},
				{headroom + required, headroom + required, 1L << 20, MAX - roomy, whole}, {headroom + required, headroom + required, 1L << 20, MAX, 0}}) {
			game.account.forgetReadings();
			game.freeBytes.set(row[0]);
			game.whileWaiting = () -> game.freeBytes.set(row[2]);
			try (var heap = prep.new HeapAllowance(plan, game.account)) {
				heap.planSurvey(input, PreparationWork.fixed(2, Thread.NORM_PRIORITY, () -> false));
				heap.openHeights(96, TerrainBlockSource.Options.NONE, 30);
				assertEquals(0, game.account.reserved());
				game.freeBytes.set(row[1]);
				heap.admit(required, workspace);
				game.freeBytes.set(row[2]);
				game.marked(row[3]);
				assertEquals(row[4] != 0, heap.planPagesAgain());
				heap.openHeights(96, TerrainBlockSource.Options.NONE, 30);
				assertEquals(workspace + row[4], game.account.reserved());
				if (row[4] != 0) assertFalse(heap.planPagesAgain(), "one pool for one island");
			}
			assertEquals(0, game.account.reserved());
		}
	}

	private enum SecondAnswer { GRANTED, REFUSED, CANCELLED }

	private static float ground(int x, int z) { return 96 + x / 32f + z / 8f; }

	/** The survey's grants from the account of an island. Its named parts need the bounds of a whole graph and stay outside. */
	private static final class SurveyGrants implements PublicationMemory {
		final LandmassPreparation.HeapAllowance heap;
		long required, optional;

		SurveyGrants(LandmassPreparation.HeapAllowance heap) { this.heap = heap; }

		@Override public boolean reserve(long bytes) { return this.reserve(bytes, true); }
		@Override public boolean reserve(long bytes, boolean required) {
			if (!this.heap.reserve(bytes, required)) return false;
			if (required) this.required += bytes;
			else this.optional += bytes;
			return true;
		}
		@Override public long surveyLimit() { return this.heap.surveyLimit(); }
		@Override public boolean surveyLimitFromStart() { return this.heap.surveyLimitFromStart(); }
		@Override public void handoff(long material, java.util.function.BooleanSupplier cancelled) { this.heap.handoff(material, cancelled); }
		@Override public AdmissionCollector.Reading measure(long bytes) { return this.heap.measure(bytes); }
		@Override public RuntimeException refusal(long bytes) { return this.heap.refusal(bytes); }
		@Override public void retainedPages(long bytes) { this.heap.retainedPages(bytes); }
		@Override public void release() { this.heap.release(); }
	}

	@ParameterizedTest @EnumSource(SecondAnswer.class)
	void aPlanBeyondTheLimitOfAFullHeapAtTheStartAsksOnceMore(SecondAnswer second) {
		var expected = ExactProfileAssemblyTest.twoRows(RegularMemoryForecastTest::ground).facts().columns();
		var preset = syntheticPreset();
		var free = new AtomicLong();
		var prep = new LandmassPreparation(preset, TestContexts.noise(preset), 42, free::get,
			() -> fail("no terrain"), new AdmissionCollector(System::nanoTime, () -> {}), Origin.OTHER);
		var plan = (LandmassPreparation.Plan) prep.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Named(FluvialQuality.BALANCED));
		var layout = new NativeAdaptivePlacementBase.Layout(1, 1, 1);
		long tile = 64L * 64 * 704 + 16L * 32 * 32 * 4;
		var input = prep.memoryInput(plan, 2, new FullModeMemoryForecast.Placement(layout, tile, 32L << 20, true), HeapRegions.NONE);
		long start = FullModeMemoryForecast.MODEL.estimate(input).bytes() + Origin.OTHER.headroom(MAX) - (3L << 20);
		free.set(start);
		var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime, MAX, free::get);
		var cancelled = new AtomicBoolean();
		var control = new SolveControl() {
			@Override public boolean cancelled() { return cancelled.get(); }
			@Override public void progress(String stage, double fraction) {}
		};
		try (var heap = prep.new HeapAllowance(plan, account); var rows = new RowParallel(2)) {
			heap.admit(plan.initialHeapBytes(), plan.initialHeapBytes() - (32L << 20));
			heap.planSurvey(input, PreparationWork.fixed(2, Thread.NORM_PRIORITY, () -> false));
			assertFalse(heap.surveyLimitFromStart(), "the limit begins with the final publication");
			long before = account.reserved();
			var grants = new SurveyGrants(heap);
			Runnable publication = () -> {
				try (var scan = new NativePublicationSurvey(layout.blocks(), 1, NativePublicationSurveyTest.OWNED, box -> true, rows, control,
						grants, NativePublicationSurvey.nativeLane(tile, layout), () -> (page, check) -> {
							for (int slot = 0; slot < 1024; slot++) {
								int at = page.find(slot);
								if (at >= 0) page.values[at] = ground(page.x * 32 + slot % 32, page.z * 32 + slot / 32);
							}
						}, RegularMemoryForecastTest::ground)) {
					scan.retainedMaterial(1);
					long limit = heap.surveyLimit();
					assertEquals(NativePublicationSurvey.boundedBytes(layout, tile, true), limit);
					scan.stage("PLAN");
					scan.request(100_000, 8);
					if (second == SecondAnswer.REFUSED) free.set(0);
					cancelled.set(second == SecondAnswer.CANCELLED);
					for (int i = 1; i < 4096; i++) scan.request(100_000 + 32 * i, 8);
					free.set(start);
					assertEquals(second == SecondAnswer.REFUSED, scan.batchProfiles());
					assertEquals(second == SecondAnswer.REFUSED ? 0 : 4L << 20, grants.optional);
					assertEquals(expected, ExactProfileAssemblyTest.twoRows(scan).facts().columns());
					assertEquals(second == SecondAnswer.REFUSED, scan.batchProfiles());
					long asked = grants.optional, recording = 8L << 20;
					free.set(0);
					assertFalse(scan.reserve(recording));
					assertEquals(asked, grants.optional);
					free.set(start);
					assertTrue(scan.reserve(recording));
					assertTrue(grants.optional >= asked + recording - (1L << 20), "the plan leaves less than one grant");
					scan.releaseReplay();
					assertTrue(grants.required <= limit, "no required grant pays for the longer plan or its recording");
				}
			};
			if (second == SecondAnswer.CANCELLED) {
				assertThrows(CancellationException.class, publication::run);
				assertEquals(0, grants.optional);
			} else {
				publication.run();
				assertEquals(before, account.reserved());
			}
		}
		assertEquals(0, account.reserved());
	}

	@Test void theHeightPoolLeavesRoomForItsPagesBesideTheForecast() {
		var preset = syntheticPreset();
		var free = new AtomicLong();
		var prep = new LandmassPreparation(preset, TestContexts.noise(preset), 42, free::get,
			() -> fail("no terrain"), new AdmissionCollector(System::nanoTime, () -> {}), Origin.OTHER);
		var plan = (LandmassPreparation.Plan) prep.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Named(FluvialQuality.BALANCED));
		// Grants of 16,384, 8,192 and one slot without a file, and the pages of the first.
		long whole = 88_215_584L, half = 44_109_856L, single = 9_520L, pages = 83_886_080L;
		long peak = 3_000_000_000L, workspace = peak - (32L << 20);
		for (long[] row : new long[][] {{whole + pages, whole, pages}, {whole + pages - 1, half, pages / 2},
				{single + pages, single, 5120}, {single + pages - 1, 0, 0}}) {
			free.set(peak + Origin.OTHER.headroom(MAX) + row[0]);
			var account = new HeapReservations(new AdmissionCollector(System::nanoTime, () -> {}), System::nanoTime, MAX, free::get);
			try (var heap = prep.new HeapAllowance(plan, account)) {
				heap.planPages(peak);
				heap.openHeights(96, TerrainBlockSource.Options.NONE, 30);
				assertEquals(row[1], account.reserved());
				free.addAndGet(-row[2]);
				heap.admit(peak, workspace);
				assertEquals(workspace + row[1], account.reserved(), "every slot holds a page and the whole forecast still fits");
			}
		}
	}
}
