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
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;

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

	// A pool mark spans the whole cross-section, even in a broad river that needs an open middle.
	static boolean smallPool(Cell cell) {
		return ColumnClass.place(cell.fluvialClass) == ColumnClass.PLACE_POOL
			&& (cell.fluvialReach & (RiverDeposit.MEDIUM | RiverDeposit.LARGE)) == 0;
	}

	// A protected source must feed the falling sheet during settlement, including on the supply ring.
	static FluvialWaterPlanner.Freezer settlement(FluvialWaterPlanner.Columns columns, FluvialWaterPlanner.Freezer freezer) {
		if (freezer == FluvialWaterPlanner.Freezer.NEVER) return freezer;
		return (x, y, z) -> {
			var column = columns.at(x, z);
			if (column.legacyRill() || column.noIce(columns, x, z) || !freezer.freezes(x, y, z)) return false;
			return !column.riverSurface() || keepsChannelIce(column.smallPool(), y, columns, x, z)
				&& freezer.keepsIce(x, y, z, column.landform(), column.lakeLandBiome());
		};
	}

	static boolean keepsChannelIce(boolean pool, int top, FluvialWaterPlanner.Columns columns, int x, int z) {
		if (columns.top(x, z) != top) return false;
		int west = columns.top(x - 1, z), east = columns.top(x + 1, z);
		int north = columns.top(x, z - 1), south = columns.top(x, z + 1);
		if (step(west, top) || step(east, top) || step(north, top) || step(south, top)) return false;
		if (pool) return true;
		// A rim must face an interior column, or two rims could close a narrow bend.
		return west == WaterSurfaceResolver.NO_WATER && interior(columns, x + 1, z, top)
			|| east == WaterSurfaceResolver.NO_WATER && interior(columns, x - 1, z, top)
			|| north == WaterSurfaceResolver.NO_WATER && interior(columns, x, z + 1, top)
			|| south == WaterSurfaceResolver.NO_WATER && interior(columns, x, z - 1, top);
	}

	private static boolean interior(FluvialWaterPlanner.Columns columns, int x, int z, int top) {
		return columns.top(x, z) == top && columns.top(x - 1, z) == top && columns.top(x + 1, z) == top
			&& columns.top(x, z - 1) == top && columns.top(x, z + 1) == top;
	}

	private static boolean step(int neighbour, int top) {
		return neighbour != WaterSurfaceResolver.NO_WATER && neighbour != top;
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
