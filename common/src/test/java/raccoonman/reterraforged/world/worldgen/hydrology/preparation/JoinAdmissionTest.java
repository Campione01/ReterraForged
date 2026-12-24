package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandPeak.Phase.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PhaseReservation.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.JoinCarry;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;

class JoinAdmissionTest {
	@Test void reusedTransactionSpaceCannotAlsoCountAsIdleOrCoverNamedGrants() {
		long mib = 1L << 20;
		var free = new java.util.concurrent.atomic.AtomicLong(200 * mib);
		var account = new HeapReservations(AdmissionCollector.shared(), System::nanoTime, free.get(), free::get);
		try (var lease = account.open()) {
			var baseline = account.snapshot();
			lease.admitSolve(100 * mib, 100 * mib, 0, 0, free.get(), baseline, 30 * mib, 0, true, 0);
			var parts = new IslandParts((name, capacity, live) -> lease.parts(capacity, live, 0, 0, 200 * mib, baseline));
			var plan = new SpillWorkspacePlan(5 * mib, 5 * mib, 10 * mib, 10 * mib, 4 * mib, mib, mib, 0);
			long used = parts.spillWorkspace(plan, 4 * mib, 40 * mib);
			assertEquals(30 * mib, used);
			parts.reserveRequired("seam-proof", mib);
			assertEquals(102 * mib, account.reserved());
			lease.joinUse(used);
			free.set(120 * mib);
			assertTrue(account.underPressureFor(Thread.currentThread()));
			parts.releaseReserved("seam-proof", mib);
			parts.spillRetained(new JoinCarry(0, 0));
			lease.joinUse(0);
			assertFalse(account.underPressureFor(Thread.currentThread()));
			assertEquals(100 * mib, account.reserved());
		}
	}

	@Test void aJoinThatAsksAgainPaysOnlyForWhatIsNew() {
		long mib = 1L << 20;
		var parts = new IslandParts((name, capacity, live) -> {});
		var opening = new SpillWorkspacePlan(5 * mib, 5 * mib, 0, 2 * mib, 0, 0, mib, 0);
		var reading = new SpillWorkspacePlan(5 * mib, 5 * mib, 10 * mib, 12 * mib, 40 * mib, 0, mib, 0);
		// The bank of the network covers eight of the levels and directories.
		assertEquals(8 * mib, parts.spillWorkspace(opening, 0, 8 * mib));
		assertEquals(5 * mib, parts.bytes());
		parts.reserveRequired("seam-proof", mib);
		assertEquals(5 * mib, parts.bytes());
		parts.reserveRequired("spill-queue", 4 * mib);
		assertEquals(9 * mib, parts.bytes());
		// The idle tiles take thirty of the forty for the workers.
		assertEquals(8 * mib, parts.spillWorkspace(reading, 30 * mib, 8 * mib));
		assertEquals((73 - 30 - 8 + 4) * mib, parts.bytes());
		assertThrows(IllegalStateException.class, () -> parts.spillWorkspace(opening, 0, 8 * mib));
		assertEquals((73 - 30 - 8 + 4) * mib, parts.bytes());
		parts.releaseReserved("spill-queue", 4 * mib);
		parts.releaseReserved("seam-proof", mib);
		parts.spillRetained(new JoinCarry(0, 0));
		assertEquals(0, parts.bytes());
	}

	@Test void aJoinThatIsRefusedMoreKeepsWhatItHas() {
		var account = new HeapReservations(AdmissionCollector.shared());
		var baseline = account.snapshot();
		long mib = 1L << 20;
		try (var lease = account.open()) {
			lease.admitSolve(100 * mib, 100 * mib, 0, 0, 150 * mib, baseline);
			var parts = new IslandParts((name, capacity, live) -> lease.parts(capacity, live, 0, 0, 150 * mib, baseline));
			parts.spillWorkspace(new SpillWorkspacePlan(5 * mib, 5 * mib, 0, 2 * mib, 0, 0, 0, 0));
			var shortage = assertThrows(HeapReservations.Shortage.class, () ->
				parts.spillWorkspace(new SpillWorkspacePlan(5 * mib, 5 * mib, 0, 2 * mib, 40 * mib, 0, 0, 0)));
			assertEquals(152 * mib, shortage.required());
			assertEquals(112 * mib, account.reserved());
			parts.spillRetained(new JoinCarry(0, 0));
			assertEquals(100 * mib, account.reserved());
		}
	}

	private static WorkKey key() {
		var terrain = new ChangeSet.Terrain(42, "overworld", "terrain", "registry", "coast", "sampler", 1);
		var id = new ChangeSet.Identity(ChangeSet.Arm.A0, terrain, "island", "settings", 1, 1, 1, 1);
		return new WorkKey("run", 1, id, "spawn", 1, false);
	}

	private static SpillWorkspacePlan full(int x, int z) {
		return FullModeWorkspace.c4Join(SpillWorkspacePlan.forGrid(512, x, z, 16, false, true, false), 512);
	}

	// Cold carry, one forest shared by both surfaces. Only a replay of the
	// recorded read set, never a forecast for the next certification.
	private static SpillWorkspacePlan historical(SpillWorkspacePlan full, int built) {
		return new SpillWorkspacePlan(full.oldLevels(), full.newLevels(), 40_960L * built,
			full.mutable() - full.oldPanels(), full.workers(), full.queue(), full.proof(), 0);
	}

	@Test void historicalReadSetFitsBothWindows() {
		admit(historical(full(79, 70), 274), 2_241_112_434L, 2_803_609_600L, 2_578_490_402L);
		admit(historical(full(89, 91), 326), 1_788_863_024L, 2_511_425_536L, 2_172_015_408L);
	}

	@Test void fullForestsAreRefusedBeforeAllocationWithoutChangingTheOldGrant() {
		admit(full(79, 70), 2_241_112_434L, 2_803_609_600L, 3_020_284_962L);
		admit(full(89, 91), 1_788_863_024L, 2_511_425_536L, 2_822_132_528L);
	}

	private static void admit(SpillWorkspacePlan plan, long base, long available, long expected) {
		var account = new HeapReservations(AdmissionCollector.shared());
		var baseline = account.snapshot();
		try (var lease = account.open()) {
			lease.admitSolve(base, base, 0, 0, available, baseline);
			var parts = new IslandParts((name, capacity, live) -> lease.parts(capacity, live, 0, 0, available, baseline));
			if (expected > available) {
				var shortage = assertThrows(HeapReservations.Shortage.class, () -> parts.spillWorkspace(plan));
				assertEquals(expected, shortage.required());
				assertEquals(base, account.reserved());
				parts.clear();
			} else {
				parts.spillWorkspace(plan);
				assertEquals(expected, account.reserved());
				parts.spillRetained(new JoinCarry(0, 0));
				assertEquals(base, account.reserved());
			}
		}
	}

	@Test void shoreKeepsOnlyThePoolAndOneForestUntilRelease() {
		var key = key();
		var plan = full(79, 70);
		var carry = new JoinCarry(228_459_008L, 274 * 40_960L);
		var queue = PhaseReservation.capacity(key, Kind.SHARED, "spill-queue", 3, plan.queue() / 2);
		var join = new PhaseReservation(key, JOIN_CERTIFY, 0, List.of(queue), 0, 0, 0).withJoin(plan, 3);
		var survey = PhaseReservation.capacity(key, Kind.SOURCE, "shore", 3, 600_000_000);
		var shore = new PhaseReservation(key, SHORE, 0, List.of(survey), 0, 0, 0).withJoinCarry(carry, 3);
		var windows = new ArrayList<>(new RemainingWorkspace(1, 1, 1, 1).publication(key, 0, 1, 0, List.of()));
		windows.add(join);
		windows.add(shore);
		var work = new IslandPeak.Remaining(key, Set.of(JOIN_CERTIFY, SHORE), windows, null);
		assertEquals(plan.footprint(), work.at(JOIN_CERTIFY));
		assertEquals(839_682_048L, work.remainingPeak());
		var parts = new IslandParts((name, capacity, live) -> {});
		parts.spillWorkspace(plan);
		parts.spillRetained(carry);
		assertEquals(239_682_048L, parts.bytes("join-certify"));
		assertThrows(IllegalStateException.class, parts::clear);
		parts.spillRetained(new JoinCarry(0, 0));
		assertEquals(0, parts.bytes());
	}

	@Test void waterLevelsAndOldPanelsAloneCannotGuaranteeTheIsland() {
		var key = key();
		var plan = full(89, 91);
		var partial = new PhaseReservation(key, JOIN_CERTIFY, 0, List.of(
			PhaseReservation.capacity(key, Kind.OLD_LEVELS, "spill-old", 1, plan.oldLevels()),
			PhaseReservation.capacity(key, Kind.NEW_LEVELS, "spill-new", 1, plan.newLevels()),
			PhaseReservation.capacity(key, Kind.OLD_PANELS, "spill-panels", 1, plan.oldPanels())), 0, 0, 0);
		var windows = new ArrayList<>(new RemainingWorkspace(1, 1, 1, 1).publication(key, 0, 1, 0, List.of()));
		windows.add(partial);
		assertEquals(IslandPeak.UNKNOWN, new IslandPeak.Remaining(key, Set.of(JOIN_CERTIFY), windows, null).remainingPeak());
	}

	@Test void sharedGrantsBeforeAndAfterAdmissionHaveOnePhysicalCharge() {
		var plan = SpillWorkspacePlan.forGrid(512, 89, 91, 16, false, true, true);
		long exact = plan.footprint().totalBytes();
		var parts = new IslandParts((name, capacity, live) -> {
			if (capacity > exact) fail("Duplicate charge for " + name);
		});
		parts.reserveRequired("seam-trace", plan.trace());
		parts.allocated("seam-trace", plan.trace());
		parts.spillWorkspace(plan);
		parts.reserveRequired("seam-proof", plan.proof());
		parts.allocated("seam-proof", plan.proof());
		parts.reserveRequired("spill-queue", plan.queue());
		parts.allocated("spill-queue", plan.queue());
		assertEquals(exact, parts.bytes());
		assertEquals(exact - plan.trace() - plan.proof() - plan.queue(), parts.bytes("join-certify"));
		assertEquals(plan.trace() + plan.proof() + plan.queue(), parts.live());
		parts.retire("spill-queue", plan.queue());
		parts.retire("seam-proof", plan.proof());
		assertEquals(exact, parts.bytes());
		parts.spillRetained(new JoinCarry(0, 0));
		assertEquals(plan.trace(), parts.bytes());
		parts.retire("seam-trace", plan.trace());
		assertEquals(0, parts.bytes());
	}
}
