package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;

/** The gaps run along the bank. Smaller patches within each stand follow the soil and the water that actually settled. */
final class RiverVegetation {
	private static final int[] DX = {-1, 1, 0, 0}, DZ = {0, 0, -1, 1};
	private static final int MOST_STEMS = 48, MOST_SHRUBS = 3;

	private RiverVegetation() {}

	static void place(RiverPlants.Patch p) {
		int start = p.seed ^ p.x0 * 73856093 ^ p.z0 * 19349663;
		// Visit all sixteen rows before returning to the same part of the chunk.
		for (int i = 0; i < 256 && p.plants + p.roots + p.reeds < MOST_STEMS; i++) {
			int local = (start + i * 73) & 255;
			int x = p.x0 + (local & 15), z = p.z0 + (local >> 4);
			Cell cell = p.cell(x, z);
			if (!cell.fluvialPlants() || cell.fluvialMouthWater()) continue;
			if (cell.fluvialRill != null) {
				if (CreekCover.special(cell)) CreekCover.plant(p, x, z, cell);
				continue;
			}
			if (ColumnClass.place(cell.fluvialClass) == ColumnClass.PLACE_BAR) {
				int part = ColumnClass.middleBar(cell.fluvialClass);
				// Wooded soil follows the original belt and shrub rules. Its wet rim still carries cane.
				if (part != 0 && (part == ColumnClass.BAR_RIM || (cell.fluvialReach & RiverDeposit.WOODED) == 0)) {
					if (p.context.levels.riverFaceCover && !RiverCover.wet(cell)) middleBar(p, x, z, part);
					continue;
				}
			}
			if (!p.group(x, z) || RiverPlants.bare(cell)) continue;
			if (cell.fluvialClass == 0 && !RiverDeposit.shore(cell.fluvialReach)) continue;
			if (RiverDeposit.tuft(cell.fluvialReach, cell.fluvialGrowth)) {
				tuft(p, x, z, ValueNoise.at(p.seed + 7, x, z));
				continue;
			}
			double cluster = ValueNoise.at(p.seed + 33, x / 5.0, z / 5.0);
			if (cluster < 0.22) continue;
			double draw = ValueNoise.at(p.seed + 7, x, z);
			if (RiverDeposit.guest(cell.fluvialReach)) {
				if (RiverDeposit.oasis(cell.fluvialReach)) oasis(p, x, z, cluster, draw);
			} else if (RiverDeposit.oldBed(cell.fluvialReach)) {
				if (ValueNoise.at(p.seed + 827, x / 13.0, z / 13.0) < 0.31) continue;
				oldBed(p, x, z, cell, cluster, draw);
			} else if (RiverDeposit.shore(cell.fluvialReach)) {
				shore(p, x, z, cell, cluster, draw);
			} else if (FluvialLandform.holdsWater(cell.fluvialLandform)) {
				if (draw < 0.35 * cluster) waterPlants(p, x, z, cell, draw / (0.35 * cluster));
			} else if (ColumnClass.band(cell.fluvialClass) != ColumnClass.BAND_NONE) {
				bank(p, x, z, cell, cluster, draw);
			}
		}
	}

	static void tuft(RiverPlants.Patch p, int x, int z, double draw) {
		int y = p.floor(x, z);
		if (!p.state(x, y, z).is(Blocks.GRASS_BLOCK) || p.cold(x, z) || !p.clear(x, y + 1, z)) return;
		boolean shrub = draw < 0.12 && p.shrubs == 0;
		if (herb(p, x, y, z, shrub ? Blocks.AZALEA : Blocks.SHORT_GRASS)) {
			if (shrub) p.shrubs++;
			p.plants++;
		}
	}

	static void oasis(RiverPlants.Patch p, int x, int z, double cluster, double draw) {
		if (draw >= cluster || p.cold(x, z)) return;
		int y = p.floor(x, z);
		var soil = p.state(x, y, z);
		if (!p.earth(soil) || !p.state(x, y + 1, z).isAir()) return;
		if (reeds(p, x, y, z, soil, 1 + (int) (3 * ValueNoise.at(p.seed + 113, x, z)))) {
			p.reeds++;
		} else if (draw < 0.03 && p.shrubs == 0 && herb(p, x, y, z, Blocks.AZALEA)) {
			p.shrubs++;
			p.plants++;
		} else if (draw < 0.32 * cluster && herb(p, x, y, z, Blocks.SHORT_GRASS)) p.plants++;
	}

	static void oldBed(RiverPlants.Patch p, int x, int z, Cell cell, double cluster, double draw) {
		if (p.cold(x, z)) return;
		if (FluvialLandform.holdsWater(cell.fluvialLandform)) {
			stillPool(p, x, z, cluster, draw);
			return;
		}
		boolean shelf = RiverDeposit.silt(cell.fluvialReach);
		if (draw >= cluster + (shelf ? 0.3 : 0)) return;
		int y = p.floor(x, z);
		BlockState soil = p.state(x, y, z);
		if (!p.state(x, y + 1, z).isAir()) return;
		if (cell.biome != BiomeType.TAIGA && cell.biome != BiomeType.COLD_STEPPE
				&& reeds(p, x, y, z, soil, 1 + (int) (3 * ValueNoise.at(p.seed + 113, x, z)))) {
			p.reeds++;
			return;
		}
		if (desert(cell) || !p.earth(soil) || draw >= (shelf ? 0.85 : 0.6) * cluster) return;
		double species = ValueNoise.at(p.seed + 983, x / 4.0, z / 4.0);
		boolean shrub = species > 0.72 && p.shrubs < MOST_SHRUBS;
		Block plant = shrub ? Blocks.AZALEA : species < 0.38 ? Blocks.TALL_GRASS : Blocks.SHORT_GRASS;
		if (herb(p, x, y, z, plant)) {
			p.plants++;
			if (shrub) p.shrubs++;
		}
	}

	private static void stillPool(RiverPlants.Patch p, int x, int z, double cluster, double draw) {
		int y = p.water(x, z), floor = p.floor(x, z);
		if (y <= floor || y - floor > 3 || !p.stillSurface(x, y, z)) return;
		double pads = ValueNoise.at(p.seed + 829, x / 7.0, z / 7.0);
		if (pads > 0.59 && draw < 0.75 * cluster && herb(p, x, y, z, Blocks.LILY_PAD)) {
			p.plants++;
			if (y == floor + 1) return;
		}
		if (cluster < 0.46 || draw > 0.54 * cluster) return;
		var grass = Blocks.SEAGRASS.defaultBlockState();
		if (grass.canSurvive(p.level, new BlockPos(x, floor + 1, z)) && p.immerse(x, floor + 1, z, grass)) p.plants++;
	}

	static void shore(RiverPlants.Patch p, int x, int z, Cell cell, double cluster, double draw) {
		if (desert(cell) || draw >= cluster) return;
		int y = p.floor(x, z);
		BlockState soil = p.state(x, y, z);
		if (!p.earth(soil) || !p.state(x, y + 1, z).isAir() || p.cold(x, z)) return;
		if ((cell.fluvialReach & RiverDeposit.LOW) != 0) {
			int height = 1 + (int) (3 * ValueNoise.at(p.seed + 113, x, z));
			if (reeds(p, x, y, z, soil, height)) p.reeds++;
			return;
		}
		boolean stand = (cell.fluvialGrowth & RiverGrowth.BAY_GRASS) != 0 && cluster >= 0.45;
		if (draw >= (stand ? 0.88 : 0.52) * cluster) return;
		double species = ValueNoise.at(p.seed + 97, x / 4.0, z / 4.0);
		Block plant = stand && species >= 0.18 ? Blocks.TALL_GRASS
			: species < 0.3 ? Blocks.FERN : species < 0.7 ? Blocks.TALL_GRASS : Blocks.SHORT_GRASS;
		if (herb(p, x, y, z, plant)) p.plants++;
	}

	private static boolean desert(Cell cell) {
		return cell.biome == BiomeType.DESERT || (cell.fluvialReach & (RiverDeposit.DESERT | RiverDeposit.DRY)) != 0;
	}

	// On a bar the stored part replaces the bank belt. Reject bare patches before consulting the biome.
	private static void middleBar(RiverPlants.Patch p, int x, int z, int part) {
		boolean rim = part == ColumnClass.BAR_RIM;
		if (!rim && part != ColumnClass.BAR_CORE && part != ColumnClass.BAR_TURF_MIX) return;
		double cluster = ValueNoise.at(p.seed + 33, x / 5.0, z / 5.0);
		if (cluster < 0.22 || ValueNoise.at(p.seed + 7, x, z) >= (rim ? cluster : 0.55 * cluster)) return;
		int y = p.floor(x, z);
		BlockState soil = p.state(x, y, z);
		if (rim) {
			if ((p.earth(soil) || soil.is(BlockTags.SAND)) && p.state(x, y + 1, z).isAir() && !p.cold(x, z)
					&& reeds(p, x, y, z, soil, 1 + (int) (3 * ValueNoise.at(p.seed + 113, x, z)))) p.reeds++;
		} else if (soil.is(Blocks.GRASS_BLOCK) && p.state(x, y + 1, z).isAir() && !p.unsuitable(x, z, true)) {
			double species = ValueNoise.at(p.seed + 97, x / 3.0, z / 3.0);
			if (herb(p, x, y, z, species < 0.55 ? Blocks.SHORT_GRASS : Blocks.TALL_GRASS)) p.plants++;
		}
	}

	static void bank(RiverPlants.Patch p, int x, int z, Cell cell, double cluster, double draw) {
		int y = p.floor(x, z);
		BlockState soil = p.state(x, y, z);
		boolean dirt = p.earth(soil);
		if ((!dirt && !soil.is(BlockTags.SAND)) || !p.state(x, y + 1, z).isAir() || p.cold(x, z)) return;
		if (ColumnClass.band(cell.fluvialClass) == ColumnClass.BAND_WET_EDGE) {
			if (draw < cluster && reeds(p, x, y, z, soil, 1 + (int) (3 * ValueNoise.at(p.seed + 113, x, z)))) p.reeds++;
			return;
		}
		boolean arid = desert(cell);
		if (arid && (!dirt || (cell.fluvialReach & RiverDeposit.LOW) == 0 || (cell.fluvialReach & RiverDeposit.DRY) != 0)) {
			if (draw < 0.07 * cluster && herb(p, x, y, z, Blocks.DEAD_BUSH)) p.plants++;
			return;
		}
		if (!dirt || draw >= 0.55 * cluster) return;
		double species = ValueNoise.at(p.seed + 97, x / 3.0, z / 3.0);
		boolean swamp = (cell.fluvialReach & RiverDeposit.SWAMP) != 0;
		Block plant = swamp ? (species < 0.1 ? Blocks.BLUE_ORCHID : species < 0.52 ? Blocks.LARGE_FERN : Blocks.TALL_GRASS)
			: switch (cell.biome) {
				case TAIGA -> species < 0.24 ? Blocks.SWEET_BERRY_BUSH : species < 0.58 ? Blocks.LARGE_FERN : Blocks.FERN;
				case TROPICAL_RAINFOREST -> species < 0.20 ? Blocks.BAMBOO_SAPLING : species < 0.6 ? Blocks.LARGE_FERN : Blocks.FERN;
				case TEMPERATE_FOREST, TEMPERATE_RAINFOREST -> species < 0.12 ? Blocks.AZALEA
					: species < 0.34 ? Blocks.FERN : species < 0.7 ? Blocks.TALL_GRASS : Blocks.SHORT_GRASS;
				case GRASSLAND -> species < 0.06 ? Blocks.OXEYE_DAISY : species < 0.45 ? Blocks.TALL_GRASS : Blocks.SHORT_GRASS;
				default -> species < 0.55 ? Blocks.SHORT_GRASS : Blocks.TALL_GRASS;
			};
		boolean shrub = plant == Blocks.SWEET_BERRY_BUSH || plant == Blocks.AZALEA;
		if (shrub && p.shrubs >= MOST_SHRUBS) return;
		if (herb(p, x, y, z, plant)) {
			p.plants++;
			if (shrub) p.shrubs++;
		}
	}

	static boolean reeds(RiverPlants.Patch p, int x, int y, int z, BlockState soil, int height) {
		if (!p.earth(soil) && !soil.is(BlockTags.SAND)) return false;
		for (int i = 0; i < 4; i++) {
			int ax = x + DX[i], az = z + DZ[i];
			if (!p.stillSurface(ax, y, az)) continue;
			var cane = Blocks.SUGAR_CANE.defaultBlockState();
			if (!p.clear(x, y + 1, z) || !cane.canSurvive(p.level, new BlockPos(x, y + 1, z))) return false;
			if (!p.put(x, y + 1, z, cane)) return false;
			for (int k = 2; k <= height; k++) if (!p.put(x, y + k, z, cane)) break;
			return true;
		}
		return false;
	}

	private static boolean herb(RiverPlants.Patch p, int x, int y, int z, Block block) {
		var state = block.defaultBlockState();
		boolean tall = state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF);
		if (tall && !p.clear(x, y + 2, z)) return false;
		if (!state.canSurvive(p.level, new BlockPos(x, y + 1, z)) || !p.put(x, y + 1, z, state)) return false;
		if (tall) p.put(x, y + 2, z, state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
		return true;
	}

	private static void waterPlants(RiverPlants.Patch p, int x, int z, Cell cell, double draw) {
		int place = ColumnClass.place(cell.fluvialClass);
		if (place == ColumnClass.PLACE_STEP || place == ColumnClass.PLACE_RIFFLE || place == ColumnClass.PLACE_BAR) return;
		int y = p.water(x, z), floor = p.floor(x, z);
		if (y <= floor || y - floor > 3 || p.cold(x, z) || !p.state(x, y, z).is(Blocks.WATER)
				|| !p.clear(x, y + 1, z) || !p.quiet(x, y, z)) return;
		boolean swamp = (cell.fluvialReach & RiverDeposit.SWAMP) != 0;
		boolean jungle = cell.biome == BiomeType.TROPICAL_RAINFOREST;
		if (desert(cell) && draw >= 0.07) return;
		if (swamp && y == floor + 1 && draw < 0.28 && p.earth(p.state(x, floor, z)) && bankBeside(p, x, y, z)) {
			if (root(p, x, y, z)) p.roots++;
			return;
		}
		if ((swamp || jungle) && draw < 0.48) {
			if (p.put(x, y + 1, z, Blocks.LILY_PAD.defaultBlockState())) p.plants++;
			return;
		}
		if (y == floor + 1 && draw > 0.75 && p.state(x, floor, z).is(Blocks.MUD)) {
			var lower = Blocks.SMALL_DRIPLEAF.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
			if (lower.canSurvive(p.level, new BlockPos(x, y, z)) && p.immerse(x, y, z, lower)) {
				p.put(x, y + 1, z, lower.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER)
					.setValue(BlockStateProperties.WATERLOGGED, false));
				p.plants++;
				return;
			}
		}
		var grass = Blocks.SEAGRASS.defaultBlockState();
		if (grass.canSurvive(p.level, new BlockPos(x, floor + 1, z)) && p.immerse(x, floor + 1, z, grass)) p.plants++;
	}

	private static boolean bankBeside(RiverPlants.Patch p, int x, int y, int z) {
		for (int i = 0; i < 4; i++) if (p.earth(p.state(x + DX[i], y, z + DZ[i]))) return true;
		return false;
	}

	static boolean root(RiverPlants.Patch p, int x, int y, int z) {
		var wet = Blocks.MANGROVE_ROOTS.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true);
		return p.immerse(x, y, z, wet);
	}
}
