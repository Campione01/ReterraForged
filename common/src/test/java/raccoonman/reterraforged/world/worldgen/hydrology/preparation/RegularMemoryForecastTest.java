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

	@Test void editorDispatchesTheOwnerIslandAtEightGiBButRefusesFour(@TempDir Path directory) throws Exception {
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
		assertTrue(peak >= 4_795_627_804L && peak <= (3914L << 20) * 5 / 4, "regular projection " + peak);
		var small = account(4L << 30, CLIENT_USED);
		var start = new FluvialPreparationService.StartWindow(input.plan(), () -> false);
		var refusal = FluvialPreparationService.editorMemory(List.of(input), small, FullModeMemoryForecast.MODEL, start);
		assertNotNull(refusal);
		assertEquals(FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY, refusal.kind());
		assertEquals(new FluvialPreparationRefusedException.Forecast(6144, 4096, false), refusal.forecast());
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

	@Test void regularStagesRespectObservedHeapAndMandatoryGrants() {
		// Replay the resolved maximum frames and growth charges from the Final inputs
		// without asking a machine's current terrain setup to rediscover three islands.
		var preset = syntheticPreset();
		var prep = new LandmassPreparation(preset, TestContexts.noise(preset), 42L, true);
		var plan = (LandmassPreparation.Plan) prep.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Named(FluvialQuality.BALANCED));
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 6);
		var input = prep.memoryInput(plan, 16, new FullModeMemoryForecast.Placement(layout, 27_000_832, 32L << 20, true));
		check(input, new PreparationLattice(11392, -29888, 8, 1665, 1689, true), 1274, 1_223_372_333L, 1448, 1_722_169_285L);
		check(input, new PreparationLattice(-3012, -5892, 12, 3383, 2999, true), 11039, 4_005_907_749L, 3914, 4_795_627_804L);
		check(input, new PreparationLattice(-10176, -18624, 16, 2785, 2857, true), 12323, 3_213_345_981L, 3482, 4_009_761_494L);
	}

	private static void check(FullModeMemoryForecast.Input input, PreparationLattice frame, int samples, long fixed,
			long gcMiB, long mandatory) {
		long columns = (1L + frame.maxX() - frame.originX()) * (1L + frame.maxZ() - frame.originZ());
		var limits = input.plan().nativeLimits(frame, columns, input.quality().nodeBudget());
		var stages = FullModeWorkspace.regular(input, frame, limits, samples, fixed);
		long peak = stages.peak().bytes();
		assertTrue(peak >= mandatory && peak >= ((gcMiB + 1) << 20) && peak <= (gcMiB << 20) * 5 / 4, stages::toString);
		assertTrue(stages.publication() > stages.mandatorySurvey() && stages.mandatorySurvey() > 0);
		assertTrue(stages.publication() >= stages.flow() - input.plan().coarseBytes(frame.nodes())
			+ (69L + 37 + 16) * frame.nodes() + stages.mandatorySurvey());
		assertEquals(NativeAdaptiveDrainage.samplingBytes(frame, limits, input.workers()),
			NativeAdaptivePreparation.samplingPhase(frame, limits, input.workers()));
		assertTrue(stages.validation() >= stages.flow() && stages.proposal() > stages.flow());
		assertEquals(stages.flow() + FullModeWorkspace.valleyEstimate(frame.spacing()), stages.packing());
	}

	@Test void inWorldPressureUsesTheSharedForecastWithoutAProfileRefusal() {
		var preset = syntheticPreset();
		var free = new java.util.concurrent.atomic.AtomicLong();
		var prep = new LandmassPreparation(preset, TestContexts.noise(preset), 42, free::get,
			() -> fail("no terrain"), new AdmissionCollector(System::nanoTime, () -> {}), Origin.OTHER);
		var plan = (LandmassPreparation.Plan) prep.plan(LandmassPreparationTest.descriptor(preset),
			new LandmassPreparation.Named(FluvialQuality.BALANCED));
		var layout = new NativeAdaptivePlacementBase.Layout(3, 2, 6);
		var input = prep.memoryInput(plan, 16, new FullModeMemoryForecast.Placement(layout, 27_000_832, 32L << 20, true));
		assertTrue(EvolutionEngine.regularSelected());
		long peak = FullModeMemoryForecast.MODEL.estimate(input).bytes();
		String previous = System.setProperty(ENGINE, "native");
		try {
			assertNotNull(FullModeWorkspace.estimate(input).occupancy());
		} finally {
			if (previous == null) System.clearProperty(ENGINE);
			else System.setProperty(ENGINE, previous);
		}
		assertNull(FullModeWorkspace.estimate(input).occupancy());
		for (int deficit : new int[]{0, 1}) {
			free.set(peak + Origin.OTHER.headroom(MAX) - deficit);
			var account = account(MAX, MAX - free.get());
			try (var heap = prep.new HeapAllowance(plan, account)) {
				heap.admit(plan.initialHeapBytes(), plan.initialHeapBytes() - (32L << 20));
				var idle = new PreparationWork() {
					@Override public boolean idle() { return true; }
					@Override public boolean cancelled() { return false; }
					@Override public int checkpoint(boolean await) { return 1; }
					@Override public int threadPriority() { return Thread.MIN_PRIORITY; }
				};
				if (deficit == 0) {
					heap.planSurvey(input, idle);
				} else {
					var refused = assertThrows(LandmassPreparation.HeapRefusal.class, () -> heap.planSurvey(input, idle));
					assertEquals(peak, refused.outcome().memory().requiredBytes());
					assertEquals(peak - 1, refused.outcome().memory().availableBytes());
				}
				heap.planSurvey(input, PreparationWork.fixed(1, Thread.NORM_PRIORITY, () -> false));
				assertEquals(Long.MAX_VALUE, heap.surveyLimit(), "shore recovery is unchanged");
				heap.handoff(1, () -> false);
				assertEquals(deficit == 0 ? Long.MAX_VALUE : NativePublicationSurvey.boundedBytes(layout, 27_000_832, true),
					heap.surveyLimit());
				assertFalse(plan.profile().isFast());
				heap.handoff(0, () -> false);
			}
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
		var input = prep.memoryInput(plan, 2, new FullModeMemoryForecast.Placement(layout, tile, 32L << 20, true));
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
					assertTrue(grants.required <= limit, "no required grant pays for the longer plan");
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
