package raccoonman.reterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Populators;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainDetail;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.TerrainPopulator;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domain;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/** Every batch result against the point sampler of the same node, bit by bit. */
class CensusNoiseBatchTest {
    private static final int SIZE = 256;
    private static final int[] SCALES = {1, 3, 17, 60, 210, 700, 9000};

    private final Random random = new Random(20261222);
    private final CensusNoiseBatch batch = new CensusNoiseBatch(SIZE, new CensusNoiseBatch.Counts());
    private final float[] x = new float[SIZE], z = new float[SIZE];
    private int n, scale;

    @BeforeAll
    static void bootstrap() {
        TestContexts.bootstrapMinecraft();
    }

    @Test
    void cachedPointAndBatchShareTheSeedAndEveryRawPosition() {
        var source = new White(1.0F);
        var cache = new Cache2d.Cached(source);
        float[] x = {-0.0F, -0.0F}, z = {0, 0}, out = new float[2];
        assertEquals(source.compute(x[0], 0, 1), cache.compute(x[0], 0, 1));
        assertEquals(source.compute(x[0], 0, 2), cache.compute(x[0], 0, 2));
        batch.eval(cache, x, z, 3, 2, out);
        assertEquals(source.compute(x[0], 0, 3), out[0]);
        assertEquals(source.compute(x[1], 0, 3), out[1]);
        assertEquals(source.compute(x[1], 0, 2), cache.compute(x[1], 0, 2));
        batch.eval(new Cache2d.Cached(source), x, z, 1, 2, out);
        assertEquals(source.compute(x[0], 0, 1), out[0]);
    }

    @Test
    void everyLeafAnswersAsItsPointSampler() {
        for (int round = 0; round < 6_000; round++) {
            Noise leaf = this.leaf(round % 9);
            this.layout();
            this.compare(leaf, leaf, random.nextInt(), "round " + round + " " + leaf);
        }
    }

    // The products check the zeros: -0 times a factor, a branch that is not asked for because of one, and factors of either sign.
    @Test
    void everyOperationAnswersAsItsPointSampler() {
        for (int round = 0; round < 3_000; round++) {
            Noise a = this.leaf(random.nextInt(8)), b = this.leaf(random.nextInt(8));
            Noise signed = Noises.map(a, -0.6F, 0.7F), holed = Noises.max(signed, 0.0F), minusZero = Noises.max(signed, -0.0F);
            Noise recipe = switch (round % 12) {
                case 0 -> Noises.mul(minusZero, 0.35F);
                case 1 -> Noises.mul(Noises.mul(minusZero, -1.0F), -0.35F);
                case 2 -> Noises.mul(holed, Noises.map(b, -0.6F, 0.7F));
                case 3 -> Noises.mul(Noises.add(a, 1.0F), signed);
                case 4 -> Noises.add(Noises.add(signed, b), -0.25F);
                case 5 -> Noises.alpha(Noises.alpha(a, 0.3F), b);
                case 6 -> Noises.map(Noises.map(a, b, Noises.constant(3.0F)), 2.0F, -5.0F);
                case 7 -> Noises.blend(a, b, signed, 0.5F, 0.3F);
                case 8 -> Noises.threshold(a, b, signed, 0.45F);
                case 9 -> Noises.terrace(a, 0.9F, 0.4F, 0.2F, 0.3F, 1 + random.nextInt(6) + 1);
                case 10 -> Noises.steps(Noises.curve(a, Interpolation.CURVE4), 5, 0.2F, 0.8F);
                default -> Noises.min(Noises.pow(Noises.clamp(a, 0.2F, 0.7F), 1.3F), Noises.invert(b));
            };
            this.layout();
            this.compare(recipe, recipe, random.nextInt(), "round " + round + " " + recipe);
        }
    }

    // The sum of the amplitudes, or only the width of the range around zero, is infinite.
    @Test
    void anInfiniteRangeAnswersAsThePointSampler() {
        var curve = Interpolation.CURVE3;
        for (float gain : new float[] {1.0E12F, 1.0E19F, 3.0E38F}) {
            int octaves = gain == 3.0E38F ? 1 : 4;
            Noise perlin = new Perlin(1, 0.01F, octaves, 2.0F, gain, curve);
            for (Noise leaf : List.of(perlin, new Perlin2(1, 0.01F, octaves, 2.0F, gain, curve),
                    new Simplex(0.01F, octaves + 1, 2.0F, gain, curve), new Simplex2(0.01F, octaves + 1, 2.0F, gain, curve),
                    new PerlinRidge(0.01F, octaves, 2.0F, gain, curve), new Billow(0.01F, octaves, 2.0F, gain, curve),
                    Noises.warp(Noises.perlin(3, 40, 2), perlin, new Perlin(2, 0.01F, octaves, 2.0F, gain, curve), 30.0F))) {
                n = SIZE;
                for (int i = 0; i < n; i++) {
                    x[i] = 100 + (i & 15);
                    z[i] = 200 + (i >> 4);
                }
                this.compare(leaf, leaf, 7, leaf.toString());
            }
        }
    }

    // Every sum keeps one slot while its second input is sampled. The branches in the innermost node need the slots after it.
    @Test
    void aRecipeAsDeepAsTheSlotsAnswersAsItsPointSampler() {
        for (int depth = CensusNoiseBatch.LAST_START; depth <= CensusNoiseBatch.LAST_START + 1; depth++) {
            for (int round = 0; round < 90; round++) {
                Noise a = this.leaf(random.nextInt(2)), b = this.leaf(random.nextInt(2)), c = this.leaf(random.nextInt(2));
                Noise inner = switch (round % 3) {
                    case 0 -> Noises.blend(a, Noises.blend(b, a, Noises.blend(c, a, b, 0.5F, 0.1F), 0.5F, 0.1F),
                        Noises.blend(c, b, Noises.blend(a, b, c, 0.45F, 0.1F), 0.5F, 0.1F), 0.5F, 0.1F);
                    case 1 -> Noises.mul(Noises.max(Noises.map(a, -0.6F, 0.7F), 0.0F), Noises.mul(Noises.max(Noises.map(b, -0.6F, 0.7F), 0.0F),
                        Noises.mul(Noises.max(Noises.map(c, -0.6F, 0.7F), 0.0F), Noises.map(a, b, c))));
                    default -> Noises.warp(Noises.warpPerlin(a, 5, 40, 1, 9.0F), Domains.compound(Domains.domainPerlin(6, 50, 1, 11.0F),
                        Domains.add(Domains.domainSimplex(7, 60, 1, 12.0F), Domains.domain(b, c, a))));
                };
                Noise recipe = inner;
                for (int i = 0; i < depth; i++) recipe = Noises.add(Noises.constant(0.001F * i), recipe);
                scale = 60;
                this.layout();
                this.compare(recipe, recipe, random.nextInt(), "depth " + depth + " round " + round);
            }
        }
    }

    @Test
    void everyWarpMovesTheLanesAsItsDomain() {
        var outX = new float[SIZE];
        var outZ = new float[SIZE];
        for (int round = 0; round < 1_500; round++) {
            scale = SCALES[2 + random.nextInt(5)];
            int octaves = 1 + random.nextInt(3), first = random.nextInt();
            Domain perlin = Domains.domainPerlin(first, scale, octaves, 0.1F * random.nextInt(2000));
            Domain simplex = Domains.domainSimplex(first, scale, octaves, 40.0F);
            Domain domain = switch (round % 7) {
                case 0 -> perlin;
                case 1 -> simplex;
                case 2 -> Domains.domain(Noises.perlin2(first, scale, octaves), Noises.perlin2(3, scale, octaves), this.leaf(0));
                case 3 -> Domains.domain(Noises.perlin(first, scale, octaves), Noises.perlin(4, scale + 1, octaves), Noises.constant(9.0F));
                case 4 -> Domains.add(perlin, simplex);
                case 5 -> Domains.compound(perlin, simplex);
                default -> Domains.direction(Noises.perlin(5, scale, 1), Noises.constant(12.0F));
            };
            this.layout();
            int seed = random.nextInt(1000);
            batch.begin(x, z, n);
            batch.warp(domain, x, z, seed, n, outX, outZ);
            for (int i = 0; i < n; i++) {
                String where = "round " + round + " at " + x[i] + ", " + z[i];
                assertEquals(Float.floatToRawIntBits(domain.getX(x[i], z[i], seed)), Float.floatToRawIntBits(outX[i]), where);
                assertEquals(Float.floatToRawIntBits(domain.getZ(x[i], z[i], seed)), Float.floatToRawIntBits(outZ[i]), where);
            }
        }
    }

    @Test
    void everyRecipeAnswersAsItsPointSampler() {
        var batched = recipes(42);
        var pointwise = recipes(42);
        for (int r = 0; r < batched.size(); r++) {
            for (int round = 0; round < 80; round++) {
                scale = SCALES[random.nextInt(SCALES.length)];
                this.layout();
                this.compare(batched.get(r), pointwise.get(r), 0, "recipe " + r + " round " + round);
            }
        }
    }

    @Test
    void shapeSurvivesOnlyTheSameRecipeAndTheCompactedPositions() {
        var settings = new TerrainSettings.Terrain(1, 1, 1, 1);
        var detail = TerrainDetail.of(true, 5, 1);
        Noise ground = Noises.constant(0.25F);
        var plateau = Populators.makePlateau(new Seed(42), ground, settings, 1);
        var mountain = Populators.makeMountainChain(new Seed(35), ground, settings, 1, 1, true, false, 0.65F, detail);
        for (var recipe : List.of(plateau, mountain)) {
            Noise shape = RepeatedNoise.shapes(recipe.weirdness())[0];
            Noise shifted = Noises.warpPerlin(shape, 9, 15, 1, 7);
            Noise height = Noises.add(shifted, recipe.height());
            Noise other = Noises.add(shifted, Noises.shiftSeed(shape, 7));
            Noise curve = Noises.threshold(Noises.perlin(2, 7, 1), recipe.weirdness(), other, 0.5F);
            float[] values = new float[SIZE], spare = new float[SIZE];
            for (int i = 0; i < SIZE; i++) {
                x[i] = (i & 15) - 8;
                z[i] = (i >> 4) + 15;
            }
            batch.recipe(height, recipe.erosion(), curve, true);
            batch.eval(height, x, z, 0, SIZE, values);
            int ordinary = 0;
            for (int i = 0; i < SIZE; i++) {
                if (i % 3 == 0) continue;
                batch.compact(i, ordinary);
                x[ordinary] = x[i];
                z[ordinary++] = z[i];
            }
            batch.shapes(recipe.erosion(), curve, x, z, ordinary, values, spare);
            for (int i = 0; i < ordinary; i++) {
                assertEquals(Float.floatToRawIntBits(curve.compute(x[i], z[i], 0)), Float.floatToRawIntBits(spare[i]));
            }
        }
    }

    @Test
    void onlyNodesWithoutAMemoryAreRepeated() {
        var settings = new TerrainSettings.Terrain(1, 1, 1, 1);
        var ground = Noises.constant(0.25F);
        assertEquals(2, RepeatedNoise.in(Populators.makeBadlands(new Seed(42), ground, settings).height()).length, "hills and their warp");
        assertEquals(1, RepeatedNoise.in(Populators.makePlateau(new Seed(42), ground, settings, 1).height()).length, "valley");

        Noise plain = Noises.warpPerlin(Noises.perlin(1, 40, 2), 2, 30, 1, 8.0F);
        Noise cached = Noises.cache2d(plain);
        Noise aroundCache = Noises.mul(cached, Noises.perlin(3, 25, 1));
        assertEquals(0, RepeatedNoise.in(Noises.add(cached, Noises.shiftSeed(cached, 32))).length);
        assertEquals(0, RepeatedNoise.in(Noises.add(aroundCache, Noises.shiftSeed(aroundCache, 32))).length);
        var below = RepeatedNoise.in(Noises.cache2d(Noises.add(plain, Noises.abs(plain))));
        assertEquals(1, below.length);
        assertSame(plain, below[0]);
    }

    // The same node under another seed, on warped coordinates and at the active lanes of a branch.
    @Test
    void aRepeatedNodeIsKeptPerSeedAndPosition() {
        Noise node = Noises.warpPerlin(Noises.perlin(11, 60, 3), 12, 45, 2, 12.0F);
        Noise mask = Noises.map(Noises.clamp(Noises.perlin(13, 30, 1), 0.45F, 0.55F), 0.0F, 1.0F);
        Noise branch = Noises.add(node, Noises.warpPerlin(node, 14, 35, 1, 20.0F));
        Noise ridges = Noises.warpPerlin(Noises.perlinRidge(15, 50, 3), 16, 40, 1, 9.0F);
        Noise recipe = Noises.add(Noises.add(ridges, Noises.shiftSeed(ridges, 7)),
            Noises.add(node, Noises.mul(mask, Noises.add(branch, node))));
        assertTrue(RepeatedNoise.in(recipe).length >= 2);
        scale = 60;
        for (int round = 0; round < 400; round++) {
            this.layout();
            this.compare(recipe, recipe, 0, "round " + round);
        }
    }

    @Test
    void onlyTheStretchOfThisPeriodCanAddOctaves() {
        var stretched = TerrainDetail.of(true, 4, 1);
        assertEquals(Noises.perlin(7, 250, 3), stretched.perlin(7, 250, 1));
        assertEquals(Noises.perlin(7, 1000, 3), TerrainDetail.of(true, 1, 4).perlin(7, 1000, 1));
        assertEquals(Noises.perlin(7, 16, 3), stretched.perlin(7, 16, 3));
        assertEquals(Noises.perlin(7, 250, 1), TerrainDetail.of(true, 2, 0.5F).perlin(7, 250, 1));
        var large = TerrainDetail.of(true, 64, 1);
        assertEquals(Noises.perlin(7, 250, 5), large.perlin(7, 250, 1));
        assertEquals(Noises.perlin(7, 250, 8), large.perlin(7, 250, 6));
    }

    @Test
    void stretchedMountainsKeepTheNativeMemoAndShareTheirBatch() {
        for (int global : new int[] {4, 8, 32}) {
            int passes = global == 4 ? 2 : global == 8 ? 3 : 4;
            var settings = TestContexts.preset().terrain().mountains;
            settings.horizontalScale = global == 4 ? 1.0F : 2.0F;
            var detail = TerrainDetail.of(true, global, settings.horizontalScale);
            var ground = Noises.constant(0.25F);
            var seed = new Seed(42);
            var mountains = new ArrayList<>(List.of(Populators.mountainProfiles(seed, ground, settings, 1, true, false, 0.65F, detail)));
            mountains.add(Populators.makeMountainChain(seed, ground, settings, 1, 1, true, false, 0.65F, detail));
            n = SIZE;
            for (int i = 0; i < n; i++) {
                x[i] = (-2092 + i % 16) / (float) global;
                z[i] = (3856 + i / 16) / (float) global;
            }
            for (var recipe : mountains) {
                var cached = (Cache2d) ((Multiply) recipe.height()).input1();
                Noise surface = cached.noise();
                var erosion = (Erosion) ((Warp) surface).input();
                assertEquals(passes, erosion.octaves());
                var memo = (ErosionInputCache) erosion.input();
                if (recipe == mountains.getFirst()) {
                    var ridge = (ShiftSeed) ((Multiply) ((Warp) memo.source()).input()).input1();
                    // The 4x face stops at 80 blocks. The 8x face with a doubled period stops at 58.
                    assertEquals(global == 4 ? 5 : global == 8 ? 7 : 8, ((PerlinRidge) ridge.input()).octaves());
                }
                float[] out = compare(recipe.height(), recipe.height().mapAll(noise -> noise), 0, recipe.type().getName());
                for (int i = n - 1; i >= 0; i--) {
                    assertEquals(Float.floatToRawIntBits(out[i]), Float.floatToRawIntBits(recipe.height().compute(x[i], z[i], 0)));
                }
                assertEquals(passes, memo.threadStencils(2).length);
            }
        }
    }

    private Noise leaf(int kind) {
        scale = SCALES[random.nextInt(SCALES.length)];
        float frequency = 1.0F / scale, lacunarity = new float[] {2.0F, 2.35F, 1.0F, 0.7F}[random.nextInt(4)];
        float gain = new float[] {0.5F, 0.975F, 1.15F}[random.nextInt(3)];
        int octaves = 1 + random.nextInt(4), seed = random.nextInt();
        var curve = Interpolation.values()[random.nextInt(Interpolation.values().length)];
        return switch (kind) {
            case 0 -> new Perlin(seed, frequency, octaves, lacunarity, gain, curve);
            case 1 -> new Perlin2(seed, frequency, octaves, lacunarity, gain, curve);
            case 2 -> new PerlinRidge(frequency, octaves, lacunarity, gain, curve);
            case 3 -> new Billow(frequency, octaves, lacunarity, gain, curve);
            case 4 -> new Simplex(frequency, octaves, lacunarity, gain, curve);
            case 5 -> new Simplex2(frequency, octaves, lacunarity, gain, curve);
            case 6 -> new Cubic(frequency, octaves, lacunarity, gain);
            case 7 -> new WorleyEdge(frequency, 0.5F * (1 + random.nextInt(2)), EdgeFunction.values()[random.nextInt(5)],
                DistanceFunction.values()[random.nextInt(DistanceFunction.values().length)]);
            default -> {
                // The heights around a lane decide, so the input has to be rough at the size of the grid.
                scale = new int[] {8, 24, 128}[random.nextInt(3)];
                yield new Erosion(new ErosionInputCache(Noises.perlin(3, scale * 2, 2)), seed, 1 + random.nextInt(2), 0.65F, scale,
                    0.15F, 3.1F, 0.8F, Erosion.BlendMode.values()[random.nextInt(3)]);
            }
        };
    }

    /** Squares around a corner of the noise cells, lines, strewn lanes, positions off the block grid and very far ones. */
    private void layout() {
        int shape = random.nextInt(10);
        n = random.nextInt(3) == 0 ? 1 + random.nextInt(SIZE) : SIZE;
        float step = shape < 5 ? 1.0F : new float[] {0.37F, 4.0F, 12.0F, 64.0F, scale}[random.nextInt(5)];
        long reach = shape == 9 ? 30_000_000L : 4_000L;
        float left = scale * Math.round((random.nextFloat() * 2.0F - 1.0F) * reach / scale) - random.nextInt(18);
        float top = scale * Math.round((random.nextFloat() * 2.0F - 1.0F) * reach / scale) - random.nextInt(18);
        for (int i = 0; i < n; i++) {
            boolean strewn = shape == 8;
            x[i] = left + (strewn ? random.nextInt(4096) : i & 15) * step;
            z[i] = top + (strewn ? random.nextInt(4096) : i >> 4) * step;
        }
    }

    private float[] compare(Noise batched, Noise pointwise, int seed, String name) {
        var out = new float[SIZE];
        batch.begin(x, z, n);
        batch.eval(batched, x, z, seed, n, out);
        for (int i = 0; i < n; i++) {
            float expected = pointwise.compute(x[i], z[i], seed);
            assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(out[i]),
                name + " lane " + i + " of " + n + " at " + x[i] + ", " + z[i] + ": " + expected + " and " + out[i]);
        }
        return out;
    }

    private static List<Noise> recipes(int seed) {
        var settings = new TerrainSettings.Terrain(1, 1, 1, 1);
        var ground = Noises.constant(0.25F);
        var made = List.<TerrainPopulator>of(
            Populators.makeSteppe(new Seed(seed), ground, settings),
            Populators.makePlains(new Seed(seed), ground, settings, 1),
            Populators.makePlateau(new Seed(seed), ground, settings, 1),
            Populators.makeHills1(new Seed(seed), ground, settings, 1),
            Populators.makeHills2(new Seed(seed), ground, settings, 1),
            Populators.makeDales(new Seed(seed), ground, settings),
            Populators.makeBadlands(new Seed(seed), ground, settings),
            Populators.makeTorridonian(new Seed(seed), ground, settings),
            Populators.makeMountains(new Seed(seed), ground, settings, 1, 1, true, false),
            Populators.makeMountains2(new Seed(seed), ground, settings, 1, true, false),
            Populators.makeMountains3(new Seed(seed), ground, settings, 1, true, false));
        var result = new ArrayList<Noise>();
        for (var recipe : made) {
            result.add(recipe.height());
            result.add(recipe.weirdness());
        }
        return result;
    }
}
