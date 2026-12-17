package raccoonman.reterraforged.world.worldgen.structure;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.concurrent.cache.Cache;
import raccoonman.reterraforged.concurrent.cache.CacheEntry;
import raccoonman.reterraforged.concurrent.cache.map.LongMap;
import raccoonman.reterraforged.concurrent.cache.map.StampedBoundLongMap;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.RTFRandomState;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.TileCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileGenerator;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;
import sun.misc.Unsafe;

class StructureProbeRoutingTest {

	@Test
	void coldQueuedAndReadyStructureProbesAlwaysUseTheAuthoritativeRoute() throws Exception {
		var tiles = tileCache(TileCache.class);
		var state = state(tiles);
		StructureProbe.enter();
		try {
			assertFalse(StructureProbe.bypass(state, 1, 1000, 2000), "a cold tile must use the ordinary path");
			var pending = new CompletableFuture<Object>();
			var ready = tileEntry();
			put(tiles, 1000 >> 4, 2000 >> 4, pending);
			try (var worker = Executors.newSingleThreadExecutor()) {
				var completed = worker.submit(() -> {
					StructureProbe.enter();
					try {
						return StructureProbe.bypass(state, 1, 1000, 2000);
					} finally {
						StructureProbe.exit();
					}
				});
				try {
					assertFalse(TestDeadlines.get(completed, 5, TimeUnit.SECONDS), "a queued tile must use the ordinary path");
				} finally {
					pending.complete(ready);
				}
			}
			assertFalse(StructureProbe.bypass(state, 1, 1000, 2000), "a ready tile must use the ordinary path");
		} finally {
			StructureProbe.exit();
		}
	}

	private record State(GeneratorContext generatorContext) implements RTFRandomState {
		@Override public void initialize(ServerLevel level) { }
		@Override public Preset preset() { return null; }
		@Override public DensityFunction wrap(DensityFunction function) { return function; }
		@Override public Noise seed(Noise noise) { return noise; }
	}

	private static State state(TileCache tiles) throws Exception {
		var context = allocate(GeneratorContext.class);
		context.cache = tiles;
		return new State(context);
	}

	private static <T extends TileCache> T tileCache(Class<T> type) throws Exception {
		// Use real cache methods without starting the cache scheduler or generating terrain.
		T tiles = allocate(type);
		var cache = allocate(Cache.class);
		set(Cache.class, cache, "map", new StampedBoundLongMap<>(16));
		set(TileCache.class, tiles, "cache", cache);
		set(TileCache.class, tiles, "tileSize", 3);
		// The production cache consults the generator's prediction origin before joining an existing tile.
		set(TileCache.class, tiles, "generator", allocate(TileGenerator.class));
		return tiles;
	}

	@SuppressWarnings("unchecked")
	private static void put(TileCache tiles, int x, int z, CompletableFuture<Object> tile) throws Exception {
		Object cache = get(TileCache.class, tiles, "cache");
		var map = (LongMap<CacheEntry<Object>>) get(Cache.class, cache, "map");
		map.put(PosUtil.pack(tiles.chunkToTile(x), tiles.chunkToTile(z)), CacheEntry.supply(tile));
	}

	private static Object tileEntry() throws Exception {
		var entry = Class.forName(TileCache.class.getName() + "$Entry");
		Object result = allocate(entry);
		set(entry, result, "tile", allocate(Tile.class));
		return result;
	}

	static <T> T allocate(Class<T> type) throws Exception {
		return type.cast(((Unsafe) get(Unsafe.class, null, "theUnsafe")).allocateInstance(type));
	}

	static Object get(Class<?> owner, Object target, String name) throws Exception {
		var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(target);
	}

	static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
		var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}
}
