package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;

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
}
