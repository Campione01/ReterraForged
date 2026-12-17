package raccoonman.reterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.levelgen.RandomState;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import sun.misc.Unsafe;

class StrataModeReporterTest {
	private static final String PREFIX = "RTF strata exclusions: mode=";
	private static final String SERVER_THREAD = "Server thread";

	@Test
	void firstSurfaceReportsEachDimensionOnceOnItsServerThread() throws Exception {
		TestContexts.bootstrapMinecraft();
		var owner = Thread.currentThread();
		String previousThreadName = owner.getName();
		var logger = (Logger) RTFCommon.LOGGER;
		var previousLevel = logger.getLevel();
		var messages = new ConcurrentLinkedQueue<Report>();
		var capture = new AbstractAppender("StrataModeReporterTest", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				String message = event.getMessage().getFormattedMessage();
				if (message.startsWith(PREFIX)) {
					messages.add(new Report(event.getLevel(), event.getThreadName(), message.substring(PREFIX.length())));
				}
			}
		};
		capture.start();
		logger.addAppender(capture);
		try {
			owner.setName(SERVER_THREAD);
			logger.setLevel(org.apache.logging.log4j.Level.INFO);
			var server = server(owner);
			var overworld = allocate(RandomState.class);
			var nether = allocate(RandomState.class);
			var end = allocate(RandomState.class);
			var vanilla = new BiomeManager((x, y, z) -> null, 0L);
			var exact = new BiomeManager((x, y, z) -> null, 0L) {};
			StrataModeReporter.arm(overworld, Level.OVERWORLD, true, server);
			StrataModeReporter.arm(nether, Level.NETHER, true, server);
			StrataModeReporter.arm(end, Level.END, false, server);
			assertTrue(messages.isEmpty());
			assertEquals(0, server.getPendingTasksCount());

			try (var worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().name("Strata worldgen test").factory())) {
				var surface = worker.submit(() -> {
					StrataModeReporter.observe(nether, exact);
					StrataModeReporter.observe(overworld, vanilla);
					StrataModeReporter.observe(end, vanilla);
					StrataModeReporter.observe(nether, vanilla);
					StrataModeReporter.observe(overworld, exact);
					StrataModeReporter.observe(end, exact);
				});
				TestDeadlines.get(surface, 10, TimeUnit.SECONDS);
			}
			assertTrue(messages.isEmpty(), "Worldgen must enqueue reports without logging them");
			assertEquals(3, server.getPendingTasksCount());
			for (int i = 0; i < 3; i++) {
				assertTrue(server.pollTask());
			}
			assertEquals(0, server.getPendingTasksCount());
			assertEquals(List.of(report("exact dimension=minecraft:the_nether"),
				report("chunk_filter dimension=minecraft:overworld"), report("inactive dimension=minecraft:the_end")), List.copyOf(messages));
		} finally {
			logger.setLevel(previousLevel);
			logger.removeAppender(capture);
			capture.stop();
			owner.setName(previousThreadName);
		}
	}

	private static Report report(String message) {
		return new Report(org.apache.logging.log4j.Level.INFO, SERVER_THREAD, message);
	}

	private record Report(org.apache.logging.log4j.Level level, String thread, String message) {}

	private static MinecraftServer server(Thread owner) throws Exception {
		// Use the real queue without starting a server or constructing its worlds.
		var server = allocate(DedicatedServer.class);
		setField(BlockableEventLoop.class, server, "pendingRunnables", new ConcurrentLinkedQueue<TickTask>());
		setField(MinecraftServer.class, server, "serverThread", owner);
		setField(MinecraftServer.class, server, "nextTickTimeNanos", Long.MAX_VALUE);
		setField(MinecraftServer.class, server, "delayedTasksMaxNextTickTimeNanos", Long.MAX_VALUE);
		setField(MinecraftServer.class, server, "profiler", InactiveProfiler.INSTANCE);
		// The stop flag is where execute could otherwise run inline.
		setField(MinecraftServer.class, server, "stopped", true);
		return server;
	}

	private static void setField(Class<?> owner, Object instance, String name, Object value) throws Exception {
		var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		field.set(instance, value);
	}

	private static <T> T allocate(Class<T> type) throws Exception {
		var access = Unsafe.class.getDeclaredField("theUnsafe");
		access.setAccessible(true);
		return type.cast(((Unsafe) access.get(null)).allocateInstance(type));
	}
}
