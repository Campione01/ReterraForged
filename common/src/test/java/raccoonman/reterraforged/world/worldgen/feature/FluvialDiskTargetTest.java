package raccoonman.reterraforged.world.worldgen.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.features.MiscOverworldFeatures;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.blockpredicates.BlockPredicate;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.DiskConfiguration;
import net.minecraft.world.level.levelgen.feature.stateproviders.RuleBasedBlockStateProvider;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

class FluvialDiskTargetTest {
	@Test
	void diskFromOutsideCrossesTheChunkBoundaryWithoutWritingInTheRiverLakeOrMouth() {
		TestContexts.bootstrapMinecraft();
		var origin = new BlockPos(-2, 64, 0);
		var oldRiver = origin.east();
		var river = origin.east(2);
		var bank = river.south();
		var lake = origin.east(3);
		var mouth = origin.east(4);
		var sea = origin.east(5);
		var dirt = Set.of(origin, oldRiver, river, river.below(), bank, lake, mouth, sea);
		var writes = new HashSet<BlockPos>();
		var target = BlockPredicate.matchesBlocks(List.of(Blocks.DIRT));
		var clay = new ConfiguredFeature<>(Feature.DISK, new DiskConfiguration(RuleBasedBlockStateProvider.simple(Blocks.CLAY), target, ConstantInt.of(6), 1));
		var grass = new ConfiguredFeature<>(Feature.DISK, new DiskConfiguration(RuleBasedBlockStateProvider.simple(Blocks.GRASS_BLOCK), target, ConstantInt.of(6), 1));
		var registry = new MappedRegistry<>(Registries.CONFIGURED_FEATURE, Lifecycle.stable());
		registry.register(MiscOverworldFeatures.DISK_CLAY, clay, RegistrationInfo.BUILT_IN);
		registry.register(MiscOverworldFeatures.DISK_GRASS, grass, RegistrationInfo.BUILT_IN);
		var access = new RegistryAccess.ImmutableRegistryAccess(List.of(registry.freeze()));
		var level = (WorldGenLevel) Proxy.newProxyInstance(WorldGenLevel.class.getClassLoader(),
			new Class<?>[] { WorldGenLevel.class }, (proxy, method, args) -> switch (method.getName()) {
				case "registryAccess" -> access;
				case "ensureCanWrite" -> true;
				case "getBlockState" -> (dirt.contains(args[0]) ? Blocks.DIRT : Blocks.AIR).defaultBlockState();
				case "setBlock" -> {
					assertSame(Blocks.CLAY.defaultBlockState(), args[1]);
					yield writes.add(((BlockPos) args[0]).immutable());
				}
				default -> throw new AssertionError(method);
			});
		var overlay = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public boolean riverSurface(int x, int z) { return x >= 0; }
			@Override public boolean nearMouth(int x, int z) { return x == mouth.getX() && z == mouth.getZ(); }
			@Override public void mark(Cell cell, float x, float z) {
				if (z != 0) cell.fluvialLandform = FluvialLandform.BANK;
				else if (x == river.getX() || x == oldRiver.getX()) cell.fluvialLandform = FluvialLandform.CHANNEL;
				else if (x == lake.getX()) cell.fluvialLandform = FluvialLandform.LAKE;
				else cell.fluvialLandform = FluvialLandform.SEA;
			}
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
		};
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		try {
			assertNull(FluvialDiskTarget.vanilla(context, level, grass));
			assertSame(target, FluvialDiskTarget.rtf(level, target), "a far-view level need not name a server");
			var disk = FluvialDiskTarget.vanilla(context, level, clay);
			assertNotNull(disk);
			assertTrue(Feature.DISK.place(disk, level, null, RandomSource.create(42), origin));
			assertEquals(Set.of(origin, oldRiver, bank, sea), writes);
			assertSame(target, clay.config().target(), "the registered target is shared by all placements");
		} finally {
			context.close();
		}
	}
}
