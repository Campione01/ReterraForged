package raccoonman.reterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import net.minecraft.core.Holder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.registries.RTFBuiltInRegistries;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Populators;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.util.Seed;

class ErosionInputCacheTest {
    private static final Method SLOT = slotMethod();

    @BeforeAll
    static void bootstrap() {
        FluvialTransportTestBootstrap.bootstrap();
    }

    @Test
    void keysRetainSignedZerosNaNPayloadsInfinitiesAndFullSeeds() {
        Probe source = new Probe(ErosionInputCacheTest::keyValue);
        Noise cached = new ErosionInputCache(source);
        float[][] points = {
            {0.0F, 0.0F}, {-0.0F, 0.0F}, {0.0F, -0.0F}, {-0.0F, -0.0F},
            {-1.25F, 0.375F}, {-1.25F, Math.nextUp(0.375F)},
            {Float.intBitsToFloat(0x7fc00011), 2.0F}, {Float.intBitsToFloat(0x7fc00012), 2.0F},
            {Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}
        };
        int queries = 0;
        for (float[] point : points) {
            for (int seed : new int[] {0, 7, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
                float expected = keyValue(point[0], point[1], seed);
                assertBits(expected, cached.compute(point[0], point[1], seed));
                assertEquals(++queries, source.calls.get(), "each full tuple is new");
                assertBits(expected, cached.compute(point[0], point[1], seed));
                assertEquals(queries, source.calls.get());
            }
        }
    }

    @Test
    void minusOneAndNonfiniteResultsAreCachedWithoutValueSentinels() {
        float[] values = {-1.0F, -0.0F, 0.0F, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
            Float.intBitsToFloat(0x7fc01234), Float.intBitsToFloat(0xffc05678)};
        Probe source = new Probe((x, z, seed) -> values[(int) x]);
        Noise cached = new ErosionInputCache(source);
        for (int i = 0; i < values.length; i++) {
            assertBits(values[i], cached.compute(i, 17.25F, 9));
            assertBits(values[i], cached.compute(i, 17.25F, 9));
            assertEquals(i + 1, source.calls.get());
        }
    }

    @Test
    void aSetKeepsItsFourMostRecentKeysAndEvictsTheLeastRecent() throws Exception {
        List<Query> set = coordinateCollisions(new Query(0, 0, 7), 5);
        Query a = set.get(0), b = set.get(1), c = set.get(2), d = set.get(3), e = set.get(4);
        Probe source = new Probe(ErosionInputCacheTest::keyValue);
        Noise cached = new ErosionInputCache(source);
        for (Query q : List.of(a, b, c, d)) query(cached, q);
        assertEquals(4, source.calls.get());
        for (Query q : List.of(b, c, d, a)) query(cached, q);
        assertEquals(4, source.calls.get(), "four colliding keys share one set");
        // Recency is now a, d, c, b: the fifth key evicts b.
        query(cached, e);
        assertEquals(5, source.calls.get());
        for (Query q : List.of(a, d, c)) query(cached, q);
        assertEquals(5, source.calls.get());
        query(cached, b);
        assertEquals(6, source.calls.get(), "the least recently used key was evicted");
        // Recency is now b, c, d, a: e was the least recent.
        query(cached, e);
        assertEquals(7, source.calls.get());

        Query firstSeed = new Query(2.5F, -4.75F, Integer.MIN_VALUE);
        Query secondSeed = seedCollision(firstSeed);
        assertEquals(slot(firstSeed), slot(secondSeed));
        assertNotEquals(firstSeed.seed(), secondSeed.seed());
        query(cached, firstSeed);
        query(cached, secondSeed);
        query(cached, firstSeed);
        query(cached, secondSeed);
        assertEquals(9, source.calls.get(), "keys that differ only in the seed are kept apart");
    }

    @Test
    void failedCollidingMissKeepsTheSetAndRetries() throws Exception {
        List<Query> set = coordinateCollisions(new Query(0, 0, 7), 5);
        Query failing = set.get(4);
        var failOnce = new AtomicBoolean(true);
        var failure = new IllegalStateException("first colliding attempt");
        Probe source = new Probe((x, z, seed) -> {
            if (Key.of(x, z, seed).equals(failing.key()) && failOnce.getAndSet(false)) throw failure;
            return keyValue(x, z, seed);
        });
        Noise cached = new ErosionInputCache(source);
        for (Query q : set.subList(0, 4)) query(cached, q);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> query(cached, failing)));
        for (Query q : set.subList(0, 4)) query(cached, q);
        assertEquals(5, source.calls.get(), "the failed miss evicted nothing");
        query(cached, failing);
        query(cached, failing);
        assertEquals(6, source.calls.get());
        query(cached, set.get(0));
        assertEquals(7, source.calls.get(), "the retried miss evicted the least recent key");
    }

    @Test
    void emptyEntriesAnswerNoQuery() {
        Probe source = new Probe(ErosionInputCacheTest::keyValue);
        Noise cached = new ErosionInputCache(source);
        int queries = 0;
        for (int bits = 0; bits < 64; bits++) {
            query(cached, new Query(0.0F, Float.intBitsToFloat(bits), 0));
            query(cached, new Query(Float.intBitsToFloat(bits), 0.0F, 0));
            queries += bits == 0 ? 1 : 2;
            assertEquals(queries, source.calls.get(), "a fresh memo computed every new key");
        }
    }

    @Test
    void cacheStateIsFixedCapacityAndContainsOnlyPrimitiveArrays() throws Exception {
        ErosionInputCache cached = new ErosionInputCache(new Probe(ErosionInputCacheTest::keyValue));
        Object state = state(cached);
        assertStateShape(state);
        var arrays = new ArrayList<Object>();
        for (Field field : state.getClass().getDeclaredFields()) {
            field.setAccessible(true);
            arrays.add(field.get(state));
        }
        for (int i = 0; i < 8192; i++) query(cached, new Query(i + 0.25F, -i - 0.75F, i));
        assertSame(state, state(cached));
        int index = 0;
        for (Field field : state.getClass().getDeclaredFields()) {
            field.setAccessible(true);
            assertSame(arrays.get(index++), field.get(state));
        }
        assertStateShape(state);
    }

    @Test
    void sourceInstancesAndMetadataRemainIndependentOfWarmState() {
        Probe firstSource = new Probe((x, z, seed) -> 0.25F);
        Probe secondSource = new Probe((x, z, seed) -> 0.75F);
        ErosionInputCache first = new ErosionInputCache(firstSource);
        ErosionInputCache second = new ErosionInputCache(secondSource);
        ErosionInputCache sameSource = new ErosionInputCache(firstSource);
        int hash = first.hashCode();
        for (int i = 0; i < 10; i++) {
            assertBits(0.25F, first.compute(-0.0F, 1, 17));
            assertBits(0.75F, second.compute(-0.0F, 1, 17));
        }
        assertEquals(1, firstSource.calls.get());
        assertEquals(1, secondSource.calls.get());
        sameSource.compute(-0.0F, 1, 17);
        assertEquals(2, firstSource.calls.get());
        assertEquals(first, sameSource);
        assertEquals(hash, first.hashCode());
        assertNotEquals(first, second);
        assertSame(firstSource, first.source());
        assertBits(firstSource.minValue(), first.minValue());
        assertBits(firstSource.maxValue(), first.maxValue());
    }

    @Test
    void oneAndSixteenWorkersHaveIndependentMemoEntries() throws Exception {
        for (int workers : new int[] {1, 16}) {
            Probe source = new Probe(ErosionInputCacheTest::keyValue);
            Noise cached = new ErosionInputCache(source);
            CountDownLatch ready = new CountDownLatch(workers);
            CountDownLatch start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(workers)) {
                List<Future<?>> futures = new ArrayList<>();
                for (int worker = 0; worker < workers; worker++) {
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        // Outwaits the main thread's own 10 s bound for the slowest worker, after which it always opens start.
                        assertTrue(TestDeadlines.await(start, 60, TimeUnit.SECONDS));
                        for (int i = 0; i < 100; i++) query(cached, new Query(8.25F, -3.5F, 19));
                        return null;
                    }));
                }
                try {
                    assertTrue(TestDeadlines.await(ready, 10, TimeUnit.SECONDS));
                } finally {
                    start.countDown();
                }
                for (Future<?> future : futures) TestDeadlines.get(future, 20, TimeUnit.SECONDS);
            }
            assertEquals(workers, source.calls.get());
        }
    }

    @Test
    void actualMountainFactoriesInstallTheCacheDespiteTheirSeparateHolderBase() {
        for (boolean legacy : new boolean[] {false, true}) {
            List<Erosion> erosions = nativeErosions(42, legacy);
            assertEquals(4, erosions.size(), "mountains 1, mountain chain, mountains 2, mountains 3");
            for (Erosion erosion : erosions) {
                ErosionInputCache cached = assertInstanceOf(ErosionInputCache.class, erosion.input());
                ErosionInputCache independentlyWrapped = assertInstanceOf(ErosionInputCache.class, Noises.cacheErosionInput(cached.source()));
                assertSame(cached.source(), independentlyWrapped.source());
                assertFalse(cached.source() instanceof Noises.HolderHolder);
                assertEquals(2, erosion.octaves());
                assertBits(128.0F, erosion.gridSize());
                assertBits(3.1F, erosion.lacunarity());
                assertBits(0.8F, erosion.distanceFallOff());
            }
        }
    }

    @Test
    void allNativeMountainInputsMatchTheIndependentOriginalErosion() {
        float[][] points = {
            {0, 0}, {-0.0F, 0}, {0, -0.0F}, {-1.25F, 0.375F}, {10, 10}, {11, 10},
            {32.999F, 33.001F}, {127.99999F, 128}, {-128, -102.4F},
            {1_000_000.125F, -999_999.875F}, {Float.MIN_VALUE, -Float.MIN_VALUE},
            {Float.MAX_VALUE, -Float.MAX_VALUE}, {Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY},
            {Float.intBitsToFloat(0x7fc00011), 0}, {Float.intBitsToFloat(0xffc00012), 0}
        };
        for (int root : new int[] {0, 42, -991, Integer.MAX_VALUE}) {
            for (boolean legacy : new boolean[] {false, true}) {
                for (Erosion current : nativeErosions(root, legacy)) {
                    Noise originalChild = assertInstanceOf(ErosionInputCache.class, current.input()).source();
                    OriginalErosionInputOracle original = original(current, originalChild);
                    for (float[] point : points) {
                        for (int seed : new int[] {0, 19, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
                            Computed expected = compute(original, point[0], point[1], seed);
                            assertEquals(expected, compute(current, point[0], point[1], seed));
                            assertEquals(expected, compute(current, point[0], point[1], seed));
                        }
                    }
                }
            }
        }
    }

    @Test
    void stencilReuseKeepsSeedsAndRawGridSizesDistinct() {
        Noise raw = new Probe(ErosionInputCacheTest::keyValue);
        Noise memo = new ErosionInputCache(raw);
        Erosion[] variants = {
            erosion(memo),
            new Erosion(memo, -67108801, 2, 0.65F, 128.0F, 0.15F, 3.1F, 0.8F, Erosion.BlendMode.CONSTANT),
            new Erosion(memo, 17, 2, 0.65F, Math.nextUp(128.0F), 0.15F, 3.1F, 0.8F, Erosion.BlendMode.CONSTANT)
        };
        float[][] points = {{10.0F, 10.0F}, {11.0F, 10.625F}, {-0.0F, +0.0F},
            {+0.0F, -0.0F}, {-128.0F, -128.0F}, {Math.nextDown(-128.0F), Math.nextUp(-128.0F)}};
        for (float[] point : points) {
            for (Erosion variant : variants) {
                var oracle = original(variant, raw);
                for (int seed : new int[] {0, -1, Integer.MAX_VALUE}) {
                    assertBits(oracle.compute(point[0], point[1], seed), variant.compute(point[0], point[1], seed));
                }
            }
        }
    }

    @Test
    void extendedMountainLeavesAndFourOctavesKeepTheMemoAndSegments() {
        Warp source = (Warp) nativeSource();
        Multiply height = (Multiply) source.input();
        ShiftSeed shifted = (ShiftSeed) height.input1();
        PerlinRidge ridge = (PerlinRidge) shifted.input();
        Alpha alpha = (Alpha) height.input2();
        Perlin layer = (Perlin) alpha.input();
        Noise extended = new Warp(new Multiply(new ShiftSeed(new PerlinRidge(ridge.frequency(), 8, ridge.lacunarity(),
            ridge.gain(), ridge.interpolation()), shifted.shift()), new Alpha(new Perlin(layer.seed(), layer.frequency(),
            8, layer.lacunarity(), layer.gain(), layer.interpolation()), alpha.alpha())), source.domain());
        var memo = assertInstanceOf(ErosionInputCache.class, Noises.cacheErosionInput(extended));
        for (int count = 2; count <= 4; count++) {
            var extendedGrid = new Erosion(memo, 17, count, 0.65F, 128.0F, 0.15F, 3.1F, 0.8F, Erosion.BlendMode.CONSTANT);
            var oracle = original(extendedGrid, extended);
            assertBits(oracle.compute(10, 10, 0), extendedGrid.compute(10, 10, 0));
            assertBits(oracle.compute(10.125F, 10, 0), extendedGrid.compute(10.125F, 10, 0));
            assertEquals(count, memo.threadStencils(count).length);
        }
    }

    @Test
    void rollingSitesMatchTheOriginalInEitherDirection() {
        float[][] path = {{10, 10}, {40, 10}, {40, 43}, {0, 0}, {-128, -128}, {-126, -127}, {8, -260},
            {128, 254}, {30_000_000, -29_999_998}, {10, 10}};
        for (Erosion current : nativeErosions(42, false)) {
            var oracle = original(current, ((ErosionInputCache) current.input()).source());
            for (int i = 0; i < path.length * 2; i++) {
                float[] point = path[i < path.length ? i : path.length * 2 - 1 - i];
                assertBits(oracle.compute(point[0], point[1], i), current.compute(point[0], point[1], i));
            }
        }
        var child = new Probe((x, z, seed) -> 0.25F);
        var rolling = erosion(new ErosionInputCache(child));
        rolling.compute(10, 10, 0);
        assertEquals(51, child.calls.get());
        rolling.compute(40, 10, 0);
        assertEquals(51 + 1 + 5, child.calls.get(), "one query and one new strip of the second octave");
    }

    @Test
    void adjacentPointsReuseActualFiveByFiveSitesWithoutChangingOriginalErosion() {
        for (float childValue : new float[] {0.25F, -1.0F}) {
            Probe plain = new Probe((x, z, seed) -> childValue);
            Probe memoized = new Probe((x, z, seed) -> childValue);
            Erosion current = erosion(new ErosionInputCache(memoized));
            OriginalErosionInputOracle original = original(current, plain);
            assertBits(original.compute(10, 10, 0), current.compute(10, 10, 0));
            int perPoint = childValue == -1.0F ? 163 : 51;
            assertEquals(perPoint, plain.calls.get(), "the original sentinel changes calls, not the set of sites");
            Set<Key> firstSites = new HashSet<>(plain.requests);
            assertEquals(51, firstSites.size());
            int before = memoized.calls.get();
            assertBits(original.compute(11, 10, 0), current.compute(11, 10, 0));
            assertEquals(perPoint * 2, plain.calls.get());
            Set<Key> newSites = new HashSet<>(plain.requests);
            newSites.removeAll(firstSites);
            assertEquals(Set.of(Key.of(11, 10, 0)), newSites, "both octave stencils are identical at these adjacent points");
            int secondMisses = memoized.calls.get() - before;
            assertTrue(secondMisses < 25, "512-slot memo must eliminate most repeated stencil work, misses=" + secondMisses);
            Set<Key> expectedSites = new HashSet<>(firstSites);
            expectedSites.add(Key.of(11, 10, 0));
            Set<Integer> distinctOutputs = new HashSet<>();
            float[][] sameCell = {{10, 10}, {Math.nextUp(10.0F), 10}, {10, Math.nextUp(10.0F)},
                {10.125F, 10.25F}, {10.375F, 10.625F}, {10.875F, 10.3125F}, {11.25F, 11.75F}, {12.125F, 9.875F}};
            for (float[] point : sameCell) {
                float expected = original.compute(point[0], point[1], 0);
                assertBits(expected, current.compute(point[0], point[1], 0));
                distinctOutputs.add(Float.floatToRawIntBits(expected));
                expectedSites.add(Key.of(point[0], point[1], 0));
            }
            assertEquals(expectedSites, new HashSet<>(plain.requests), "only the direct query changes within one stencil cell");
            assertTrue(distinctOutputs.size() >= 3, "final erosion must not be quantized to its stencil cell");
            for (float x : new float[] {-1, 32.999F, 33.001F, 127.99999F, 128.00002F}) {
                assertBits(original.compute(x, 10, 23), current.compute(x, 10, 23));
            }
        }
    }

    @Test
    void gateRejectsUnknownHolderAndStatefulInputsWithoutEvaluatingThem() {
        Noise unknown = unexplorable();
        assertSame(unknown, Noises.cacheErosionInput(unknown));
        Noise source = nativeSource();
        Noise holder = new Noises.HolderHolder(Holder.direct(source));
        assertSame(holder, Noises.cacheErosionInput(holder));
        Noise oldCache = new Cache2d(source);
        assertSame(oldCache, Noises.cacheErosionInput(oldCache));
        Noise rewritten = source.mapAll(node -> node instanceof Perlin ? unknown : node);
        assertSame(rewritten, Noises.cacheErosionInput(rewritten));
    }

    @Test
    void gateChecksMappedDomainIdentityAndRejectsMalformedLeafMetadata() {
        Noise source = nativeSource();
        Noise copiedAxes = source.mapAll(node -> node instanceof Perlin p
            ? new Perlin(p.seed(), p.frequency(), p.octaves(), p.lacunarity(), p.gain(), p.interpolation()) : node);
        assertSame(copiedAxes, Noises.cacheErosionInput(copiedAxes));
        Noise invalidRidge = source.mapAll(node -> node instanceof PerlinRidge ridge
            ? new PerlinRidge(ridge.frequency(), ridge.octaves(), ridge.lacunarity(), ridge.gain(), ridge.interpolation(),
                new float[0], ridge.min(), ridge.max()) : node);
        assertSame(invalidRidge, Noises.cacheErosionInput(invalidRidge));

        Warp warp = assertInstanceOf(Warp.class, source);
        Multiply height = assertInstanceOf(Multiply.class, warp.input());
        Alpha alpha = assertInstanceOf(Alpha.class, height.input2());
        Perlin perlin = assertInstanceOf(Perlin.class, alpha.input());
        Noise invalidFrequency = new Warp(new Multiply(height.input1(), new Alpha(
            new Perlin(perlin.seed(), Float.NaN, perlin.octaves(), perlin.lacunarity(), perlin.gain(), perlin.interpolation()),
            alpha.alpha())), warp.domain());
        assertSame(invalidFrequency, Noises.cacheErosionInput(invalidFrequency));
    }

    @Test
    void visitorsRetainTheOriginalSequenceAndStripMemoization() {
        Noise source = nativeSource();
        Noise cached = Noises.cacheErosionInput(source);
        cached.compute(2, 3, 0);
        List<Class<?>> expectedVisits = new ArrayList<>();
        List<Class<?>> actualVisits = new ArrayList<>();
        Noise expected = source.mapAll(node -> { expectedVisits.add(node.getClass()); return node; });
        Noise mapped = cached.mapAll(node -> { actualVisits.add(node.getClass()); return node; });
        assertEquals(expectedVisits, actualVisits);
        assertFalse(mapped instanceof ErosionInputCache);
        assertBits(expected.compute(-3.5F, 4.25F, 9), mapped.compute(-3.5F, 4.25F, 9));
        AtomicInteger sequence = new AtomicInteger();
        Probe changing = new Probe((x, z, seed) -> sequence.incrementAndGet());
        Noise replaced = cached.mapAll(node -> node instanceof Warp ? changing : node);
        assertSame(changing, replaced);
        assertSame(changing, Noises.cacheErosionInput(replaced));
        assertBits(1, replaced.compute(2, 3, 0));
        assertBits(2, replaced.compute(2, 3, 0));
    }

    @Test
    void codecOmitsWarmStateAndDecodedHolderGraphsFallBackUncached() {
        Noise source = nativeSource();
        Noise cached = Noises.cacheErosionInput(source);
        var cold = Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, cached).getOrThrow();
        for (int i = 0; i < 20; i++) cached.compute(i + 0.25F, -i - 0.75F, i);
        var warm = Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, cached).getOrThrow();
        assertEquals(cold, warm);
        assertEquals("reterraforged:erosion_input_cache", warm.getAsJsonObject().get("type").getAsString());
        assertEquals(2, warm.getAsJsonObject().size());
        Noise decoded = Noise.DIRECT_CODEC.parse(JsonOps.INSTANCE, warm).getOrThrow();
        assertNotSame(cached, decoded);
        assertFalse(decoded instanceof ErosionInputCache);
        var encodedAgain = Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, decoded).getOrThrow();
        Noise decodedAgain = Noise.DIRECT_CODEC.parse(JsonOps.INSTANCE, encodedAgain).getOrThrow();
        for (int i = 0; i < 12; i++) {
            float x = -10.5F + i * 7.125F, z = 5.25F - i * 2.375F;
            assertBits(source.compute(x, z, i), decoded.compute(x, z, i));
            assertBits(source.compute(x, z, i), decodedAgain.compute(x, z, i));
        }
        JsonObject unknown = new JsonObject();
        unknown.addProperty("type", "reterraforged:erosion_input_cache");
        unknown.addProperty("value", 0.375F);
        Noise constant = Noise.DIRECT_CODEC.parse(JsonOps.INSTANCE, unknown).getOrThrow();
        assertFalse(constant instanceof ErosionInputCache);
        assertBits(0.375F, constant.compute(1, 2, 3));
    }

    @Test
    void codecIsAppendedWithoutMovingExistingCacheRegistrations() {
        assertEquals("reterraforged:cache", RTFBuiltInRegistries.NOISE_TYPE.getKey(Cache2d.CODEC).toString());
        assertEquals(RTFBuiltInRegistries.NOISE_TYPE.getId(LegacyMoisture.CODEC) + 1,
            RTFBuiltInRegistries.NOISE_TYPE.getId(ErosionInputCache.CODEC));
    }

    private static List<Erosion> nativeErosions(int seed, boolean legacy) {
        var settings = TestContexts.preset().terrain().mountains;
        Noise ground = new Noises.HolderHolder(Holder.direct(Noises.constant(0.25F)));
        List<TerrainPopulator> populators = List.of(
            Populators.makeMountains(new Seed(seed), ground, settings, 1, 1, true, legacy),
            Populators.makeMountainChain(new Seed(seed), ground, settings, 1, 1, true, legacy),
            Populators.makeMountains2(new Seed(seed), ground, settings, 1, true, legacy),
            Populators.makeMountains3(new Seed(seed), ground, settings, 1, true, legacy));
        List<Erosion> result = new ArrayList<>();
        for (TerrainPopulator populator : populators) {
            assertSame(ground, populator.base());
            Multiply height = assertInstanceOf(Multiply.class, populator.height());
            Cache2d cache = assertInstanceOf(Cache2d.class, height.input1());
            Warp warp = assertInstanceOf(Warp.class, cache.noise());
            result.add(assertInstanceOf(Erosion.class, warp.input()));
        }
        return result;
    }

    private static Noise nativeSource() {
        return assertInstanceOf(ErosionInputCache.class, nativeErosions(42, false).getFirst().input()).source();
    }

    private static Erosion erosion(Noise input) {
        return new Erosion(input, 17, 2, 0.65F, 128.0F, 0.15F, 3.1F, 0.8F, Erosion.BlendMode.CONSTANT);
    }

    private static OriginalErosionInputOracle original(Erosion erosion, Noise child) {
        return new OriginalErosionInputOracle(child, erosion.seed(), erosion.octaves(), erosion.strength(), erosion.gridSize(),
            erosion.amplitude(), erosion.lacunarity(), erosion.distanceFallOff(),
            OriginalErosionInputOracle.BlendMode.valueOf(erosion.blendMode().name()));
    }

    private static Computed compute(Noise noise, float x, float z, int seed) {
        try {
            // Arithmetic may return any NaN pattern, and the warmed production formula and the oracle copy are compiled apart;
            // every other result stays bit-exact, -0.0 included.
            return new Computed(Float.floatToIntBits(noise.compute(x, z, seed)), null, null);
        } catch (RuntimeException failure) {
            return new Computed(0, failure.getClass().getName(), failure.getMessage());
        }
    }

    private static void query(Noise cached, Query query) {
        assertBits(keyValue(query.x(), query.z(), query.seed()), cached.compute(query.x(), query.z(), query.seed()));
    }

    private static float keyValue(float x, float z, int seed) {
        int value = Integer.rotateLeft(Float.floatToRawIntBits(x), 7)
            ^ Integer.rotateRight(Float.floatToRawIntBits(z), 11) ^ Integer.rotateLeft(seed, 13);
        return Float.intBitsToFloat(0x3f000000 | (value & 0x007fffff));
    }

    /** The original and count - 1 other queries of its seed in the same set. */
    private static List<Query> coordinateCollisions(Query original, int count) throws Exception {
        int wanted = slot(original);
        List<Query> found = new ArrayList<>(List.of(original));
        for (int i = 1; i <= 100_000 && found.size() < count; i++) {
            Query candidate = new Query(i, -i * 0.25F, original.seed());
            if (slot(candidate) == wanted) found.add(candidate);
        }
        if (found.size() < count) throw new AssertionError("Too few coordinate collisions found");
        return found;
    }

    private static Query seedCollision(Query original) throws Exception {
        int wanted = slot(original);
        for (int seed = 1; seed <= 100_000; seed++) {
            Query candidate = new Query(original.x(), original.z(), seed);
            if (slot(candidate) == wanted) return candidate;
        }
        throw new AssertionError("No seed collision found");
    }

    private static int slot(Query query) throws Exception {
        long coordinates = ((long) Float.floatToRawIntBits(query.x()) << 32) | Integer.toUnsignedLong(Float.floatToRawIntBits(query.z()));
        return (int) SLOT.invoke(null, coordinates, query.seed());
    }

    private static Method slotMethod() {
        try {
            Method method = ErosionInputCache.class.getDeclaredMethod("slot", long.class, int.class);
            method.setAccessible(true);
            return method;
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private static Object state(ErosionInputCache cached) throws Exception {
        Field field = ErosionInputCache.class.getDeclaredField("cache");
        field.setAccessible(true);
        return ((ThreadLocal<?>) field.get(cached)).get();
    }

    private static void assertStateShape(Object state) throws Exception {
        int bytes = 0;
        Field[] fields = state.getClass().getDeclaredFields();
        assertEquals(1, fields.length);
        for (Field field : fields) {
            field.setAccessible(true);
            Class<?> component = field.getType().getComponentType();
            assertTrue(component != null && component.isPrimitive(), "state retains a non-primitive reference: " + field);
            assertEquals(long.class, component);
            bytes += 8 * Array.getLength(field.get(state));
        }
        assertEquals(8192, bytes, "512 entries of two longs");
    }

    private static Noise unexplorable() {
        return new Noise() {
            @Override public float compute(float x, float z, int seed) { throw new AssertionError("evaluated"); }
            @Override public float minValue() { throw new AssertionError("inspected min"); }
            @Override public float maxValue() { throw new AssertionError("inspected max"); }
            @Override public Noise mapAll(Visitor visitor) { throw new AssertionError("traversed"); }
            @Override public MapCodec<? extends Noise> codec() { throw new AssertionError("inspected codec"); }
        };
    }

    private static void assertBits(float expected, float actual) {
        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual));
    }

    private record Query(float x, float z, int seed) {
        Key key() { return Key.of(this.x, this.z, this.seed); }
    }

    private record Key(int xBits, int zBits, int seed) {
        static Key of(float x, float z, int seed) {
            return new Key(Float.floatToRawIntBits(x), Float.floatToRawIntBits(z), seed);
        }
    }

    private record Computed(int bits, String failureClass, String failureMessage) {}

    @FunctionalInterface
    private interface Sample {
        float compute(float x, float z, int seed);
    }

    private static final class Probe implements Noise {
        private final Sample sample;
        final AtomicInteger calls = new AtomicInteger();
        final ConcurrentLinkedQueue<Key> requests = new ConcurrentLinkedQueue<>();

        Probe(Sample sample) {
            this.sample = sample;
        }

        @Override
        public float compute(float x, float z, int seed) {
            this.calls.incrementAndGet();
            this.requests.add(Key.of(x, z, seed));
            return this.sample.compute(x, z, seed);
        }

        @Override public float minValue() { return -2.0F; }
        @Override public float maxValue() { return 3.0F; }
        @Override public Noise mapAll(Visitor visitor) { return visitor.apply(this); }
        @Override public MapCodec<? extends Noise> codec() { throw new UnsupportedOperationException("test probe"); }
    }
}
