package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.IslandPeak.Phase;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.JoinCarry;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.LivePart;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.PhaseFootprint;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;

/** One simultaneous window. A distinct generation is a distinct allocation, even
 * during replacement. A reader of a shared allocation uses its original key. */
record PhaseReservation(WorkKey key, Phase phase, long fixed, List<Part> parts,
		long mandatoryExternal, long securedExternal, long optionalExternal) {
	enum Kind {
		INPUT, PRODUCT, SOURCE, MUTABLE, SHARED, READER, WORKER, PENDING, OUTPUT,
		OLD_LAYOUT, NEW_LAYOUT, OLD_FLOW, NEW_FLOW, OLD_LEVELS, NEW_LEVELS, OLD_PANELS,
		PROJECTION, NORMAL, WIDE, CURSOR, REPAIR, ROLLBACK, OVERLAP
	}

	record Part(Kind kind, LivePart allocation) {
		Part {
			if (kind == null || allocation == null) throw new IllegalArgumentException("Missing allocation");
		}
	}
	private record Physical(WorkKey owner, String name, long generation) {}

	PhaseReservation {
		if (key == null || phase == null || fixed < IslandPeak.UNKNOWN || mandatoryExternal < IslandPeak.UNKNOWN
				|| securedExternal < 0 || optionalExternal < 0) throw new IllegalArgumentException("Invalid phase reservation");
		var unique = new LinkedHashMap<Physical, Part>();
		for (var part : parts) {
			var a = part.allocation;
			var owner = a.key();
			if (!owner.runId().equals(key.runId()) || owner.requestId() != key.requestId()
					|| !owner.identity().terrain().equals(key.identity().terrain()) || owner.attemptId() > key.attemptId()) {
				throw new IllegalArgumentException("Unrelated workspace allocation");
			}
			var id = new Physical(owner, a.name(), a.generation());
			var previous = unique.putIfAbsent(id, part);
			if (previous != null && !previous.equals(part)) throw new IllegalArgumentException("Conflicting allocation " + id);
		}
		parts = List.copyOf(unique.values());
	}

	/** Future capacity with no observed live payload yet. */
	static Part capacity(WorkKey key, Kind kind, String name, long generation, long bytes) {
		return new Part(kind, new LivePart(key, name, generation, 1, bytes, 0, 0, true, kind == Kind.SHARED, false));
	}

	/** Add the complete window to the caller's graph and product. A named
	 * sublease in the base window keeps its physical key and generation. */
	PhaseReservation withJoin(SpillWorkspacePlan plan, long generation) {
		if (phase != Phase.JOIN_CERTIFY) throw new IllegalArgumentException("Expected join certification");
		var all = new ArrayList<>(parts);
		all.addAll(List.of(
			capacity(key, Kind.OLD_LEVELS, "spill-old", generation, plan.oldLevels()),
			capacity(key, Kind.NEW_LEVELS, "spill-new", generation, plan.newLevels()),
			capacity(key, Kind.OLD_PANELS, "spill-panels", generation, plan.oldPanels()),
			capacity(key, Kind.MUTABLE, "spill-build", generation, plan.mutable()),
			capacity(key, Kind.WORKER, "spill-workers", generation, plan.workers())));
		includeShared(all, "spill-queue", generation, plan.queue());
		includeShared(all, "seam-proof", generation, plan.proof());
		includeShared(all, "seam-trace", generation, plan.trace());
		return new PhaseReservation(key, phase, fixed, all, mandatoryExternal, securedExternal, optionalExternal);
	}

	private void includeShared(List<Part> all, String name, long generation, long bytes) {
		if (bytes == 0) return;
		for (int i = 0; i < all.size(); i++) {
			var part = all.get(i);
			var a = part.allocation;
			if (part.kind == Kind.SHARED && key.equals(a.key()) && name.equals(a.name()) && generation == a.generation()) {
				all.set(i, new Part(Kind.SHARED, new LivePart(key, name, generation, a.slots(),
					Math.max(bytes, a.capacityBytes()), a.liveBytes(), a.overlapBytes(), true, true, a.idle())));
				return;
			}
		}
		all.add(capacity(key, Kind.SHARED, name, generation, bytes));
	}

	/** Only the surviving subset crosses into shore, coverage or discard. */
	PhaseReservation withJoinCarry(JoinCarry carry, long generation) {
		if (carry.bytes() == 0) return this;
		return retaining(List.of(
			capacity(key, Kind.WORKER, "spill-workers", generation, carry.pool()),
			capacity(key, Kind.MUTABLE, "spill-build", generation, carry.forest())), 0);
	}

	PhaseReservation retaining(List<Part> retained, long oldDisk) {
		if (retained.isEmpty() && oldDisk == 0) return this;
		var all = new ArrayList<>(parts);
		all.addAll(retained);
		long required = mandatoryExternal < 0 ? IslandPeak.UNKNOWN : Math.addExact(mandatoryExternal, oldDisk);
		return new PhaseReservation(key, phase, fixed, all, required, Math.addExact(securedExternal, oldDisk), optionalExternal);
	}

	boolean storageReady() {
		return mandatoryExternal >= 0 && securedExternal >= mandatoryExternal && securedExternal <= TerrainScratch.SEGMENT_BYTES;
	}

	// A mandatory predecessor cannot be replaced by optional cache capacity.
	private boolean covers(Kind... required) {
		for (var kind : required) {
			boolean found = false;
			for (var part : parts) {
				if (part.kind == kind && part.allocation.required() && part.allocation.capacityBytes() > 0) found = true;
			}
			if (!found) return false;
		}
		return true;
	}

	/** The three-version subtotal can be inspected alone, but cannot bind an
	 * island without the build, worker pool and physical queue. */
	boolean joinWorkspaceCovered() {
		if (phase != Phase.JOIN_CERTIFY) return true;
		return covers(Kind.MUTABLE, Kind.WORKER) && parts.stream().anyMatch(part ->
			part.kind == Kind.SHARED && part.allocation.required() && part.allocation.capacityBytes() > 0
				&& part.allocation.name().equals("spill-queue") && part.allocation.key().equals(key));
	}

	boolean covered() {
		return switch (phase) {
			case FINAL_SURFACE -> covers(Kind.PRODUCT, Kind.SOURCE);
			case REGULAR_LAYOUT -> covers(Kind.OLD_LAYOUT, Kind.NEW_LAYOUT);
			case LAKE_REROUTE -> covers(Kind.OLD_FLOW, Kind.NEW_FLOW, Kind.ROLLBACK);
			case JOIN_CERTIFY -> covers(Kind.OLD_LEVELS, Kind.NEW_LEVELS, Kind.OLD_PANELS);
			case GRADE_PROJECTION, SLOPE_SOLVE -> covers(Kind.PROJECTION, Kind.SOURCE);
			case DRY_CERTIFY -> covers(Kind.NORMAL, Kind.CURSOR, Kind.SOURCE);
			case DRY_WIDE -> covers(Kind.WIDE, Kind.CURSOR, Kind.SOURCE);
			case DRY_REPAIR, FINAL_RECHECK -> covers(Kind.PRODUCT, Kind.REPAIR, Kind.SOURCE, Kind.ROLLBACK);
			case ATTEMPT_DISCARD -> covers(Kind.PRODUCT, Kind.ROLLBACK);
			case SERIALIZE, VERIFY -> covers(Kind.PRODUCT, Kind.OUTPUT);
			case PUBLISH -> covers(Kind.OUTPUT);
			default -> !parts.isEmpty();
		};
	}

	/** Capacities are absolute and already cover the live/overlap subsets reported
	 * by LivePart. Only a second physical version contributes another charge. */
	long bytes(Kind... kinds) {
		long total = 0;
		for (var part : parts) {
			for (var kind : kinds) {
				if (part.kind == kind) {
					total = Math.addExact(total, part.allocation.capacityBytes());
					break;
				}
			}
		}
		return total;
	}

	long immutableHeld() { return bytes(Kind.INPUT, Kind.PRODUCT, Kind.READER); }
	long mutableHeld() { return bytes(Kind.MUTABLE, Kind.SOURCE, Kind.REPAIR); }
	long sharedPages() { return bytes(Kind.SHARED); }
	long workerScratch() { return bytes(Kind.WORKER, Kind.PROJECTION, Kind.NORMAL, Kind.WIDE, Kind.CURSOR); }
	long oldNewOverlap() { return bytes(Kind.OLD_LAYOUT, Kind.OLD_FLOW, Kind.OLD_LEVELS, Kind.OLD_PANELS, Kind.OVERLAP); }
	long rollback() { return bytes(Kind.ROLLBACK); }

	PhaseFootprint footprint() {
		if (!covered()) return new PhaseFootprint(IslandPeak.UNKNOWN, 0, 0, 0, 0);
		long held = Math.addExact(Math.addExact(immutableHeld(), mutableHeld()), sharedPages());
		long pending = bytes(Kind.PENDING, Kind.OUTPUT, Kind.NEW_LAYOUT, Kind.NEW_FLOW, Kind.NEW_LEVELS);
		return new PhaseFootprint(fixed, held, pending, oldNewOverlap(), Math.addExact(workerScratch(), rollback()));
	}

	enum GuaranteeState { ON_DEMAND, GUARANTEED, REFUSED }

	record Receipt(Phase phase, long attemptId, Set<Phase> remainingWork, long immutableHeld, long mutableHeld,
			long sharedPages, long workerScratch, long oldNewOverlap, long rollback, long mandatoryExternal,
			long optionalExternal, long leaseRequired, long leaseGranted, long measuredAllocated, GuaranteeState guaranteeState) {}

	Receipt receipt(Set<Phase> remaining, HeapReservations.Reservation lease, long measuredAllocated,
			boolean refused) {
		long required = footprint().totalBytes();
		long granted = lease.bytes();
		boolean guaranteed = lease.guaranteedBytes() > 0;
		if (!remaining.contains(phase) || measuredAllocated < -1 || measuredAllocated > granted
				|| guaranteed && (refused || required < 0 || required > lease.guaranteedBytes() || !storageReady())) {
			throw new IllegalStateException("Phase is outside the granted plan");
		}
		return new Receipt(phase, key.attemptId(), Set.copyOf(remaining), immutableHeld(), mutableHeld(), sharedPages(),
			workerScratch(), oldNewOverlap(), rollback(), mandatoryExternal, optionalExternal, required,
			granted, measuredAllocated, guaranteed ? GuaranteeState.GUARANTEED
				: refused ? GuaranteeState.REFUSED : GuaranteeState.ON_DEMAND);
	}
}
