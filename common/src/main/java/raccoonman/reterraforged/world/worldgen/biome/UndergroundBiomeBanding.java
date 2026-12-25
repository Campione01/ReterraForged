package raccoonman.reterraforged.world.worldgen.biome;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.data.worldgen.preset.settings.ClimateSettings.BiomeShape;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;

/** Per-overworld cave selection, adapted from FTF 90555745. Never rewrite the global climate/spawn sample. */
public final class UndergroundBiomeBanding {
    private static final long OCCUPANCY = 0x3CB2F11B1A5D39E7L;
    private static final long IDENTITY = 0x61F0CE12D47A958BL;
    private static final long BOTTOM_ROLE = Climate.quantizeCoord(0.9F);
    private static final long DEEP_START = Climate.quantizeCoord(1.1F);
    private static final TagKey<Biome> CAVE = common("is_cave"), CAVES = common("caves"), UNDERGROUND = common("is_underground");
    private final UndergroundBiomeSurfaceProtection surface;
    private final long seed;
    private final int minY, maxY, horizontal, vertical;
    private final float coverage, influence;
    private final boolean banding;
    private volatile Layout layout;

    public UndergroundBiomeBanding(GeneratorContext context) {
        var world = context.preset.world().properties;
        var shape = context.preset.climate().biomeShape;
        this.surface = new UndergroundBiomeSurfaceProtection(context);
        this.seed = context.worldSeed();
        this.minY = -world.worldDepth;
        this.maxY = world.worldHeight;
        this.horizontal = Math.clamp(shape.undergroundBiomeSize, BiomeShape.MIN_SIZE, BiomeShape.MAX_SIZE);
        this.vertical = Math.clamp(shape.undergroundBiomeVerticalSize, BiomeShape.MIN_VERTICAL_SIZE,
            BiomeShape.maximumUndergroundVerticalSize(world.worldHeight, world.worldDepth));
        this.coverage = shape.undergroundBiomeCoverage;
        this.influence = shape.undergroundBiomeClimateInfluence;
        this.banding = shape.undergroundBiomeBanding;
    }

    public Holder<Biome> resolve(Climate.ParameterList<Holder<Biome>> source, Climate.Sampler sampler,
            Holder<Biome> original, int quartX, int quartY, int quartZ) {
        Layout current = this.layout;
        if (current == null || current.source != source) current = this.layoutFor(source);
        if (current.surface.isEmpty()) return original; // A cave-only source has no legal replacement.
        Holder<Biome> cave = select(current, sampler, quartX, quartY, quartZ);
        if (cave != null) return cave;
        // Keep the actual positional result unless a cave escaped its allowed band or shell.
        if (current.surface.contains(original) || (!current.caves.contains(original) && !isCave(original))) return original;
        return current.background(withDepth(sampler.sample(quartX, quartY, quartZ), 0L));
    }

    @org.jetbrains.annotations.Nullable
    private Holder<Biome> select(Layout current, Climate.Sampler sampler, int quartX, int quartY, int quartZ) {
        int x = QuartPos.toBlock(quartX), y = QuartPos.toBlock(quartY), z = QuartPos.toBlock(quartZ);
        if (current.caves.isEmpty() || this.coverage <= 0 || y < this.minY || y >= this.maxY) return null;
        int cellX = Math.floorDiv(x, this.horizontal), cellZ = Math.floorDiv(z, this.horizontal);
        double roll = (hash(this.seed ^ OCCUPANCY, cellX, cellZ) >>> 11) * 0x1.0p-53;
        if (roll >= this.coverage) return null;
        int clearance = this.surface.minimumSurfaceY(x, z) - y;
        if (roll >= this.coverage * UndergroundBiomeSurfaceProtection.coverageFactor(clearance)) return null;

        // The router's -0.205 offset and TerraBlender clamp are not physical depth.
        long depth = Climate.quantizeCoord(clearance / 128F);
        List<Candidate> pool = depth < DEEP_START ? current.shallow : current.deep;
        if (pool.isEmpty()) return null;
        long hash = hash(this.seed ^ IDENTITY, cellX, cellZ);
        int phase = Math.floorMod((int) (hash ^ (hash >>> 32)), pool.size());
        int layer = this.banding ? Math.floorDiv(y, this.vertical) : 0;
        if (this.influence <= 0 || pool.size() == 1) {
            return pool.get(Math.floorMod(layer + phase, pool.size())).value;
        }
        var target = sampler.sample(quartX, quartY, quartZ);
        int count = 1 + Math.round((1F - this.influence) * (pool.size() - 1));
        return rank(pool, withDepth(target, depth), Math.floorMod(layer + phase, count));
    }

    private synchronized Layout layoutFor(Climate.ParameterList<Holder<Biome>> source) {
        if (this.layout == null || this.layout.source != source) this.layout = new Layout(source);
        return this.layout;
    }

    private static Climate.TargetPoint withDepth(Climate.TargetPoint p, long depth) {
        return new Climate.TargetPoint(p.temperature(), p.humidity(), p.continentalness(), p.erosion(), depth, p.weirdness());
    }

    private static TagKey<Biome> common(String name) {
        return TagKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("c", name));
    }

    private static boolean isCave(Holder<Biome> biome) {
        return biome.is(Biomes.LUSH_CAVES) || biome.is(Biomes.DRIPSTONE_CAVES) || biome.is(Biomes.DEEP_DARK)
            || biome.is(CAVE) || biome.is(CAVES) || biome.is(UNDERGROUND);
    }

    private static final class Layout {
        final Climate.ParameterList<Holder<Biome>> source;
        final Set<Holder<Biome>> caves;
        final Set<Holder<Biome>> surface = new HashSet<>();
        private volatile Climate.ParameterList<Holder<Biome>> filtered;

        Holder<Biome> background(Climate.TargetPoint target) {
            // Avoid building a second overworld search tree at startup. Most sources already
            // select a non-cave at depth zero; only overlapping registrations need filtering.
            var value = this.source.findValue(target);
            if (!this.caves.contains(value)) return value;
            var fallback = this.filtered;
            if (fallback == null) fallback = this.surfaceOnly();
            return fallback.findValue(target);
        }

        private synchronized Climate.ParameterList<Holder<Biome>> surfaceOnly() {
            if (this.filtered == null) {
                this.filtered = new Climate.ParameterList<>(this.source.values().stream()
                    .filter(entry -> this.surface.contains(entry.getSecond())).toList());
            }
            return this.filtered;
        }
        final List<Candidate> shallow = new ArrayList<>(), deep = new ArrayList<>();

        Layout(Climate.ParameterList<Holder<Biome>> source) {
            this.source = source;
            Map<Holder<Biome>, List<Climate.ParameterPoint>> candidates = new LinkedHashMap<>();
            for (var entry : source.values()) {
                var point = entry.getFirst();
                var biome = entry.getSecond();
                if (this.surface.contains(biome)) continue;
                if (point.depth().min() > 0 || isCave(biome)) {
                    candidates.computeIfAbsent(biome, ignored -> new ArrayList<>()).add(point);
                } else {
                    // Vanilla also registers ordinary surface biomes at depth 1.0.
                    this.surface.add(biome);
                    candidates.remove(biome);
                }
            }
            this.caves = Set.copyOf(candidates.keySet());
            candidates.forEach((value, points) -> {
                var upper = points.stream().filter(p -> p.depth().min() < BOTTOM_ROLE && !value.is(Biomes.DEEP_DARK)).toList();
                if (!upper.isEmpty()) this.shallow.add(new Candidate(value, upper));
                this.deep.add(new Candidate(value, points));
            });
        }
    }

    private record Candidate(Holder<Biome> value, List<Climate.ParameterPoint> points) {
        long distance(Climate.TargetPoint target) {
            long best = Long.MAX_VALUE;
            for (int i = 0; i < this.points.size(); i++) best = Math.min(best, this.points.get(i).fitness(target));
            return best;
        }
    }

    // Only numeric scratch survives a query; no biome, registry or world references on worker threads.
    private static final ThreadLocal<Ranks> RANKS = ThreadLocal.withInitial(Ranks::new);
    private static final class Ranks {
        int[] indices = new int[8];
        long[] distances = new long[8];
    }

    private static Holder<Biome> rank(List<Candidate> pool, Climate.TargetPoint target, int rank) {
        Ranks ranks = RANKS.get();
        if (ranks.indices.length <= rank) {
            ranks.indices = new int[pool.size()];
            ranks.distances = new long[pool.size()];
        }
        for (int i = 0; i < pool.size(); i++) {
            long distance = pool.get(i).distance(target);
            int pos = Math.min(i, rank);
            if (i > rank && distance >= ranks.distances[rank]) continue;
            while (pos > 0 && distance < ranks.distances[pos - 1]) {
                ranks.indices[pos] = ranks.indices[pos - 1];
                ranks.distances[pos] = ranks.distances[pos - 1];
                pos--;
            }
            ranks.indices[pos] = i;
            ranks.distances[pos] = distance;
        }
        return pool.get(ranks.indices[rank]).value;
    }

    private static long hash(long seed, int x, int z) {
        long hash = mix(seed ^ 0x9E3779B97F4A7C15L);
        hash = mix(hash ^ (Integer.toUnsignedLong(x) * 0xD6E8FEB86659FD93L));
        return mix(hash ^ (Integer.toUnsignedLong(z) * 0x9E6C63D0676A9A99L));
    }

    private static long mix(long value) {
        value = (value ^ value >>> 30) * 0xBF58476D1CE4E5B9L;
        value = (value ^ value >>> 27) * 0x94D049BB133111EBL;
        return value ^ value >>> 31;
    }
}
