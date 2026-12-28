package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.HotSpotDiagnosticMXBean;
import org.jetbrains.annotations.Nullable;

/** HotSpot reports explicit global Shenandoah and major ZGC collections as cycles, separately from their pauses. */
final class ExplicitCycle {
	private final String name;
	private final LongSupplier count;
	private final Set<String> pools;
	private volatile long before = Long.MAX_VALUE;
	private volatile long after = Long.MAX_VALUE;
	private volatile @Nullable Report report;

	private record Report(long id, long usedBytes) {}

	ExplicitCycle(String name, LongSupplier count, Set<String> pools) {
		this.name = name;
		this.count = count;
		this.pools = pools;
	}

	static @Nullable ExplicitCycle forCollectors(List<GarbageCollectorMXBean> collectors) {
		for (var bean : collectors) {
			String name = bean.getName();
			if (!name.equals("Shenandoah Cycles") && !name.equals("ZGC Major Cycles")) continue;
			var vm = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
			if (vm == null || Boolean.parseBoolean(vm.getVMOption("DisableExplicitGC").getValue())) return null;
			var pools = ManagementFactory.getMemoryPoolMXBeans().stream().filter(pool -> pool.getType() == MemoryType.HEAP)
				.map(java.lang.management.MemoryPoolMXBean::getName).collect(Collectors.toUnmodifiableSet());
			return new ExplicitCycle(name, bean::getCollectionCount, pools);
		}
		return null;
	}

	// A notification can arrive on either side of the return. Only the request thread checks completion.
	void beforeRequest() { this.before = this.count.getAsLong(); }
	void afterRequest() { this.after = this.count.getAsLong(); }
	boolean cycleEnded() { return this.before >= 0 && this.after != Long.MAX_VALUE && this.after > this.before; }

	void accept(GarbageCollectionNotificationInfo info) {
		if (!this.name.equals(info.getGcName()) || !"end of GC cycle".equals(info.getGcAction())
				|| !"System.gc()".equals(info.getGcCause())) return;
		var gc = info.getGcInfo();
		if (gc.getId() <= this.before || gc.getId() > this.after) return;
		var usage = gc.getMemoryUsageAfterGc();
		long used = 0L;
		for (String pool : this.pools) {
			var memory = usage.get(pool);
			if (memory == null) return;
			used = Math.addExact(used, memory.getUsed());
		}
		if (used > 0L && this.report == null) this.report = new Report(gc.getId(), used);
	}

	boolean completed() {
		var seen = this.report;
		return cycleEnded() && seen != null && seen.id() <= this.after;
	}

	long freeAfter(long maxHeapBytes) {
		return Math.max(0L, maxHeapBytes - this.report.usedBytes());
	}
}
