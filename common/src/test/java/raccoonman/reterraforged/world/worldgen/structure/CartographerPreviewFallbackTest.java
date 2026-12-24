package raccoonman.reterraforged.world.worldgen.structure;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.structure.StructureProbeRoutingTest.allocate;
import static raccoonman.reterraforged.world.worldgen.structure.StructureProbeRoutingTest.get;
import static raccoonman.reterraforged.world.worldgen.structure.StructureProbeRoutingTest.set;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview.PaintProgress;

class CartographerPreviewFallbackTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void disabledServiceResumesDeliveredMapAcrossColdSlicesAndRepeatedAccess() throws Exception {
		var level = level();
		var work = new CartographyWork();
		var map = MapItemSavedData.createFresh(0, 0, CartographerMap.SCALE, true, true, Level.OVERWORLD);
		map.setColor(6, 2, (byte) 77);
		var cursor = new Cursor(259);
		work.resumePreview(map, cursor, false, false);
		assertTrue(work.hasFallbacks());
		assertEquals(259, cursor.pixel);
		work.tickFallbacks(level);
		assertTrue(work.hasFallbacks());
		for (int i = 0; i < 100 && work.hasFallbacks(); i++) {
			work.resumePreview(map, cursor, false, false);
			work.tickFallbacks(level);
			assertFalse(HydrologySearch.active());
		}
		assertFalse(work.hasFallbacks());
		assertEquals(PaintProgress.COMPLETE, cursor.pixel);
		assertEquals(0, map.colors[258]);
		assertNotEquals(0, map.colors[260]);
		assertEquals(77, map.colors[262]);
	}

	@Test
	void fallbackDefersColdRequestsAndStopsInsideTheBiomeLookupAtTheTickDeadline() throws Exception {
		var level = level();
		var serverThread = Thread.currentThread();
		set(MinecraftServer.class, level.getServer(), "serverThread", serverThread);
		var map = MapItemSavedData.createFresh(0, 0, CartographerMap.SCALE, true, true, Level.OVERWORLD);
		var preview = new MapBiomePreview(new MapBiomePreview.Area(map.centerX, map.centerZ, map.scale));
		var clock = new AtomicLong(4_999_999L);
		var release = new CountDownLatch(1);
		var finished = new CompletableFuture<Thread>();
		var biomes = level.getBiomeManager().withDifferentSource((x, y, z) -> {
			assertTrue(level.getServer().isSameThread());
			assertTrue(HydrologySearch.active(level));
			HydrologySearch.checkTime();
			HydrologySearch.submitColdRequest(() -> {
				try {
					if (Thread.currentThread() != serverThread && !TestDeadlines.await(release, 5, TimeUnit.SECONDS)) {
						finished.completeExceptionally(new AssertionError("Sampling waited for cold admission"));
						return;
					}
					finished.complete(Thread.currentThread());
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
					finished.completeExceptionally(interrupted);
				}
			});
			assertFalse(finished.isDone(), "Cold admission ran on the server thread");
			clock.incrementAndGet();
			HydrologySearch.checkTime();
			return fail("The nested lookup outlived the remaining tick budget");
		});
		set(Level.class, level, "biomeManager", biomes);
		try {
			assertEquals(259, preview.paintFallback(level, map, 259, clock::get, 5_000_000L));
			assertEquals(5_000_000L, clock.get());
			assertFalse(HydrologySearch.active());
			assertFalse(finished.isDone());
		} finally {
			release.countDown();
		}
		assertNotSame(serverThread, TestDeadlines.get(finished, 5, TimeUnit.SECONDS));
	}

	@Test
	void ledgerKeepsItsFallbackAndEnabledServiceKeepsTheWorkerQueue() throws Exception {
		var work = new CartographyWork();
		var map = MapItemSavedData.createFresh(0, 0, CartographerMap.SCALE, true, true, Level.OVERWORLD);
		var cursor = new Cursor(259);
		var paints = (Map<?, ?>) get(CartographyWork.class, work, "previewPaints");
		work.resumePreview(map, cursor, false, true);
		assertFalse(work.hasFallbacks());
		assertTrue(paints.isEmpty());
		work.resumePreview(map, cursor, true, false);
		assertFalse(work.hasFallbacks());
		assertTrue(paints.containsKey(map));
		assertEquals(259, cursor.pixel);
	}

	private static final class Cursor implements PaintProgress {
		int pixel;
		Cursor(int pixel) { this.pixel = pixel; }
		@Override public int reterraforged$previewPixel() { return this.pixel; }
		@Override public void reterraforged$setPreviewPixel(int pixel) { this.pixel = pixel; }
	}

	private static ServerLevel level() throws Exception {
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		var ocean = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.OCEAN);
		var water = registry.register(Biomes.OCEAN, ocean.value(), RegistrationInfo.BUILT_IN);
		registry.freeze();
		registry.bindTags(Map.of(BiomeTags.WATER_ON_MAP_OUTLINES, List.of(water)));
		var samples = new AtomicInteger();
		var biomes = new BiomeManager((x, y, z) -> {
			if (samples.incrementAndGet() % 4096 == 0) HydrologySearch.skip();
			return water;
		}, 42);
		var level = allocate(ServerLevel.class);
		var cache = allocate(ServerChunkCache.class);
		var chunks = allocate(ChunkMap.class);
		var generator = allocate(NoiseBasedChunkGenerator.class);
		set(ChunkMap.class, chunks, "worldGenContext", new WorldGenContext(level, generator, null, null, null));
		set(ServerChunkCache.class, cache, "chunkMap", chunks);
		set(ServerLevel.class, level, "chunkSource", cache);
		set(ServerLevel.class, level, "server", allocate(DedicatedServer.class));
		set(Level.class, level, "biomeManager", biomes);
		return level;
	}
}
