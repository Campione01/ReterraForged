package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.Pipe;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import raccoonman.reterraforged.test.TestDeadlines;

@Timeout(value = 60 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class LocatorCloseLoggingTest {
	private static final String MESSAGE = "A REALISTIC landmass could not be asked for ahead of its use: ";
	private static final String LOOKUP_FAILED = "Geodesic lookup is unavailable: null";
	private static final List<LandmassPriority> PRIORITIES = List.of(LandmassPriority.START_AHEAD, LandmassPriority.ARRIVAL);

	@Test
	void closeCancellationIsDebugOnBothLocatorThreads() throws Exception {
		for (var priority : PRIORITIES) {
			assertCloseLog(priority, stopped -> new CancellationException("Landmass discovery cancelled"),
				Level.DEBUG, "Landmass discovery cancelled");
			assertCloseLog(priority, stopped -> new LandmassUnavailableException(LOOKUP_FAILED, stopped), Level.DEBUG, LOOKUP_FAILED);
		}
	}

	@Test
	void genuineIoFailureStillWarnsDuringCloseOnBothLocatorThreads() throws Exception {
		for (var priority : PRIORITIES) {
			// An ordinary I/O failure with the same message reaches an already-interrupted locator during close.
			assertCloseLog(priority, stopped -> new LandmassUnavailableException(LOOKUP_FAILED, new IOException()), Level.WARN, LOOKUP_FAILED);
		}
	}

	@Test
	void aPassingShortageOfMemoryIsNoWarningOnBothLocatorThreads() throws Exception {
		String shortage = "Geodesic discovery needs 107497472 heap bytes; 0 available";
		for (var priority : PRIORITIES) {
			assertCloseLog(priority, stopped -> LandmassUnavailableException.memory(shortage, 107_497_472L, null), Level.DEBUG, shortage);
		}
	}

	private record Report(Level level, String message, String thread) {}

	private static void assertCloseLog(LandmassPriority priority, Function<ClosedByInterruptException, RuntimeException> failure,
			Level level, String message) throws Exception {
		var logger = (Logger) LogManager.getLogger("ReTerraForged");
		var reports = new CopyOnWriteArrayList<Report>();
		var appender = new AbstractAppender("LocatorCloseLoggingCapture", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				String text = event.getMessage().getFormattedMessage();
				if (text.startsWith(MESSAGE)) reports.add(new Report(event.getLevel(), text, event.getThreadName()));
			}
		};
		appender.start();
		Level originalLevel = logger.getLevel();
		logger.addAppender(appender);
		logger.setLevel(Level.DEBUG);
		try {
			var pipe = Pipe.open();
			try (var input = pipe.source(); var output = pipe.sink()) {
				var entered = new CountDownLatch(1);
				var source = new LandmassSource() {
					@Override public boolean supportsCellDiscovery() { return true; }
					@Override public List<Plan> locate(int gridX, int gridZ) { throw new AssertionError("Expected cell discovery"); }
					@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("No solve is started"); }

					@Override
					public CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks) {
						entered.countDown();
						try {
							input.read(ByteBuffer.allocate(1));
							throw new AssertionError("The open pipe has no bytes to read");
						} catch (ClosedByInterruptException stopped) {
							throw failure.apply(stopped);
						} catch (IOException broken) {
							throw new UncheckedIOException(broken);
						}
					}
				};
				try (var overlay = new LazyFluvialOverlay(new CoarseLandBitmap((x, z) -> false), source, new LocalSeaRules(768, 512), 256, 1)) {
					overlay.request(0, 0, 0, 0, priority);
					assertTrue(TestDeadlines.await(entered, 10, TimeUnit.SECONDS), "The " + priority + " locator did not start");
				}
			}
		} finally {
			logger.removeAppender(appender);
			logger.setLevel(originalLevel);
			appender.stop();
		}
		assertEquals(1, reports.size(), priority + " " + reports);
		var report = reports.getFirst();
		assertEquals(level, report.level(), priority.toString());
		assertEquals(MESSAGE + message, report.message());
		String threadPrefix = priority == LandmassPriority.ARRIVAL ? "RTF-Fluvial-Locate-Arrival-" : "RTF-Fluvial-Locate-";
		assertTrue(report.thread().matches(threadPrefix + "[0-9]+"), report.thread());
	}
}
