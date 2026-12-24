package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryType;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

import com.sun.management.GarbageCollectorMXBean;
import com.sun.management.HotSpotDiagnosticMXBean;
import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;

/**
 * What is known about the free heap of the game while no landmass is computed. What a round of collections for a waiting player leaves
 * free is evidence, which {@link MemoryVerdict} weighs. What the game's own collections leave free is a hint only: G1 still counts the
 * garbage as used that a marking has just found, so the figure can be far too low. It may hurry a wait and never decides anything.
 */
final class HeapCeiling {
	/** A hint is used for this long. */
	static final long VALID_NANOS = TimeUnit.SECONDS.toNanos(60);
	/** What a round has shown is kept for this long, to be compared with the next. */
	private static final long KEPT_NANOS = TimeUnit.MINUTES.toNanos(3);
	/**
	 * G1 reports two pauses for each marking of the whole heap, and it sweeps what one marking found before the next begins. Five pauses
	 * therefore hold one whole marking that began after the last workspace was gone, and its sweep.
	 */
	static final int MARKING_PAUSES = 5;
	/** G1 leaves regions that are nearly full of live data unswept: this share of the maximum heap may still be garbage. */
	private static final int UNSWEPT_DIVISOR = 10;

	/** What the JVM reports about its heap and its collections. Every method keeps the same order of collectors. */
	interface Collections {
		/** For an account whose heap is not the JVM's own: the game's collections say nothing about it. */
		Collections NONE = new Collections() {
			@Override public long[] completed() { return new long[0]; }
			@Override public boolean whole(int collector) { return false; }
			@Override public boolean freesNewObjects(int collector) { return false; }
			@Override public @Nullable Left last(int collector) { return null; }
		};

		/** How many collections each collector has completed. */
		long[] completed();
		/** Whether this collector looks at the whole heap, not only at new objects. */
		boolean whole(int collector);
		/** Whether its runs free new objects. After one that only marks, everything allocated since the last such run still counts as used. */
		boolean freesNewObjects(int collector);
		/** What this collector's last run has left; null before the first one and when it does not say. */
		@Nullable Left last(int collector);
		/** Size of the regions of this heap in bytes, see {@link HeapRegions}; 0 when it has none that a large array fills alone. */
		default long regionBytes() { return 0L; }
	}

	/**
	 * What a collection has left.
	 *
	 * @param run its number among the runs of its collector, from 1
	 * @param endMillis when it ended, on the clock of the JVM
	 * @param usedBytes the heap in use right after it
	 */
	record Left(long run, long endMillis, long usedBytes) {}

	private record Reading(long freeBytes, long atNanos, boolean completed) {}

	private final LongSupplier clock, freeHeap;
	private final long maxHeap;
	private final Collections collections;
	/** The counts when the last computation left the heap; null while there is one. */
	private long @Nullable [] quietSince;
	/** After each round, the oldest first. */
	private final ArrayDeque<Reading> rounds = new ArrayDeque<>();
	private @Nullable Reading natural;

	/** @param nanoClock the clock of the {@link AdmissionCollector} that makes the rounds */
	HeapCeiling(LongSupplier nanoClock, long maxHeapBytes, LongSupplier freeHeap, Collections collections) {
		this.clock = Objects.requireNonNull(nanoClock);
		this.maxHeap = maxHeapBytes;
		this.freeHeap = Objects.requireNonNull(freeHeap);
		this.collections = Objects.requireNonNull(collections);
		this.quietSince = collections.completed();
	}

	/** A computation uses the heap again. What the quiet time has shown until now stays known. */
	synchronized void busy() {
		noteNatural();
		this.quietSince = null;
	}

	/** The last computation has left the heap. */
	synchronized void quiet() { this.quietSince = this.collections.completed(); }

	/** Another world opens, or the last one has closed: its data says nothing about the next. */
	synchronized void forget() {
		this.rounds.clear();
		this.natural = null;
		if (this.quietSince != null) this.quiet();
	}

	/**
	 * A round has ended while nobody computed. A completed collection replaces what the game's own have shown. An unfinished round that
	 * has found what it sought ended there, so it says nothing about a larger need and is not kept.
	 *
	 * @param soughtBytes the free heap it was made for
	 */
	synchronized void shown(AdmissionCollector.Reading round, long soughtBytes) {
		boolean completed = round.collectionCompleted();
		this.rounds.removeIf(earlier -> round.endNanos() - earlier.atNanos > KEPT_NANOS);
		if (completed || round.available() < soughtBytes) this.rounds.add(new Reading(round.available(), round.endNanos(), completed));
		if (completed) {
			this.natural = null;
			if (this.quietSince != null) this.quiet();
		}
	}

	/** The rounds as they look to a step that needs {@code neededBytes} of free heap. */
	synchronized List<MemoryVerdict.Round> rounds(long neededBytes) {
		if (this.rounds.isEmpty()) return List.of();
		// What is free now can be had for certain, whatever an earlier round showed.
		long free = this.freeHeap.getAsLong();
		return this.rounds.stream().map(round -> new MemoryVerdict.Round(neededBytes - Math.max(round.freeBytes, free), round.atNanos, round.completed)).toList();
	}

	/** A hint: probably no more than this can be free, in bytes; {@link Long#MAX_VALUE} while nothing suggests a limit. */
	synchronized long likelyFreeBytes() {
		noteNatural();
		if (this.natural == null && this.rounds.isEmpty()) return Long.MAX_VALUE;
		long now = this.clock.getAsLong();
		long likely = Math.min(valid(this.rounds.peekLast(), now), valid(this.natural, now));
		return likely == Long.MAX_VALUE ? likely : Math.max(likely, this.freeHeap.getAsLong());
	}

	private void noteNatural() {
		long shown = this.quietSince == null ? Long.MAX_VALUE : this.shownByNaturalCollections();
		if (shown != Long.MAX_VALUE) this.natural = new Reading(shown, this.clock.getAsLong(), false);
	}

	private static long valid(@Nullable Reading reading, long now) {
		return reading == null || now - reading.atNanos > VALID_NANOS ? Long.MAX_VALUE : reading.freeBytes;
	}

	private long shownByNaturalCollections() {
		long[] now = this.collections.completed();
		long marked = 0L, used = Long.MAX_VALUE;
		for (int i = 0; i < now.length; i++) {
			long runs = now[i] - this.quietSince[i];
			if (runs <= 0L) continue;
			if (this.collections.whole(i)) marked = Math.max(marked, runs);
			var left = this.collections.last(i);
			if (left != null) used = Math.min(used, left.usedBytes());
		}
		return marked < MARKING_PAUSES || used == Long.MAX_VALUE ? Long.MAX_VALUE
			: this.maxHeap - used + this.maxHeap / UNSWEPT_DIVISOR;
	}

	/** The collectors of this JVM. One that cannot be read reports no collections, so it never gives a hint. */
	static final class Jvm implements Collections {
		private final List<GarbageCollectorMXBean> collectors = new ArrayList<>();
		private final Set<String> heapPools;

		Jvm() {
			for (var collector : ManagementFactory.getGarbageCollectorMXBeans()) {
				if (collector instanceof GarbageCollectorMXBean readable) this.collectors.add(readable);
			}
			this.heapPools = ManagementFactory.getMemoryPoolMXBeans().stream().filter(pool -> pool.getType() == MemoryType.HEAP)
				.map(java.lang.management.MemoryPoolMXBean::getName).collect(Collectors.toUnmodifiableSet());
		}

		@Override public long[] completed() {
			long[] runs = new long[this.collectors.size()];
			for (int i = 0; i < runs.length; i++) runs[i] = Math.max(0L, this.collectors.get(i).getCollectionCount());
			return runs;
		}

		@Override public boolean whole(int collector) { return whole(this.collectors.get(collector).getName()); }

		static boolean whole(String collector) {
			String name = collector.toLowerCase(Locale.ROOT);
			return !(name.contains("young") || name.contains("minor") || name.contains("scavenge") || name.equals("copy")
				|| name.equals("parnew"));
		}

		@Override public boolean freesNewObjects(int collector) { return freesNewObjects(this.collectors.get(collector).getName()); }

		/** The two pauses of a marking of G1 have a collector of their own. */
		static boolean freesNewObjects(String collector) { return !collector.equals("G1 Concurrent GC"); }

		@Override public @Nullable Left last(int collector) {
			var last = this.collectors.get(collector).getLastGcInfo();
			if (last == null) return null;
			long used = 0L;
			for (var pool : last.getMemoryUsageAfterGc().entrySet()) {
				if (this.heapPools.contains(pool.getKey())) used += pool.getValue().getUsed();
			}
			// The pauses of ZGC and Shenandoah do not say what is in use.
			return used == 0L ? null : new Left(last.getId(), last.getEndTime(), used);
		}

		@Override public long regionBytes() {
			var vm = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
			if (vm == null) return 0L;
			try {
				return Boolean.parseBoolean(vm.getVMOption("UseG1GC").getValue()) ? Long.parseLong(vm.getVMOption("G1HeapRegionSize").getValue()) : 0L;
			} catch (IllegalArgumentException unknownOption) {
				// A JVM without this collector.
				return 0L;
			}
		}
	}
}
