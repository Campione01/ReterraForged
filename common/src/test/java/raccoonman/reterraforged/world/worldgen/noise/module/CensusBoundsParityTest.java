package raccoonman.reterraforged.world.worldgen.noise.module;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Random;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.data.worldgen.preset.settings.TerrainSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Populators;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;
import raccoonman.reterraforged.world.worldgen.util.Seed;

/** The census bounds without an object per operation against the loops they replaced. */
class CensusBoundsParityTest {
    private static final int[] SIDES = {1, 4, 8, 16, 32};
    private static final int[] SCALES = {10, 20, 24, 40, 125, 250, 610};
    private static final float[] LACUNARITIES = {1, 2, 2.35F, 3.75F}, GAINS = {0.5F, 1, 1.15F, 0.975F, -0.5F};

    private final AffineWork work = new AffineWork();
    private final AffineBox tile = new AffineBox(work);
    private final AffineForm out = new AffineForm();
    private final RAA2D.Work before = new RAA2D.Work();
    private final OriginalBoundsOracle original = new OriginalBoundsOracle();
    private final Random random = new Random(1189627736);

    @Test
    void everyAffineOctaveLoopKeepsItsBits() {
        int finite = 0, sloped = 0, count = 40_000;
        for (int i = 0; i < count; i++) {
            var box = this.box();
            int seed = random.nextInt(), octaves = 1 + random.nextInt(5);
            float frequency = 1.0F / pick(SCALES), lacunarity = pick(LACUNARITIES), gain = pick(GAINS);
            var curve = i % 5 == 0 ? Interpolation.CURVE4 : Interpolation.CURVE3;
            int quintic = i % 5 == 0 ? 3 : 0;
            Noise noise;
            RAA2D expected;
            switch (i % 8) {
                case 0, 1 -> {
                    var n = new Perlin(seed, frequency, octaves, lacunarity, gain, curve);
                    noise = n;
                    expected = original.octaves(box, seed, frequency, octaves, lacunarity, gain, n.min(), n.max(), 1 + quintic);
                }
                case 2, 3 -> {
                    var n = new Perlin2(seed, frequency, octaves, lacunarity, gain, curve);
                    noise = n;
                    expected = original.octaves(box, seed, frequency, octaves, lacunarity, gain, n.min(), n.max(), 2 + quintic);
                }
                case 4 -> {
                    var n = new Simplex(frequency, octaves, lacunarity, gain, curve);
                    noise = n;
                    expected = original.octaves(box, 7, frequency, octaves, lacunarity, gain, n.min(), n.max(), 0);
                }
                case 5 -> {
                    var n = new PerlinRidge(frequency, octaves, lacunarity, gain, curve);
                    noise = n;
                    expected = original.ridge(box.scale(frequency), 7, octaves, lacunarity, gain, n.spectralWeights(),
                        n.min(), n.max(), 1 + quintic, false);
                }
                case 6 -> {
                    var n = new SimplexRidge(frequency, octaves, lacunarity, gain, curve);
                    noise = n;
                    expected = original.ridge(box.scale(frequency), 7, octaves, lacunarity, gain, n.spectralWeights(),
                        n.min(), n.max(), 3, false);
                }
                default -> {
                    var n = new Billow(frequency, octaves, lacunarity, gain, curve);
                    noise = n;
                    expected = original.ridge(box.scale(frequency), 7, octaves, lacunarity, gain, n.spectralWeights(),
                        n.min(), n.max(), 1 + quintic, true);
                }
            }
            var actual = AffineNoise.of(noise, this.tile(box), 7, out);
            same(expected, actual, () -> noise + " over " + box);
            if (actual.finite()) finite++;
            if (actual.u() != 0 || actual.v() != 0) sloped++;
        }
        assertTrue(finite > count / 2 && sloped > count / 10, finite + " finite and " + sloped + " sloped bounds");
    }

    @Test
    void everyOperationKeepsItsBits() {
        AffineForm t = new AffineForm(), other = new AffineForm();
        for (int i = 0; i < 300_000; i++) {
            RAA2D a = this.operand(), b = random.nextInt(16) == 0 ? a : this.operand();
            var weight = random.nextInt(8) == 0 ? b : new RAA2D(random.nextFloat(), 0.2F * random.nextFloat(), 0.1F * random.nextFloat(), 0.05F * random.nextFloat());
            float k = switch (random.nextInt(4)) { case 0 -> 1; case 1 -> 0; default -> b.c(); };
            float low = Math.min(a.c(), k), high = low + Math.abs(b.u());
            fill(other, b);
            fill(t, weight);
            int side = 4 << random.nextInt(3), step = random.nextInt(9);
            var expected = switch (i % 24) {
                case 0 -> a.plus(b);
                case 1 -> a.minus(b);
                case 2 -> a.plus(RAA2D.point(k));
                case 3 -> a.minus(RAA2D.point(k));
                case 4 -> RAA2D.point(k).minus(a);
                case 5 -> a.times(k);
                case 6 -> a.divide(k);
                case 7, 8 -> a.times(b);
                case 9 -> a.square();
                case 10 -> a.abs();
                case 11 -> a.min(b);
                case 12 -> a.max(b);
                case 13 -> a.hull(new RAA2D(b.c(), b.u(), b.v(), b.r()));
                case 14 -> a.hull(new RAA2D(low, high));
                case 15 -> a.intersect(b);
                case 16 -> a.intersect(new RAA2D(low, high));
                case 17 -> a.clamp(low, high);
                case 18 -> a.map(low, high, high - low);
                case 19, 20 -> a.blend(b, weight);
                case 21 -> RAA2D.hermite(weight);
                case 22 -> a.child(step, 1, 32, side);
                default -> a.widen(Math.abs(k));
            };
            fill(out, i % 24 == 21 ? weight : a);
            var actual = switch (i % 24) {
                case 0 -> out.plus(other);
                case 1 -> out.minus(other);
                case 2 -> out.plus(k);
                case 3 -> out.minus(k);
                case 4 -> out.subtractFrom(k);
                case 5 -> out.times(k);
                case 6 -> out.divide(k);
                case 7, 8 -> out.times(other);
                case 9 -> out.square();
                case 10 -> out.abs();
                case 11 -> out.min(other);
                case 12 -> out.max(other);
                case 13 -> out.hull(other);
                case 14 -> out.hull(low, high);
                case 15 -> out.intersect(other);
                case 16 -> out.intersect(low, high);
                case 17 -> out.clamp(low, high);
                case 18 -> out.map(low, high, high - low);
                case 19, 20 -> out.blend(other, t, work);
                case 21 -> out.hermite(work);
                case 22 -> out.child(step, 1, 32, side);
                default -> out.widen(Math.abs(k));
            };
            int at = i;
            same(expected, actual, () -> "operation " + at % 24 + " on " + a + ", " + b + ", " + weight + ", " + k);
            same(b, other, () -> "operand of operation " + at % 24);
            same(weight, t, () -> "weight of operation " + at % 24);
            assertEquals(0, work.mark());
        }
    }

    @Test
    void theTwoCoastAxesKeepTheirBits() {
        var spectrum = new AffineSpectrum();
        var last = original.new Spectrum();
        for (int i = 0; i < 5_000; i++) {
            var box = this.box();
            int octaves = 1 + random.nextInt(5);
            float frequency = 1.0F / pick(SCALES), lacunarity = pick(LACUNARITIES), gain = pick(GAINS);
            var a = new Perlin2(random.nextInt(), frequency, octaves, lacunarity, gain, Interpolation.CURVE3);
            var b = new Perlin2(random.nextInt(), frequency, octaves, lacunarity, gain, Interpolation.CURVE3);
            spectrum.begin(this.tile(box), a, b, 40);
            last.begin(box, a, b, 40);
            for (int count : new int[] {random.nextInt(octaves + 1), octaves}) {
                var expected = last.extend(count);
                var actual = spectrum.extend(count, new AffineBox(work));
                same(expected.x(), actual.x(), () -> a + " x over " + box);
                same(expected.z(), actual.z(), () -> b + " z over " + box);
            }
        }
    }

    @Test
    void theTwoAxesOfAWarpEqualTwoSingleNodes() {
        var other = new AffineForm();
        for (int i = 0; i < 10_000; i++) {
            var box = this.box();
            int octaves = 1 + random.nextInt(4);
            float frequency = 1.0F / pick(SCALES), lacunarity = pick(LACUNARITIES), gain = pick(GAINS);
            var x = Noises.map(new Perlin(random.nextInt(), frequency, octaves, lacunarity, gain, Interpolation.CURVE3), -0.5F, 0.5F);
            var z = Noises.map(new Perlin(random.nextInt(), frequency, octaves, lacunarity, gain, Interpolation.CURVE3), -0.5F, 0.5F);
            AffineNoise.axes(x, z, this.tile(box), 0, out, other);
            same(OriginalAffineNoise.of(x, box, 0), out, () -> x + " over " + box);
            same(OriginalAffineNoise.of(z, box, 0), other, () -> z + " over " + box);
        }
    }

    @Test
    void everyIntervalOctaveLoopKeepsItsEnds() {
        int narrow = 0, count = 60_000;
        for (int i = 0; i < count; i++) {
            int seed = random.nextInt(), octaves = 1 + random.nextInt(5), form = i % 4, side = pick(SIDES);
            float frequency = 1.0F / pick(SCALES), lacunarity = pick(LACUNARITIES), gain = pick(GAINS);
            float x = this.origin(), z = this.origin();
            var box = new OriginalNoiseRange.Box(new OriginalNoiseRange(x, x + side - 1), new OriginalNoiseRange(z, z + side - 1));
            Noise noise;
            float min, max;
            switch (form) {
                case 0 -> {
                    var n = new Simplex(frequency, octaves, lacunarity, gain, Interpolation.CURVE3);
                    noise = n;
                    min = n.min();
                    max = n.max();
                }
                case 1 -> {
                    var n = new Perlin(seed, frequency, octaves, lacunarity, gain, Interpolation.CURVE3);
                    noise = n;
                    min = n.min();
                    max = n.max();
                }
                case 2 -> {
                    var n = new Perlin2(seed, frequency, octaves, lacunarity, gain, Interpolation.CURVE3);
                    noise = n;
                    min = n.min();
                    max = n.max();
                }
                default -> {
                    var n = new Simplex2(frequency, octaves, lacunarity, gain, Interpolation.CURVE3);
                    noise = n;
                    min = n.min();
                    max = n.max();
                }
            }
            var expected = OriginalBoundsOracle.Ranges.range(box, seed, frequency, octaves, lacunarity, gain, min, max, form);
            long actual = NoiseRange.bound(noise, NoiseRange.of(x, x + side - 1), NoiseRange.of(z, z + side - 1), seed);
            same(expected, actual, () -> noise + " over " + box);
            if (NoiseRange.finite(actual) && NoiseRange.hi(actual) - NoiseRange.lo(actual) < 0.5F) narrow++;
        }
        assertTrue(narrow > count / 10, narrow + " narrow bounds");
    }

    @Test
    void everyTerrainRangeKeepsItsEnds() {
        int narrow = 0, unknown = 0, count = 1_500;
        var recipes = recipes();
        for (var recipe : recipes) {
            for (int i = 0; i < count; i++) {
                int seed = random.nextInt(8) == 0 ? random.nextInt() : 0;
                float side = pick(SIDES) - 1, x = this.origin(), z = this.origin();
                boolean local = i % 3 != 0;
                if (i % 16 == 0) z = Float.POSITIVE_INFINITY;
                var box = new OriginalNoiseRange.Box(new OriginalNoiseRange(x, x + side), new OriginalNoiseRange(z, z + side));
                var expected = OriginalNoiseRange.terrain(recipe, box, seed, local);
                long actual = TerrainNoiseBounds.of(recipe, NoiseRange.of(x, x + side), NoiseRange.of(z, z + side), seed, local);
                same(expected, actual, () -> recipe + " over " + box);
                if (!NoiseRange.finite(actual)) unknown++;
                else if (NoiseRange.hi(actual) - NoiseRange.lo(actual) < 0.25F) narrow++;
            }
        }
        int all = recipes.length * count;
        assertTrue(narrow > all / 8 && unknown > all / 16, narrow + " narrow and " + unknown + " unknown bounds of " + all);
    }

    private static Noise[] recipes() {
        TestContexts.bootstrapMinecraft();
        var settings = new TerrainSettings.Terrain(1, 1, 1, 1);
        var ground = Noises.constant(0.25F);
        var hills = Noises.perlin(3, 90, 3);
        var edge = Noises.warpPerlin(Noises.worleyEdge(11, 700, EdgeFunction.DISTANCE_2_ADD, DistanceFunction.EUCLIDEAN), 12, 333, 2, 250);
        return new Noise[] {
            Populators.makeSteppe(new Seed(42), ground, settings).height(),
            Populators.makePlains(new Seed(42), ground, settings, 1).height(),
            Populators.makeHills1(new Seed(42), ground, settings, 1).height(),
            Populators.makeHills2(new Seed(42), ground, settings, 1).height(),
            Populators.makeDales(new Seed(42), ground, settings).height(),
            Populators.makePlateau(new Seed(42), ground, settings, 1).height(),
            Populators.makeBadlands(new Seed(42), ground, settings).height(),
            Populators.makeTorridonian(new Seed(42), ground, settings).height(),
            Populators.makeMountains(new Seed(42), ground, settings, 1, 1, true, false).height(),
            Populators.makeMountains2(new Seed(42), ground, settings, 1, true, false).height(),
            Populators.makeMountains3(new Seed(42), ground, settings, 1, true, false).height(),
            // The selector of the mountain chains, the masks of the islands and the nodes that no recipe has.
            Noises.map(Noises.clamp(Noises.curve(edge, Interpolation.CURVE3), 0, 0.9F), 0, 1),
            Noises.clamp(Noises.warpPerlin(Noises.warpPerlin(Noises.simplex(5, 120, 3), 9, 80, 2, 30), 10, 40, 1, 12), 0, 1),
            Noises.powCurve(Noises.perlinRidge(7, 60, 3, 2.4F, 0.9F), 1.8F),
            Noises.max(Noises.invert(hills), Noises.frequency(Noises.simplex2(6, 200, 2), 0.5F, 2)),
            Noises.threshold(hills, Noises.abs(Noises.add(hills, -0.5F)), Noises.perlin2(8, 70, 2), 0.5F),
            Noises.warp(Noises.simplexRidge(9, 150, 2), Domains.add(Domains.domainPerlin(4, 60, 2, 20), Domains.direct())),
            Noises.warp(hills, Domains.compound(Domains.domainSimplex(4, 60, 2, 20), Domains.direction(hills, Noises.constant(3)))),
        };
    }

    /** With the nodes that only the affine bounds follow. */
    private static Noise[] affineRecipes() {
        var known = recipes();
        var hills = Noises.perlin(3, 90, 3);
        Noise[] more = {
            Noises.steps(hills, 5, 0.1F, 0.7F, Interpolation.CURVE3),
            Noises.advancedTerrace(hills, Noises.perlin2(8, 70, 2), Noises.simplex(5, 120, 1), Noises.constant(0.4F), 0.2F, 0.7F, 6, 2),
            Noises.min(Noises.cubic(4, 60, 3), Noises.boost(Noises.billow(7, 50, 3))),
            Noises.blend(Noises.worleyEdge(11, 90), hills, Noises.pow(hills, 1.5F), 0.4F, 0.3F),
            Noises.erosion(hills, 5, 2, 0.6F, 128, 0.15F, 3.1F, 0.8F, Erosion.BlendMode.CONSTANT),
            deepChain(hills),
        };
        var all = Arrays.copyOf(known, known.length + more.length);
        System.arraycopy(more, 0, all, known.length, more.length);
        return all;
    }

    /** Holds more forms and boxes at once than the two stacks of AffineWork keep: 48 forms and 8 boxes before its leaf. */
    private static Noise deepChain(Noise leaf) {
        var alpha = Noises.simplex(5, 400, 1);
        var other = Noises.perlin2(8, 300, 2);
        var chain = leaf;
        for (int i = 0; i < 20; i++) chain = Noises.blend(alpha, other, chain, 0.5F, 2);
        // The upper operand reads the box again after the chain has taken its own.
        for (int i = 0; i < 8; i++) chain = Noises.blend(alpha, Noises.frequency(chain, 0.9F), other, 0.5F, 2);
        return chain;
    }

    // The sign of a zero end reaches no comparison and no other value.
    private static void same(OriginalNoiseRange expected, long actual, Supplier<String> where) {
        assertEquals(expected.lo() + 0.0F, NoiseRange.lo(actual) + 0.0F, () -> "Low of " + where.get());
        assertEquals(expected.hi() + 0.0F, NoiseRange.hi(actual) + 0.0F, () -> "High of " + where.get());
    }

    // The old graph evaluates every use of a node, so a remembered warp or product meets a fresh one.
    @Test
    void everyAffineRecipeKeepsItsBitsAlsoWhenItIsRemembered() {
        int finite = 0, reseeds = 0, count = 150;
        var recipes = affineRecipes();
        for (var recipe : recipes) {
            for (int i = 0; i < count; i++) {
                var old = this.box();
                var box = this.tile(old);
                var expected = OriginalAffineNoise.of(recipe, old, 0);
                same(expected, AffineNoise.of(recipe, box, 0, out), () -> recipe + " over " + old);
                same(expected, AffineNoise.of(recipe, box, 0, out), () -> recipe + " again over " + old);
                var reseeded = OriginalAffineNoise.of(recipe, old, 7);
                same(reseeded, AffineNoise.of(recipe, box, 7, out), () -> recipe + " with another seed over " + old);
                assertEquals(0, work.mark());
                if (expected.finite()) finite++;
                if (reseeded.c() != expected.c()) reseeds++;
            }
        }
        int all = recipes.length * count;
        assertTrue(finite > all / 2 && reseeds > all / 16, finite + " finite bounds and " + reseeds + " that depend on the seed of " + all);
    }

    private RAA2D.Box box() {
        if (random.nextInt(4) != 0) {
            return RAA2D.Box.blocks((int) this.origin(), (int) this.origin(), pick(SIDES), before);
        }
        return new RAA2D.Box(this.form(), this.form(), before);
    }

    /** The same coordinates in the lane's box. */
    private AffineBox tile(RAA2D.Box box) {
        AffineForm x = new AffineForm(), z = new AffineForm();
        fill(x, box.x());
        fill(z, box.z());
        return tile.set(x, z);
    }

    private static void fill(AffineForm form, RAA2D a) {
        form.c = a.c();
        form.u = a.u();
        form.v = a.v();
        form.r = a.r();
    }

    private RAA2D form() {
        float span = (float) Math.scalb(1.0, random.nextInt(12) - 6);
        return new RAA2D(this.origin(), span * (random.nextFloat() * 2 - 1), span * (random.nextFloat() * 2 - 1),
            random.nextInt(3) == 0 ? 0 : span * random.nextFloat() * 0.25F);
    }

    private RAA2D operand() {
        return switch (random.nextInt(12)) {
            case 0 -> RAA2D.UNKNOWN;
            case 1 -> RAA2D.UNIT;
            case 2 -> RAA2D.point(random.nextInt(3) - 1);
            case 3 -> new RAA2D(Float.MAX_VALUE, random.nextFloat(), 0, 0);
            case 4, 5, 6 -> this.form();
            default -> new RAA2D(random.nextFloat() * 2 - 0.5F, random.nextFloat() - 0.5F, random.nextFloat() * 0.25F, random.nextFloat() * 0.25F);
        };
    }

    // Mostly near the origin, where negative and integral lattice coordinates meet, and some at the certified limit.
    private float origin() {
        int reach = 1 << (4 + random.nextInt(random.nextInt(8) == 0 ? 22 : 13));
        return random.nextInt(2 * reach) - reach;
    }

    private int pick(int[] values) {
        return values[random.nextInt(values.length)];
    }

    private float pick(float[] values) {
        return values[random.nextInt(values.length)];
    }

    private static void same(RAA2D expected, AffineForm actual, Supplier<String> where) {
        boolean equal = Float.floatToIntBits(expected.c()) == Float.floatToIntBits(actual.c())
            && Float.floatToIntBits(expected.u()) == Float.floatToIntBits(actual.u())
            && Float.floatToIntBits(expected.v()) == Float.floatToIntBits(actual.v())
            && Float.floatToIntBits(expected.r()) == Float.floatToIntBits(actual.r());
        assertTrue(equal, () -> where.get() + ": expected " + expected + " but was " + actual);
    }
}
