package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.locale.Language;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.EditorAdmissionFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.EditorMemory;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;

// E9: the estimate row and a refused Start read one heap measurement, so they show the same numbers, in both modes.
class EditorMemoryAdmissionTest {
	private static final long SEED = 42L;
	private static final long MAX = 4L << 30;
	private final Language previous = Language.getInstance();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	private static Preset preset(boolean quick) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		preset.fluvialErosion().fastMode = quick;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.world().properties.spawnX = 0;
		preset.world().properties.spawnZ = 0;
		return preset;
	}

	private static HydrologyArtifactStore store(Path directory) throws IOException {
		return new HydrologyArtifactStore(directory, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
	}

	private static FluvialPreparationService service(HydrologyArtifactStore store) {
		return CanonicalWorldFixture.service(store, 1, () -> 6L << 30, (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96, new AtomicInteger());
	}

	private static Throwable start(RealisticPreparation preparation, Preset preset) {
		FluvialDraft draft = RealisticPreparation.draft(preset, SEED);
		var job = preparation.computation(preset, TestContexts.noise(preset)).start(draft, ignored -> {});
		return assertThrows(ExecutionException.class, () -> job.completion().get(5, TimeUnit.MINUTES)).getCause();
	}

	// The case the player saw at 4 GiB: the row said 6.5 GB and the refused Start 6 GB. A collection between the two must not
	// move the number either.
	@Test
	void fullModeShowsTheSameNumbersBeforeAndAfterStart(@TempDir Path directory) throws Exception {
		var preset = preset(false);
		long used = 371_925_832L;
		var free = new AtomicLong(MAX - (800L << 20));
		var store = store(directory);
		var service = service(store);
		EditorAdmissionFixture.limit(service, MAX, free::get, () -> free.set(MAX - used), quality -> 5_115_114_023L);
		try (var preparation = new RealisticPreparation(store, service)) {
			var forecast = preparation.estimateFullMode(preset.copy(), TestContexts.noise(preset), SEED, FluvialPreparationOptions.DEFAULT, () -> false)
				.get(5, TimeUnit.MINUTES).orElseThrow();
			var advice = forecast.advice();
			assertNotNull(advice, "6 GB does not fit in 4 GB");
			free.set(MAX - (800L << 20));
			var refusal = FluvialPreparationRefusedException.find(start(preparation, preset));
			assertSame(advice.editorMemory(), refusal.editorMemory(), "Start reuses the estimate's admission");

			FluvialCalcPanelTest.use("en_us");
			String row = FluvialMessages.estimateRow(advice).getFirst().getString();
			assertEquals(row, FluvialMessages.describe(refusal, "").getString());
			assertTrue(row.startsWith("These settings need about 6 GB total, including headroom. You have 4 GB allocated. You can turn on Quick Hydrology"), row);
			FluvialCalcPanelTest.use("zh_cn");
			assertEquals(FluvialMessages.estimateRow(advice).getFirst().getString(), FluvialMessages.describe(refusal, "").getString());
		}
	}

	// Quick Hydrology has no time to show, but its memory check now reaches the row, and a refused Start says the same.
	@Test
	void quickHydrologyShowsItsShortageInTheRowWithoutHoldingStart(@TempDir Path directory) throws Exception {
		var preset = preset(true);
		long free = (64L << 20) + EditorAdmissionFixture.quickReserve(MAX);
		var store = store(directory);
		var service = service(store);
		EditorAdmissionFixture.limit(service, MAX, () -> free, () -> {}, quality -> 64L << 30);
		var logged = new ArrayList<Throwable>();
		try (var preparation = new RealisticPreparation(store, service);
			 var session = new FluvialEstimateSession(() -> 0L, 0L, logged::add)) {
			FluvialDraft draft = RealisticPreparation.draft(preset, SEED);
			session.update(draft, cancelled -> preparation.estimateFullMode(preset.copy(), TestContexts.noise(preset), SEED,
				FluvialPreparationOptions.DEFAULT, cancelled));
			assertTrue(session.allowsStart(), "Quick Hydrology never waits for its estimate");
			session.tick(false);
			long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
			while (session.running()) {
				assertTrue(System.nanoTime() < deadline, "the estimate did not finish");
				Thread.sleep(20L);
			}
			var advice = session.memoryAdvice();
			assertNotNull(advice, "the shortage reaches the row: " + logged);
			assertEquals(List.of(), logged);
			assertEquals(FluvialEstimateSession.State.HIDDEN, session.state(), "no time line in Quick Hydrology");
			assertTrue(session.allowsStart());
			var report = advice.editorMemory();
			assertTrue(report.selected().quick());

			FluvialCalcPanelTest.use("en_us");
			String row = FluvialMessages.estimateRow(advice).getFirst().getString();
			assertTrue(row.endsWith("Give the game at least " + gb(smallest(report)) + " GB to run on the lowest settings."), "nothing fits: " + row);

			session.startAccepted();
			assertNull(session.memoryAdvice(), "Start checks again");
			Throwable failure = start(preparation, preset);
			session.startFinished(failure);
			var refusal = FluvialPreparationRefusedException.find(failure);
			assertSame(report, refusal.editorMemory());
			assertSame(refusal, session.memoryAdvice(), "a refused Quick Start keeps its explanation in the row");
			assertEquals(row, FluvialMessages.describe(refusal, "").getString());
		}
	}

	// The player's case at 4 GiB: the settings need more than the heap can ever hold, so Start submits nothing and the panel shows
	// the row's refusal at once instead of starting and stopping half a minute later.
	@Test
	void aStartThatCanNeverFitSubmitsNothingAndShowsTheRowsRefusal(@TempDir Path directory) throws Exception {
		var preset = preset(false);
		var free = new AtomicLong(MAX - (800L << 20));
		var store = store(directory);
		var service = service(store);
		EditorAdmissionFixture.limit(service, MAX, free::get, () -> {}, quality -> 5_115_114_023L);
		var logged = new ArrayList<Throwable>();
		try (var preparation = new RealisticPreparation(store, service);
			 var session = new FluvialEstimateSession(() -> 0L, 0L, logged::add);
			 var coordinator = new FluvialPreviewCoordinator(Runnable::run, () -> 0L)) {
			FluvialDraft draft = RealisticPreparation.draft(preset, SEED);
			session.update(draft, cancelled -> preparation.estimateFullMode(preset.copy(), TestContexts.noise(preset), SEED,
				FluvialPreparationOptions.DEFAULT, cancelled));
			session.tick(false);
			long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
			while (session.running()) {
				assertTrue(System.nanoTime() < deadline, "the estimate did not finish");
				Thread.sleep(20L);
			}
			assertEquals(List.of(), logged);
			var advice = session.memoryAdvice();
			assertNotNull(advice, "the row explains the shortage");
			assertTrue(advice.editorMemory().selectedNeverFits());
			coordinator.updateDraft(true, draft);

			var submitted = new AtomicInteger();
			var computation = preparation.computation(preset, TestContexts.noise(preset));
			FluvialComputation counted = new FluvialComputation() {
				@Override public String quality() { return computation.quality(); }
				@Override public Job start(FluvialDraft request, Consumer<FluvialProgressSnapshot> progress) {
					submitted.incrementAndGet();
					return computation.start(request, progress);
				}
			};
			assertTrue(session.allowsStart());
			assertTrue(session.start(coordinator, counted));
			assertEquals(0, submitted.get(), "nothing is submitted");
			assertEquals(FluvialPreviewState.FAILED, coordinator.state());
			assertSame(advice, coordinator.display().failure(), "the panel shows the row's refusal");
			assertSame(advice, session.memoryAdvice());
			FluvialCalcPanelTest.use("en_us");
			String row = FluvialMessages.estimateRow(advice).getFirst().getString();
			assertEquals(row, FluvialMessages.describe(coordinator.display().failure(), "").getString());
			assertTrue(row.startsWith("These settings need about 6.5 GB total"), row);
		}
	}

	private static long smallest(EditorMemory report) {
		long smallest = report.selected().displayedHeapMiB();
		for (var option : report.alternatives()) {
			assertTrue(!option.fits(), option.toString());
			if (option.displayedHeapMiB() >= 0) smallest = Math.min(smallest, option.displayedHeapMiB());
		}
		return smallest;
	}

	private static String gb(long mib) {
		return BigDecimal.valueOf(mib).divide(BigDecimal.valueOf(1024), 2, RoundingMode.DOWN).stripTrailingZeros().toPlainString();
	}
}
