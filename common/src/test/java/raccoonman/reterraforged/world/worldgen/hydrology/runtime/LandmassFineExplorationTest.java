package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.CellDiscovery.OVERRIDE_SIDE;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.CellDiscovery.UNOWNED;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlayTest.KEY_A;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlayTest.KEY_B;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlayTest.RULES;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlayTest.below;
import static raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlayTest.composed;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay.RangeStatus;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.CellDiscovery;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.ExactOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Plan;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource.Refused;

/** Runtime discovery and publication, using deterministic plans without a resolver or on-disk store. */
@Timeout(value = 30 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LandmassFineExplorationTest {
	@Test
	void aCellDiscoveryCopiesItsPlansAndOverrides() {
		var one = land(1, LandmassKind.FINE_ONLY, 0, 0, 0, 4, null);
		var plans = new ArrayList<>(List.of(one.plan));
		String[] overrides = grid();
		overrides[0] = one.plan.id();
		var found = new CellDiscovery(plans, overrides);
		plans.clear();
		overrides[0] = UNOWNED;
		found.overrides()[0] = UNOWNED;
		assertEquals(List.of(one.plan), found.plans());
		assertEquals(one.plan.id(), found.overrides()[0]);
		assertNull(new CellDiscovery(List.of(), grid()).overrides());
		assertThrows(IllegalArgumentException.class, () -> new CellDiscovery(List.of(), new String[1]));
	}

	@Test
	void exactOwnershipCompactsAndDefensivelyCopiesItsValidatedRuns() {
		var one = land(1, LandmassKind.FINE_ONLY, 1, 1, 0, 4, null);
		String[] blocks = blocks(UNOWNED);
		blocks[24 * 256 + 24] = one.plan.id();
		blocks[65535] = one.plan.id();
		ExactOwnership exact = ExactOwnership.fromBlocks(blocks);
		assertArrayEquals(new int[] {0, 6168, 6169, 65535}, exact.starts());
		assertArrayEquals(new String[] {UNOWNED, one.plan.id(), UNOWNED, one.plan.id()}, exact.owners());
		blocks[6168] = null;
		exact.starts()[1] = 7;
		exact.owners()[1] = UNOWNED;
		assertEquals(6168, exact.starts()[1]);
		assertEquals(one.plan.id(), exact.owners()[1]);
		int[] starts = {0};
		String[] owners = {one.plan.id()};
		var copied = new ExactOwnership(starts, owners);
		starts[0] = 1;
		owners[0] = null;
		assertArrayEquals(new int[] {0}, copied.starts());
		assertEquals(one.plan.id(), copied.owners()[0]);
		assertEquals(1, ExactOwnership.fromBlocks(blocks(one.plan.id())).starts().length);
		assertNull(new CellDiscovery(List.of(), null).exactOwnership());
		assertThrows(IllegalArgumentException.class, () -> ExactOwnership.fromBlocks(new String[1]));
		assertThrows(IllegalArgumentException.class, () -> new ExactOwnership(new int[0], new String[0]));
		assertThrows(IllegalArgumentException.class, () -> new ExactOwnership(new int[] {1}, new String[] {null}));
		assertThrows(IllegalArgumentException.class, () -> new ExactOwnership(new int[] {0, 0}, new String[] {null, UNOWNED}));
		assertThrows(IllegalArgumentException.class, () -> new ExactOwnership(new int[] {0, 65536}, new String[] {null, UNOWNED}));
		assertThrows(IllegalArgumentException.class, () -> new ExactOwnership(new int[] {0}, new String[] {"invalid-id"}));
	}

	@ParameterizedTest
	@ValueSource(ints = {16, 256})
	void exactOwnershipUsesItsActualCellSizeAndKeepsCompatibilityFactories(int size) {
		var one = land(1, LandmassKind.FINE_ONLY, 1, 1, 0, 4, null);
		String[] values = blocks(size, UNOWNED);
		values[size * size - 1] = one.plan.id();
		ExactOwnership exact = ExactOwnership.fromBlocks(size, values);
		assertEquals(size, exact.cellSize());
		assertEquals(size * size, exact.blockCount());
		assertArrayEquals(new int[] {0, size * size - 1}, exact.starts());
		assertEquals(one.plan.id(), exact.owners()[1]);
		values[size * size - 1] = null;
		exact.owners()[1] = null;
		assertEquals(one.plan.id(), exact.owners()[1]);
		assertArrayEquals(new int[] {0}, ExactOwnership.constant(size, one.plan.id()).starts());
		assertEquals(256, new ExactOwnership(new int[] {0}, new String[] {UNOWNED}).cellSize());
		assertEquals(256, ExactOwnership.fromBlocks(blocks(UNOWNED)).cellSize());
		assertThrows(IllegalArgumentException.class,
			() -> new ExactOwnership(size, new int[] {0, size * size}, new String[] {UNOWNED, null}));
		assertThrows(IllegalArgumentException.class, () -> ExactOwnership.fromBlocks(size, new String[size * size - 1]));
		assertThrows(IllegalArgumentException.class, () -> ExactOwnership.constant(32, UNOWNED));
	}

	@Test
	void coarseSeaSuppressionFlagsAreCopiedAndSplitRunsWithoutChangingTheirOwner() {
		var owner = land(1, LandmassKind.COARSE, 0, 0, 0, 2, null);
		String[] owners = blocks(16, owner.plan.id());
		boolean[] flags = new boolean[256];
		flags[1] = flags[2] = flags[255] = true;
		ExactOwnership exact = ExactOwnership.fromBlocks(16, owners, flags);
		assertArrayEquals(new int[] {0, 1, 3, 255}, exact.starts());
		assertArrayEquals(new boolean[] {false, true, false, true}, exact.regularSeaSuppression());
		assertArrayEquals(new String[] {owner.plan.id(), owner.plan.id(), owner.plan.id(), owner.plan.id()}, exact.owners());
		flags[1] = false;
		exact.regularSeaSuppression()[1] = false;
		assertTrue(exact.regularSeaSuppression()[1]);
		assertArrayEquals(new boolean[] {false}, ExactOwnership.constant(16, owner.plan.id()).regularSeaSuppression());
		boolean[] supplied = {true};
		var direct = new ExactOwnership(16, new int[] {0}, new String[] {owner.plan.id()}, supplied);
		supplied[0] = false;
		assertTrue(direct.regularSeaSuppression()[0]);
		assertThrows(IllegalArgumentException.class, () -> ExactOwnership.fromBlocks(16, owners, new boolean[255]));
		assertThrows(IllegalArgumentException.class,
			() -> new ExactOwnership(16, new int[] {0}, new String[] {UNOWNED}, new boolean[] {true}));
	}

	@ParameterizedTest
	@ValueSource(ints = {0, -16})
	void classifyRangeSeparatesCoverageFromPreparationAndDoesNotPublish(int origin) throws Exception {
		var owner = land(1, LandmassKind.COARSE, 0, 0, origin, 2, null);
		var suppression = land(2, LandmassKind.COARSE, 1, 0, origin, 3, null);
		var fine = land(3, LandmassKind.FINE_ONLY, 0, 0, origin, 5, null);
		String[] owners = blocks(16, UNOWNED);
		owners[0] = owners[1] = owner.plan.id();
		boolean[] flags = new boolean[256];
		flags[1] = true;
		var source = new Source(16, (x, z) -> x == origin / 16
			? new CellDiscovery(List.of(owner.plan, suppression.plan, fine.plan), null, ExactOwnership.fromBlocks(16, owners, flags))
			: new CellDiscovery(List.of(), null, ExactOwnership.constant(16, UNOWNED)), owner, suppression, fine);
		int edge = origin + 16;
		try (var overlay = source.overlay(); var lease = overlay.retainRange(origin, 0, edge, 0)) {
			assertEquals(RangeStatus.NEEDS_PREPARATION, FluvialOverlay.classifyRange(overlay, origin, 0, edge, 0));
			assertNull(overlay.discoveredLandmassIds(origin, 0, edge, 0));
			assertTrue(source.discoveries.isEmpty());
			assertEquals(0, overlay.pendingRequests());

			overlay.requestDiscovery(origin, 0, edge, 0);
			await(() -> overlay.discoveredLandmassIds(origin, 0, edge, 0) != null && overlay.pendingRequests() == 0);
			assertEquals(RangeStatus.NO_EFFECT, overlay.classifyRange(origin + 2, 0, edge, 0));
			assertEquals(RangeStatus.NEEDS_PREPARATION, overlay.classifyRange(origin, 0, edge, 0));
			assertEquals(Set.of(owner.plan.id(), suppression.plan.id()), overlay.discoveredLandmassIds(origin, 0, edge, 0));
			assertEquals(0, overlay.stats().flightCount());
			assertEquals(0, overlay.stats().cellsResolved());

			FluvialOverlay.request(overlay, origin, 0, origin, 0, FluvialOverlay.Priority.PREGENERATION);
			await(() -> overlay.classifyRange(origin, 0, origin, 0) == RangeStatus.DECISIONS_READY);
			assertEquals(RangeStatus.NEEDS_PREPARATION, overlay.classifyRange(origin + 1, 0, edge, 0));
			FluvialOverlay.request(overlay, origin + 1, 0, edge, 0, FluvialOverlay.Priority.PREGENERATION);
			await(() -> overlay.classifyRange(origin, 0, edge, 0) == RangeStatus.DECISIONS_READY);
			assertEquals(1, owner.computes());
			assertEquals(1, suppression.computes());
			assertEquals(0, fine.computes());
			assertEquals(0, overlay.stats().waitCount());
			assertEquals(0, overlay.stats().cellsResolved());
			assertEquals(RangeStatus.NO_EFFECT, overlay.classifyRange(origin + 2, 0, edge, 0));
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {0, -16})
	void exactSeaWaitsForEveryCoarseSuppressionOwnerButNeverSelectsFineOnly(int origin) throws Exception {
		long fineContinent = RealisticFluvialOverlay.continentKey(99, 99);
		var owner = land(1, LandmassKind.COARSE, 0, 0, new long[] {CoarseMask.pack(0, 0)}, origin + 8, origin + 8, 2, null);
		var otherCoarse = withContinents(land(2, LandmassKind.COARSE, 1, 0, new long[] {CoarseMask.pack(1, 0)},
			origin + 8, origin + 8, 3, null), KEY_B);
		var fine = withContinents(land(3, LandmassKind.FINE_ONLY, 0, 0, new long[] {CoarseMask.pack(0, 0)},
			origin + 8, origin + 8, 5, null), fineContinent);
		String[] owners = blocks(16, UNOWNED);
		owners[0] = owners[1] = owner.plan.id();
		owners[2] = fine.plan.id();
		boolean[] flags = new boolean[256];
		flags[1] = true;
		var source = new Source(16, (x, z) -> new CellDiscovery(List.of(owner.plan, otherCoarse.plan, fine.plan), null,
			ExactOwnership.fromBlocks(16, owners, flags)), owner, otherCoarse, fine);
		source.settings.set(LandmassWorldSettings.defaults().withPaused(true));
		try (var overlay = source.overlay()) {
			int seaX = origin + 1, z = origin;
			overlay.request(seaX, z, seaX, z, LandmassPriority.FAR_VIEW);
			await(() -> overlay.pendingRequests() == 0 && source.discoveries.size() == 1);
			assertEquals(0, owner.computes() + otherCoarse.computes() + fine.computes());
			assertEquals(102.0, composed(overlay, origin, z, 100.0));
			assertTrue(overlay.ready(origin, z, origin, z));
			assertFalse(overlay.ready(seaX, z, seaX, z), "the explicit owner alone is not enough for coarse SEA suppression");
			assertEquals(0, otherCoarse.computes());
			source.settings.set(LandmassWorldSettings.defaults());
			overlay.settingsChanged();
			await(() -> overlay.ready(seaX, z, seaX, z));
			assertEquals(1, otherCoarse.computes(), "request must include the other coarse suppression candidate");
			assertEquals(0, fine.computes(), "fine-only is not a coarse-suppression dependency");
			assertEquals(102.0, composed(overlay, seaX, z, 100.0), "ownership remains exclusive, not nearest-candidate fallback");
			assertTrue(overlay.suppressesLegacyRivers(below(KEY_B), seaX, z), "the coarse union must retain another continent's suppression");
			assertFalse(overlay.suppressesLegacyRivers(below(fineContinent), seaX, z));
			assertEquals(0, fine.computes());
			assertEquals(105.0, composed(overlay, origin + 2, z, 100.0));
			assertFalse(overlay.suppressesLegacyRivers(below(fineContinent), seaX, z), "a ready fine neighbor must still be excluded");
			assertTrue(overlay.suppressesLegacyRivers(below(KEY_B), seaX, z));
			var high = below(KEY_B);
			high.height = 1.0F;
			assertFalse(overlay.suppressesLegacyRivers(high, seaX, z), "the flag must not suppress above-sea terrain");
			assertEquals(102.0, composed(overlay, seaX, z, 100.0));
			assertEquals(Map.of(CoarseMask.pack(Math.floorDiv(origin, 16), Math.floorDiv(origin, 16)), 1), source.discoveries);
			assertEquals(0, overlay.bitmap().filledPages());
		}
	}

	@Test
	void startAheadIncludesCoarseSeaDependenciesOutsideTheRequestedSiteRadius() throws Exception {
		var owner = land(1, LandmassKind.COARSE, 0, 0, 0, 2, null);
		var other = withContinents(land(2, LandmassKind.COARSE, 1, 0, 0, 3, null), KEY_B);
		var fine = land(3, LandmassKind.FINE_ONLY, 1, 1, 0, 5, null);
		String[] owners = blocks(16, UNOWNED);
		owners[1] = owner.plan.id();
		boolean[] flags = new boolean[256];
		flags[1] = true;
		var source = new Source(16, (x, z) -> new CellDiscovery(List.of(owner.plan, other.plan, fine.plan), null,
			ExactOwnership.fromBlocks(16, owners, flags)), owner, other, fine);
		try (var overlay = source.overlay()) {
			overlay.enqueue(new LazyFluvialOverlay.Wanted(0, 0, 0, 0, 1, 0, 1, 0, 0, LandmassPriority.ARRIVAL, "coarse sea"));
			await(() -> overlay.pendingRequests() == 0 && overlay.ready(1, 0, 1, 0));
			assertEquals(1, owner.computes());
			assertEquals(1, other.computes());
			assertEquals(0, fine.computes());
			assertTrue(overlay.suppressesLegacyRivers(below(KEY_B), 1, 0));
			assertEquals(102.0, composed(overlay, 1, 0, 100.0));
		}
	}

	@Test
	void sixteenCellSourcesCannotReturnLegacyCornerOrWrongSizedOwnership() {
		assertThrows(IllegalArgumentException.class,
			() -> new CellDiscovery(List.of(), grid(), ExactOwnership.constant(16, UNOWNED)));
		for (CellDiscovery invalid : List.of(new CellDiscovery(List.of(), null),
			new CellDiscovery(List.of(), null, ExactOwnership.constant(256, UNOWNED)))) {
			try (var overlay = new Source(16, (x, z) -> invalid).overlay()) {
				assertThrows(IllegalStateException.class, () -> overlay.owns(0, 0));
			}
		}
		assertThrows(IllegalArgumentException.class, () -> new Source(32, (x, z) -> found(null)).overlay());
	}

	@ParameterizedTest
	@ValueSource(ints = {16, 256})
	void pointReadsAndReadyUseActualCellsAcrossNegativeAndPositivePages(int size) {
		for (int boundary : new int[] {0, size * 64}) {
			var left = land(1, LandmassKind.FINE_ONLY, 0, 0, boundary, 2, null);
			var right = land(2, LandmassKind.FINE_ONLY, 1, 0, boundary, 5, null);
			int dividingCell = boundary / size;
			var source = new Source(size, (x, z) -> {
				FakeLand owner = x < dividingCell ? left : right;
				return new CellDiscovery(List.of(owner.plan), null, ExactOwnership.constant(size, owner.plan.id()));
			}, left, right);
			List<Long> reportedBlocks = new ArrayList<>();
			try (var overlay = source.overlay()) {
				overlay.onWait(new LazyFluvialOverlay.WaitListener() {
					@Override public void waited(LazyFluvialOverlay.Landmass landmass, long nanos, boolean point, Throwable failure) { }
					@Override public void located(int x, int z, long nanos, int plans) { reportedBlocks.add(CoarseMask.pack(x, z)); }
				});
				assertFalse(overlay.ready(boundary - 1, 0, boundary, 0));
				assertTrue(source.discoveries.isEmpty());
				assertEquals(102.0, composed(overlay, boundary - 1, 0, 100.0));
				assertEquals(Map.of(CoarseMask.pack(dividingCell - 1, 0), 1), source.discoveries,
					"one point must not discover its enclosing 256-block area");
				assertFalse(overlay.ready(boundary, 0, boundary, 0));
				assertEquals(105.0, composed(overlay, boundary, 0, 100.0));
				assertTrue(overlay.ready(boundary - 1, 0, boundary, 0));
				assertEquals(2, source.discoveries.size());
				assertEquals(2L, overlay.stats().cellsResolved());
				assertEquals(List.of(CoarseMask.pack(boundary - size, 0), CoarseMask.pack(boundary, 0)), reportedBlocks);
				assertEquals(List.of(dividingCell - 1, dividingCell), overlay.stats().located().stream().map(LazyOverlayStats.Located::gridX).toList());
				for (int i = 0; i < 16; i++) assertEquals(102.0, composed(overlay, boundary - 1, 0, 100.0));
				assertEquals(2, source.discoveries.size());
				assertEquals(0, overlay.bitmap().filledPages());
			}
		}
	}

	@Test
	void sixteenCellRectanglesSelectOnlyActualRunDependencies() throws Exception {
		var target = land(1, LandmassKind.FINE_ONLY, 1, 1, 0, 5, null);
		var outsideColumn = land(2, LandmassKind.FINE_ONLY, 2, 1, 8, 2, null);
		String[] values = blocks(16, UNOWNED);
		values[16] = target.plan.id();
		values[8] = outsideColumn.plan.id();
		var source = new Source(16, (x, z) -> new CellDiscovery(List.of(target.plan, outsideColumn.plan), null,
			ExactOwnership.fromBlocks(16, values)), target, outsideColumn);
		source.settings.set(LandmassWorldSettings.defaults().withPaused(true));
		try (var overlay = source.overlay()) {
			overlay.request(0, 0, 0, 1, LandmassPriority.FAR_VIEW);
			await(() -> overlay.pendingRequests() == 0 && source.discoveries.size() == 1);
			assertEquals(0, target.computes() + outsideColumn.computes());
			assertFalse(overlay.ready(0, 0, 0, 1));
			assertTrue(overlay.ready(0, 0, 0, 0));
			source.settings.set(LandmassWorldSettings.defaults());
			overlay.settingsChanged();
			await(() -> overlay.ready(0, 0, 0, 1));
			assertEquals(105.0, composed(overlay, 0, 1, 100.0));
			assertEquals(0, outsideColumn.computes());
			assertFalse(overlay.ready(8, 0, 8, 0));
			assertFalse(overlay.ready(16, 0, 16, 0), "the next 16-cell has not been discovered");
			assertEquals(Map.of(CoarseMask.pack(0, 0), 1), source.discoveries);
		}
	}

	@Test
	void anEighteenCellRectangleDoesNotExpandToLegacyCellsOrCompute() throws Exception {
		var source = new Source(16, (x, z) -> new CellDiscovery(List.of(), null, ExactOwnership.constant(16, UNOWNED)));
		try (var overlay = source.overlay()) {
			overlay.request(-16, -1, 271, -1, LandmassPriority.PREGENERATION);
			await(() -> overlay.pendingRequests() == 0 && overlay.ready(-16, -1, 271, -1));
			assertEquals(18, source.discoveries.size());
			for (int x = -1; x <= 16; x++) assertEquals(1, source.discoveries.get(CoarseMask.pack(x, -1)));
			assertTrue(overlay.landmasses().isEmpty());
			assertEquals(18, overlay.stats().located().size());
			assertFalse(overlay.intersects(-16, -1, 271, -1));
			assertEquals(18L, overlay.stats().cellsResolved());
			assertFalse(overlay.owns(-1, -1));
			assertEquals(18, source.discoveries.size());
			assertEquals(0, overlay.bitmap().filledPages());
		}
	}

	@ParameterizedTest
	@ValueSource(ints = {16, 256})
	void startAheadStreamsActualCellsInTheSameNearestFirstOrder(int size) throws Exception {
		int from = -1, radius = 2 * size + 3;
		var source = new Source(size, (x, z) -> new CellDiscovery(List.of(), null, ExactOwnership.constant(size, UNOWNED)));
		record Expected(int x, int z, long distance) { }
		List<Expected> expected = new ArrayList<>();
		for (int z = Math.floorDiv(from - radius, size); z <= Math.floorDiv(from + radius, size); z++) {
			for (int x = Math.floorDiv(from - radius, size); x <= Math.floorDiv(from + radius, size); x++) {
				long dx = from - Math.clamp(from, x * size, x * size + size - 1);
				long dz = from - Math.clamp(from, z * size, z * size + size - 1);
				long distance = dx * dx + dz * dz;
				if (distance <= (long) radius * radius) expected.add(new Expected(x, z, distance));
			}
		}
		expected.sort(Comparator.comparingLong(Expected::distance).thenComparingInt(Expected::z).thenComparingInt(Expected::x));
		try (var overlay = source.overlay()) {
			overlay.enqueue(new LazyFluvialOverlay.Wanted(0, 0, 0, 0, from, from, from, from, radius, LandmassPriority.ARRIVAL, "sized cells"));
			await(() -> overlay.pendingRequests() == 0);
			assertEquals(expected.stream().map(cell -> CoarseMask.pack(cell.x(), cell.z())).toList(), source.discoveryOrder);
			assertEquals(expected.size(), source.discoveries.size());
			assertTrue(overlay.landmasses().isEmpty());
			assertEquals(0, overlay.bitmap().filledPages());
		}
	}

	@Test
	void legacySourcesDoNotConsultTheNewCellSize() {
		var entry = land(1, LandmassKind.COARSE, 0, 0, 0, 4, null);
		Plan legacy = new Plan(entry.plan.id(), entry.plan.start(), entry.plan.coarseLand(), null);
		AtomicInteger locates = new AtomicInteger();
		LandmassSource source = new LandmassSource() {
			@Override public int discoveryCellSize() { throw new AssertionError("legacy traversal must stay at 256"); }
			@Override public List<Plan> locate(int x, int z) { locates.incrementAndGet(); return List.of(legacy); }
			@Override public Outcome compute(Plan plan, Work work) { return entry.synthetic.computed(); }
		};
		try (var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> x == 0 && z == 0), source, RULES, SyntheticLandmasses.UNITS, 1)) {
			assertEquals(104.0, composed(overlay, 0, 0, 100.0));
			assertEquals(104.0, composed(overlay, 31, 0, 100.0));
			assertEquals(1, locates.get());
			assertEquals(1L, overlay.stats().cellsResolved());
		}
	}

	@Test
	void exactLandTieDoesNotRoundToTheOtherCornerAndOverridesTheCompatibilityGrid() {
		var lower = land(1, LandmassKind.COARSE, -1, 0, 24, 2, null);
		var upper = land(2, LandmassKind.COARSE, 1, 1, 24, 5, null);
		String[] corners = grid();
		corners[2 * OVERRIDE_SIDE + 2] = upper.plan.id();
		String[] blocks = blocks(UNOWNED);
		// Known LAND at (24,24) ties LAND corners (16,16) and (32,32); signed (x,z) chooses the first component.
		blocks[24 * 256 + 24] = lower.plan.id();
		blocks[32 * 256 + 32] = upper.plan.id();
		var exact = ExactOwnership.fromBlocks(blocks);
		var source = new Source((x, z) -> new CellDiscovery(List.of(upper.plan, lower.plan), corners, exact), lower, upper);
		try (var overlay = source.overlay()) {
			assertEquals(102.0, composed(overlay, 24, 24, 100.0));
			assertEquals(1, lower.computes());
			assertEquals(0, upper.computes(), "rounding to (32,32) must not select or await its owner");
			assertTrue(overlay.ready(24, 24, 24, 24));
			assertFalse(overlay.ready(32, 32, 32, 32));
			assertEquals(105.0, composed(overlay, 32, 32, 100.0));
			for (int i = 0; i < 32; i++) assertEquals(102.0, composed(overlay, 24, 24, 100.0));
			assertEquals(Map.of(CoarseMask.pack(0, 0), 1), source.discoveries);
			assertEquals(0, overlay.bitmap().filledPages());
		}
	}

	@Test
	void exactSeaKeepsCoarsePrecedenceBesideFineOnlyLand() {
		var coarse = land(1, LandmassKind.COARSE, 0, 0, 768, 2, null);
		var fine = land(2, LandmassKind.FINE_ONLY, 48, 1, 768, 5, null);
		String[] corners = grid();
		corners[OVERRIDE_SIDE + 16] = fine.plan.id();
		String[] blocks = blocks(UNOWNED);
		// The raw SEA point is inside C=(0,0)'s reach; the rounded LAND corner F=(768,16) is outside it.
		assertTrue(760L * 760 + 8L * 8 <= 768L * 768);
		assertTrue(768L * 768 + 16L * 16 > 768L * 768);
		blocks[8 * 256 + 248] = coarse.plan.id();
		blocks[16 * 256 + 255] = fine.plan.id();
		var source = new Source((x, z) -> new CellDiscovery(List.of(fine.plan, coarse.plan), corners, ExactOwnership.fromBlocks(blocks)), coarse, fine);
		try (var overlay = source.overlay()) {
			assertEquals(102.0, composed(overlay, 760, 8, 100.0));
			assertEquals(0, fine.computes());
			assertEquals(105.0, composed(overlay, 767, 16, 100.0), "raw LAND may still belong to the complete fine component");
		}
	}

	@Test
	void exactRequestsDiscoverWithoutComputingAndSelectActualRowsNotTheirLinearEnvelope() throws Exception {
		var target = land(1, LandmassKind.FINE_ONLY, 1, 1, 0, 5, null);
		var outsideColumn = land(2, LandmassKind.COARSE, 1, 0, 128, 2, null);
		String[] blocks = blocks(UNOWNED);
		blocks[256] = target.plan.id();
		blocks[128] = outsideColumn.plan.id();
		var source = new Source((x, z) -> foundExact(blocks, outsideColumn, target), target, outsideColumn);
		source.settings.set(LandmassWorldSettings.defaults().withPaused(true));
		try (var overlay = source.overlay()) {
			assertFalse(overlay.ready(0, 0, 0, 1));
			assertTrue(source.discoveries.isEmpty());
			overlay.request(0, 0, 0, 1, LandmassPriority.FAR_VIEW);
			await(() -> overlay.pendingRequests() == 0 && source.discoveries.size() == 1);
			assertEquals(0, target.computes() + outsideColumn.computes(), "discovery must not solve while the scheduler is paused");
			assertFalse(overlay.ready(0, 0, 0, 1));
			assertTrue(overlay.ready(0, 0, 0, 0), "an exact unowned block has no computation dependency");
			assertFalse(overlay.owns(0, 0));
			source.settings.set(LandmassWorldSettings.defaults());
			overlay.settingsChanged();
			await(() -> overlay.ready(0, 0, 0, 1));
			assertEquals(1, target.computes());
			assertEquals(0, outsideColumn.computes(), "the rectangle does not contain linear index 128");
			assertFalse(overlay.ready(128, 0, 128, 0));
			assertEquals(105.0, composed(overlay, 0, 1, 100.0));
			assertEquals(100.0, composed(overlay, 0, 0, 100.0));
			assertEquals(Map.of(CoarseMask.pack(0, 0), 1), source.discoveries);
			assertEquals(0, overlay.bitmap().filledPages());
		}
	}

	@Test
	void anExactRefusalOrUnownedRunNeverFallsBackToAReadyNeighbor() {
		var refused = land(1, LandmassKind.FINE_ONLY, 1, 1, 0, 2, new Refused("TEST_REFUSAL", "retains base"));
		var neighbor = land(2, LandmassKind.COARSE, 0, 0, 0, 4, null);
		String[] blocks = blocks(neighbor.plan.id());
		blocks[20] = refused.plan.id();
		blocks[21] = UNOWNED;
		try (var overlay = new Source((x, z) -> foundExact(blocks, neighbor, refused), refused, neighbor).overlay()) {
			assertEquals(104.0, composed(overlay, 0, 0, 100.0));
			assertFalse(overlay.owns(20, 0));
			assertFalse(overlay.suppressesLegacyRivers(below(KEY_A), 20, 0));
			assertFalse(overlay.owns(21, 0));
			assertEquals(100.0, composed(overlay, 20, 0, 100.0));
			assertEquals(100.0, composed(overlay, 21, 0, 100.0));
			assertEquals(0, refused.computes());
		}
	}

	@Test
	void exactRunsCoverTheLastBlockOfNegativeCells() {
		var target = land(1, LandmassKind.FINE_ONLY, -1, -1, new long[] {CoarseMask.pack(-1, -1)}, -1, -1, 5, null);
		String[] blocks = blocks(UNOWNED);
		blocks[65535] = target.plan.id();
		var source = new Source((x, z) -> foundExact(blocks, target), target);
		try (var overlay = source.overlay()) {
			assertEquals(105.0, composed(overlay, -1, -1, 100.0));
			assertEquals(100.0, composed(overlay, -2, -1, 100.0));
			assertTrue(overlay.ready(-2, -1, -1, -1));
			assertEquals(Map.of(CoarseMask.pack(-1, -1), 1), source.discoveries);
		}
	}

	@Test
	void startAheadSelectsExactBlocksAtTheRadiusBoundary() throws Exception {
		var target = land(1, LandmassKind.FINE_ONLY, 64, 48, new long[] {CoarseMask.pack(64, 48)}, 1024, 768, 5, null);
		var outside = land(2, LandmassKind.COARSE, 4, 3, new long[] {CoarseMask.pack(4, 3)}, 1024, 768, 2, null);
		String[] blocks = blocks(UNOWNED);
		blocks[0] = target.plan.id();
		blocks[1] = outside.plan.id();
		var source = new Source((x, z) -> x == 4 && z == 3 ? foundExact(blocks, target, outside) : found(null), target, outside);
		try (var overlay = source.overlay()) {
			new StartAhead(overlay).target(976, 768, StartAhead.Reason.PORTAL);
			await(() -> overlay.pendingRequests() == 0 && overlay.ready(1024, 768, 1024, 768));
			assertEquals(1, target.computes());
			assertEquals(0, outside.computes(), "(1025,768) lies outside the 48-block landing hint");
			assertFalse(overlay.ready(1025, 768, 1025, 768));
			assertEquals(105.0, composed(overlay, 1024, 768, 100.0));
		}
	}

	@Test
	void canonicalDistanceTiesUseTheNearestSiteNotTheLandmassAnchor() {
		var leftSite = land(1, LandmassKind.COARSE, -10, 10, new long[] {CoarseMask.pack(-10, 10), CoarseMask.pack(0, 0)}, 128, 0, 2, null);
		var earlierAnchor = land(2, LandmassKind.COARSE, -20, 10, new long[] {CoarseMask.pack(-20, 10), CoarseMask.pack(1, 0)}, 128, 0, 5, null);
		try (var overlay = new Source((x, z) -> found(null, earlierAnchor, leftSite), leftSite, earlierAnchor).overlay()) {
			assertEquals(102.0, composed(overlay, 128, 0, 100.0));
			assertEquals(105.0, composed(overlay, 129, 0, 100.0));
		}
	}

	@Test
	void samePackedStartDoesNotMergeKindsAndEachOverrideWaitsOnlyForItsOwner() {
		var coarse = land(1, LandmassKind.COARSE, -1, 2, 1024, 2, null);
		var fine = land(2, LandmassKind.FINE_ONLY, -1, 2, 1024, 5, null);
		assertEquals(coarse.plan.start(), fine.plan.start());
		String[] overrides = grid();
		overrides[0] = coarse.plan.id();
		overrides[1] = fine.plan.id();
		overrides[2] = UNOWNED;
		var source = new Source((x, z) -> found(overrides, fine, coarse), coarse, fine);
		try (var overlay = source.overlay()) {
			assertFalse(overlay.ready(1056, 0, 1056, 0));
			assertTrue(source.discoveries.isEmpty(), "ready must only peek");
			assertFalse(overlay.owns(1056, 0));
			assertFalse(overlay.suppressesLegacyRivers(below(KEY_A), 1056, 0));
			assertTrue(overlay.ready(1056, 0, 1056, 0));
			assertEquals(0, coarse.computes() + fine.computes(), "an unowned slot must not start the other cell plans");
			assertEquals(105.0, composed(overlay, 1040, 0, 100.0));
			assertEquals(0, coarse.computes());
			assertTrue(overlay.suppressesLegacyRivers(below(KEY_A), 1040, 0), "stored coverage extends beyond the coarse sea rule");
			assertEquals(102.0, composed(overlay, 1024, 0, 100.0));
			assertEquals(100.0, composed(overlay, 1056, 0, 100.0));
			assertEquals(1, coarse.computes());
			assertEquals(1, fine.computes());
			assertEquals(Map.of(CoarseMask.pack(4, 0), 1), source.discoveries);
			assertEquals(0, overlay.bitmap().filledPages());
			var coarseStatus = status(overlay, coarse);
			var fineStatus = status(overlay, fine);
			assertEquals(-256, coarseStatus.startBlockX());
			assertEquals(512, coarseStatus.startBlockZ());
			assertEquals(LandmassKind.COARSE, coarseStatus.identityKind());
			assertEquals(256, coarseStatus.identitySpacing());
			assertEquals(-16, fineStatus.startBlockX());
			assertEquals(32, fineStatus.startBlockZ());
			assertEquals(LandmassKind.FINE_ONLY, fineStatus.identityKind());
			assertEquals(16, fineStatus.identitySpacing());
		}
	}

	@Test
	void aRefusedExplicitOwnerNeverFallsBackToAReadyNeighbor() {
		var refused = land(1, LandmassKind.FINE_ONLY, 0, 0, 0, 2, new Refused("TEST_REFUSAL", "retains base"));
		var neighbor = land(2, LandmassKind.COARSE, 0, 0, 0, 4, null);
		String[] overrides = grid();
		overrides[1] = refused.plan.id();
		var source = new Source((x, z) -> found(overrides, neighbor, refused), refused, neighbor);
		try (var overlay = source.overlay()) {
			assertEquals(104.0, composed(overlay, 0, 0, 100.0));
			assertTrue(overlay.ready(16, 0, 16, 0));
			assertFalse(overlay.owns(16, 0));
			assertFalse(overlay.suppressesLegacyRivers(below(KEY_A), 16, 0));
			assertEquals(100.0, composed(overlay, 16, 0, 100.0));
			assertEquals(ExplorationStatus.State.LEGACY_RIVERS, status(overlay, refused).state());
			assertEquals(0, refused.computes());
		}
	}

	@Test
	void regularOverlapBeyondTheClipStillFindsTheNearerCanonicalSite() {
		var west = land(1, LandmassKind.COARSE, -4, 0, 0, 2, null);
		var east = land(2, LandmassKind.FINE_ONLY, 64, 0, 0, 5, null);
		var source = new Source((x, z) -> found(null, east, west), west, east);
		try (var overlay = source.overlay()) {
			assertEquals(102.0, composed(overlay, -1, 0, 100.0));
			assertEquals(102.0, composed(overlay, 0, 0, 100.0), "the smaller signed start wins a tie");
			assertEquals(105.0, composed(overlay, 1, 0, 100.0), "two sites beyond the clip do not both count as infinity");
			assertEquals(1, west.computes());
			assertEquals(1, east.computes());
		}
	}

	@Test
	void aFallbackTieUsesSignedZBeforeIdentityKindOrId() {
		var north = land(2, LandmassKind.FINE_ONLY, 0, -16, 0, 5, null);
		var south = land(1, LandmassKind.COARSE, 0, 1, 0, 2, null);
		try (var overlay = new Source((x, z) -> found(null, south, north), north, south).overlay()) {
			assertEquals(105.0, composed(overlay, 0, 0, 100.0));
		}
	}

	@Test
	void aFarViewRequestUsesTheActualRectangleAndDoesNotAwaitNeighboringSlots() throws Exception {
		var target = land(1, LandmassKind.FINE_ONLY, 128, 0, 2048, 5, null);
		var notAsked = land(2, LandmassKind.COARSE, 8, 0, 2048, 2, null);
		String[] overrides = grid();
		overrides[0] = target.plan.id();
		overrides[1] = notAsked.plan.id();
		var source = new Source((x, z) -> found(overrides, target, notAsked), target, notAsked);
		try (var overlay = source.overlay()) {
			assertFalse(FluvialOverlay.ready(overlay, 2048, 0, 2048, 0));
			FluvialOverlay.request(overlay, 2048, 0, 2048, 0, FluvialOverlay.Priority.FAR_VIEW);
			await(() -> overlay.pendingRequests() == 0 && overlay.ready(2048, 0, 2048, 0));
			assertEquals(Map.of(CoarseMask.pack(8, 0), 1), source.discoveries);
			assertTrue(source.discoverer.startsWith("RTF-Fluvial-Locate-"));
			assertEquals(105.0, composed(overlay, 2048, 0, 100.0));
			assertFalse(overlay.ready(2064, 0, 2064, 0));
			assertEquals(0, notAsked.computes());
			assertTrue(overlay.intersects(2064, 0, 2064, 0));
			assertTrue(overlay.ready(2064, 0, 2064, 0));
			assertEquals(1, notAsked.computes());
		}
	}

	@Test
	void startAheadLocatesFineSlotsInTheTargetRadiusWithoutAnotherHalo() throws Exception {
		var fine = land(1, LandmassKind.FINE_ONLY, 0, 88, 1024, 5, null);
		var halo = land(2, LandmassKind.COARSE, 6, 0, 1536, 2, null);
		String[] overrides = grid();
		overrides[0] = fine.plan.id();
		var source = new Source((x, z) -> x == 4 && z == 0 ? found(overrides, fine, halo) : found(null), fine, halo);
		try (var overlay = source.overlay()) {
			new StartAhead(overlay).target(990, 34, StartAhead.Reason.PORTAL);
			await(() -> overlay.pendingRequests() == 0 && overlay.ready(1024, 0, 1024, 0));
			assertFalse(source.discoveries.containsKey(CoarseMask.pack(4, -1)), "the corner of the radius box is outside the circle");
			assertEquals(1, fine.computes());
			assertEquals(0, halo.computes(), "the caller's arrival radius already includes the halo");
			assertEquals(105.0, composed(overlay, 1024, 0, 100.0));
		}
	}

	@Test
	void closeDrainsBackgroundDiscoveryAndKeepsPublishedAnswers() throws Exception {
		var fine = land(1, LandmassKind.FINE_ONLY, 0, 0, 0, 5, null);
		var begun = new CountDownLatch(1);
		var interrupted = new AtomicBoolean();
		var source = new Source((x, z) -> {
			if (x == 20) {
				begun.countDown();
				try {
					TestDeadlines.await(new CountDownLatch(1), 15, TimeUnit.SECONDS);
					throw new AssertionError("background discovery was not stopped");
				} catch (InterruptedException stopped) {
					interrupted.set(true);
					throw new CancellationException("stopped");
				}
			}
			return found(null, fine);
		}, fine);
		try (var overlay = source.overlay()) {
			assertTrue(overlay.owns(0, 0));
			overlay.request(5120, 0, 5120, 0, LandmassPriority.PREGENERATION);
			assertTrue(TestDeadlines.await(begun, 5, TimeUnit.SECONDS));
			assertFalse(overlay.ready(5120, 0, 5120, 0), "ready must not wait on the active discovery");
			overlay.close();
			assertTrue(interrupted.get());
			assertTrue(source.closed);
			assertEquals(0, overlay.pendingRequests());
			assertEquals(105.0, composed(overlay, 0, 0, 100.0));
			assertThrows(LandmassUnavailableException.class, () -> overlay.owns(8000, 0));
		}
	}

	private static String[] grid() {
		return new String[OVERRIDE_SIDE * OVERRIDE_SIDE];
	}

	private static String[] blocks(String owner) {
		return blocks(256, owner);
	}

	private static String[] blocks(int size, String owner) {
		String[] blocks = new String[size * size];
		Arrays.fill(blocks, owner);
		return blocks;
	}

	private static CellDiscovery foundExact(String[] blocks, FakeLand... land) {
		return new CellDiscovery(found(null, land).plans(), null, ExactOwnership.fromBlocks(blocks));
	}

	private static CellDiscovery found(String[] overrides, FakeLand... land) {
		var plans = new ArrayList<Plan>();
		for (FakeLand entry : land) plans.add(entry.plan);
		return new CellDiscovery(plans, overrides);
	}

	private static FakeLand land(int name, LandmassKind kind, int gridX, int gridZ, int centerX, double correction, Refused refusal) {
		return land(name, kind, gridX, gridZ, new long[] {CoarseMask.pack(gridX, gridZ)}, centerX, 0, correction, refusal);
	}

	private static FakeLand withContinents(FakeLand entry, long... continents) {
		var original = entry.synthetic;
		return new FakeLand(entry.plan, new SyntheticLandmasses.Land(original.group, entry.plan.coarseLand().nodes(),
			original.ownedMinX, original.ownedMinZ, original.ownedMaxX, original.ownedMaxZ, original.raise, continents));
	}

	private static FakeLand land(int name, LandmassKind kind, int gridX, int gridZ, long[] nodes, int centerX, int centerZ, double correction, Refused refusal) {
		long anchor = CoarseMask.pack(gridX, gridZ);
		int spacing = kind.spacing(), x = gridX * spacing, z = gridZ * spacing;
		var id = new HydrologyDomainId(String.format("%032x", name));
		int minX = x, maxX = x, minZ = z, maxZ = z;
		for (long node : nodes) {
			minX = Math.min(minX, CoarseMask.unpackX(node) * spacing);
			maxX = Math.max(maxX, CoarseMask.unpackX(node) * spacing);
			minZ = Math.min(minZ, CoarseMask.unpackZ(node) * spacing);
			maxZ = Math.max(maxZ, CoarseMask.unpackZ(node) * spacing);
		}
		var bounds = new HydrologyBounds(minX, minZ, maxX, maxZ);
		var descriptor = new HydrologyDomainDescriptor(id, 0, new IslandDomainFingerprint("0".repeat(64)), kind.identityVersion(), x, z, bounds,
			bounds.expand(768), spacing, 16, 2, nodes, nodes, new long[0], 0);
		return new FakeLand(new Plan(id.value(), anchor, CoarseMask.of(spacing, nodes), refusal, descriptor),
			new SyntheticLandmasses.Land(name, nodes, centerX - 48, centerZ - 48, centerX + 48, centerZ + 48, correction, KEY_A));
	}

	private static ExplorationStatus.Entry status(LazyFluvialOverlay overlay, FakeLand land) {
		return overlay.status().landmasses().stream().filter(entry -> entry.id().equals(land.plan.id())).findFirst().orElseThrow();
	}

	private static void await(BooleanSupplier condition) throws InterruptedException {
		TestDeadlines.await(condition, 10, TimeUnit.SECONDS, "the background work did not become ready");
	}

	private record FakeLand(Plan plan, SyntheticLandmasses.Land synthetic) {
		int computes() { return this.synthetic.computes.get(); }
	}

	private static final class Source implements LandmassSource {
		final Map<Long, Integer> discoveries = new ConcurrentHashMap<>();
		final List<Long> discoveryOrder = new CopyOnWriteArrayList<>();
		final Map<String, FakeLand> byId = new ConcurrentHashMap<>();
		final BiFunction<Integer, Integer, CellDiscovery> discovery;
		final int cellSize;
		final AtomicReference<LandmassWorldSettings> settings = new AtomicReference<>(LandmassWorldSettings.defaults());
		volatile String discoverer;
		volatile boolean closed;

		Source(BiFunction<Integer, Integer, CellDiscovery> discovery, FakeLand... known) {
			this(256, discovery, known);
		}

		Source(int cellSize, BiFunction<Integer, Integer, CellDiscovery> discovery, FakeLand... known) {
			this.cellSize = cellSize;
			this.discovery = discovery;
			for (FakeLand entry : known) this.byId.put(entry.plan.id(), entry);
		}

		LazyFluvialOverlay overlay() {
			return new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> {
				throw new AssertionError("canonical discovery must not sample the legacy bitmap");
			}), this, RULES, SyntheticLandmasses.UNITS, Exploration.inMemory(1).withSettings(this.settings::get));
		}

		@Override public boolean supportsCellDiscovery() { return true; }
		@Override public int discoveryCellSize() { return this.cellSize; }
		@Override public List<Plan> locate(int x, int z) { throw new AssertionError("canonical discovery must not use legacy locate"); }

		@Override
		public CellDiscovery discoverCell(int x, int z, int reach) {
			assertEquals(RULES.trigger(), reach);
			this.discoverer = Thread.currentThread().getName();
			this.discoveries.merge(CoarseMask.pack(x, z), 1, Integer::sum);
			this.discoveryOrder.add(CoarseMask.pack(x, z));
			return this.discovery.apply(x, z);
		}

		@Override
		public Outcome compute(Plan plan, Work work) {
			var entry = this.byId.get(plan.id());
			entry.synthetic.computes.incrementAndGet();
			return entry.synthetic.computed();
		}

		@Override public void close() { this.closed = true; }
	}
}
