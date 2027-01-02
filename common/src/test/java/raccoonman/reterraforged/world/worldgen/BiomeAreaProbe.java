package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.Set;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.RandomState;

/** The command's search against a real dimension sampler, without running a server or making the reference chunk. */
public record BiomeAreaProbe(BlockPos position, ResourceKey<Biome> id) {
	public static BiomeAreaProbe cave(RandomState state, LevelHeightAccessor height, BlockPos origin) {
		var world = (RTFRandomState) (Object) state;
		var wanted = Set.of(Biomes.LUSH_CAVES, Biomes.DRIPSTONE_CAVES);
		var question = new BiomeAreaLocate.Question(null, origin, wanted, 4);
		try (var scope = HydrologySearch.openStructureLocate(null, world.fluvialOverlay(), () -> false)) {
			var answer = BiomeAreaLocate.find(question, height, world.biomeSource(), state.sampler(), world.generatorContext().cache, 0);
			assertFalse(answer.unsettled());
			assertNotNull(answer.hit());
			return new BiomeAreaProbe(answer.hit().position(), answer.hit().id());
		}
	}
}
