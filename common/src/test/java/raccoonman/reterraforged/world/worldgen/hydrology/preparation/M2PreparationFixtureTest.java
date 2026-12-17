package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;

class M2PreparationFixtureTest {
	@BeforeAll static void bootstrap() { FluvialTransportTestBootstrap.bootstrap(); }

	@Test
	void eagerStartUsesTheCohortAndDoesNotReplayAnExpiredRequest(@TempDir Path path) throws Exception {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		preset.world().continent.continentType = raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType.MULTI;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.PRECOMPUTED_SET_ONLY;
		preset.fluvialErosion().maximumComputedIslands = 2;
		preset.rivers().rillsEnabled = false;
		var noises = TestContexts.noise(preset);
		var scratch = FluvialPreparationServiceTest.store(path.resolve("cache/reterraforged/hydrology-preview"));
		var clock = new AtomicLong();
		var closed = new AtomicInteger();
		CanonicalWorldFixture.Land land = (x, z) -> Math.abs(z) <= 96
			&& (Math.abs(x) <= 128 || Math.abs(x - 512) <= 96 || Math.abs(x - 1024) <= 96);
		var service = new FluvialPreparationService(scratch, 1, () -> 2L << 30,
			(settings, lookup, seed) -> CanonicalWorldFixture.context(settings, seed, land, closed), clock::get);
		var attempts = new ArrayList<Integer>();
		service.computeForTest((plan, ordinal) -> {
			attempts.add(plan.descriptor().canonicalAnchorX());
			clock.set(1_000_000_000L);
			return null;
		});
		var request = FluvialPreparationRequest.forEditor(preset, noises, 42, new FluvialPreparationOptions(1));
		assertEquals(1, request.options().timeBudgetSeconds());
		var first = service.prepare(request, () -> false, ignored -> {});
		assertEquals(List.of(0), attempts);
		assertEquals(1, first.dispatch().verifiedCount());
		assertEquals(StopReason.TIME_BUDGET_EXHAUSTED, first.dispatch().stopReason());
		assertEquals(512, first.dispatch().deferredIslands().getFirst().anchorX());
		assertTrue(first.neighborDiscoveryComplete());
		clock.set(0);
		attempts.clear();
		var again = service.prepare(request, () -> false, ignored -> {});
		assertEquals(2, again.dispatch().verifiedCount());
		assertEquals(List.of(512), attempts, "Reuse the verified primary, then finish the admitted neighbor after expiry");
		assertEquals(first.manifest().island(0), again.manifest().island(0));
		assertEquals(StopReason.COMPLETED, again.dispatch().stopReason());
		assertEquals(first.dispatch().deferredIslands().getFirst().domainId(), again.manifest().island(1).domainId());
	}
}