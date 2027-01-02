package raccoonman.reterraforged.world.worldgen.biome.territory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.mojang.serialization.JsonOps;

import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes.Snapshot;

/** The same land and the same source, changing only the cave snapshot passed to the other side. */
final class CaveBordersProbe {
	static Preset unmanaged() {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CAVE_BORDERS);
		preset.biomes().enabled = false;
		return preset;
	}

	static void rebind(RandomState state, HolderGetter<Biome> biomes, Runnable checkChunks) {
		var old = SurfaceBiomes.of(state).snapshot();
		var before = Snapshot.CODEC.encodeStart(JsonOps.INSTANCE, old).getOrThrow();
		assertFalse(before.getAsJsonObject().getAsJsonObject("ruleOfTheCaves").has("worldDepth"));
		assertEquals(-1, Snapshot.CODEC.parse(JsonOps.INSTANCE, before).getOrThrow().caves().worldDepth());
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CAVE_BORDERS);
		var raised = preset.copy();
		raised.world().properties.worldHeight = 384;
		raised.world().properties.worldDepth = -16;
		var aboveZero = Snapshot.of(old.land(), raised);
		var written = Snapshot.CODEC.encodeStart(JsonOps.INSTANCE, aboveZero).getOrThrow();
		assertEquals(0, written.getAsJsonObject().getAsJsonObject("ruleOfTheCaves").get("worldDepth").getAsInt());
		assertEquals(0, Snapshot.CODEC.parse(JsonOps.INSTANCE, written).getOrThrow().caves().worldDepth());
		for (int depth : new int[] {64, 512}) {
			preset.world().properties.worldDepth = depth;
			var current = Snapshot.of(old.land(), preset);
			var encoded = Snapshot.CODEC.encodeStart(JsonOps.INSTANCE, current).getOrThrow();
			var copy = Snapshot.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
			assertEquals(depth, copy.caves().worldDepth());
			assertEquals(current.caves(), copy.caves());
			SurfaceBiomes.of(copy, biomes).bind(state);
			checkChunks.run();
		}
	}
}
