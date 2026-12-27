package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static net.minecraft.core.registries.BuiltInRegistries.BLOCK;
import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import com.mojang.serialization.Lifecycle;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.LevelSimulatedReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.WeightedPlacedFeature;
import net.minecraft.world.level.levelgen.feature.configurations.RandomFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.featuresize.TwoLayersFeatureSize;
import net.minecraft.world.level.levelgen.feature.foliageplacers.BlobFoliagePlacer;
import net.minecraft.world.level.levelgen.feature.foliageplacers.FoliagePlacer;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.feature.trunkplacers.GiantTrunkPlacer;
import net.minecraft.world.level.levelgen.feature.trunkplacers.StraightTrunkPlacer;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.feature.template.template.BlockInfo;
import raccoonman.reterraforged.world.worldgen.feature.template.template.FeatureTemplate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;

@Isolated
class RiverTreesTest {
	private static final BlockPos BASE = new BlockPos(-8, 65, 40);
	private static final Map<TagKey<Block>, List<Holder<Block>>> previous = new IdentityHashMap<>();
	private static Field tags;
	private static Object sets;
	private static Holder<Biome> woodland;

	@BeforeAll
	static void bootstrap() throws ReflectiveOperationException {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		var selector = new RandomFeatureConfiguration(List.of(new WeightedPlacedFeature(tree(true), 1)), tree(false));
		var nested = new PlacedFeature(Holder.direct(new ConfiguredFeature<>(Feature.RANDOM_SELECTOR, selector)), List.of());
		woodland = biome(new BiomeGenerationSettings.PlainBuilder()
			.addFeature(GenerationStep.Decoration.VEGETAL_DECORATION, Holder.direct(nested)).build());
		tags = MappedRegistry.class.getDeclaredField("tags");
		tags.setAccessible(true);
		BLOCK.getTags().forEach(pair -> previous.put(pair.getFirst(), pair.getSecond().stream().toList()));
		sets = tags.get(BLOCK);
		var bound = new IdentityHashMap<>(previous);
		bound.put(BlockTags.DIRT, List.of(Blocks.DIRT.builtInRegistryHolder()));
		bound.put(BlockTags.LOGS, List.of(Blocks.CHERRY_LOG.builtInRegistryHolder()));
		bound.put(BlockTags.LEAVES, List.of(Blocks.AZALEA_LEAVES.builtInRegistryHolder()));
		BLOCK.bindTags(bound);
	}

	@AfterAll
	static void restore() throws IllegalAccessException {
		if (sets == null) return;
		tags.set(BLOCK, sets);
		BLOCK.bindTags(previous);
		assertEquals(previous.size(), BLOCK.getTagNames().count());
	}

	private static Holder<PlacedFeature> tree(boolean wide) {
		var config = new TreeConfiguration.TreeConfigurationBuilder(BlockStateProvider.simple(Blocks.CHERRY_LOG),
			wide ? new GiantTrunkPlacer(4, 0, 0) : new StraightTrunkPlacer(4, 0, 0),
			BlockStateProvider.simple(Blocks.AZALEA_LEAVES), new BlobFoliagePlacer(ConstantInt.of(2), ConstantInt.of(0), 3),
			new TwoLayersFeatureSize(1, 0, 1)).build();
		return Holder.direct(new PlacedFeature(Holder.direct(new ConfiguredFeature<>(Feature.TREE, config)), List.of()));
	}

	private static Holder<Biome> biome(BiomeGenerationSettings features) {
		var local = new Biome.BiomeBuilder().temperature(0.8F).downfall(0.6F).generationSettings(features)
			.mobSpawnSettings(MobSpawnSettings.EMPTY).specialEffects(new BiomeSpecialEffects.Builder()
				.skyColor(0).fogColor(0).waterColor(0).waterFogColor(0).build()).build();
		var biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		var key = ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("other", "woodland"));
		biomes.register(key, local, RegistrationInfo.BUILT_IN);
		return biomes.freeze().getHolderOrThrow(key);
	}

	@Test
	void aForeignBiomeSuppliesItsOwnTrunkAndCrownThroughASelector() {
		var p = new Bank();
		p.mark(BASE, ColumnClass.PLACE_ROOT_SPUR, 0);
		RiverTrees.place(p);
		assertEquals(1, p.trees);
		for (int i = 0; i < 4; i++) assertTrue(p.blocks.get(BASE.above(i)).is(Blocks.CHERRY_LOG));
		assertEquals(4, p.blocks.values().stream().filter(s -> s.is(BlockTags.LOGS)).count());
		assertTrue(p.blocks.values().stream().anyMatch(s -> s.is(Blocks.AZALEA_LEAVES)));
		assertTrue(p.blocks.values().stream().allMatch(s -> s.is(Blocks.CHERRY_LOG) || s.is(Blocks.AZALEA_LEAVES)
			&& s.getValue(LeavesBlock.DISTANCE) < LeavesBlock.DECAY_DISTANCE && s.getFluidState().isEmpty()));
	}

	@Test
	void oldBedsOfferOnlyScatteredDryEdgesToTreesFromTheLocalBiome() {
		var p = new Bank();
		int old = RiverDeposit.shore(RiverDeposit.SWAMP, ColumnClass.GRAIN_LEAVE);
		for (int x = -16; x < 0; x++) for (int z = 32; z < 48; z++) {
			p.mark(new BlockPos(x, BASE.getY(), z), ColumnClass.PLACE_NONE, old);
			p.cell(x, z).fluvialGrowth = RiverGrowth.BELT;
		}
		RiverTrees.place(p);
		assertEquals(0, p.trees);
		int scattered = 0;
		for (int x = -14; x < -2; x++) for (int z = 34; z < 46; z++) {
			Cell c = p.cell(x, z);
			Cell edge = p.cell(x - 1, z);
			edge.fluvialReach = 0;
			if (RiverTrees.fringe(p, c, x, z)) scattered++;
			c.fluvialReach |= RiverDeposit.LOW;
			assertFalse(RiverTrees.fringe(p, c, x, z));
			c.fluvialReach = edge.fluvialReach = (short) old;
		}
		assertTrue(scattered > 0 && scattered < 36);
	}

	@Test
	void woodedIslandsHaveAtMostTwoTreesAndBareBarsHaveNone() {
		var p = new Bank();
		p.mark(BASE, ColumnClass.PLACE_BAR, 0);
		RiverTrees.place(p);
		assertTrue(p.blocks.isEmpty());
		for (var pos : List.of(BASE.offset(-4, 0, -4), BASE.offset(-4, 0, 4), BASE.offset(4, 0, 4))) {
			p.mark(pos, ColumnClass.PLACE_BAR, RiverDeposit.WOODED);
		}
		RiverTrees.place(p);
		assertEquals(2, p.trees);
		assertEquals(2, p.blocks.keySet().stream().filter(pos -> pos.getY() == BASE.getY()).count());
		assertFalse(p.blocks.containsKey(BASE));
	}

	@Test
	void noFallbackTreeAndNoPartialTreeBesideExistingWoodsSnowOrFlow() {
		for (String reason : List.of("empty", "wide", "cold", "flow", "wood", "wet")) {
			var p = new Bank();
			p.mark(BASE, ColumnClass.PLACE_ROOT_SPUR, 0);
			switch (reason) {
				case "empty" -> p.local = biome(BiomeGenerationSettings.EMPTY);
				case "wide" -> p.local = biome(new BiomeGenerationSettings.PlainBuilder()
					.addFeature(GenerationStep.Decoration.VEGETAL_DECORATION, tree(true)).build());
				case "cold" -> p.cold = true;
				case "flow" -> p.flow = BASE.above(4).east();
				case "wood" -> p.blocks.put(BASE.above().east(2), Blocks.CHERRY_LOG.defaultBlockState());
				case "wet" -> p.water = BASE.getY();
			}
			var before = Map.copyOf(p.blocks);
			RiverTrees.place(p);
			assertEquals(before, p.blocks, reason);
			assertEquals(0, p.trees, reason);
		}
	}

	@Test
	void aBakedTemplateMustFitTheChunkAndStandOnOneColumn() {
		var log = Blocks.CHERRY_LOG.defaultBlockState();
		var leaf = Blocks.AZALEA_LEAVES.defaultBlockState();
		var template = new FeatureTemplate(List.of(new BlockInfo(BlockPos.ZERO, log),
			new BlockInfo(BlockPos.ZERO.above(), log), new BlockInfo(BlockPos.ZERO.above().east(), leaf)));
		var p = new Bank();
		var edge = new RiverTreesShape(p, BASE.east(7));
		edge.copy(template, Mirror.NONE, Rotation.NONE);
		assertFalse(edge.place());
		var wide = new RiverTreesShape(p, BASE);
		wide.copy(new FeatureTemplate(List.of(new BlockInfo(BlockPos.ZERO, log), new BlockInfo(BlockPos.ZERO.east(), log),
			new BlockInfo(BlockPos.ZERO.above(), log), new BlockInfo(BlockPos.ZERO.above().east(), leaf))), Mirror.NONE, Rotation.NONE);
		assertFalse(wide.place());
		assertTrue(p.blocks.isEmpty());
		var single = new RiverTreesShape(p, BASE);
		single.copy(template, Mirror.NONE, Rotation.NONE);
		assertTrue(single.place());
		assertEquals(1, p.blocks.get(BASE.above().east()).getValue(LeavesBlock.DISTANCE));
	}

	/** Reads the block below as NeoForge's own trunk placers do. */
	private static final class LevelTrunk extends StraightTrunkPlacer {
		LevelTrunk() {
			super(4, 0, 0);
		}

		@Override
		public List<FoliagePlacer.FoliageAttachment> placeTrunk(LevelSimulatedReader level, BiConsumer<BlockPos, BlockState> blocks,
				RandomSource random, int height, BlockPos pos, TreeConfiguration tree) {
			assertTrue(((LevelReader) level).getBlockState(pos.below()).isAir());
			assertTrue(((LevelReader) level).getFluidState(pos.below()).isEmpty());
			var tips = super.placeTrunk(level, blocks, random, height, pos, tree);
			assertTrue(((LevelReader) level).getBlockState(pos).is(Blocks.CHERRY_LOG));
			return tips;
		}
	}

	@Test
	void aTrunkPlacerMayTakeTheShapeForALevel() {
		var config = new TreeConfiguration.TreeConfigurationBuilder(BlockStateProvider.simple(Blocks.CHERRY_LOG), new LevelTrunk(),
			BlockStateProvider.simple(Blocks.AZALEA_LEAVES), new BlobFoliagePlacer(ConstantInt.of(2), ConstantInt.of(0), 3),
			new TwoLayersFeatureSize(1, 0, 1)).build();
		var p = new Bank();
		var shape = new RiverTreesShape(p, BASE);
		shape.grow(config, RandomSource.create(7));
		assertTrue(shape.place());
		assertTrue(p.blocks.get(BASE).is(Blocks.CHERRY_LOG));
	}

	private static final class Bank extends RiverPlants.Patch {
		final Map<BlockPos, Cell> sites = new HashMap<>();
		final Map<BlockPos, BlockState> blocks = new HashMap<>();
		Holder<Biome> local = woodland;
		BlockPos flow;
		boolean cold;
		int water = WaterSurfaceResolver.NO_WATER;

		Bank() {
			super(-16, 32, 42, null, null, null);
		}

		void mark(BlockPos pos, int place, int flags) {
			var c = new Cell();
			c.fluvialFlags = Cell.RIVER_SURFACE | Cell.RIVER_PLANTS;
			c.fluvialLandform = FluvialLandform.BANK;
			c.fluvialClass = ColumnClass.of(0, place, ColumnClass.BAND_FLOODED, 0);
			c.fluvialReach = (short) flags;
			sites.put(pos, c);
		}

		@Override Cell cell(int x, int z) { return sites.get(new BlockPos(x, BASE.getY(), z)); }
		@Override int floor(int x, int z) { return BASE.getY() - 1; }
		@Override int water(int x, int z) { return water; }
		@Override boolean cold(int x, int z) { return cold; }
		@Override Holder<Biome> biome(int x, int z) { return local; }
		@Override boolean quiet(int x, int y, int z) { return !new BlockPos(x, y, z).equals(flow); }

		@Override
		boolean clear(int x, int y, int z) {
			return in(x, z) && !cold(x, z) && state(x, y, z).isAir() && quiet(x, y, z);
		}

		@Override
		BlockState state(int x, int y, int z) {
			assertTrue(in(x, z));
			return y <= floor(x, z) ? Blocks.DIRT.defaultBlockState() : blocks.getOrDefault(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState());
		}

		@Override
		boolean put(int x, int y, int z, BlockState state) {
			assertTrue(clear(x, y, z));
			assertNull(blocks.put(new BlockPos(x, y, z), state));
			return true;
		}
	}
}
