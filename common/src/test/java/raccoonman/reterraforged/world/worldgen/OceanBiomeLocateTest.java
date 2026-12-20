package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.DensityFunctions;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;

class OceanBiomeLocateTest {
	@Test
	void vanillaSearchKeepsVerticalMatchesButBuildsTerrainOncePerReadyColumn() {
		TestContexts.bootstrapMinecraft();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		var plains = registry.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		var ocean = registry.register(Biomes.OCEAN, vanilla.getOrThrow(Biomes.OCEAN).value(), RegistrationInfo.BUILT_IN);
		var deep = registry.register(Biomes.DEEP_OCEAN, vanilla.getOrThrow(Biomes.DEEP_OCEAN).value(), RegistrationInfo.BUILT_IN);
		registry.freeze();
		registry.bindTags(Map.of(BiomeTags.IS_OCEAN, List.of(ocean, deep)));
		var source = MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(List.of(
			Pair.of(Climate.parameters(0, 0, 0, 0, 0, 0, 0), plains),
			Pair.of(Climate.parameters(0, 0, 0, 0, 1, 0, 0), deep))));
		Predicate<Holder<Biome>> tag = biome -> biome.is(BiomeTags.IS_OCEAN);
		var level = (LevelReader) Proxy.newProxyInstance(LevelReader.class.getClassLoader(), new Class<?>[]{LevelReader.class},
			(proxy, method, args) -> switch (method.getName()) {
				case "getMinBuildHeight" -> -64;
				case "getMaxBuildHeight" -> 320;
				default -> throw new AssertionError(method);
			});
		var overlay = new Decisions();
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42,
			TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		var clock = new AtomicLong();
		try {
			var climate = new Climate.Sampler(new CellSampler(() -> context.lookup, Field.TEMPERATURE),
				new CellSampler(() -> context.lookup, Field.MOISTURE), new CellSampler(() -> context.lookup, Field.CONTINENT),
				new CellSampler(() -> context.lookup, Field.EROSION), DensityFunctions.yClampedGradient(0, 64, 0, 1),
				new CellSampler(() -> context.lookup, Field.WEIRDNESS), List.of());
			try (var search = HydrologySearch.open(overlay, true, clock::get)) {
				assertFalse(HydrologySearch.prepareOceanSearch(source.possibleBiomes(), biome -> true));
				assertTrue(HydrologySearch.prepareOceanSearch(source.possibleBiomes(), tag));
				var result = source.findClosestBiome3d(new BlockPos(-1, 0, 3), 0, 32, 64, tag, climate, level);
				assertNotNull(result);
				assertEquals(new BlockPos(-1, 64, 3), result.getFirst());
				assertEquals(deep, result.getSecond());
				assertEquals(1, overlay.reads);
				assertFalse(HydrologySearch.incomplete());
				overlay.ready = false;
				assertThrows(HydrologySearch.Unavailable.class, () -> climate.sample(-1, 16, 0));
				assertTrue(HydrologySearch.incomplete());
				assertFalse(HydrologySearch.timedOut());
				overlay.ready = true;
				climate.sample(-1, 16, 0);
				assertEquals(2, overlay.reads);
				climate.sample(0, 16, 0);
				assertEquals(3, overlay.reads);
				clock.set(TimeUnit.SECONDS.toNanos(1));
				assertThrows(HydrologySearch.Limit.class, () -> climate.sample(0, 16, 0));
				assertTrue(HydrologySearch.timedOut());
			}
			try (var next = HydrologySearch.open(overlay, true, clock::get)) {
				assertTrue(HydrologySearch.prepareOceanSearch(Set.of(ocean, plains), biome -> biome.is(Biomes.OCEAN)));
				climate.sample(0, 16, 0);
				assertEquals(4, overlay.reads);
				assertFalse(HydrologySearch.incomplete());
			}
		} finally {
			context.close();
		}
	}

	private static final class Decisions implements FluvialOverlay, FluvialOverlay.Lazy {
		int reads;
		boolean ready = true;
		@Override public boolean owns(float x, float z) { this.reads++; return false; }
		@Override public void mark(Cell cell, float x, float z) { throw new AssertionError(); }
		@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		@Override public boolean ready(int x0, int z0, int x1, int z1) { return this.ready; }
		@Override public void request(int x0, int z0, int x1, int z1, Priority priority) { throw new AssertionError(); }
		@Override public void requireSearchReady(int x, int z) {
			if (!this.ready) throw HydrologySearch.unavailable();
		}
	}
}
