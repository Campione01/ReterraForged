package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseMask;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.ExplorationStatus;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassPriority;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LocalSeaRules;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

class MirrorExplorationHintsTest {

	@Test
	void onlyAPublishedLiveMirrorCanAskItsOwnerForPlayerStartAhead(@TempDir Path world) throws Exception {
		TestContexts.bootstrapMinecraft();
		int gridX = 64, gridZ = -40;
		int blockX = gridX * CoarseLandBitmap.SPACING, blockZ = gridZ * CoarseLandBitmap.SPACING;
		long node = CoarseMask.pack(gridX, gridZ);
		var paused = new CountDownLatch(1);
		var plan = new LandmassSource.Plan(StoreLandmasses.domainId(0), node, CoarseMask.of(new long[] {node}), null);
		LandmassSource source = new LandmassSource() {
			@Override
			public List<Plan> locate(int x, int z) {
				assertEquals(gridX, x);
				assertEquals(gridZ, z);
				try {
					assertTrue(TestDeadlines.await(paused, 5, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					throw new AssertionError(interrupted);
				}
				return List.of(plan);
			}

			@Override
			public Outcome compute(Plan plan, Work work) {
				throw new AssertionError("background work must wait while paused");
			}
		};
		StoreLandmasses.createEmptyStore(world);
		LandmassStore store = LandmassStore.open(world, StoreLandmasses.identity(), message -> { });
		var bitmap = new CoarseLandBitmap((x, z) -> x == blockX && z == blockZ);
		try (var landscape = new ExploredLandscape(store, source, bitmap, StoreLandmasses.UNITS, FluvialQuality.BALANCED, 8,
			message -> { }, message -> { });
			var otherOwner = new LazyFluvialOverlay(bitmap, source, LocalSeaRules.PROVISIONAL, StoreLandmasses.UNITS, 1)) {
			landscape.saveSettings(store.settings().withIdleGeneration(false, 35, 25, 2));
			var owner = landscape.overlay();
			Preset preset = TestContexts.preset();
			var registry = new FluvialOverlayRegistry(message -> { });
			var registration = registry.register(owner, 1L, FluvialOverlayRegistry.OVERWORLD, preset, new Object());
			var mirror = registration.mirror("reterraforged_test:mirror");
			assertNotNull(mirror);
			var noise = TestContexts.noise(preset);
			try (var mixedState = new State(GeneratorContext.makeUncached(preset, noise, 1, 3, 1, 2, mirror));
				var noOverlay = new State(GeneratorContext.makeUncached(preset, noise, 1, 3, 1, 2, null))) {
				assertFalse(RealisticExploration.hasLiveMirror(new Object(), owner));
				assertFalse(RealisticExploration.hasLiveMirror(new State(null), owner));
				assertFalse(RealisticExploration.hasLiveMirror(noOverlay, owner));
				assertFalse(RealisticExploration.hasLiveMirror(mixedState, otherOwner));
				assertTrue(RealisticExploration.hasLiveMirror(mixedState, owner));

				var session = new RealisticExploration.Session(landscape);
				for (int tick = 1; tick < RealisticExploration.START_AHEAD_TICKS; tick++) {
					assertFalse(session.tick());
				}
				assertTrue(session.tick());
				var player = new Object();
				session.startAhead(List.of(new PlayerMotion.Sample(player, mixedState, blockX - 3.5, blockZ + 4.5, 128)));
				assertEquals(0, owner.pendingRequests());
				for (int i = 0; i < RealisticExploration.START_AHEAD_TICKS; i++) session.tick();
				session.startAhead(List.of(new PlayerMotion.Sample(player, mixedState, blockX + 1.5, blockZ + 4.5, 128)));
				// Pause after the moving sample, before its course can start a solve.
				landscape.saveSettings(store.settings().withPaused(true));
				paused.countDown();
				TestDeadlines.await(() -> owner.pendingRequests() == 0, 5, TimeUnit.SECONDS, "player start-ahead requests did not settle");
				var status = owner.status();
				assertTrue(status.paused());
				assertEquals(1, status.queued());
				assertEquals(1, status.landmasses().size());
				var queued = status.landmasses().getFirst();
				assertEquals(plan.id(), queued.id());
				assertEquals(ExplorationStatus.State.QUEUED, queued.state());
				assertEquals(LandmassPriority.START_AHEAD, queued.priority());
				assertEquals("PLAYER_COURSE", queued.reason());

				registry.unregister(registration);
				assertFalse(RealisticExploration.hasLiveMirror(mixedState, owner));
			}
		}
	}

	private record State(@Nullable GeneratorContext generatorContext) implements RTFRandomState, AutoCloseable {
		@Override public void initialize(ServerLevel level) { }
		@Override public Preset preset() { return null; }
		@Override public DensityFunction wrap(DensityFunction function) { return function; }
		@Override public Noise seed(Noise noise) { return noise; }
		@Override public void close() { GeneratorContext.closeQuietly(this.generatorContext); }
	}
}
