package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.datafixers.util.Pair;

import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.ClampToNearestUnit;
import raccoonman.reterraforged.world.worldgen.densityfunction.ConditionalFlatCache;
import raccoonman.reterraforged.world.worldgen.densityfunction.LinearSplineFunction;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class C2MEShallowVisitorCompatibilityTest {
	private static final Method REPAIR_C2ME_SHALLOW_MAPPING = findRepairMethod();

	@BeforeAll
	static void bootstrapMinecraft() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void repairsCellSamplerHiddenByClampAndHolder() {
		CellSampler sampler = sampler(CellSampler.Field.HEIGHT);
		ClampToNearestUnit root = new ClampToNearestUnit(holder(sampler), 64);
		AtomicInteger mapped = new AtomicInteger();

		DensityFunction repaired = repairC2MEShallowMapping(root, (cellSampler) -> {
			mapped.incrementAndGet();
			return cellSampler.new CacheChunk(null, new CellSampler.Cache2d(), 0, 0);
		});

		assertEquals(1, mapped.get());
		assertEquals(64, ((ClampToNearestUnit) repaired).resolution());
		assertEquals(0, countCellSamplers(repaired));
		assertEquals(1, countCacheChunks(repaired));
	}

	@Test
	void repairsEveryRtfCompositeChildRecursively() {
		CellSampler height = sampler(CellSampler.Field.HEIGHT);
		CellSampler erosion = sampler(CellSampler.Field.EROSION);
		CellSampler weirdness = sampler(CellSampler.Field.WEIRDNESS);
		LinearSplineFunction spline = new LinearSplineFunction(
			new ConditionalFlatCache(holder(height)),
			List.of(
				Pair.of(0.0D, holder(erosion)),
				Pair.of(1.0D, new ClampToNearestUnit(holder(weirdness), 32))
			)
		);
		ClampToNearestUnit root = new ClampToNearestUnit(holder(spline), 128);
		AtomicInteger mapped = new AtomicInteger();

		DensityFunction repaired = repairC2MEShallowMapping(root, (cellSampler) -> {
			mapped.incrementAndGet();
			return DensityFunctions.constant(cellSampler.field().ordinal() / 16.0D);
		});

		assertEquals(3, mapped.get());
		assertEquals(0, countCellSamplers(repaired));
		ClampToNearestUnit repairedRoot = (ClampToNearestUnit) repaired;
		assertEquals(128, repairedRoot.resolution());
	}

	@Test
	void leavesVanillaAndAlreadyMappedRootsUntouched() {
		CellSampler hiddenVanillaSampler = sampler(CellSampler.Field.HEIGHT);
		DensityFunction vanilla = DensityFunctions.add(
			holder(hiddenVanillaSampler),
			DensityFunctions.constant(0.5D)
		);
		AtomicInteger mapped = new AtomicInteger();

		DensityFunction repaired = repairC2MEShallowMapping(vanilla, (cellSampler) -> {
			mapped.incrementAndGet();
			return DensityFunctions.zero();
		});

		assertSame(vanilla, repaired);
		assertEquals(0, mapped.get());

		DensityFunction thirdParty = new ThirdPartyComposite(
			holder(sampler(CellSampler.Field.EROSION))
		);
		DensityFunction thirdPartyRepair = repairC2MEShallowMapping(thirdParty, (cellSampler) -> {
			mapped.incrementAndGet();
			return DensityFunctions.zero();
		});

		assertSame(thirdParty, thirdPartyRepair);
		assertEquals(0, mapped.get());

		CellSampler sampler = sampler(CellSampler.Field.HEIGHT);
		CellSampler.CacheChunk cacheChunk = sampler.new CacheChunk(null, new CellSampler.Cache2d(), 0, 0);
		ClampToNearestUnit cachedRoot = new ClampToNearestUnit(cacheChunk, 64);
		DensityFunction cachedRepair = repairC2MEShallowMapping(cachedRoot, (cellSampler) -> {
			mapped.incrementAndGet();
			return DensityFunctions.zero();
		});

		assertEquals(0, mapped.get());
		assertEquals(0, countCellSamplers(cachedRepair));
		assertTrue(((ClampToNearestUnit) cachedRepair).function() instanceof CellSampler.CacheChunk);
	}

	@Test
	void cellSamplerIdentityMatchesC2MEFieldSemantics() {
		CellSampler temperatureA = new CellSampler(() -> null, CellSampler.Field.TEMPERATURE);
		CellSampler temperatureB = new CellSampler(() -> null, CellSampler.Field.TEMPERATURE);
		CellSampler moisture = new CellSampler(() -> null, CellSampler.Field.MOISTURE);

		assertEquals(temperatureA, temperatureB);
		assertEquals(temperatureA.hashCode(), temperatureB.hashCode());
		assertNotEquals(temperatureA, moisture);
	}

	@Test
	void cacheChunkFallbackMatchesFullClimateSamplingAcrossChunkBorders() {
		Preset preset = TestContexts.preset();
		GeneratorContext generator = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42L,
			TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false);
		try {
			CellSampler.Field[] fields = {
				CellSampler.Field.TEMPERATURE,
				CellSampler.Field.MOISTURE,
				CellSampler.Field.CONTINENT,
				CellSampler.Field.EROSION,
				CellSampler.Field.WEIRDNESS
			};
			int[][] points = {{16, 16}, {64, 128}, {-16, 48}, {256, -192}};
			for (CellSampler.Field field : fields) {
				CellSampler sampler = new CellSampler(() -> generator.lookup, field);
				CellSampler.CacheChunk cacheChunk = sampler.new CacheChunk(null, new CellSampler.Cache2d(), 0, 0);
				for (int[] point : points) {
					DensityFunction.FunctionContext context = new TestPoint(point[0], 64, point[1]);
					assertEquals(sampler.compute(context), cacheChunk.compute(context), 1.0E-6,
						field + " differs at cross-chunk fallback " + point[0] + "," + point[1]);
				}
			}
		} finally {
			generator.close();
			CellSampler.clearThreadLocalCache();
		}
	}

	private record TestPoint(int blockX, int blockY, int blockZ) implements DensityFunction.FunctionContext {}

	private static Method findRepairMethod() {
		try {
			Method method = MixinNoiseChunk.class.getDeclaredMethod("repairC2MEShallowMapping", DensityFunction.class, Function.class);
			assertEquals(DensityFunction.class, method.getReturnType());
			assertTrue(Modifier.isPrivate(method.getModifiers()));
			assertTrue(Modifier.isStatic(method.getModifiers()));
			method.setAccessible(true);
			return method;
		} catch(NoSuchMethodException e) {
			throw new AssertionError(e);
		}
	}

	private static DensityFunction repairC2MEShallowMapping(DensityFunction function, Function<CellSampler, DensityFunction> mapper) {
		try {
			return (DensityFunction) REPAIR_C2ME_SHALLOW_MAPPING.invoke(null, function, mapper);
		} catch(IllegalAccessException e) {
			throw new AssertionError(e);
		} catch(InvocationTargetException e) {
			if(e.getCause() instanceof RuntimeException cause) {
				throw cause;
			}
			if(e.getCause() instanceof Error cause) {
				throw cause;
			}
			throw new AssertionError(e.getCause());
		}
	}

	private static DensityFunction holder(DensityFunction function) {
		return new DensityFunctions.HolderHolder(Holder.direct(function));
	}

	private static CellSampler sampler(CellSampler.Field field) {
		return new CellSampler(() -> null, field);
	}

	private static int countCellSamplers(DensityFunction function) {
		AtomicInteger count = new AtomicInteger();
		function.mapAll((child) -> {
			if(child instanceof CellSampler) {
				count.incrementAndGet();
			}
			return child;
		});
		return count.get();
	}

	private static int countCacheChunks(DensityFunction function) {
		AtomicInteger count = new AtomicInteger();
		function.mapAll((child) -> {
			if(child instanceof CellSampler.CacheChunk) {
				count.incrementAndGet();
			}
			return child;
		});
		return count.get();
	}

	private record ThirdPartyComposite(DensityFunction child) implements DensityFunction {
		@Override
		public double compute(FunctionContext context) {
			return this.child.compute(context);
		}

		@Override
		public void fillArray(double[] array, ContextProvider contextProvider) {
			this.child.fillArray(array, contextProvider);
		}

		@Override
		public DensityFunction mapAll(Visitor visitor) {
			return visitor.apply(new ThirdPartyComposite(this.child.mapAll(visitor)));
		}

		@Override
		public double minValue() {
			return this.child.minValue();
		}

		@Override
		public double maxValue() {
			return this.child.maxValue();
		}

		@Override
		public KeyDispatchDataCodec<ThirdPartyComposite> codec() {
			throw new UnsupportedOperationException();
		}
	}
}
