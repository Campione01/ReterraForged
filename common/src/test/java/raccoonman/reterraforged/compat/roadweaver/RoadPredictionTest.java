package raccoonman.reterraforged.compat.roadweaver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.RoadPrediction;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class RoadPredictionTest {
	public record Start(BlockPos pos) {}

	private static Holder<Biome> forest, plains;

	@BeforeAll
	static void biomes() {
		TestContexts.bootstrapMinecraft();
		var lookup = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		forest = lookup.getOrThrow(Biomes.FOREST);
		plains = lookup.getOrThrow(Biomes.PLAINS);
	}

	private static boolean accepted(BiomeResolver source, int x, int y) {
		return RoadPrediction.biome(source, x, y, -1, null, () -> source.getNoiseBiome(x, y, -1, null)) == forest;
	}

	@Test
	void aChangedDrawReplaysWithBothConfirmedHeightsAndChecksAnyNewStartExactly() {
		var exact = new ArrayList<Integer>();
		var passes = new AtomicInteger();
		BiomeResolver source = (x, y, z, sampler) -> {
			if (HydrologySearch.active()) return x < 0 ? forest : plains;
			exact.add(y);
			return y == 0 ? plains : forest;
		};
		var starts = RoadPrediction.run(() -> {
			passes.incrementAndGet();
			boolean cave = accepted(source, -1, 0);
			boolean sky = accepted(source, -1, 16);
			boolean next = accepted(source, 0, 8);
			List<Start> list = new ArrayList<>();
			if (cave && sky) list.add(new Start(new BlockPos(-8, 0, -8)));
			if (next) list.add(new Start(new BlockPos(8, 0, -8)));
			return list;
		}, RoadWeaverHooks::position);
		assertEquals(List.of(new Start(new BlockPos(8, 0, -8))), starts);
		assertEquals(2, passes.get());
		assertEquals(List.of(0, 8, 16), exact.stream().sorted().toList());
	}

	@Test
	void confirmationAndNewReplayQuestionsCanCertifyWithoutChangingTheSift() {
		var checked = new ArrayList<Integer>();
		BiomeResolver source = (x, y, z, sampler) -> {
			if (HydrologySearch.active()) {
				assertNull(HydrologySearch.road());
				return forest;
			}
			assertNotNull(HydrologySearch.road());
			checked.add(x);
			return x < 0 ? plains : forest;
		};
		var starts = RoadPrediction.run(() -> {
			if (accepted(source, -1, 16)) return List.of(new Start(new BlockPos(-4, 64, -4)));
			assertNull(HydrologySearch.road());
			return accepted(source, 1, 16) ? List.of(new Start(new BlockPos(4, 64, -4))) : List.<Start>of();
		}, RoadWeaverHooks::position);
		assertEquals(List.of(new Start(new BlockPos(4, 64, -4))), starts);
		assertEquals(List.of(-1, 1), checked);
		assertNull(HydrologySearch.road());
	}

	@Test
	void matchingStartNeedsOneConfirmationAndARejectedChunkNone() {
		var exact = new ArrayList<Integer>();
		BiomeResolver source = (x, y, z, sampler) -> {
			if (!HydrologySearch.active()) exact.add(x);
			return x < 0 ? forest : plains;
		};
		assertThrows(IllegalStateException.class, () -> RoadPrediction.run(() -> {
			assertTrue(accepted(source, -2, 16));
			throw new IllegalStateException();
		}, RoadWeaverHooks::position));
		var start = new Start(new BlockPos(-1, 0, -1));
		assertEquals(List.of(start), RoadPrediction.run(() -> {
			assertFalse(accepted(source, 0, 16));
			return accepted(source, -2, 16) ? List.of(start) : List.of();
		}, RoadWeaverHooks::position));
		assertEquals(List.of(-2), exact);
		assertFalse(HydrologySearch.active());
	}
}
