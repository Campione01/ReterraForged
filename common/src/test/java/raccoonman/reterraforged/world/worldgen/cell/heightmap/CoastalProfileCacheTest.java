package raccoonman.reterraforged.world.worldgen.cell.heightmap;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;

class CoastalProfileCacheTest {
    private static final int SIDE = 48;
    private static final int STRIDE = 13;
    // SHA-256 of the height and seabed bits of each window column, row by row, sampled with the adaptive shore grid.
    private static final String BAY = "62c49e8b9b56029d4d6630814eceaf082706701f843fe05311d0210a90087503";
    private static final String ISLAND_SHELF = "2f46c4d28e532bfe2890ecabed1216c175606e6f1cbced8fbd9983fd37202c3b";
    private static final String DEFAULT_COAST = "9cc8a0ffef87f8f0143aa048bdd8b9ce987dbbf282d898dc0d6a5d481a467f85";

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void sharedSamplesReproduceTheBay() throws Exception {
        check(CoastalProfileContinuityTest.bayPreset(), 42, -57008, 64145, BAY);
    }

    @Test
    void sharedSamplesReproduceAnIslandOnTheShelf() throws Exception {
        check(CoastalProfileContinuityTest.bayPreset(), -39796458, 52800, -42688, ISLAND_SHELF);
    }

    @Test
    void sharedSamplesReproduceADefaultCoast() throws Exception {
        check(TestContexts.preset(), 42, 36928, -53312, DEFAULT_COAST);
    }

    // Every cache state and access order must give the same shaped seabed.
    private static void check(Preset preset, int seed, int centerX, int centerZ, String expected) throws Exception {
        GeneratorContext context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, 3, 1, 2, null);
        try {
            Heightmap map = context.generator.getHeightmap();
            int x0 = centerX - SIDE * STRIDE / 2;
            int z0 = centerZ - SIDE * STRIDE / 2;
            List<Integer> rows = order(false, false);
            String fresh = digest(map, x0, z0, rows, 1);
            String cached = digest(map, x0, z0, rows, 1);
            int shaped = shaped(map, x0, z0);
            assertAll(
                () -> assertTrue(shaped > SIDE * SIDE / 20, "the window crosses the shaped shore: " + shaped),
                () -> assertEquals(expected, fresh, "rows, default bounds"),
                () -> assertEquals(expected, cached, "rows again, from the filled caches"),
                () -> assertEquals(expected, digest(bounded(map, 1, 1), x0, z0, order(true, false), 1), "reversed, one patch and one tile"),
                () -> assertEquals(expected, digest(bounded(map, 8, 64), x0, z0, order(false, true), 4), "shuffled on four threads, small bounds"));
        } finally {
            context.close();
        }
    }

    private static Heightmap bounded(Heightmap map, int patches, int tiles) {
        return new Heightmap(map.terrain(), map.region(), map.continent(), map.climate(), map.levels(), map.controlPoints(),
            map.terrainFrequency(), map.beachNoise(), map.fakeWaterBiomeResolver(), map.skipsIslandRivers(), map.shoreDepth(),
            map.unclampedSeabed(), map.coastalProfile().withCapacity(patches, tiles));
    }

    private static List<Integer> order(boolean reversed, boolean shuffled) {
        List<Integer> indices = new ArrayList<>(SIDE * SIDE);
        for (int i = 0; i < SIDE * SIDE; i++) indices.add(i);
        if (reversed) Collections.reverse(indices);
        if (shuffled) Collections.shuffle(indices, new Random(252));
        return indices;
    }

    private static int shaped(Heightmap map, int x0, int z0) {
        int shaped = 0;
        Cell cell = new Cell();
        Cell raw = new Cell();
        for (int index = 0; index < SIDE * SIDE; index++) {
            int x = x0 + index % SIDE * STRIDE;
            int z = z0 + index / SIDE * STRIDE;
            map.applyTerrain(cell.reset(), x, z);
            map.applyTerrainForFilters(raw.reset(), x, z);
            map.finishSeabed(new Cell[] {raw}, 1);
            if (Float.floatToRawIntBits(raw.height) != Float.floatToRawIntBits(cell.height)) shaped++;
        }
        return shaped;
    }

    private static String digest(Heightmap map, int x0, int z0, List<Integer> indices, int threads) throws Exception {
        int[] bits = new int[2 * SIDE * SIDE];
        AtomicInteger next = new AtomicInteger();
        Runnable work = () -> {
            Cell cell = new Cell();
            for (int k = next.getAndIncrement(); k < indices.size(); k = next.getAndIncrement()) {
                int index = indices.get(k);
                map.applyTerrain(cell.reset(), x0 + index % SIDE * STRIDE, z0 + index / SIDE * STRIDE);
                bits[2 * index] = Float.floatToRawIntBits(cell.height);
                bits[2 * index + 1] = Float.floatToRawIntBits(cell.seabedHeight);
            }
        };
        if (threads == 1) {
            work.run();
        } else {
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (int t = 0; t < threads; t++) futures.add(pool.submit(work));
                for (Future<?> future : futures) future.get();
            } finally {
                pool.shutdown();
            }
        }
        ByteBuffer buffer = ByteBuffer.allocate(4 * bits.length).order(ByteOrder.LITTLE_ENDIAN);
        for (int value : bits) buffer.putInt(value);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(buffer.array()));
    }
}
