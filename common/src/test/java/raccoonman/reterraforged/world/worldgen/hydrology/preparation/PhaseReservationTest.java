package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandPeak.Phase.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandPeak.Phase;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PhaseReservation.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PhaseReservation.Part;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.LeaseEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RegularMemoryProjection;

class PhaseReservationTest {
	private static final long M = 1L << 20;
	private static final long MAX = 8L << 30;

	private static WorkKey key(long attempt) {
		var terrain = new ChangeSet.Terrain(42, "overworld", "terrain", "registry", "coast", "sampler", 1);
		var id = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, "island", "settings", attempt, 1, 1, 1);
		return new WorkKey("run", 1, id, "spawn", 1, false);
	}

	private static Part part(WorkKey key, Kind kind, long bytes) {
		return PhaseReservation.capacity(key, kind, kind.name(), 0, bytes);
	}

	private static PhaseReservation phase(WorkKey key, Phase phase, Part... parts) {
		return new PhaseReservation(key, phase, M, List.of(parts), 0, 0, 0);
	}

	@Test void physicalVersionsAndLastReadersDetermineTheSum() {
		var key = key(1);
		var shared = new Part(Kind.SHARED, new WorkspacePlan.LivePart(key, "pages", 2, 1, 100, 80, 30, true, true, true));
		var old = PhaseReservation.capacity(key, Kind.OLD_FLOW, "lake", 3, 60);
		var next = PhaseReservation.capacity(key, Kind.NEW_FLOW, "lake", 4, 70);
		var rollback = part(key, Kind.ROLLBACK, 5);
		var lake = phase(key, LAKE_REROUTE, shared, old, shared, next, rollback);
		assertEquals(M + 235, lake.footprint().totalBytes());
		assertEquals(-1, phase(key, LAKE_REROUTE, shared, next, rollback).footprint().totalBytes());
		assertThrows(IllegalArgumentException.class, () -> phase(key, FLOW, old,
			PhaseReservation.capacity(key, Kind.NEW_FLOW, "lake", 3, 70)));
		assertEquals(M + 21, phase(key, REGULAR_LAYOUT, part(key, Kind.OLD_LAYOUT, 11),
			part(key, Kind.NEW_LAYOUT, 10)).footprint().totalBytes());
		var source = part(key, Kind.SOURCE, 12);
		var repair = part(key, Kind.REPAIR, 10);
		var product = part(key, Kind.PRODUCT, 11);
		assertEquals(M + 38, phase(key, FINAL_RECHECK, source, repair, product, rollback).footprint().totalBytes());
		assertEquals(-1, phase(key, DRY_CERTIFY, part(key, Kind.NORMAL, 10), part(key, Kind.CURSOR, 1)).footprint().totalBytes());
		assertEquals(-1, phase(key, JOIN_CERTIFY, part(key, Kind.NEW_LEVELS, 8), part(key, Kind.OLD_PANELS, 10)).footprint().totalBytes());
		assertEquals(M + 26, phase(key, JOIN_CERTIFY, part(key, Kind.OLD_LEVELS, 8), part(key, Kind.NEW_LEVELS, 8),
			part(key, Kind.OLD_PANELS, 10)).footprint().totalBytes());
	}

	@Test void lastRetryCarriesSharedPagesAndNeedsTheEntireRemainingProof() {
		var key = key(1);
		var second = key(2);
		var pages = part(key, Kind.SHARED, 7 * M);
		var discard = phase(key, ATTEMPT_DISCARD, pages, part(key, Kind.PRODUCT, 30 * M), part(key, Kind.ROLLBACK, 10 * M));
		var windows = new ArrayList<>(new RemainingWorkspace(5 * M, 7 * M, 9 * M, 2 * M)
			.publication(key, M, M, 0, List.of()));
		windows.add(phase(key, Q4_FINAL, pages, part(key, Kind.WORKER, 30 * M)));
		windows.add(discard);
		var required = EnumSet.of(Q4_FINAL, ATTEMPT_DISCARD);
		var incomplete = new IslandPeak.Remaining(key, required, windows, null);
		assertFalse(incomplete.retryCovered());
		assertEquals(-1, incomplete.remainingPeak());

		var retryWork = EnumSet.of(FLOW, PROPOSAL, VALIDATION, ROLLBACK, BELT, NETWORK, COVERAGE, EXACT, Q4_FINAL, RILL, SERIALIZE, VERIFY, PUBLISH);
		var retryWindows = new ArrayList<>(new RemainingWorkspace(5 * M, 7 * M, 9 * M, 2 * M)
			.publication(second, M, M, 0, List.of()));
		for (var phase : retryWork) {
			if (phase == SERIALIZE || phase == VERIFY || phase == PUBLISH) continue;
			retryWindows.add(phase(second, phase, pages, part(second, Kind.WORKER, phase == FLOW ? 50 * M : M)));
		}
		var retry = new IslandPeak.Retry(new IslandPeak.Remaining(second, retryWork, retryWindows, null), List.of(pages), 0);
		var plan = new IslandPeak.Remaining(key, required, windows, retry);
		assertEquals(58 * M, plan.remainingPeak());
		assertEquals(23 * M, plan.retry().at(VERIFY).totalBytes());
		assertEquals(-1, new IslandPeak.Remaining(key, Set.of(Q4_FINAL), windows.subList(0, 4), retry).remainingPeak());
		var schedule = new IslandPeak();
		schedule.remaining(plan);
		var account = new HeapReservations(AdmissionCollector.shared());
		var current = new HeapReservations.Handoff(38 * M, 31 * M, 7 * M);
		try (var lease = account.open()) {
			assertFalse(schedule.bind(lease, current, 58 * M - 1, account.snapshot(), false));
			assertTrue(schedule.bind(lease, current, 58 * M, account.snapshot(), false));
			var receipt = plan.receipt(ATTEMPT_DISCARD, lease, -1, false);
			assertEquals(PhaseReservation.GuaranteeState.GUARANTEED, receipt.guaranteeState());
			assertThrows(IllegalStateException.class, () -> plan.receipt(Q4_FINAL, lease, -1, true));
			assertEquals(48 * M, receipt.leaseRequired());
			assertEquals(58 * M, receipt.leaseGranted());
			assertEquals(-1, receipt.measuredAllocated());
			assertEquals(10 * M, receipt.rollback());
			assertThrows(IllegalStateException.class, () -> schedule.remaining(incomplete));
			schedule.remaining(plan.retry());
			lease.admitSolve(58 * M, 57 * M, 0, M, 0, account.snapshot());
			assertFalse(lease.bind(58 * M, 59 * M, 0, 90 * M, account.snapshot(), false).guaranteed());
			assertEquals(58 * M, schedule.upper());
		}
		assertEquals(0, account.reserved());
	}

	@Test void missingGradeOrRequiredDiskKeepsTheLeaseOnDemand() {
		var key = key(1);
		var windows = new ArrayList<>(new RemainingWorkspace(M, M, M, M).publication(key, M, M, 0, List.of()));
		var source = part(key, Kind.SOURCE, M);
		var projection = part(key, Kind.PROJECTION, 192 * M);
		windows.add(phase(key, SLOPE_SOLVE, source, projection));
		windows.add(phase(key, FINAL_RECHECK, source, part(key, Kind.PRODUCT, M), part(key, Kind.REPAIR, M), part(key, Kind.ROLLBACK, M)));
		assertEquals(-1, new IslandPeak.Remaining(key, Set.of(SLOPE_SOLVE), windows, null).remainingPeak());
		windows.add(new PhaseReservation(key, GRADE_PROJECTION, M, List.of(source, projection), M, M - 1, 2 * M));
		var denied = new IslandPeak.Remaining(key, Set.of(SLOPE_SOLVE), windows, null);
		assertFalse(denied.mandatoryStorageReady());
		assertEquals(-1, denied.remainingPeak());
		windows.removeLast();
		windows.add(new PhaseReservation(key, GRADE_PROJECTION, M, List.of(source, projection), M, M, 0));
		assertEquals(194 * M, new IslandPeak.Remaining(key, Set.of(SLOPE_SOLVE), windows, null).remainingPeak());
	}

	@Test void onlyDrainedLanesCanShareCertificationSpace() {
		long cursor = 65_536L;
		long normal = 643_981_312L / 16 - cursor, wide = 623_191_552L - cursor;
		assertEquals(644_003_136L, FullModeWorkspace.dryBytes(21_824, 16, normal, wide, cursor, true));
		assertEquals(644_005_632L, FullModeWorkspace.dryBytes(24_320, 16, normal, wide, cursor, true));
		assertEquals(644_005_632L + 623_191_552L, FullModeWorkspace.dryBytes(24_320, 16, normal, wide, cursor, false));
		assertEquals(-1, FullModeWorkspace.dryBytes(24_320, 16, normal, wide, 0, true));
		assertEquals(81_920L * 8_099 + 48L * 8_377_438 + 128,
			FullModeWorkspace.spillBytes(8099, 8_377_438, true, true, true, 128));
	}

	@Test void frozenPagesTransferOnceAndPriorReadersSurvivePublication() {
		long[][] inputs = {
			{3_936_739, 605_819, 360_978_048, 391_160_736, 31_022_416, 422_183_152},
			{4_933_984, 732_518, 451_799_456, 488_407_712, 36_616_416, 525_024_128}
		};
		for (var row : inputs) {
			var merge = RemainingWorkspace.pageMerge(row[2], (int) row[0], (int) (row[0] + row[1]));
			assertEquals(row[3], merge.retained());
			assertEquals(row[5], merge.duringMerge(row[4]));
			var parts = new IslandParts((name, bytes, held) -> {});
			parts.reserveRequired("block-material", merge.material());
			parts.allocated("block-material", merge.material());
			parts.reserveRequired("block-material", merge.added());
			parts.allocated("block-material", merge.added());
			parts.transfer("block-material", "block-facts", merge.retained());
			assertEquals(row[3], parts.live());
			parts.retire("block-facts", merge.retained());
			assertEquals(0, parts.bytes());
		}
		var key = key(1);
		var prior = part(key, Kind.READER, 7 * M);
		var output = new RemainingWorkspace(40 * M, 20 * M, 24 * M, 12 * M)
			.publication(key, M, 2 * M, M, List.of(prior, prior));
		var plan = new IslandPeak.Remaining(key, Set.of(SERIALIZE), output, null);
		assertEquals(75 * M, plan.remainingPeak());
		assertEquals(22 * M, plan.at(PUBLISH).totalBytes());
	}

	@Test void optionalHeightPoolStaysFundedAcrossHandoffUntilDrain() {
		var capacity = FullModeWorkspace.heightPages(128 * M, 217_600_000L, true);
		assertEquals(104_900_896L, capacity.heapBytes(false));
		assertEquals(130_066_976L, capacity.heapBytes(true));
		// The larger file of an island alone costs the heap nothing.
		var ample = FullModeWorkspace.heightPages(128 * M, TerrainScratch.ISLAND_BYTES, true);
		assertEquals(512L << 20, ample.ampleDiskBytes());
		assertEquals(217_600_000L, ample.diskBytes());
		assertEquals(130_066_976L, ample.heapBytes(true));
		assertEquals(0, FullModeWorkspace.heightPages(104_900_896L, 217_600_000L, true).historyPages());
		assertNull(FullModeWorkspace.heightPages(0, 0, false));
		var events = new ArrayList<LeaseEvent>();
		var parts = new IslandParts((name, bytes, held) -> {});
		var revision = RawHeightPagesTest.revision(1, 96);
		var key = new WorkKey("run", 1, revision.identity(), "spawn", 1, false);
		var pages = parts.openHeightPages(key, 1, 128 * M, 0, null, false, event -> events.add(event.event()));
		assertEquals(88_215_584L, parts.bytes());
		pages.handoff("CENSUS", revision);
		assertEquals(parts.peak(), parts.bytes());
		assertThrows(IllegalStateException.class, () -> pages.release(new WorkState(key, 1, 5, true, false)));
		pages.release(new WorkState(key, 0, 5, false, true));
		assertEquals(0, parts.bytes());
		assertEquals(List.of(LeaseEvent.GRANT, LeaseEvent.ALLOCATE, LeaseEvent.HANDOFF, LeaseEvent.RETIRE, LeaseEvent.RELEASE), events);
		assertEquals(637_320L + 73_600 + 392, FullModeWorkspace.filterExtra(192, 1, 1, 1, 0, 0));
		assertEquals(0, FullModeWorkspace.filterExtra(192, 1, 1, 1, 0, 512L * 192 * 192));
		assertEquals(253_061L, FullModeWorkspace.groundExtra(0, 100, 1, false, 0, 1300));
		assertEquals(70_904_472L, RegularMemoryProjection.packingScratch(3297, 2913, 5_112_113));
		assertEquals(54_656_936L, RegularMemoryProjection.packingScratch(2785, 2857, 3_212_823));
	}

	@Test void fourEightGiBBudgetsKeepForecastSeparateFromGuarantee() {
		// Historical inputs test accounting only. No world is generated.
		long[][] cases = {{0, 5_115_114_023L}, {0, 4_123_734_429L},
			{483_183_821L, 5_115_114_023L}, {1_342_177_280L, 5_115_114_023L}};
		for (var row : cases) {
			long free = MAX - row[0];
			Origin origin = row[0] == 1_342_177_280L ? Origin.OTHER : Origin.EDITOR;
			var account = new HeapReservations(new AdmissionCollector(() -> 0, () -> {}), () -> 0, MAX, () -> free);
			try (var lease = account.open(origin)) {
				var reading = lease.initialRoom(row[1], free, account.snapshot(), false);
				assertEquals(free - origin.headroom(MAX), reading.available());
				assertTrue(row[1] <= reading.available());
				assertEquals(0, lease.guaranteedBytes());
			}
		}
	}
}
