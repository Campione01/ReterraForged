package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.JoinCarry;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.LeaseEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.PartEvent;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.WorkspacePlan.WorkKey;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SpillWorkspacePlan;

/** One island, one grant. New and replaced pages overlap until the caller retires the old page. */
final class IslandParts implements BlockCompositionAssembly.Lease, WorkspacePlan.JoinAdmission {
	@FunctionalInterface
	interface Charge {
		void update(String part, long capacity, long live);
	}

	private static final class Balance {
		long capacity, live;
	}

	private final Map<String, Balance> parts = new HashMap<>();
	private final Charge charge;
	private long total, allocated, peak;
	private @Nullable SpillWorkspacePlan join;
	private long sharedJoin;
	private long carryBytes;
	private @Nullable RawHeightPages heightPages;

	IslandParts(Charge charge) { this.charge = charge; }

	long bytes() { return this.total; }
	// Height pages are opened only out of surplus above the solve forecast.
	// They stay in bytes() for both lease checks until the last borrower leaves.
	long requiredBytes() { return this.total - bytes("height-pages"); }
	long live() { return this.allocated; }
	long peak() { return this.peak; }

	long bytes(String name) {
		if ("join-certify".equals(name)) return this.join == null ? this.carryBytes : joinExtra(this.join) - this.sharedJoin;
		var part = this.parts.get(name);
		return part == null ? 0 : part.capacity;
	}

	/** Trace can precede the plan. Proof and queue normally arrive later and
	 * may retire and reopen within it. Fund max(plan, grant) per name, never
	 * use an excess on one sublease as credit against a different one. */
	private long joinFloor(String name) {
		if (this.join == null) return 0;
		return switch (name) {
			case "spill-queue" -> this.join.queue();
			case "seam-proof" -> this.join.proof();
			case "seam-trace" -> this.join.trace();
			default -> 0;
		};
	}

	private long joinExtra(SpillWorkspacePlan plan) {
		return plan.footprint().totalBytes() - Math.min(plan.queue(), bytes("spill-queue"))
			- Math.min(plan.proof(), bytes("seam-proof")) - Math.min(plan.trace(), bytes("seam-trace"));
	}

	@Override public void spillWorkspace(SpillWorkspacePlan plan) {
		spillWorkspace(plan, 0);
	}

	/** Existing provider capacity covers only the scratch which runs between
	 * placement passes. Keep the gross plan for named grants and handoff. */
	void spillWorkspace(SpillWorkspacePlan plan, long sharedWorkers) {
		spillWorkspace(plan, sharedWorkers, 0);
	}

	/** The next plan of a join that is still open covers this one and takes its place. */
	long spillWorkspace(SpillWorkspacePlan plan, long sharedWorkers, long retired) {
		if (this.carryBytes != 0) throw new IllegalStateException("Previous join still active");
		if (this.join != null && plan.footprint().totalBytes() < this.join.footprint().totalBytes()) {
			throw new IllegalStateException("An open join keeps what it has asked for");
		}
		if (sharedWorkers < 0 || sharedWorkers > plan.workers() || retired < 0) throw new IllegalArgumentException("Invalid shared join scratch");
		long shared = sharedWorkers + FullModeWorkspace.sharedJoinStorage(plan, sharedWorkers, retired);
		long extra = joinExtra(plan) - shared;
		if (extra < 0) throw new IllegalArgumentException("Unknown join capacity");
		replaceJoin(this.join == null ? 0 : joinExtra(this.join) - this.sharedJoin, extra);
		this.join = plan;
		this.sharedJoin = shared;
		return shared - sharedWorkers;
	}

	@Override public void spillRetained(JoinCarry carry) {
		long prior = this.join == null ? this.carryBytes : joinExtra(this.join);
		long retained = carry.bytes();
		if (retained > prior) throw new IllegalStateException("Unfunded join carry");
		// Shore may use the entire tile grant again. Any survivor now needs
		// its own capacity, even when that grows the net reservation.
		replaceJoin(prior - this.sharedJoin, retained);
		this.sharedJoin = 0;
		this.join = null;
		this.carryBytes = retained;
	}

	private void replaceJoin(long prior, long next) {
		charge("join-certify", Math.addExact(this.total - prior, next), this.allocated);
	}

	/** The height pages can end inside the charge, to make room for it. */
	private void charge(String name, long capacity, long live) {
		long before = this.total;
		this.charge.update(name, capacity, live);
		this.total = capacity - (before - this.total);
		this.peak = Math.max(this.peak, this.total);
	}

	@Override public void reserveRequired(String name, long bytes) {
		if (bytes == 0) return;
		var part = this.parts.computeIfAbsent(name, ignored -> new Balance());
		change(name, part, Math.addExact(part.capacity, bytes), part.live);
	}

	@Override public void allocated(String name, long bytes) {
		if (bytes == 0) return;
		var part = this.parts.get(name);
		change(name, part, part.capacity, Math.addExact(part.live, bytes));
	}

	@Override public void retire(String name, long bytes) {
		if (bytes == 0) return;
		var part = this.parts.get(name);
		change(name, part, Math.subtractExact(part.capacity, bytes), Math.subtractExact(part.live, bytes));
	}

	/** An observer supplies an absolute working set, including resize overlap. */
	void window(String name, long bytes) {
		var part = this.parts.computeIfAbsent(name, ignored -> new Balance());
		change(name, part, bytes, 0);
	}

	private void change(String name, Balance part, long capacity, long live) {
		if (live < 0 || capacity < live) throw new IllegalStateException("Unfunded workspace " + name);
		if (capacity == part.capacity && live == part.live) return;
		long floor = joinFloor(name);
		long next = Math.addExact(this.total - Math.max(floor, part.capacity), Math.max(floor, capacity));
		long held = Math.addExact(this.allocated - part.live, live);
		if (next != this.total || held != this.allocated) charge(name, next, held);
		this.allocated = held;
		part.capacity = capacity;
		part.live = live;
	}

	@Override public void transfer(String from, String to, long bytes) {
		if (bytes == 0) return;
		var old = this.parts.get(from);
		if (bytes < 0 || old == null || bytes > old.live) throw new IllegalStateException("Missing live part " + from);
		var next = this.parts.computeIfAbsent(to, ignored -> new Balance());
		old.capacity -= bytes;
		old.live -= bytes;
		next.capacity += bytes;
		next.live += bytes;
	}

	/** Coordinator only. The pool survives handoffs. Its reported live bytes are
	 * estimates, so never credit them as settled heap against another admission. */
	@Nullable RawHeightPages openHeightPages(WorkKey key, long generation, long optionalHeap, long optionalDisk,
			@Nullable TerrainScratch scratch, boolean measured, @Nullable Consumer<PartEvent> observer) {
		var capacity = FullModeWorkspace.heightPages(optionalHeap, scratch == null ? 0 : optionalDisk, measured);
		if (capacity == null) return null;
		String name = "height-pages";
		if (bytes(name) != 0) throw new IllegalStateException("Height pool still in use");
		long grant = capacity.heapBytes(measured);
		try {
			window(name, grant);
		} catch (LandmassPreparation.HeapRefusal | HeapReservations.Shortage unavailable) {
			return null;
		}
		try {
			return this.heightPages = new RawHeightPages(key, generation, capacity, scratch, measured, event -> {
				// RawHeightPages.release already checked the generation, pins and drain barrier.
				if (event.event() == LeaseEvent.RELEASE) {
					this.heightPages = null;
					window(name, 0);
				}
				if (observer != null) observer.accept(event);
			});
		} catch (RuntimeException | Error failure) {
			window(name, 0);
			throw failure;
		}
	}

	/** Coordinator only: the pool gives its memory back, see {@link RawHeightPages#giveUp}. Returns the bytes that other parts can have now. */
	long endHeightPages() {
		if (this.heightPages == null) return 0L;
		long before = this.total;
		window("height-pages", this.heightPages.giveUp());
		return before - this.total;
	}

	void clear() {
		if (this.join != null || this.carryBytes != 0) throw new IllegalStateException("Release join after its last reader");
		if (bytes("height-pages") != 0) throw new IllegalStateException("Release the height pool after its last reader");
		this.parts.clear();
		this.total = this.allocated = 0;
	}
}
