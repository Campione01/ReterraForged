package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateSession;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialEstimateText;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialMessages;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Memory;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

class FluvialPreparationRefusalsTest {
	private static final long ENOUGH_HEAP = 6L << 30;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void onlyTheCurrentOversizedDraftBlocksStartAndShowsItsReason() {
		var refusal = FluvialPreparationRefusedException.fullModeTooLarge();
		try (var session = new FluvialEstimateSession(() -> 0, 0, failure -> fail("Unexpected estimate error", failure))) {
			session.update("large", cancel -> CompletableFuture.failedFuture(new IOException("wrapped", refusal)));
			session.tick(false);
			assertEquals(FluvialEstimateSession.State.TOO_LARGE, session.state());
			assertFalse(session.allowsStart());
			assertNull(session.forecast());
			assertEquals(List.of(FluvialMessages.describe(refusal, "")), FluvialEstimateText.candidates(session.state(), session.forecast()));
			session.update("smaller", cancel -> CompletableFuture.completedFuture(Optional.of(
				new FluvialEstimateSession.Forecast(new FullModePreparationEstimate.WallSeconds(1, 2, 3), 1))));
			assertFalse(session.allowsStart());
			session.tick(false);
			assertTrue(session.allowsStart());
			session.update("large", cancel -> CompletableFuture.failedFuture(refusal));
			session.tick(false);
			assertFalse(session.allowsStart());
			session.update(null, null);
			assertTrue(session.allowsStart(), "Quick Hydrology needs no full-mode estimate");
			assertEquals(FluvialEstimateSession.State.HIDDEN, session.state());
		}
	}

	@Test
	void uncertifiedNetworkKeepsTheDiagnosticOutOfTheEditor() {
		String diagnostic = "UNCERTIFIED_TERMINAL river=7 node=42";
		var refusal = new FluvialPreparationRefusedException(Kind.ADAPTIVE_SUPPORT_UNCERTIFIED, diagnostic);
		var failure = new IOException("Fluvial network: " + diagnostic, refusal);
		assertTrue(FluvialMessages.refused(failure));
		assertRefusal(failure, Kind.ADAPTIVE_SUPPORT_UNCERTIFIED, "network", diagnostic);
	}

	@Test
	void crossingFailureDistinguishesTemporaryFileIoFromGeometry() {
		var geometry = new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_CROSSING, "crossing failed");
		var storage = new AdaptiveDrainage.Refusal(AdaptiveDrainage.Reason.UNCERTIFIED_CROSSING, "crossing failed");
		storage.initCause(new IOException("arc record unavailable"));
		assertCrossingMessage(geometry, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ADAPTIVE_SUPPORT_UNCERTIFIED);
		assertCrossingMessage(storage, RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_TEMPORARY_FILE_IO);
	}

	private static void assertCrossingMessage(AdaptiveDrainage.Refusal crossing, String key) {
		var refusal = FluvialPreparationRefusedException.canonical(LandmassPreparation.adaptiveRefusal(crossing), FluvialQuality.DRAFT, 0, 0);
		var description = FluvialMessages.describe(new IOException("wrapped", refusal), "fallback");
		var translated = assertInstanceOf(TranslatableContents.class, description.getContents());
		assertEquals(key, translated.getKey());
		assertEquals(0, translated.getArgs().length);
		assertTrue(description.getSiblings().isEmpty());
	}

	@Test
	void modeOffIsTypedThroughTheUnchangedWrapper(@TempDir Path directory) throws IOException {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), 42);
		var refusal = expectRefusal(service(directory, input -> fail("Mode off must not solve")), request, directory,
			Kind.MODE_OFF, "anchor", "REALISTIC hydrology is turned off");
		assertNoDetails(refusal);
	}

	@Test
	void noLandNearSpawnIsTypedThroughTheUnchangedWrapper(@TempDir Path directory) throws IOException {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().controlPoints.shallowOcean = Float.MAX_VALUE;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), 42, BlockPos.ZERO);
		var refusal = expectRefusal(service(directory, input -> fail("Open water must not solve")), request, directory,
			Kind.NO_LAND_NEAR_SPAWN, "anchor", "No land near the spawn within 64 coarse rings");
		assertNoDetails(refusal);
	}

	@Test
	void emptySolveCarriesTheCoresReasonAndTheOriginalMessage(@TempDir Path directory) throws IOException {
		var excluded = new AtomicInteger(-1);
		var service = service(directory, input -> {
			byte[] land = new byte[input.nodeKind.length];
			Arrays.fill(land, HydrologyInput.LAND);
			var solved = HydrologySolver.solve(withFields(input, input.baseElevation, land));
			assertTrue(solved.empty);
			excluded.set(solved.excludedNodes);
			return solved;
		});
		var request = FluvialPreparationServiceTest.request(42);
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		assertTrue(excluded.get() >= 0);
		String reason = "no land drains to the sea inside the lattice (" + excluded.get() + " land nodes drain through OUTSIDE)";
		var refusal = assertRefusal(failure, Kind.NO_COASTAL_BASIN, "exclusion",
			"REALISTIC needs a coastline: no complete river basin reaches the sea inside the spawn lattice. " + reason);
		assertEquals(reason, refusal.coreReason());
		assertEquals(0, refusal.excludedNodes());
		assertNull(refusal.memory());
		assertEmptyStore(directory);
	}

	@Test
	void enclosedLandExclusionCarriesExactCountAndMessage(@TempDir Path directory) throws IOException {
		var service = service(directory, input -> {
			// A small independent core input with one land node draining into OUTSIDE and one draining into the sea.
			int width = 9;
			float[] elevation = new float[width * width];
			Arrays.fill(elevation, 61);
			byte[] kinds = new byte[elevation.length];
			kinds[1 + 4 * width] = HydrologyInput.OUTSIDE;
			elevation[1 + 4 * width] = 62.5F;
			kinds[2 + 4 * width] = HydrologyInput.LAND;
			elevation[2 + 4 * width] = 80;
			for (int j = 3; j <= 5; j++) {
				for (int i = 1; i <= 3; i++) {
					int n = j * width + i;
					if (kinds[n] == HydrologyInput.OCEAN) elevation[n] = 120;
				}
			}
			kinds[6 + 4 * width] = HydrologyInput.LAND;
			elevation[6 + 4 * width] = 90;
			byte[] owned = new byte[elevation.length];
			Arrays.fill(owned, (byte) 1);
			float[] driver = new float[elevation.length];
			Arrays.fill(driver, 1);
			var solved = HydrologySolver.solve(new HydrologyInput(0, 0, 8, width, width, 62, elevation,
				kinds, owned, driver, driver, input.erosion, input.network, input.read, input.control, input.threadFactory));
			assertFalse(solved.empty, solved.emptyReason);
			assertEquals(1, solved.excludedNodes, "fixture must exercise the enclosed-land guard");
			return solved;
		});
		var refusal = expectRefusal(service, FluvialPreparationServiceTest.request(42), directory, Kind.LAND_EXCLUDED,
			"stored_form", "Enclosed REALISTIC island excluded 1 LAND nodes");
		assertEquals(1, refusal.excludedNodes());
		assertNull(refusal.coreReason());
		assertNull(refusal.memory());
	}

	@Test
	void heapDetailsAreInMiBAndRecommendOnlyAQualityThatFits(@TempDir Path directory) throws IOException {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DETAILED;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), 0);
		var store = FluvialPreparationServiceTest.store(directory);
		// Seed 0 DETAILED plans 3,451,657 nodes (1,293,409,237 bytes with I/O headroom).
		// DRAFT fits the 600 MiB case at the same 365-byte charge.
		for (int available : new int[] {1, 600}) {
			var service = new FluvialPreparationService(store, 1, () -> ((long) available << 20) + 1023,
				input -> fail("Heap refusal must precede the solve"));
			String advice = available == 1 ? "No lower quality fits; increase the available JVM heap." : "Choose DRAFT.";
			var refusal = expectRefusal(service, request, directory, Kind.NOT_ENOUGH_MEMORY, "lattice",
				"Not enough heap for DETAILED (needs 1234 MiB, " + available + " MiB available). " + advice);
			assertEquals(new Memory(FluvialQuality.DETAILED, 1234, available, available == 1 ? null : FluvialQuality.DRAFT),
				refusal.memory());
			assertEquals(0, refusal.excludedNodes());
			assertNull(refusal.coreReason());
		}
	}

	@Test
	void oceanGuardWithoutCoordinatesIsStillLocalized() {
		var refusal = new FluvialPreparationRefusedException(Kind.OCEAN_GUARD_BAND_UNPROVED, "missing guard detail");
		var words = assertInstanceOf(TranslatableContents.class, FluvialMessages.describe(refusal, "fallback").getContents());
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OCEAN_GUARD_NO_COORDINATES, words.getKey());
		assertEquals(0, words.getArgs().length);
	}

	@Test
	void memoryRefusalWithoutNumbersUsesItsDiagnostic() {
		var refusal = new FluvialPreparationRefusedException(Kind.NOT_ENOUGH_MEMORY, "missing memory detail");
		assertEquals("missing memory detail", FluvialMessages.describe(new IOException("wrapper", refusal), "fallback").getString());
	}

	@Test
	void finderDoesNotClassifyOrdinaryFailuresOrCancellation(@TempDir Path directory) throws IOException {
		var service = service(directory, input -> { throw new IllegalStateException("injected solve failure"); });
		var request = FluvialPreparationServiceTest.request(42);
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		assertEquals("Fluvial exclusion: injected solve failure", failure.getMessage());
		assertInstanceOf(IllegalStateException.class, failure.getCause());
		assertNull(FluvialPreparationRefusedException.find(failure));
		var cancelled = assertThrows(CancellationException.class, () -> service.prepare(request, () -> true, ignored -> {}));
		assertNull(FluvialPreparationRefusedException.find(cancelled));
		assertNull(FluvialPreparationRefusedException.find(null));
		assertEmptyStore(directory);
	}

	@Test
	void canonicalFineDiscoveryDisplayProjectionRetainsItsExactWorldRefusal(@TempDir Path directory) throws IOException {
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 256L << 20,
			(x, z) -> x == 16 && z >= 0 && z <= 160_544, new AtomicInteger());
		var failure = assertThrows(IOException.class, () -> service.prepare(FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, true),
			() -> false, ignored -> {}));
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refusal);
		assertEquals(Kind.ISLAND_NOT_ENCLOSED, refusal.kind(), "existing GUI projection, not the canonical failure kind");
		assertEquals(FluvialPreparationRefusedException.Scope.WORLD, refusal.scope());
		assertEquals(LandmassPreparation.FailureKind.TOO_LARGE, refusal.canonicalRefusal().kind(), "the one refusal of over-limit land");
		assertEquals(CanonicalLandmassResolver.IncompleteReason.EXTENT, refusal.canonicalRefusal().fineDiscovery().reason());
		assertEquals(new FluvialPreparationRefusedException.Border(16, 16), refusal.border());
		assertEquals(CanonicalLandmassResolver.Limits.BEFORE_LARGE_LANDMASSES, refusal.canonicalRefusal().identityLimits());
		assertEmptyStore(directory);
	}

	@Test
	void canonicalSelectedSpawnOnUnownedLandIsNotSilentlyMovedToAnotherIsland(@TempDir Path directory) throws IOException {
		var preset = FluvialPreparationServiceTest.canonicalRequest(FluvialQuality.DRAFT, true).preset();
		preset.world().properties.spawnX = 17;
		preset.world().properties.spawnZ = 17;
		var request = new FluvialPreparationRequest(preset, TestContexts.noise(preset), 42);
		var service = CanonicalWorldFixture.service(FluvialPreparationServiceTest.store(directory), 1, () -> 512L << 20,
			(x, z) -> x == 17 && z == 17 || Math.abs(x - 512) <= 64 && Math.abs(z) <= 64, new AtomicInteger());
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		assertEquals(Kind.SPAWN_NOT_ON_ISLAND, FluvialPreparationRefusedException.find(failure).kind());
		assertEmptyStore(directory);
	}

	@Test
	void canonicalNeighborSelectionDeduplicatesIdsAndReportsUnownedAndRequestLimitSkips() throws IOException {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		TerrainSurfaceSampler terrain = (x, z, sample) -> {
			boolean land = Math.abs(z) <= 32 && (Math.abs(x) <= 32 || Math.abs(x - 512) <= 32 || Math.abs(x - 1024) <= 32)
				|| x == 2065 && z == 16;
			sample.set(land ? 1 : 0, land ? .75F : .25F, .25F, .5F, 0, 0);
		};
		// Not a memory test: with one shared collection per 30 s (review A M3), the test JVM's garbage must not decide it.
		var preparation = new LandmassPreparation(preset, TestContexts.noise(preset), 42, () -> 2L << 30);
		var discovery = PreparationDomains.discoverCanonical((spawn, cancelled) -> List.of(new int[] {512, 0}, new int[] {512, 0},
			new int[] {1024, 0}, new int[] {2065, 16}), terrain, BlockPos.ZERO, null, 42, IslandDomainFingerprint.from(preset),
			preparation, FluvialQuality.DRAFT, 2, () -> false);
		assertEquals(2, discovery.plans().size());
		assertEquals(0, discovery.plans().getFirst().descriptor().canonicalAnchorX());
		assertEquals(512, discovery.plans().get(1).descriptor().canonicalAnchorX());
		assertEquals(1, discovery.skipped().stream().filter(skip -> skip.reason() == FluvialPreparationResult.SkipReason.NO_OWNED_LAND).count());
		assertEquals(1, discovery.skipped().stream().filter(skip -> skip.reason() == FluvialPreparationResult.SkipReason.REQUEST_LIMIT).count());
	}

	private static FluvialPreparationService service(Path path, Function<HydrologyInput, HydrologyResult> solver) throws IOException {
		return FluvialPreparationService.legacyReference(FluvialPreparationServiceTest.store(path), 1, () -> ENOUGH_HEAP, solver);
	}

	private static HydrologyInput withFields(HydrologyInput input, float[] elevation, byte[] kind) {
		return new HydrologyInput(input.originX, input.originZ, input.spacing, input.width, input.height, input.seaLevel,
			elevation, kind, input.owned, input.erodibility, input.rain, input.erosion, input.network, input.read, input.control,
			input.threadFactory);
	}

	private static FluvialPreparationRefusedException expectRefusal(FluvialPreparationService service,
		FluvialPreparationRequest request, Path directory, Kind kind, String stage, String message) throws IOException {
		var failure = assertThrows(IOException.class, () -> service.prepare(request, () -> false, ignored -> {}));
		var refusal = assertRefusal(failure, kind, stage, message);
		assertEmptyStore(directory);
		return refusal;
	}

	static FluvialPreparationRefusedException assertRefusal(IOException failure, Kind kind, String stage, String message) {
		assertEquals("Fluvial " + stage + ": " + message, failure.getMessage());
		var refusal = FluvialPreparationRefusedException.find(failure);
		assertNotNull(refusal, "refusal must survive in the cause chain");
		assertSame(failure.getCause(), refusal);
		assertSame(refusal, FluvialPreparationRefusedException.find(refusal));
		assertEquals(kind, refusal.kind());
		assertEquals(message, refusal.getMessage());
		assertTranslation(refusal, failure);
		return refusal;
	}

	static void assertTranslation(FluvialPreparationRefusedException refusal, Throwable failure) {
		String key = switch (refusal.kind()) {
			case MODE_OFF -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OFF;
			case FULL_MODE_TOO_LARGE -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_FULL_MODE_TOO_LARGE;
			case NO_LAND_NEAR_SPAWN -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_NO_LAND;
			case NO_COASTAL_BASIN -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_NO_BASIN;
			case LAND_EXCLUDED -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EXCLUDED;
			case NOT_ENOUGH_MEMORY -> refusal.memory().recommendedQuality() == null ? RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_MEMORY
				: RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_MEMORY_LOWER;
			case UNSUPPORTED_TERRAIN_TYPES -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_TERRAIN_TYPES;
			case TOO_MANY_RIVER_MAPS -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_RIVER_MAPS;
			case OCEAN_GUARD_BAND_UNPROVED -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OCEAN_GUARD;
			case ADAPTIVE_SUPPORT_UNCERTIFIED -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ADAPTIVE_SUPPORT_UNCERTIFIED;
			case ISLAND_NOT_ENCLOSED -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ISLAND_NOT_ENCLOSED;
			case SPAWN_NOT_ON_LAND -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_SPAWN_NOT_ON_LAND;
			case SPAWN_NOT_ON_ISLAND -> RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_SPAWN_NOT_ON_ISLAND;
		};
		// The wrapper is still usable for logs, but the editor must ignore its wording.
		var description = FluvialMessages.describe(new IOException("Different wording", failure), "unavailable");
		var translated = assertInstanceOf(TranslatableContents.class, description.getContents());
		assertEquals(key, translated.getKey());
		if (refusal.kind() == Kind.ADAPTIVE_SUPPORT_UNCERTIFIED) {
			assertEquals(0, translated.getArgs().length);
			assertTrue(description.getSiblings().isEmpty());
		} else if (refusal.kind() == Kind.OCEAN_GUARD_BAND_UNPROVED) {
			assertArrayEquals(new Object[] {256, 0}, translated.getArgs());
		} else if (refusal.kind() == Kind.ISLAND_NOT_ENCLOSED) {
			assertArrayEquals(new Object[] {refusal.border().x(), refusal.border().z()}, translated.getArgs());
		} else if (refusal.kind() == Kind.SPAWN_NOT_ON_ISLAND) {
			assertArrayEquals(new Object[] {refusal.spawnIsland().anchorX(), refusal.spawnIsland().anchorZ()}, translated.getArgs());
		} else if (refusal.kind() == Kind.NOT_ENOUGH_MEMORY) {
			assertEquals(1234L, translated.getArgs()[1]);
		}
	}

	private static void assertNoDetails(FluvialPreparationRefusedException refusal) {
		assertNull(refusal.memory());
		assertNull(refusal.coreReason());
		assertEquals(0, refusal.excludedNodes());
	}

	private static void assertEmptyStore(Path directory) throws IOException {
		try (var paths = Files.walk(directory)) {
			assertEquals(2L, paths.count(), "store contains only its empty v1 directory");
		}
	}
}
