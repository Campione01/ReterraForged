package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

class PreparationRepositoryTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void publishedLandAndWaterReadBitForBitThroughTheWorldRepository(@TempDir Path root) throws Exception {
		var request = FluvialPreparationServiceTest.request(42);
		var preset = request.preset();
		var baseline = new AtomicReference<HydrologyResult>();
		var landKeys = new TreeSet<Long>();
		var service = new FluvialPreparationService(FluvialPreparationServiceTest.store(root), 4, () -> 6L << 30, input -> {
			var check = GeneratorContext.makeUncached(preset, request.noises(), (int) request.worldSeed(), 3, 0, 2, null);
			try {
				collectContinents(check, input, landKeys);
			} finally {
				check.close();
			}
			var solved = HydrologySolver.solve(input);
			baseline.set(solved.withCurrentStoredFormVersion());
			return solved;
		});
		var ready = service.prepare(request, () -> false, ignored -> {});
		// D9: solver-injection keeps the legacy reference algorithm and its full quality-dependent fingerprint.
		var worldInputs = FluvialRepository.Identity.of(preset, request.worldSeed());
		var expectedIdentity = new FluvialRepository.Identity(worldInputs.seed(), worldInputs.inputFingerprint(),
			FluvialInputFingerprint.settings(preset.fluvialErosion()), worldInputs.unitsPerNormalized(), worldInputs.seaLevel());
		var world = FluvialRepository.open(ready.storeRoot(), ready.manifestKey(), expectedIdentity, 96);
		try {
			var islandEntry = world.manifest().island(0);
			var solved = baseline.get();
			var inMemory = solved.reader();
			var fromWorld = world.overlay().islands().getFirst().reader();
			assertTrue(inMemory.header().tilesX > 1 && inMemory.header().tilesZ > 1, "fixture must cross tile borders");
			assertTrue(inMemory.vectors().x.length > 0, "fixture must include channels");
			assertEquals(solved.contentHash, islandEntry.storedFormHash().value());
			assertArrayEquals(landKeys.stream().mapToLong(Long::longValue).toArray(), islandEntry.riverContinents());
			assertArrayEquals(RealisticFluvialOverlay.ownedBox(solved.stored),
				new int[] {islandEntry.ownedMinX(), islandEntry.ownedMinZ(), islandEntry.ownedMaxX(), islandEntry.ownedMaxZ()});
			var check = GeneratorContext.makeUncached(preset, request.noises(), (int) request.worldSeed(), 3, 0, 2, null);
			try {
				var scratch = new Cell();
				StoredFormWriter.compareSamples(inMemory, fromWorld, (x, z) -> {
					check.generator.getHeightmap().applyTerrain(scratch.reset(), (float) x, (float) z);
					return scratch.height * check.levels.worldHeight;
				}, islandEntry.domainId(), () -> false);
			} finally {
				check.close();
			}
			assertEquals(Double.doubleToRawLongBits(expectedIdentity.seaLevel()), Double.doubleToRawLongBits(fromWorld.header().seaLevel));
			assertEquals(62.0, fromWorld.header().seaLevel);
			assertEquals(0, ready.islands().getFirst().excludedNodes());
		} finally {
			world.overlay().release();
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {192, 256, 384, 1024})
	void solverAndWorldDeriveTheSameSeaLevelBits(int height) throws FluvialPreparationRefusedException {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().properties.worldHeight = height;
		preset.world().properties.seaLevel = 54;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		try (var scheduler = HydrologyScheduler.production(1)) {
			var smallCut = new PreparationLattice(6272, 5248, 16, 17, 17, false);
			var samples = LatticeSampler.sample(context, smallCut, new long[0], 256, 6400, 5376,
				scheduler, () -> false, ignored -> {}, key -> false);
			long expected = Double.doubleToRawLongBits(FluvialRepository.Identity.of(preset, 42).seaLevel());
			assertEquals(expected, Double.doubleToRawLongBits(samples.seaLevel()));
			assertEquals(expected, Double.doubleToRawLongBits(SolveBackends.input(smallCut, samples, preset.fluvialErosion(),
				1, 1, null, null).erosion.seaLevel));
			assertEquals(Math.min(height, 256), samples.unitsPerNormalized());
		} finally {
			context.close();
		}
	}

	private static void collectContinents(GeneratorContext context, HydrologyInput input, TreeSet<Long> keys) {
		var scratch = new Cell();
		int land = 0;
		assertEquals(input.width * input.height, input.nodeKind.length);
		for (int i = 0; i < input.nodeKind.length; i++) {
			if (input.nodeKind[i] != HydrologyInput.LAND) continue;
			context.generator.getHeightmap().applyTerrain(scratch.reset(),
				(float) (input.originX + i % input.width * input.spacing), (float) (input.originZ + i / input.width * input.spacing));
			keys.add(HydrologyDomainDescriptor.pack(scratch.continentX, scratch.continentZ));
			land++;
		}
		assertTrue(land > 1000);
	}
}
