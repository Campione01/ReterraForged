package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.continent.Continent;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassLimitException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult.SkipReason;

/**
 * Item 7b: a secondary island whose computation is refused as too large is skipped and listed with its reason and place, and the
 * other islands are prepared; the island the prepare started on still fails the prepare with that reason.
 */
class ComputeTimeTooLargeSkipTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static volatile Continent continent;
	private static final List<GeneratorContext> CONTEXTS = new java.util.concurrent.CopyOnWriteArrayList<>();

	@org.junit.jupiter.api.AfterAll
	static void closeContexts() {
		CONTEXTS.forEach(GeneratorContext::close);
	}

	/**
	 * The spawn island at the origin, and an island at every continent centre: the neighbour candidates the service samples are the
	 * centres nearest to points around the spawn island.
	 */
	static boolean land(int x, int z) {
		if (Math.abs(x) <= 160 && Math.abs(z) <= 160) return true;
		long center = continent.getNearestCenter(x, z);
		return Math.abs(x - PosUtil.unpackLeft(center)) <= 128 && Math.abs(z - PosUtil.unpackRight(center)) <= 128;
	}

	private static FluvialPreparationRequest request() {
		// The request hands out copies of its preset: the settings are made before it is built.
		Preset preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, false).preset();
		preset.world().continent.continentType = ContinentType.MULTI;
		preset.fluvialErosion().maximumComputedIslands = 2;
		// Continent cells small enough that the points sampled around the spawn island fall into other cells.
		preset.world().continent.continentScale = 600;
		var noises = TestContexts.noise(preset);
		// Kept open while the test samples it; closed after the class.
		var context = GeneratorContext.makeUncached(preset, noises, 42, 3, 0, 2, null);
		CONTEXTS.add(context);
		continent = context.generator.getHeightmap().continent();
		return new FluvialPreparationRequest(preset, noises, 42, null);
	}

	private static LandmassPreparation.Computation tooLarge() {
		return LandmassPreparation.Refused.of(new LandmassLimitException(CanonicalLandmassResolver.Limits.PRODUCTION));
	}

	@Test
	void aSecondaryIslandRefusedAsTooLargeAtComputationIsSkippedWithItsReasonAndPlace(@TempDir Path directory) throws IOException {
		var request = request();
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 2L << 30, ComputeTimeTooLargeSkipTest::land,
			new AtomicInteger());
		var refusedPlans = new ArrayList<LandmassPreparation.Plan>();
		service.computeForTest((plan, ordinal) -> {
			if (ordinal == 0) return null;
			refusedPlans.add(plan);
			return tooLarge();
		});
		var result = service.prepare(request, () -> false, ignored -> {});
		assertEquals(1, refusedPlans.size(), "the second island reached its computation");
		assertEquals(1, result.islands().size(), "the spawn island is prepared");
		var tooLarge = result.tooLargeIslands();
		assertEquals(1, tooLarge.size(), result.skippedCandidates().toString());
		var skip = tooLarge.getFirst();
		var descriptor = refusedPlans.getFirst().descriptor();
		assertEquals(SkipReason.TOO_LARGE, skip.reason());
		assertEquals(descriptor.id().value(), skip.domainId());
		assertEquals(descriptor.canonicalAnchorX(), skip.x());
		assertEquals(descriptor.canonicalAnchorZ(), skip.z());
		assertTrue(skip.detail().contains(LandmassPreparation.OVER_LIMIT_MESSAGE), skip.detail());
		// The remaining centres are beyond the requested two islands.
		assertEquals(List.of(), result.skippedCandidates().stream().filter(other -> other.reason() != SkipReason.TOO_LARGE
			&& other.reason() != SkipReason.REQUEST_LIMIT).toList());
	}

	@Test
	void theStartedIslandRefusedAsTooLargeAtComputationFailsThePrepare(@TempDir Path directory) throws IOException {
		var request = request();
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 2L << 30, ComputeTimeTooLargeSkipTest::land,
			new AtomicInteger());
		service.computeForTest((plan, ordinal) -> ordinal == 0 ? tooLarge() : null);
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refusal, failure.toString());
		assertEquals(LandmassPreparation.FailureKind.TOO_LARGE, refusal.canonicalRefusal().kind());
		assertEquals(LandmassPreparation.OVER_LIMIT_MESSAGE, refusal.canonicalRefusal().message());
	}
}
