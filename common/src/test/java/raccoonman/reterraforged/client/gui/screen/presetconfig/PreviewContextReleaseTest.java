package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.concurrent.cache.Cache;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.rivermap.RiverCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

/** The preview's generator contexts are released with their request, whether it finishes, is superseded or the preview closes. */
class PreviewContextReleaseTest {
	private static final int BATCH_COUNT = 2;

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void aFinishedRequestReleasesItsContext() throws Exception {
		PreviewSession session = new PreviewSession();
		List<Runnable> queue = new ArrayList<>();
		long generation = session.begin();
		GeneratorContext context = context(session.executor(generation, queue::add));
		ScheduledFuture<?> poll = riverPollOf(context);
		CompletableFuture<Tile> tile = session.track(generation, context.generator.generateZoomed(0, 0, 4, false), () -> GeneratorContext.closeQuietly(context));

		assertEquals(BATCH_COUNT * BATCH_COUNT, queue.size(), "every batch of the tile goes through the request's executor");
		assertFalse(poll.isCancelled(), "a running request keeps its context");
		runAll(queue);
		assertTrue(tile.isDone() && !tile.isCompletedExceptionally(), "the tile is delivered");
		assertTrue(poll.isCancelled(), "the context is released once the tile is there");
		session.close();
	}

	@Test
	void aSupersededRequestStopsAndReleasesItsContext() throws Exception {
		PreviewSession session = new PreviewSession();
		List<Runnable> queue = new ArrayList<>();
		long generation = session.begin();
		GeneratorContext context = context(session.executor(generation, queue::add));
		ScheduledFuture<?> poll = riverPollOf(context);
		CompletableFuture<Tile> tile = session.track(generation, context.generator.generateZoomed(0, 0, 4, false), () -> GeneratorContext.closeQuietly(context));
		queue.remove(0).run();

		session.begin();
		assertTrue(tile.isCancelled(), "the older tile is no longer wanted");
		assertTrue(poll.isCancelled(), "its context is released at once");
		runAll(queue);
		assertTrue(tile.isCancelled());
		session.close();
	}

	@Test
	void workOnTheTileStillHasTheContext() throws Exception {
		PreviewSession session = new PreviewSession();
		List<Runnable> queue = new ArrayList<>();
		long generation = session.begin();
		GeneratorContext context = context(session.executor(generation, queue::add));
		ScheduledFuture<?> poll = riverPollOf(context);
		CompletableFuture<Tile> tile = context.generator.generateZoomed(0, 0, 4, false);
		CompletableFuture<Boolean> openDuringWork = session.then(generation, tile, queue::add, made -> !poll.isCancelled());
		session.track(generation, openDuringWork, () -> GeneratorContext.closeQuietly(context));

		runAll(queue);
		assertTrue(tile.isDone() && !tile.isCompletedExceptionally(), "the tile is delivered");
		assertTrue(openDuringWork.join(), "the context is open while the work runs");
		assertTrue(poll.isCancelled(), "and released after it");
		session.close();
	}

	@Test
	void aSupersededRequestStopsTheTileThatWorkWaitsFor() throws Exception {
		PreviewSession session = new PreviewSession();
		List<Runnable> queue = new ArrayList<>();
		long generation = session.begin();
		GeneratorContext context = context(session.executor(generation, queue::add));
		ScheduledFuture<?> poll = riverPollOf(context);
		CompletableFuture<Tile> tile = context.generator.generateZoomed(0, 0, 4, false);
		CompletableFuture<Tile> work = session.then(generation, tile, queue::add, made -> made);
		session.track(generation, work, () -> GeneratorContext.closeQuietly(context));

		session.begin();
		assertTrue(work.isCancelled());
		assertTrue(tile.isCancelled(), "the older tile is no longer wanted");
		assertTrue(poll.isCancelled(), "its context is released at once");
		runAll(queue);
		session.close();
	}

	@Test
	void whatAFrameSharesWithOthersOutlivesIt() {
		PreviewSession session = new PreviewSession();
		CompletableFuture<String> tile = new CompletableFuture<>(), shared = new CompletableFuture<>();
		long generation = session.begin();
		CompletableFuture<String> work = session.track(generation, session.then(generation, tile, shared, Runnable::run, String::concat));
		session.begin();
		assertTrue(work.isCancelled() && tile.isCancelled(), "the older frame is no longer wanted");
		assertFalse(shared.isDone(), "the next one waits for it as well");

		CompletableFuture<String> next = new CompletableFuture<>();
		long newer = session.begin();
		CompletableFuture<String> made = session.track(newer, session.then(newer, next, shared, Runnable::run, String::concat));
		next.complete("tile");
		assertFalse(made.isDone());
		shared.complete(" and biomes");
		assertEquals("tile and biomes", made.join());
		session.close();
	}

	@Test
	void closingThePreviewReleasesItsContext() throws Exception {
		PreviewSession session = new PreviewSession();
		List<Runnable> queue = new ArrayList<>();
		long generation = session.begin();
		GeneratorContext context = context(session.executor(generation, queue::add));
		ScheduledFuture<?> poll = riverPollOf(context);
		session.track(generation, context.generator.generateZoomed(0, 0, 4, false), () -> GeneratorContext.closeQuietly(context));

		session.close();
		assertTrue(poll.isCancelled(), "a closed preview leaves no context behind");
		runAll(queue);
	}

	@Test
	void aPreviewKnowsTheWholeSeed() {
		Preset preset = TestContexts.preset();
		long seed = 42L | 7L << 40;
		GeneratorContext context = PreviewTerrain.makeContext(preset, TestContexts.noise(preset), seed, 1, Runnable::run, null);
		assertEquals(seed, context.worldSeed());
		GeneratorContext.closeQuietly(context);
	}

	@Test
	void thePreviewDoesNotReachTheGlobalCacheClear() throws Exception {
		for (String name : List.of("PreviewTerrain", "PreviewTerrain$Request", "PreviewCanvas", "IsometricPreview", "PreviewSession")) {
			String path = "/raccoonman/reterraforged/client/gui/screen/presetconfig/" + name + ".class";
			try (InputStream stream = PreviewContextReleaseTest.class.getResourceAsStream(path)) {
				assertNotNull(stream, path);
				String bytes = new String(stream.readAllBytes(), StandardCharsets.ISO_8859_1);
				assertFalse(bytes.contains("raccoonman/reterraforged/concurrent/cache/CacheManager"), name + " refers to CacheManager");
			}
		}
	}

	private static GeneratorContext context(java.util.concurrent.Executor executor) {
		Preset preset = TestContexts.preset();
		return PreviewTerrain.makeContext(preset, TestContexts.noise(preset), 42, BATCH_COUNT, executor, null);
	}

	private static void runAll(List<Runnable> queue) {
		while (!queue.isEmpty()) {
			queue.remove(0).run();
		}
	}

	private static ScheduledFuture<?> riverPollOf(GeneratorContext context) throws Exception {
		Object continent = context.generator.getHeightmap().continent();
		for (Class<?> type = continent.getClass(); type != null; type = type.getSuperclass()) {
			for (Field field : type.getDeclaredFields()) {
				if (RiverCache.class.isAssignableFrom(field.getType())) {
					field.setAccessible(true);
					Field cache = RiverCache.class.getDeclaredField("cache");
					cache.setAccessible(true);
					Field poll = Cache.class.getDeclaredField("poll");
					poll.setAccessible(true);
					return (ScheduledFuture<?>) poll.get(cache.get(field.get(continent)));
				}
			}
		}
		throw new AssertionError("no river cache in " + continent.getClass());
	}
}
