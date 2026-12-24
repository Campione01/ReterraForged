package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.Holder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.data.worldgen.preset.PresetSurfaceRuleData;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.PreparationWork;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.surface.StrataBiomeExclusions;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

@Isolated("The production StrataRule looks up its four tags in the built-in block registry")
class NativeStrataTest {
    @Test
    void frozenColumnSurvivesLaterSamplingAndScratchReuse() {
        assertThrows(IllegalArgumentException.class, () -> new NativeStrata(42, 3));
        var sampler = new NativeStrata(42, NativeStrata.DEFAULT_SCALE);
        var frozen = sampler.column(15100, 10672, 190);
        int boundary = frozen.boundary(0);
        var block = frozen.block(112);
        var scratch = new NativeStrata.Column();
        assertSame(scratch, sampler.column(15100, 10672, 100, scratch));
        assertNotEquals(boundary, scratch.boundary(0));
        sampler.column(-73, 11, 0, scratch);
        assertEquals(Integer.MIN_VALUE, scratch.lower(0));
        assertThrows(IndexOutOfBoundsException.class, () -> scratch.boundary(scratch.layerCount()));
        assertEquals(boundary, frozen.boundary(0));
        assertSame(block, frozen.block(112));
    }

    @Test
    void matchesTheOverworldRuleAtEveryLayerAndBlock() throws ReflectiveOperationException {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        assertEquals(preset.miscellaneous().strataRegionSize, NativeStrata.DEFAULT_SCALE);
        var makeRule = PresetSurfaceRuleData.class.getDeclaredMethod("makeStrataRule", HolderGetter.class);
        makeRule.setAccessible(true);
        var sourceType = Class.forName(StrataRule.class.getName() + "$Source");
        var constructor = sourceType.getDeclaredConstructor(StrataRule.class, SurfaceRules.Context.class,
            Noise.class, List.class, StrataBiomeExclusions.class);
        constructor.setAccessible(true);
        Field layers = sourceType.getDeclaredField("layers");
        Field depths = sourceType.getDeclaredField("depthBuffer");
        layers.setAccessible(true);
        depths.setAccessible(true);

        var tags = defaultTags();
        var chunk = new HeightChunk();
        var context = new SurfaceRules.Context(null, null, chunk, null, null, null, null);
        var scratch = new NativeStrata.Column();
        var samples = new Random(0x552FDD109BEAL);
        long[] seeds = {0, 14, 29, 42, -1, Long.MIN_VALUE, Long.MAX_VALUE, 42 + (1L << 32),
            samples.nextLong(), samples.nextLong(), samples.nextLong(), samples.nextLong()};
        int[] heights = {-64, -1, 0, 1, 2, 7, 63, 64, 128, 255, 319};
        for (int scale : new int[] {NativeStrata.DEFAULT_SCALE, 419, 4}) {
            preset.miscellaneous().strataRegionSize = scale;
            var rule = (StrataRule) makeRule.invoke(null, TestContexts.noise(preset));
            for (long seed : seeds) {
                var sampler = new NativeStrata(seed, scale);
                var selector = Noises.shiftSeed(rule.selector().value(), (int) seed);
                var source = (SurfaceRules.SurfaceRule) constructor.newInstance(rule, context, selector,
                    generate(rule, seed, tags), null);
                for (int i = 0; i < 128; i++) {
                    int x = i < heights.length ? -scale : samples.nextInt(-30_000_000, 30_000_001);
                    int z = i < heights.length ? 0 : samples.nextInt(-30_000_000, 30_000_001);
                    int top = i < heights.length ? heights[i] : samples.nextInt(1, 320);
                    context.blockX = x;
                    context.blockZ = z;
                    context.lastUpdateXZ++;
                    chunk.top = top;
                    source.tryApply(x, top, z);
                    var column = sampler.column(x, z, top, scratch);
                    String location = "seed=" + seed + " scale=" + scale + " x=" + x + " z=" + z + " top=" + top;
                    compare(column, source, (List<?>) layers.get(source), (float[]) depths.get(source), x, z, location);
                }
            }
        }
    }

    private static void compare(NativeStrata.Column column, SurfaceRules.SurfaceRule source,
                                List<?> layers, float[] depths, int x, int z, String location) {
        assertEquals(layers.size(), column.layerCount(), location);
        for (int i = 0; i < layers.size(); i++) {
            var expected = (StrataRule.Layer) layers.get(i);
            assertSame(expected.material(), state(column.materialAt(i)), location);
            assertEquals(depths[i], (float) column.boundary(i), location);
        }
        int layer = 0;
        for (int y = 320; y >= -65; y--) {
            while (layer + 1 < layers.size() && y <= depths[layer]) layer++;
            int bottom = layer + 1 == layers.size() ? Integer.MIN_VALUE : (int) depths[layer];
            BlockState expected = source.tryApply(x, y, z);
            int kind = expected.is(Blocks.STONE) ? 1
                : expected.is(Blocks.GRANITE) || expected.is(Blocks.ANDESITE) || expected.is(Blocks.DIORITE) ? 2 : 0;
            assertSame(expected, state(column.block(y)), location);
            assertEquals(kind, column.kind(y), location);
            assertEquals(bottom, column.lower(y), location);
        }
    }

    private static BlockState state(NativeStrata.Material material) {
        Block block = switch (material) {
            case DIRT -> Blocks.DIRT;
            case COARSE_DIRT -> Blocks.COARSE_DIRT;
            case SAND -> Blocks.SAND;
            case GRAVEL -> Blocks.GRAVEL;
            case CLAY -> Blocks.CLAY;
            case GRANITE -> Blocks.GRANITE;
            case ANDESITE -> Blocks.ANDESITE;
            case STONE -> Blocks.STONE;
            case DIORITE -> Blocks.DIORITE;
        };
        return block.defaultBlockState();
    }

    private static Object generate(StrataRule rule, long seed, MappedRegistry<Block> tags) throws ReflectiveOperationException {
        // Use Minecraft's two positional factories and the real Strata.generateLayers draw sequence.
        var draws = new XoroshiroRandomSource(seed).forkPositional().fromHashOf(RTFCommon.location("geology"))
            .forkPositional().fromHashOf(rule.name());
        var generate = StrataRule.class.getDeclaredMethod("generateStrata", RandomSource.class);
        generate.setAccessible(true);
        // Swap only the lookup table for the duration of the call. Never bind tags to the global holders.
        var lookup = MappedRegistry.class.getDeclaredField("tags");
        lookup.setAccessible(true);
        Object original = lookup.get(BuiltInRegistries.BLOCK);
        try {
            lookup.set(BuiltInRegistries.BLOCK, lookup.get(tags));
            return generate.invoke(rule, draws);
        } finally {
            lookup.set(BuiltInRegistries.BLOCK, original);
        }
    }

    @Test
    void requestFreezesRegistryOrderAndFullSeedBeforeWorkersStart() throws ReflectiveOperationException {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        preset.miscellaneous().strataRegionSize = 419;
        var noises = TestContexts.noise(preset);
        long seed = 14L + (1L << 40);
        var make = PresetSurfaceRuleData.class.getDeclaredMethod("makeStrataRule", HolderGetter.class);
        make.setAccessible(true);
        var rule = (StrataRule) make.invoke(null, noises);
        var tags = rockTags(Blocks.DIORITE, Blocks.STONE, Blocks.GRANITE);
        var lookup = MappedRegistry.class.getDeclaredField("tags");
        lookup.setAccessible(true);
        Object original = lookup.get(BuiltInRegistries.BLOCK);
        NativeStrata.Input input;
        try {
            lookup.set(BuiltInRegistries.BLOCK, lookup.get(tags));
            input = FluvialPreparationRequest.forEditor(preset, noises, seed).strata();
        } finally {
            lookup.set(BuiltInRegistries.BLOCK, original);
        }
        preset.miscellaneous().strataRegionSize = NativeStrata.DEFAULT_SCALE;
        assertEquals(seed, input.seed());
        assertEquals(419, input.scale());
        assertEquals(List.of("minecraft:diorite", "minecraft:stone", "minecraft:granite"), input.tags().get(3));
        assertThrows(UnsupportedOperationException.class, () -> input.tags().get(3).clear());
        var sampler = new NativeStrata(input);
        var generated = (List<?>) generate(rule, seed, tags);
        var select = NativeStrata.class.getDeclaredMethod("select", float.class, float.class);
        select.setAccessible(true);
        for (int i = 0; i < 128; i++) {
            int x = 15100 + 93 * i, z = -20731 - i * 167;
            var column = sampler.column(x, z, 250);
            var layers = (List<?>) generated.get((int) select.invoke(sampler, (float) x, (float) z));
            assertEquals(layers.size(), column.layerCount());
            for (int k = 0; k < layers.size(); k++) {
                var expected = (StrataRule.Layer) layers.get(k);
                assertSame(expected.material(), state(column.materialAt(k)));
            }
        }
    }

    @Test
    void reorderedTagsChangeWorldAndPreviewIdentityAndRejectAStalePreparation() throws ReflectiveOperationException {
        TestContexts.bootstrapMinecraft();
        var preset = TestContexts.preset();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        var noise = TestContexts.noise(preset);
        var lookup = MappedRegistry.class.getDeclaredField("tags");
        lookup.setAccessible(true);
        Object original = lookup.get(BuiltInRegistries.BLOCK);
        try {
            lookup.set(BuiltInRegistries.BLOCK, lookup.get(defaultTags()));
            var first = FluvialPreparationRequest.forEditor(preset, noise, 14);
            var world = FluvialRepository.Identity.of(preset, 14);
            var open = new LandmassPreparation(preset, noise, 14);
            assertEquals(world.inputFingerprint(), first.inputFingerprint());
            assertEquals(FluvialInputFingerprint.from(preset, NativeStrata.Input.defaults(14, 600)), first.inputFingerprint());
            var reordered = rockTags(Blocks.ANDESITE, Blocks.GRANITE, Blocks.STONE, Blocks.DIORITE);
            lookup.set(BuiltInRegistries.BLOCK, lookup.get(reordered));
            var second = FluvialPreparationRequest.forEditor(preset, noise, 14);
            assertNotEquals(first.inputFingerprint(), second.inputFingerprint());
            assertNotEquals(world, FluvialRepository.Identity.of(preset, 14));
            assertEquals(FluvialInputFingerprint.from(preset, first.strata()), first.inputFingerprint());
            assertThrows(IllegalStateException.class,
                () -> open.resolve(BlockPos.ZERO, PreparationWork.fixed(1, Thread.NORM_PRIORITY - 1, () -> false)));
            lookup.set(BuiltInRegistries.BLOCK, lookup.get(rockTags()));
            var partial = FluvialPreparationRequest.forEditor(preset, noise, 14);
            assertEquals(NativeStrata.Input.defaults(14, 600), partial.strata());
            assertEquals(world.inputFingerprint(), partial.inputFingerprint());
            preset.rivers().hydrologyMode = HydrologyMode.FLAT;
            lookup.set(BuiltInRegistries.BLOCK, lookup.get(reordered));
            assertEquals(NativeStrata.Input.defaults(14, 600), FluvialPreparationRequest.forEditor(preset, noise, 14).strata());
        } finally {
            lookup.set(BuiltInRegistries.BLOCK, original);
        }
    }

    @Test
    void emptyTagsAreQuietAndPartialTagsFallBackAsAUnitWithinTheSliderRange() {
        var messages = new ArrayList<String>();
        List<List<String>> empty = List.of(List.of(), List.of(), List.of(), List.of());
        assertEquals(NativeStrata.Input.defaults(7, 419), NativeStrata.Input.snapshot(7, 419, empty, messages::add));
        assertEquals(List.of(), messages);
        var partial = new ArrayList<>(empty);
        partial.set(3, List.of("pack:limestone"));
        assertEquals(NativeStrata.Input.defaults(7, 419), NativeStrata.Input.snapshot(7, 419, partial, messages::add));
        assertEquals(1, messages.size());
        assertEquals(50, NativeStrata.Input.snapshot(7, 3, empty, messages::add).scale());
        assertEquals(1000, NativeStrata.Input.snapshot(7, 1001, empty, messages::add).scale());
        assertEquals(3, messages.size());
    }

    @Test
    void customBlockKeepsItsExactIdAndItsTagMechanics() {
        var groups = new ArrayList<>(NativeStrata.Input.defaults(12L, 600).tags());
        groups.set(3, List.of("pack:limestone"));
        var input = new NativeStrata.Input(12L, 600, groups, false);
        groups.clear();
        var column = new NativeStrata(input).column(0, 0, 210);
        assertEquals("pack:limestone", column.blockId(-1));
        assertEquals(1, column.kind(-1));
    }

    private static MappedRegistry<Block> defaultTags() {
        return rockTags(Blocks.GRANITE, Blocks.ANDESITE, Blocks.STONE, Blocks.DIORITE);
    }

    private static MappedRegistry<Block> rockTags(Block... order) {
        // Independent snapshot of RTFBlockTagsProvider.addTags in provider order.
        var blocks = new MappedRegistry<Block>(Registries.BLOCK, Lifecycle.stable());
        Map<TagKey<Block>, List<Holder<Block>>> tags = Map.of(
            RTFBlockTags.SOIL, register(blocks, Blocks.DIRT, Blocks.COARSE_DIRT),
            RTFBlockTags.SEDIMENT, register(blocks, Blocks.SAND, Blocks.GRAVEL),
            RTFBlockTags.CLAY, register(blocks, Blocks.CLAY),
            RTFBlockTags.ROCK, register(blocks, order));
        blocks.freeze();
        blocks.bindTags(tags);
        return blocks;
    }

    private static List<Holder<Block>> register(MappedRegistry<Block> registry, Block... blocks) {
        var holders = new ArrayList<Holder<Block>>();
        for (Block block : blocks) {
            holders.add(registry.register(block.builtInRegistryHolder().key(), block, RegistrationInfo.BUILT_IN));
        }
        return holders;
    }

    private static final class HeightChunk extends ProtoChunk {
        int top;

        HeightChunk() {
            super(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes(), null);
        }

        private static MappedRegistry<Biome> biomes() {
            var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
            var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
            biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
            biomes.freeze();
            return biomes;
        }

        @Override
        public int getHeight(Heightmap.Types type, int x, int z) {
            assertSame(Heightmap.Types.WORLD_SURFACE_WG, type);
            return top;
        }
    }
}
