package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/**
 * The default overworld StrataRule candidate at the original, pre-erosion WORLD_SURFACE_WG height.
 * This snapshots the built-in tag order and the preset noise graph without bootstrapping registries.
 * Eligibility, biome exclusions, surface cover and later deposits belong to the caller.
 * A sampler is immutable and shared across workers. Only a reused column is worker-owned.
 */
public final class NativeStrata {
    public static final int DEFAULT_SCALE = 600;

    /** Use the values actually retained by the solver and reader, including normalized JVM options. */
    public record Model(double hardRate, boolean weakRetreat, String sideCut, boolean layered) {
        public static Model active() {
            return new Model(StreamPowerIncision.Geology.HARD_RATE, BankCapacity.WEAK_RETREAT,
                DryBankCut.MODE.name() + (DryBankCut.VERTICES < 0 ? "" : "/" + DryBankCut.VERTICES), layeredIncision());
        }
    }

    public static boolean layeredIncision() {
        return Boolean.parseBoolean(System.getProperty("rtf.fluvial.layeredIncision", "true"));
    }
    private static final int BASE_SEED = 1234153;
    private static final int MAX_LAYERS = 1 + 2 + 2 + 30;

    public enum Material {
        DIRT(0), COARSE_DIRT(0), SAND(0), GRAVEL(0), CLAY(0),
        GRANITE(2), ANDESITE(2), STONE(1), DIORITE(2);

        private final int kind;

        Material(int kind) {
            this.kind = kind;
        }

        /** Loose material (0), ordinary rock (1) or hard rock (2). */
        public int kind() {
            return kind;
        }
    }

    // PresetSurfaceRuleData.makeStrataRule and RTFBlockTagsProvider.addTags, in draw order.
    private record Group(int minLayers, int maxLayers, float minDepth, float maxDepth, Material... blocks) {}
    private static final Group[] GROUPS = {
        new Group(0, 1, 0.10F, 0.25F, Material.DIRT, Material.COARSE_DIRT),
        new Group(0, 2, 0.05F, 0.15F, Material.SAND, Material.GRAVEL),
        new Group(0, 2, 0.05F, 0.10F, Material.CLAY),
        new Group(10, 30, 0.10F, 1.50F, Material.GRANITE, Material.ANDESITE, Material.STONE, Material.DIORITE)
    };

    private static final List<List<String>> DEFAULT_TAGS = Arrays.stream(GROUPS).map(group ->
        Arrays.stream(group.blocks).map(m -> "minecraft:" + m.name().toLowerCase(Locale.ROOT)).toList()).toList();

    /** Tag entries are registry names in draw order, captured once, outside the worker pool. */
    public record Input(long seed, int scale, List<List<String>> tags, boolean defaults) {
        public Input {
            if (scale < 4) throw new IllegalArgumentException("strata scale / 4 must be positive");
            tags = tags.stream().map(List::copyOf).toList();
            if (tags.size() != GROUPS.length || tags.stream().anyMatch(List::isEmpty))
                throw new IllegalArgumentException("incomplete native strata tags");
            if (defaults && !DEFAULT_TAGS.equals(tags)) throw new IllegalArgumentException("inconsistent strata source");
        }

        public static Input defaults(long seed, int scale) {
            return new Input(seed, scale, DEFAULT_TAGS, true);
        }

        /** Normalize preset inputs at the registry boundary. The standalone sampler also supports small test scales. */
        public static Input snapshot(long seed, int requestedScale, List<List<String>> groups, Consumer<String> warning) {
            int scale = Math.clamp(requestedScale, 50, 1000); // MiscellaneousPage's strata region slider
            if (scale != requestedScale) {
                warning.accept("Native strata region size " + requestedScale + " outside 50..1000, using " + scale);
            }
            if (groups.stream().allMatch(List::isEmpty)) return defaults(seed, scale);
            if (groups.size() != GROUPS.length || groups.stream().anyMatch(List::isEmpty)) {
                warning.accept("Incomplete native strata tags (soil, sediment, clay, rock) "
                    + groups.stream().map(List::size).toList() + ", using all four built-in groups");
                return defaults(seed, scale);
            }
            return new Input(seed, scale, groups, false);
        }

        public boolean standardLayout() {
            return scale == DEFAULT_SCALE && tags.equals(DEFAULT_TAGS);
        }

        public String receipt() {
            return "seed=" + seed + " scale=" + scale + " tags=" + (defaults ? "defaults" : "registry")
                + " order=" + String.join("/", tags.stream().map(tag -> String.join(",", tag)).toList());
        }
    }

    private static Material material(String id, int group) {
        for (Material m : Material.values()) {
            if (id.equals("minecraft:" + m.name().toLowerCase(Locale.ROOT))) return m;
        }
        return group == GROUPS.length - 1 ? Material.STONE : Material.DIRT;
    }

    private record Recipe(Material[] blocks, String[] ids, float[] weights) {}
    private final Recipe[] recipes = new Recipe[100];
    private final int selectorSeed;
    private final float frequency;
    private final float warpFrequency;
    private final float warpDistance;

    public NativeStrata(long seed, int scale) {
        this(Input.defaults(seed, scale));
    }

    public NativeStrata(Input input) {
        int scale = input.scale;
        long seed = input.seed;
        selectorSeed = (int) seed + BASE_SEED;
        frequency = 1.0F / scale;
        warpFrequency = 1.0F / (scale / 4);
        warpDistance = scale / 2.0F;
        var draws = Draws.world(seed).fork("reterraforged:geology").fork("reterraforged:overworld_strata");
        Material[][] materials = new Material[GROUPS.length][];
        for (int i = 0; i < GROUPS.length; i++) {
            int group = i;
            materials[i] = input.tags.get(i).stream().map(id -> material(id, group)).toArray(Material[]::new);
        }
        for (int i = 0; i < recipes.length; i++) recipes[i] = recipe(draws, input, materials);
    }

    public Column column(int x, int z, int top) {
        return column(x, z, top, new Column());
    }

    /** Fill and return the caller's scratch column. The top is the highest occupied Y, including water. */
    public Column column(int x, int z, int top, Column out) {
        Recipe recipe = recipes[select(x, z)];
        out.blocks = recipe.blocks;
        out.ids = recipe.ids;
        layers(recipe, x, z, top, out.boundaries, 0);
        return out;
    }

    /** A channel head checks just the bed. It need not retain a column of layer boundaries. */
    Material blockAt(int x, int z, int top, int bed) {
        Recipe recipe = recipes[select(x, z)];
        return recipe.blocks[layers(recipe, x, z, top, null, bed)];
    }

    private int layers(Recipe recipe, int x, int z, int top, int[] boundaries, int bed) {
        // Perlin.compute uses its constructor seed and ignores the per-group and per-layer
        // shifts. Evaluate once, but keep each float multiplication before normalizing.
        float field = perlin(x * frequency, z * frequency, BASE_SEED + 3, 3);
        float sum = 0.0F;
        for (float weight : recipe.weights) sum += field * weight;
        int y = top;
        for (int i = 0; i < recipe.weights.length; i++) {
            y -= Math.round((field * recipe.weights[i] / sum) * top);
            if (boundaries != null) boundaries[i] = y;
            else if (bed > y) return i;
        }
        return recipe.blocks.length - 1;
    }

    /** Fill with column(x, z, top, out) before querying. Layer indices run from the surface down. */
    public static final class Column {
        private final int[] boundaries = new int[MAX_LAYERS];
        private Material[] blocks;
        private String[] ids;

        /** Exact registry name, including data pack additions outside the built-in mechanical classes. */
        public String blockId(int y) {
            return ids[layer(y)];
        }

        public Material block(int y) {
            return blocks[layer(y)];
        }

        public int kind(int y) {
            return block(y).kind;
        }

        /** Exclusive lower bound. The last layer also supplies the fallback below the stack. */
        public int lower(int y) {
            int i = layer(y);
            return i == blocks.length - 1 ? Integer.MIN_VALUE : boundaries[i];
        }

        private int layer(int y) {
            int last = blocks.length - 1;
            for (int i = 0; i < last; i++) {
                if (y > boundaries[i]) return i;
            }
            return last;
        }

        public int layerCount() {
            return blocks.length;
        }

        public Material materialAt(int index) {
            return blocks[index];
        }

        /** Raw StrataRule depth buffer, including zero-thickness layers and the last calculated boundary. */
        public int boundary(int index) {
            return boundaries[Objects.checkIndex(index, blocks.length)];
        }
    }

    private static Recipe recipe(Draws draws, Input input, Material[][] materials) {
        String[] ids = new String[MAX_LAYERS];
        Material[] blocks = new Material[MAX_LAYERS];
        float[] weights = new float[MAX_LAYERS];
        int count = 0;
        for (int g = 0; g < GROUPS.length; g++) {
            Group group = GROUPS[g];
            int layers = group.minLayers + NoiseUtil.round(draws.fraction() * (group.maxLayers - group.minLayers));
            draws.next(); // Group seed is consumed even for an empty group.
            int previous = -1;
            for (int i = 0; i < layers; i++) {
                int index = draws.index(materials[g].length);
                for (int retry = 0; retry < 3 && index == previous; retry++) index = draws.index(materials[g].length);
                if (index == previous) continue;
                previous = index;
                blocks[count] = materials[g][index];
                ids[count] = input.tags.get(g).get(index);
                weights[count++] = group.minDepth + draws.fraction() * (group.maxDepth - group.minDepth);
                draws.next(); // Only accepted layers draw a shift seed.
            }
        }
        return new Recipe(Arrays.copyOf(blocks, count), Arrays.copyOf(ids, count), Arrays.copyOf(weights, count));
    }

    // PresetStrataNoise applies the outer (15-block) warp first. Each axis samples
    // the same incoming coordinates. Only the Worley cell lookup sees the world seed.
    private int select(float x, float z) {
        float u = x * (1.0F / 15);
        float v = z * (1.0F / 15);
        x += (perlin(u, v, BASE_SEED + 2, 2) - 0.5F) * 30;
        z += (perlin(u, v, BASE_SEED + 3, 2) - 0.5F) * 30;
        u = x * warpFrequency;
        v = z * warpFrequency;
        x += (perlin(u, v, BASE_SEED + 1, 2) - 0.5F) * warpDistance;
        z += (perlin(u, v, BASE_SEED + 2, 2) - 0.5F) * warpDistance;
        x *= frequency;
        z *= frequency;
        int ix = NoiseUtil.floor(x), iz = NoiseUtil.floor(z);
        int bestX = ix, bestZ = iz;
        float nearest = Float.MAX_VALUE;
        for (int cz = iz - 1; cz <= iz + 1; cz++) {
            for (int cx = ix - 1; cx <= ix + 1; cx++) {
                var point = NoiseUtil.cell(selectorSeed, cx, cz);
                float dx = cx + point.x() - x;
                float dz = cz + point.y() - z;
                float distance = dx * dx + dz * dz;
                if (distance < nearest) {
                    nearest = distance;
                    bestX = cx;
                    bestZ = cz;
                }
            }
        }
        float value = NoiseUtil.valCoord2D(selectorSeed, bestX, bestZ);
        float selector = NoiseUtil.map(value, -1.0F, 1.0F, 2.0F);
        return Math.min((int) (selector * recipes.length), recipes.length - 1);
    }

    private static float perlin(float x, float z, int seed, int octaves) {
        float signal = octaves == 2 ? 0.83F : 0.75F;
        float sum = 0.0F, bound = 0.0F, amplitude = 0.5F;
        for (int octave = 0; octave < octaves; octave++) {
            sum += gradient(x, z, seed + octave) * amplitude;
            bound += signal * amplitude;
            x *= 2;
            z *= 2;
            amplitude *= 0.5F;
        }
        return NoiseUtil.map(sum, -bound, bound, bound + bound);
    }

    private static float gradient(float x, float z, int seed) {
        int ix = NoiseUtil.floor(x), iz = NoiseUtil.floor(z);
        float dx = x - ix, dz = z - iz;
        float u = NoiseUtil.interpHermite(dx);
        float near = NoiseUtil.lerp(NoiseUtil.gradCoord2D(seed, ix, iz, dx, dz),
            NoiseUtil.gradCoord2D(seed, ix + 1, iz, dx - 1, dz), u);
        float far = NoiseUtil.lerp(NoiseUtil.gradCoord2D(seed, ix, iz + 1, dx, dz - 1),
            NoiseUtil.gradCoord2D(seed, ix + 1, iz + 1, dx - 1, dz - 1), u);
        return NoiseUtil.lerp(near, far, NoiseUtil.interpHermite(dz));
    }

    /** Minecraft's deterministic Xoroshiro128++ draw order, used only to construct the preset catalogue. */
    private static final class Draws {
        private static final long GOLDEN = 0x9E3779B97F4A7C15L;
        private static final long SILVER = 0x6A09E667F3BCC909L;
        private long lo;
        private long hi;

        private Draws(long lo, long hi) {
            this.lo = (lo | hi) == 0 ? GOLDEN : lo;
            this.hi = (lo | hi) == 0 ? SILVER : hi;
        }

        static Draws world(long seed) {
            long initial = seed ^ SILVER;
            return new Draws(mix(initial), mix(initial + GOLDEN));
        }

        private static long mix(long bits) {
            bits = (bits ^ (bits >>> 30)) * 0xBF58476D1CE4E5B9L;
            bits = (bits ^ (bits >>> 27)) * 0x94D049BB133111EBL;
            return bits ^ (bits >>> 31);
        }

        Draws fork(String name) {
            try {
                var hash = MessageDigest.getInstance("MD5").digest(name.getBytes(StandardCharsets.UTF_8));
                var halves = ByteBuffer.wrap(hash);
                return new Draws(next() ^ halves.getLong(), next() ^ halves.getLong());
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("Missing Minecraft name hash", e);
            }
        }

        long next() {
            long result = Long.rotateLeft(lo + hi, 17) + lo;
            hi ^= lo;
            lo = Long.rotateLeft(lo, 49) ^ hi ^ (hi << 21);
            hi = Long.rotateLeft(hi, 28);
            return result;
        }

        float fraction() {
            return (next() >>> 40) * 0x1.0p-24F;
        }

        int index(int bound) {
            // XoroshiroRandomSource.nextInt(bound) rejects the low tail for non-power-of-two tags.
            long threshold = 0x100000000L % bound;
            long product;
            do {
                product = (next() & 0xFFFFFFFFL) * bound;
            } while ((product & 0xFFFFFFFFL) < threshold);
            return (int) (product >>> 32);
        }
    }
}
