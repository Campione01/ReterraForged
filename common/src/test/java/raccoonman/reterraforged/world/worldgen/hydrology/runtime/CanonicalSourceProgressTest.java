package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.CanonicalWorldFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.Stage;

class CanonicalSourceProgressTest {
	@Test
	void explorationPublishesNativeBandProgressBeforeExclusion() {
		TestContexts.bootstrapMinecraft();
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		CanonicalWorldFixture.Land island = (x, z) -> Math.abs(x) <= 96 && Math.abs(z) <= 96;
		var preparation = CanonicalWorldFixture.preparation(preset, 42, () -> 2L << 30, island, new AtomicInteger());
		var probe = CanonicalWorldFixture.context(preset, 42, island, new AtomicInteger());
		try (var source = new CanonicalLandmassSource(preset, 42, probe, preparation, () -> 2L << 30)) {
			var plan = source.locate(0, 0).getFirst();
			var band = new AtomicReference<FluvialPreparationProgress>();
			var stop = new AtomicBoolean();
			var work = new LandmassSource.Work() {
				@Override public long activeNanos() { return bandClock; }
				private long bandClock;
				@Override public int nodeBudget() { return FluvialQuality.DRAFT.nodeBudget(); }
				@Override public int workers() { return 1; }
				@Override public boolean cancelled() { return stop.get(); }
				@Override public void progress(String stage, double fraction) { fail("Expected full-mode progress at " + stage); }
				@Override public void progress(FluvialPreparationProgress event) {
					if (event.stage() == Stage.CENSUS && event.stageProgress() == 0) bandClock = 7_000_000_000L;
					if (event.stage() == Stage.CENSUS && event.stageProgress() > 0 && event.stageProgress() < 1) {
						band.set(event);
						stop.set(true);
					}
					if (event.stage() == Stage.EXCLUSION) stop.set(true);
				}
			};
			assertThrows(CancellationException.class, () -> source.compute(plan, work));
			assertTrue(band.get() != null && band.get().totalProgress() > 0, "No native band reached the exploration tracker");
			assertEquals(7_000, band.get().elapsedMillis(), "the runtime model uses the work's active clock");
		}
	}
}
