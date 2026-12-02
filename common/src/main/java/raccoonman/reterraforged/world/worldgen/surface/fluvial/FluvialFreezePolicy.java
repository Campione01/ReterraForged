package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;

/** Snow climate for REALISTIC surface ice, shared by water settlement and vanilla's freeze checks. */
public final class FluvialFreezePolicy {
	private FluvialFreezePolicy() {
	}

	/**
	 * A channel requires a snowy biome at base temperature, with snow at the water's exposure. A lake follows the snow line
	 * of its land biome, at the same elevation as the would-be snow cover. That land climate is sampled before the lake can
	 * take a river biome. The exposed biome must also permit snow cover.
	 */
	public static boolean canFreeze(byte landform, Biome exposed, @Nullable Biome lakeLandBiome, BlockPos water) {
		BlockPos snow = water.above();
		if (!exposed.coldEnoughToSnow(water) || exposed.getPrecipitationAt(snow) != Biome.Precipitation.SNOW) {
			return false;
		}
		if (landform == FluvialLandform.CHANNEL) {
			return exposed.getBaseTemperature() < FluvialMarks.FREEZING_TEMPERATURE;
		}
		return lakeLandBiome == null || lakeLandBiome.getPrecipitationAt(snow) == Biome.Precipitation.SNOW;
	}

	/** Called after vanilla has found water that can freeze. Reads only the chunk that already holds that water. */
	public static boolean allowsVanillaFreeze(LevelReader level, BlockPos water) {
		if (!(level instanceof WorldGenLevel)) {
			return true;
		}
		int x = SectionPos.blockToSectionCoord(water.getX()), z = SectionPos.blockToSectionCoord(water.getZ());
		ChunkAccess chunk = level instanceof ServerLevel server ? server.getChunkSource().getChunkNow(x, z)
			: level.getChunk(x, z, ChunkStatus.EMPTY, false);
		return chunk == null || !FluvialFreezeProtection.contains(chunk, water);
	}
}
