package raccoonman.reterraforged.world.worldgen.util;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.util.WorldGenTracker.Stage;

class WorldGenTrackerTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void serverWithoutAnRtfContextStaysSilent() {
		var registries = VanillaRegistries.createLookup();
		var settings = registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD);
		var vanilla = RandomState.create(settings.value(), registries.lookupOrThrow(Registries.NOISE), 42);
		assertNull(WorldGenTracker.of(vanilla));
		var tracker = new WorldGenTracker();
		tracker.serverReady();
		tracker.playerJoined();
		assertFalse(tracker.enabled());
		assertNull(tracker.finish());
	}

	@ParameterizedTest
	@ValueSource(ints = {1, 8})
	void concurrentFillsAndASecondStop(int workers) throws Exception {
		var tracker = new WorldGenTracker();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 1, 1, 1, null);
		try (var executor = Executors.newFixedThreadPool(workers)) {
			tracker.bind(context);
			assertSame(tracker, context.generationTracker);
			tracker.preparedSpawn(2_500_000);
			tracker.serverReady();
			tracker.playerJoined();
			var together = new CyclicBarrier(workers);
			var tasks = new ArrayList<Future<Long>>();
			for (int worker = 0; worker < workers; worker++) {
				tasks.add(executor.submit(() -> {
					long structures = tracker.begin();
					tracker.end(Stage.STRUCTURES, structures, null);
					long fill = tracker.begin();
					together.await();
					tracker.end(Stage.NOISE, fill, null);
					long surface = tracker.begin();
					tracker.end(Stage.SURFACE, surface, null);
					return fill;
				}));
			}
			for (var task : tasks) {
				long fill = task.get();
				WorldGenTracker.Chunk sample = () -> fill;
				tracker.end(Stage.FEATURES, tracker.begin(), sample);
			}
		} finally {
			context.close();
		}
		String report = tracker.finish();
		assertNotNull(report);
		assertEquals(Integer.toString(workers), value(report, "Successful noise fills"));
		assertEquals(Integer.toString(workers), value(report, "Peak concurrent workers"));
		assertEquals("0", value(report, "Failed stages"));
		assertEquals("0", value(report, "Unfinished stages"));
		assertEquals("2.500", value(report, "Spawn preparation (ms)"));
		assertNotEquals("n/a", value(report, "Server start to ready (ms)"));
		assertFalse(value(report, "First post-join chunk (ms)").startsWith("n/a"));
		assertTrue(report.contains("elapsed per worker, not CPU time"));
		assertNull(tracker.finish());
	}

	private static String value(String report, String label) {
		return report.lines().filter(line -> line.startsWith(label)).findFirst().orElseThrow().substring(label.length()).trim();
	}
}
