package raccoonman.reterraforged.world.worldgen.densityfunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class PointCellCacheTest {
	@org.junit.jupiter.api.BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	@Test
	void usesPublishedIdentityAndKeepsDifferentWorldsSeparate() {
		Preset preset = TestContexts.preset();
		var noises = TestContexts.noise(preset);
		GeneratorContext first = GeneratorContext.makeCached(preset, noises, 42, 4, 1, false);
		GeneratorContext second = GeneratorContext.makeCached(preset, noises, 43, 4, 1, false);
		try {
			CellSampler.clearThreadLocalCache();
			var a = PointCellCache.get(first.lookup, 7, 11, true);
			assertSame(a, PointCellCache.get(first.lookup, 7, 11, true));
			var b = PointCellCache.get(second.lookup, 7, 11, true);
			assertNotSame(a, b);
			assertEquals(b.height, PointCellCache.get(second.lookup, 7, 11, true).height);
		} finally {
			first.close();
			second.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	@Test
	void cacheCanBeClearedBetweenWorkerTasks() {
		Preset preset = TestContexts.preset();
		GeneratorContext context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 4, 1, false);
		try {
			PointCellCache.get(context.lookup, 0, 0, true);
			CellSampler.clearThreadLocalCache();
			var fresh = PointCellCache.get(context.lookup, 0, 0, true);
			assertEquals(fresh.height, PointCellCache.get(context.lookup, 0, 0, true).height);
		} finally {
			context.close();
		}
	}
}
