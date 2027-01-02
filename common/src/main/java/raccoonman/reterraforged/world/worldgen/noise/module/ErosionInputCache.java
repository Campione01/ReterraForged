package raccoonman.reterraforged.world.worldgen.noise.module;

import java.util.Objects;

import com.mojang.serialization.MapCodec;

import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.EdgeFunction;
import raccoonman.reterraforged.world.worldgen.noise.function.Interpolation;

/**
 * Exact bounded child-query memo for the native fancy-mountain recipes. Native graph fields, spectral weights and noise
 * lookup tables must remain immutable while it is used; arbitrary external mutation of those internals is not supported.
 */
final class ErosionInputCache implements Noise {
    static final MapCodec<Noise> CODEC = Noise.DIRECT_CODEC
        .xmap(Noises::cacheErosionInput, ErosionInputCache::uncachedSource).fieldOf("value");
    // 128 sets of four entries, each set holding its four most recently used keys, the most recent first. On a preparation
    // lattice this misses about a quarter as often as 512 direct-mapped slots, in the same memory.
    private static final int WAYS = 4;
    private static final int SETS = 128;

    private final Noise source;
    private final ThreadLocal<State> cache = ThreadLocal.withInitial(State::new);
    private final ThreadLocal<Erosion.Stencil[]> stencils =
        ThreadLocal.withInitial(() -> new Erosion.Stencil[] {new Erosion.Stencil(), new Erosion.Stencil()});

    ErosionInputCache(Noise source) {
        this.source = Objects.requireNonNull(source);
    }

    static Noise create(Noise input) {
        return mountainOne(input) || mountainSurface(input) || mountainThree(input) ? new ErosionInputCache(input) : input;
    }

    @Override
    public float compute(float x, float z, int seed) {
        return this.compute(this.threadState(), x, z, seed);
    }

    State threadState() {
        return this.cache.get();
    }

    Erosion.Stencil[] threadStencils(int octaves) {
        Erosion.Stencil[] rows = this.stencils.get();
        if (rows.length < octaves) {
            int first = rows.length;
            rows = java.util.Arrays.copyOf(rows, octaves);
            for (int i = first; i < octaves; i++) rows[i] = new Erosion.Stencil();
            this.stencils.set(rows);
        }
        return rows;
    }

    float compute(State state, float x, float z, int seed) {
        int at = state.find(x, z, seed);
        if (at >= 0) return state.value(at);
        float value = this.source.compute(x, z, seed);
        state.put(x, z, seed, value);
        return value;
    }

    @Override
    public float minValue() {
        return this.source.minValue();
    }

    @Override
    public float maxValue() {
        return this.source.maxValue();
    }

    @Override
    public Noise mapAll(Visitor visitor) {
        // A visitor may replace a native child with a stateful node; retain its original traversal without the memo.
        return this.source.mapAll(visitor);
    }

    @Override
    public MapCodec<Noise> codec() {
        return CODEC;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ErosionInputCache cached && this.source.equals(cached.source);
    }

    @Override
    public int hashCode() {
        return this.source.hashCode();
    }

    Noise source() {
        return this.source;
    }

    private static Noise uncachedSource(Noise noise) {
        return noise instanceof ErosionInputCache cached ? cached.source : noise;
    }

    private static long coordinates(float x, float z) {
        return ((long) Float.floatToRawIntBits(x) << 32) | Integer.toUnsignedLong(Float.floatToRawIntBits(z));
    }

    private static int slot(long coordinates, int seed) {
        long mixed = coordinates ^ (Integer.toUnsignedLong(seed) * 0x9E3779B97F4A7C15L);
        mixed = (mixed ^ (mixed >>> 33)) * 0xFF51AFD7ED558CCDL;
        mixed = (mixed ^ (mixed >>> 33)) * 0xC4CEB9FE1A85EC53L;
        return (int) (mixed ^ (mixed >>> 33)) & (SETS - 1);
    }

    private static boolean mountainOne(Noise input) {
        return input instanceof Warp warp && Domains.isTerrainSelectorWarp(warp.domain())
            && warp.input() instanceof Multiply height
            && ridge(height.input1(), 2.35F, 1.15F)
            && perlinAlpha(height.input2(), 4, 0.075F);
    }

    /** The shared un-eroded surface of mountains 2 and 3. */
    private static boolean mountainSurface(Noise input) {
        return input instanceof Power power && same(power.power(), 1.1F)
            && power.input() instanceof Multiply surface
            && surface.input2() instanceof Alpha ridgeAlpha && constant(ridgeAlpha.alpha(), 0.37F)
            && ridge(ridgeAlpha.input(), 2.0F, 0.975F)
            && surface.input1() instanceof Multiply blurred
            && perlinAlpha(blurred.input2(), 1, 0.025F)
            && blurred.input1() instanceof Clamp outer && bounds(outer, 0.0F, 1.0F)
            && outer.input() instanceof Warp warp && Domains.isTerrainSelectorWarp(warp.domain())
            && warp.input() instanceof Clamp inner && bounds(inner, 0.0F, 1.0F)
            && inner.input() instanceof Multiply scaled && constant(scaled.input2(), 1.2F)
            && scaled.input1() instanceof ShiftSeed shifted && shifted.input() instanceof WorleyEdge edge
            && edge.edgeFunction() == EdgeFunction.DISTANCE_2 && edge.distanceFunction() == DistanceFunction.EUCLIDEAN
            && same(edge.distance(), 1.0F) && positiveFinite(edge.frequency());
    }

    private static boolean mountainThree(Noise input) {
        return input instanceof AdvancedTerrace terrace && mountainSurface(terrace.source())
            && terrace.modulation() instanceof Multiply modulation && perlin(modulation.input1(), 1)
            && constant(modulation.input2(), 0.5F)
            && terrace.mask() instanceof Map mask && constant(mask.from(), 0.0F) && constant(mask.to(), 1.0F)
            && mask.alpha() instanceof Clamp clamped && bounds(clamped, 0.5F, 0.95F) && perlin(clamped.input(), 1)
            && constant(terrace.slope(), 0.45F) && same(terrace.blendMin(), 0.2F) && same(terrace.blendMax(), 0.45F)
            && terrace.steps() == 24 && terrace.octaves() == 1;
    }

    private static boolean perlinAlpha(Noise input, int octaves, float amount) {
        return input instanceof Alpha alpha && constant(alpha.alpha(), amount) && perlin(alpha.input(), octaves);
    }

    // Detail may add up to four octaves to the same pure leaf, without changing the rest of its recipe.
    private static boolean perlin(Noise input, int octaves) {
        return input instanceof Perlin perlin && perlin.octaves() >= octaves && perlin.octaves() <= octaves + 4
            && perlin.interpolation() == Interpolation.CURVE3 && same(perlin.lacunarity(), 2.0F) && same(perlin.gain(), 0.5F)
            && positiveFinite(perlin.frequency()) && Float.isFinite(perlin.min()) && Float.isFinite(perlin.max());
    }

    private static boolean ridge(Noise input, float lacunarity, float gain) {
        return input instanceof ShiftSeed shifted && shifted.input() instanceof PerlinRidge ridge && ridge.octaves() >= 4 && ridge.octaves() <= 8
            && ridge.interpolation() == Interpolation.CURVE3 && same(ridge.lacunarity(), lacunarity) && same(ridge.gain(), gain)
            && positiveFinite(ridge.frequency()) && Float.isFinite(ridge.min()) && Float.isFinite(ridge.max())
            && ridge.spectralWeights() != null && ridge.spectralWeights().length == ridge.octaves();
    }

    private static boolean bounds(Clamp clamp, float min, float max) {
        return constant(clamp.min(), min) && constant(clamp.max(), max);
    }

    private static boolean constant(Noise input, float value) {
        return input instanceof Constant constant && same(constant.value(), value);
    }

    private static boolean same(float a, float b) {
        return Float.floatToRawIntBits(a) == Float.floatToRawIntBits(b);
    }

    private static boolean positiveFinite(float value) {
        return value > 0.0F && Float.isFinite(value);
    }

    // Primitive-only state cannot retain the source graph after its ThreadLocal key is collected.
    static final class State {
        // Per entry the coordinates, then the seed and the value's raw bits. An empty entry holds a key of another set, which
        // no query of its own set can equal.
        private final long[] table = new long[2 * WAYS * SETS];

        State() {
            for (int set = 0; set < SETS; set++) {
                long empty = 0;
                while (slot(empty, 0) == set) empty++;
                for (int way = 0; way < WAYS; way++) this.table[(set * WAYS + way) * 2] = empty;
            }
        }

        /** The place of a remembered value, now the most recent of its set, or -1. */
        int find(float x, float z, int seed) {
            long coordinates = coordinates(x, z);
            int first = slot(coordinates, seed) * (2 * WAYS);
            for (int at = first; at < first + 2 * WAYS; at += 2) {
                long entry = this.table[at + 1];
                if (this.table[at] == coordinates && (int) (entry >>> 32) == seed) {
                    if (at != first) {
                        System.arraycopy(this.table, first, this.table, first + 2, at - first);
                        this.table[first] = coordinates;
                        this.table[first + 1] = entry;
                    }
                    return first;
                }
            }
            return -1;
        }

        float value(int place) {
            return Float.intBitsToFloat((int) this.table[place + 1]);
        }

        /** Remembers a value that find did not have, instead of the oldest of its set. */
        void put(float x, float z, int seed, float value) {
            long coordinates = coordinates(x, z);
            int first = slot(coordinates, seed) * (2 * WAYS);
            System.arraycopy(this.table, first, this.table, first + 2, 2 * WAYS - 2);
            this.table[first] = coordinates;
            this.table[first + 1] = ((long) seed << 32) | Integer.toUnsignedLong(Float.floatToRawIntBits(value));
        }
    }
}
