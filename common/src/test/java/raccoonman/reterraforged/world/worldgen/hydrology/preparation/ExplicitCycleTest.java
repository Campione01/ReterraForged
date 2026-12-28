package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import javax.management.Notification;
import javax.management.StandardMBean;
import javax.management.openmbean.CompositeData;
import javax.management.openmbean.CompositeDataSupport;
import javax.management.openmbean.CompositeType;
import javax.management.openmbean.OpenType;
import javax.management.openmbean.SimpleType;
import javax.management.openmbean.TabularData;

import com.sun.management.GarbageCollectionNotificationInfo;
import org.junit.jupiter.api.Test;

class ExplicitCycleTest {
	private static final long HEAP = 2L << 30;

	/** Microsoft OpenJDK 25.0.5.0.2. Expected used bytes (0 ignored, -1 legacy), arm, event fields and heap pool tuples. */
	@Test
	void recordedCompletionsAndPauses() throws Exception {
		try (var rows = recordings()) {
			for (String line : rows.lines().toList()) {
				var row = new Recorded(line);
				var count = new AtomicLong(row.id - 1);
				var signal = row.signal(count);
				signal.beforeRequest();
				row.deliver(signal);
				count.incrementAndGet();
				signal.afterRequest();
				assertEquals(row.expected != 0, signal.completed(), line);
				if (signal.completed()) assertEquals(row.expected < 0 ? 123L : HEAP - row.expected, signal.freeAfter(HEAP, () -> 123L), line);
			}
		}
	}

	@Test
	void neitherAnEarlierRequestNorALaterOneCanConfirmThisCall() throws Exception {
		var row = global();
		for (long start : new long[] {row.id, row.id - 2}) {
			var count = new AtomicLong(start);
			var signal = row.signal(count);
			signal.beforeRequest();
			count.incrementAndGet();
			signal.afterRequest();
			row.deliver(signal);
			assertFalse(signal.completed());
		}
	}

	@Test
	void concurrentGlobalWorkPrecedesTheAnnouncementWaitAndSuppliesItsOwnReading() throws Exception {
		var row = global();
		var count = new AtomicLong(row.id - 1);
		var signal = row.signal(count);
		var clock = new AtomicLong();
		long work = TimeUnit.SECONDS.toNanos(7);
		long delivery = work + TimeUnit.MILLISECONDS.toNanos(500);
		var collector = new AdmissionCollector(clock::get, () -> {
			clock.addAndGet(work);
			count.incrementAndGet();
		}, () -> signal, nanos -> {
			if (clock.addAndGet(nanos) >= delivery) row.deliver(signal);
		}, () -> { throw new AssertionError("unexpected histogram"); }, bytes -> { throw new AssertionError("unexpected allocation"); });
		var result = collector.collectForPlayer(() -> 123L, HEAP, HEAP, () -> MemoryWaiter.SERVER);
		assertTrue(result.collectionCompleted());
		assertEquals(HEAP - row.expected, result.available());
		assertEquals(delivery, clock.get());
		assertEquals(1, collector.collections());
	}

	private static BufferedReader recordings() {
		return new BufferedReader(new InputStreamReader(ExplicitCycleTest.class.getResourceAsStream("/hydrology/explicit-cycles.tsv"), StandardCharsets.UTF_8));
	}

	private static Recorded global() throws Exception {
		try (var rows = recordings()) { return new Recorded(rows.readLine()); }
	}

	public interface UsageViewMXBean {
		Map<String, MemoryUsage> getUsage();
	}

	/** Replay the notification's CompositeData with the recorded after-GC heap pools. No live JVM collection is needed. */
	private static final class Recorded {
		final long expected, id;
		final String bean, arm;
		final Map<String, MemoryUsage> pools = new HashMap<>();
		final Notification event;

		Recorded(String line) throws Exception {
			var parts = line.split("\t");
			this.expected = Long.parseLong(parts[0]);
			this.arm = parts[1];
			this.bean = parts[2];
			this.id = Long.parseLong(parts[5]);
			long start = Long.parseLong(parts[6]), end = Long.parseLong(parts[7]);
			for (int i = 8; i < parts.length; i++) {
				String[] pool = parts[i].split("=");
				long[] sizes = Arrays.stream(pool[1].split(",")).mapToLong(Long::parseLong).toArray();
				this.pools.put(pool[0], new MemoryUsage(sizes[0], sizes[1], sizes[2], sizes[3]));
			}
			UsageViewMXBean view = () -> this.pools;
			var usage = (TabularData) new StandardMBean(view, UsageViewMXBean.class, true).getAttribute("Usage");
			String[] keys = {"id", "startTime", "endTime", "duration", "memoryUsageBeforeGc", "memoryUsageAfterGc"};
			OpenType<?>[] types = {SimpleType.LONG, SimpleType.LONG, SimpleType.LONG, SimpleType.LONG, usage.getTabularType(), usage.getTabularType()};
			var info = new CompositeType("GcInfo", "GcInfo", keys, keys, types);
			CompositeData gc = new CompositeDataSupport(info, keys, new Object[] {this.id, start, end, end - start, usage, usage});
			String[] names = {"gcName", "gcAction", "gcCause", "gcInfo"};
			var type = new CompositeType("GC", "GC", names, names, new OpenType<?>[] {SimpleType.STRING, SimpleType.STRING, SimpleType.STRING, info});
			this.event = new Notification(GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION, this.bean, this.id);
			this.event.setUserData(new CompositeDataSupport(type, names, new Object[] {this.bean, parts[3], parts[4], gc}));
		}

		AdmissionCollector.ExplicitGc signal(AtomicLong count) {
			String name = this.arm.equals("zgc") ? "ZGC Major Cycles" : "Shenandoah Cycles";
			return new AdmissionCollector.ExplicitGc(this.arm.equals("g1") ? null : new ExplicitCycle(name, count::get, this.pools.keySet()));
		}

		void deliver(AdmissionCollector.ExplicitGc signal) { signal.handleNotification(this.event, this.bean); }
	}
}
