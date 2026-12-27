package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Role;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants.Patch;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** Follow the surveyed end of a creek. The water planner alone decides which columns are wet. */
final class CreekCover {
	private CreekCover() {}

	static boolean special(Cell c) {
		if (c.fluvialRill == null) return false;
		return switch (c.fluvialRill.role()) {
			case DRY_GULLY, WET_MEADOW, SPRING -> true;
			default -> false;
		};
	}

	static Block bed(Cell c, boolean foreign, int seed, int x, int z) {
		return bed(c, foreign, seed, x, z, new RiverPatchField(false));
	}

	static Block bed(Cell c, boolean foreign, int seed, int x, int z, RiverPatchField field) {
		if (foreign && !c.fluvialRill.isWet()) return null;
		if (c.biome == BiomeType.DESERT) return (c.fluvialReach & RiverDeposit.BADLANDS) != 0 ? Blocks.RED_SAND : Blocks.SAND;
		if (!c.fluvialRill.isWet()) {
			return switch (c.fluvialRill.role()) {
				case WET_MEADOW -> field.paint(RiverMix.DAMP, c.fluvialClass, seed, x, z, RiverPatchField.SOIL);
				case DRY_GULLY -> field.paint(RiverMix.GULLY, c.fluvialClass, seed, x, z, RiverPatchField.SOIL);
				default -> null;
			};
		}
		return switch (c.fluvialRill.role()) {
			case WET_MEADOW -> field.paint(RiverMix.MEADOW, c.fluvialClass, seed, x, z, RiverPatchField.MEADOW);
			case SPRING -> Blocks.MOSSY_COBBLESTONE;
			default -> null;
		};
	}

	static void plant(Patch p, int x, int z, Cell c) {
		if (c.biome == BiomeType.DESERT || p.cold(x, z)) return;
		int roll = NoiseUtil.hash2D(p.seed + 211, x, z);
		Role role = c.fluvialRill.role();
		if (role == Role.DRY_GULLY) {
			int y = p.floor(x, z);
			var ground = p.state(x, y, z);
			if ((roll & 15) == 0 && p.boulders < 3 && (p.earth(ground) || ground.is(Blocks.GRAVEL))) {
				if (p.put(x, y + 1, z, Blocks.ANDESITE.defaultBlockState())) p.boulders++;
			} else if ((roll & 1) != 0 && p.earth(ground)) {
				grass(p, x, y, z, Blocks.SHORT_GRASS);
			}
			return;
		}
		// A spring is one column. The meadow already has a row of sources.
		for (int i = 0; i < 4; i++) {
			int d = (roll + i) & 3;
			int bx = x + (d == 0 ? 1 : d == 2 ? -1 : 0);
			int bz = z + (d == 1 ? 1 : d == 3 ? -1 : 0);
			if (!p.in(bx, bz)) continue;
			Cell side = p.cell(bx, bz);
			if (!side.fluvialPlants() || side.fluvialRill != null || side.biome == BiomeType.DESERT || RiverPlants.bare(side)
					|| p.water(bx, bz) != WaterSurfaceResolver.NO_WATER) continue;
			int y = p.floor(bx, bz);
			if (Math.abs(y - p.water(x, z)) > 1 || !p.earth(p.state(bx, y, bz))) continue;
			if (role == Role.SPRING && i < 2) {
				if (p.boulders < 3 && p.put(bx, y + 1, bz, Blocks.MOSSY_COBBLESTONE.defaultBlockState())) p.boulders++;
			} else if (role == Role.SPRING || (roll >>> (4 + i) & 1) != 0) {
				grass(p, bx, y, bz, role == Role.SPRING || (roll & 7) == 0 ? Blocks.FERN : Blocks.SHORT_GRASS);
			}
		}
	}

	private static void grass(Patch p, int x, int y, int z, Block plant) {
		var state = plant.defaultBlockState();
		if (state.canSurvive(p.level, new BlockPos(x, y + 1, z)) && p.put(x, y + 1, z, state)) p.plants++;
	}
}
