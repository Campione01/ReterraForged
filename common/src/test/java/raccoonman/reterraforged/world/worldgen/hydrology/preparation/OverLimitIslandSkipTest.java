package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;

/**
 * Review B delta md3, as the coordinator decided it: the editor treats land beyond the fixed identity limits as the world does. A
 * neighbouring island refused that way is skipped and listed once with its reason and place (it keeps RTF's own terrain); the
 * island the prepare was started on fails the prepare with that reason, since nothing is left to prepare.
 */
class OverLimitIslandSkipTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aNeighbourBeyondTheFixedLimitsIsSkippedOnceWithItsReasonAndPlace() throws Exception {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		TerrainSurfaceSampler terrain = (x, z, sample) -> {
			boolean land = OverLimitResolveTest.strips(x, z);
			sample.set(land ? 1 : 0, land ? .75F : .25F, .25F, .5F, 0, 0);
		};
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), 42, () -> 2L << 30);
		// Three sampled centres reach the same over-limit strip; the island N beside it is the spawn island.
		var discovery = PreparationDomains.discoverCanonical((spawn, cancelled) -> List.of(new int[] {5000, 0}, new int[] {100_000, 0},
			new int[] {5000, 0}), terrain, new BlockPos(5000, 0, 600), null, 42, IslandDomainFingerprint.from(preset), preparation,
			FluvialQuality.DRAFT, 4, () -> false);
		assertEquals(1, discovery.plans().size(), "the spawn island is prepared");
		var tooLarge = FluvialPreparationResult.tooLarge(discovery.skipped());
		assertEquals(1, tooLarge.size(), "one listing for the one refused land: " + discovery.skipped());
		var skip = tooLarge.getFirst();
		assertEquals(SkipReason.TOO_LARGE, skip.reason());
		assertEquals(5000, skip.x());
		assertEquals(0, skip.z());
		assertTrue(skip.detail().contains(LandmassPreparation.overLimitMessage(CanonicalLandmassResolver.Limits.BEFORE_LARGE_LANDMASSES)), skip.detail());
		assertEquals(0, discovery.skipped().stream().filter(other -> other.reason() == SkipReason.DISCOVERY_FAILED).count(), discovery.skipped().toString());
	}

	@Test
	void theIslandThePrepareStartedOnFailsThePrepareWithThatReason(@TempDir Path directory) throws IOException {
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 2L << 30, OverLimitResolveTest::strips,
			new AtomicInteger());
		var request = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false);
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refusal, failure.toString());
		assertEquals(LandmassPreparation.FailureKind.TOO_LARGE, refusal.canonicalRefusal().kind());
		assertEquals(LandmassPreparation.overLimitMessage(CanonicalLandmassResolver.Limits.BEFORE_LARGE_LANDMASSES), refusal.canonicalRefusal().message());
		assertEquals(FluvialPreparationRefusedException.Scope.WORLD, refusal.scope());
	}
}
