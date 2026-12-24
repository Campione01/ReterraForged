package raccoonman.reterraforged.world.worldgen.structure.locate;

import java.util.concurrent.ConcurrentHashMap;

/** Runtime counters for the server-thread section that services map searches. */
public final class LocateTrace implements AutoCloseable {
	public static final boolean ENABLED = Boolean.getBoolean("reterraforged.asyncLocate.trace");
	private static final ConcurrentHashMap<Thread, LocateTrace> SECTIONS = new ConcurrentHashMap<>();

	private int managedBlocks;
	private int coldSyncReads;

	void enter() {
		SECTIONS.put(Thread.currentThread(), this);
	}

	static int currentManagedBlocks() {
		LocateTrace active = SECTIONS.get(Thread.currentThread());
		return active == null ? 0 : active.managedBlocks;
	}

	static int currentColdSyncReads() {
		LocateTrace active = SECTIONS.get(Thread.currentThread());
		return active == null ? 0 : active.coldSyncReads;
	}

	public static void managedBlock() {
		if (!ENABLED) return;
		LocateTrace trace = SECTIONS.get(Thread.currentThread());
		if (trace != null) trace.managedBlocks++;
	}

	public static boolean observing() {
		return ENABLED && SECTIONS.containsKey(Thread.currentThread());
	}

	public static void coldSyncRead() {
		LocateTrace trace = SECTIONS.get(Thread.currentThread());
		if (trace != null) trace.coldSyncReads++;
	}

	int managedBlocks() { return this.managedBlocks; }

	int coldSyncReads() { return this.coldSyncReads; }

	@Override
	public void close() {
		if (ENABLED) SECTIONS.remove(Thread.currentThread(), this);
	}
}
