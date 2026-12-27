package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants.Patch;

import static raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants.bare;

/** The water selects a rock's site. Its whole footprint and every fallen trunk stay on dry ground. */
final class RiverDebris {
	private static final int MAX_BOULDERS = 3;
	private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};

	private RiverDebris() {}

	static void place(Patch p) {
		int bearing = Driftwood.bearing(p.seed, p.x0 >> 4, p.z0 >> 4);
		boolean ordinary = Driftwood.ordinary(p.seed, p.x0 >> 4, p.z0 >> 4);
		// An odd stride visits every column once without always giving the north bank first choice.
		int start = NoiseUtil.hash2D(p.seed, p.x0, p.z0);
		for (int i = 0; i < 256; i++) {
			if (p.boulders >= MAX_BOULDERS && p.logs > 0) break;
			int index = start + 73 * i;
			int x = p.x0 + (index & 15), z = p.z0 + (index >> 4 & 15);
			Cell c = p.cell(x, z);
			if (!c.fluvialPlants() || (c.fluvialReach & RiverDeposit.DRY) != 0) continue;
			if (RiverDeposit.shore(c.fluvialReach)) {
				if (p.boulders < MAX_BOULDERS && p.rockGroup(x, z)) shoreStone(p, x, z);
			} else if (c.fluvialClass == 0) {
				continue;
			} else if (c.fluvialLandform == FluvialLandform.CHANNEL) {
				int limit = (c.fluvialReach & (RiverDeposit.MEDIUM | RiverDeposit.LARGE)) == 0 ? 2 : MAX_BOULDERS;
				if (p.boulders < limit && ColumnClass.place(c.fluvialClass) == ColumnClass.PLACE_STEP
						&& p.rockGroup(x, z)) rocks(p, x, z, c.fluvialReach);
			} else if (p.logs == 0 && bearing >= 0 && bank(c)) {
				boolean bar = bare(c);
				if (bar ? !p.head(x, z) : !low(c)) continue;
				if (Driftwood.accepts(c, bearing, ordinary, bar, swamp(c), woodland(c))) trunk(p, x, z, c, bar, bearing);
			}
		}
	}

	private static void shoreStone(Patch p, int x, int z) {
		int draw = NoiseUtil.hash2D(p.seed + 853, x, z);
		if ((draw & 15) != 0) return;
		int y = p.floor(x, z);
		var soil = p.state(x, y, z);
		if (!soil.is(Blocks.GRAVEL) && !soil.is(Blocks.ANDESITE)) return;
		Block rock = (draw & 16) == 0 ? Blocks.COBBLESTONE : Blocks.ANDESITE;
		if (p.put(x, y + 1, z, rock.defaultBlockState())) p.boulders++;
	}

	private static boolean bank(Cell c) {
		if (RiverDeposit.shore(c.fluvialReach)) return false;
		return c.fluvialPlants() && (c.fluvialReach & (RiverDeposit.WOODED | RiverDeposit.DRY)) == 0
			&& c.fluvialLandform != FluvialLandform.SEA && !FluvialLandform.holdsWater(c.fluvialLandform)
			&& ColumnClass.place(c.fluvialClass) != ColumnClass.PLACE_ROOT_SPUR && RiverDeposit.cause(c.fluvialReach) != RiverTable.CAUSE_ROOTS
			&& c.biome != BiomeType.TUNDRA && c.biome != BiomeType.ALPINE;
	}

	private static boolean low(Cell c) {
		int band = ColumnClass.band(c.fluvialClass);
		return band == ColumnClass.BAND_WET_EDGE || band == ColumnClass.BAND_FLOODED || (c.fluvialReach & RiverDeposit.LOW) != 0;
	}

	private static boolean supported(Patch p, int x, int y, int z) {
		BlockState ground = p.state(x, y, z);
		return ground.getFluidState().isEmpty() && ground.blocksMotion()
			&& (p.earth(ground) || ground.is(BlockTags.SAND) || ground.is(BlockTags.BASE_STONE_OVERWORLD)
				|| ground.is(Blocks.GRAVEL) || ground.is(Blocks.CLAY)
				|| ground.is(Blocks.COBBLESTONE) || ground.is(Blocks.MOSSY_COBBLESTONE) || ground.is(Blocks.STONE)
				|| ground.is(Blocks.ANDESITE) || ground.is(Blocks.TUFF) || ground.is(Blocks.SAND) || ground.is(Blocks.RED_SAND));
	}

	private static void rocks(Patch p, int x, int z, int reach) {
		int water = p.water(x, z);
		if (water == WaterSurfaceResolver.NO_WATER) return;
		int sides = 0;
		for (int d = 0; d < 4; d++) {
			int u = x + DX[d], v = z + DZ[d];
			// A source on the lip may not itself be flowing. Reject an unobserved edge too.
			if (!p.in(u, v)) return;
			int adjacent = p.water(u, v);
			if (adjacent != WaterSurfaceResolver.NO_WATER) {
				if (adjacent < water) return;
			} else if (bank(p.cell(u, v)) && !bare(p.cell(u, v))) {
				sides |= 1 << d;
			}
		}
		if (sides == 0 || p.cold(x, z)) return;
		BlockState surface = p.state(x, water, z);
		if (!surface.is(Blocks.WATER) || !surface.getFluidState().isSource() || !p.quiet(x, water, z)) return;
		int roll = NoiseUtil.hash2D(p.seed + 197, x, z);
		boolean large = (reach & RiverDeposit.LARGE) != 0;
		boolean small = !large && (reach & RiverDeposit.MEDIUM) == 0;
		int width = large ? 3 + (roll >>> 8) % 3 : (small ? 1 : 2) + (roll >>> 8 & 1);
		for (int i = 0; i < 4; i++) {
			int d = (roll + i) & 3;
			if ((sides & 1 << d) == 0) continue;
			int u = x + DX[d], v = z + DZ[d];
			if (large && !p.gorge(x, z) && !p.cell(u, v).fluvialGorgeWall) continue;
			if (boulder(p, u, v, DX[d], DZ[d], water, width, small, roll)) {
				p.boulders++;
				return;
			}
		}
	}

	private static boolean footing(Patch p, int x, int y, int z) {
		if (!p.in(x, z) || p.floor(x, z) != y || p.water(x, z) != WaterSurfaceResolver.NO_WATER) return false;
		Cell c = p.cell(x, z);
		return bank(c) && !bare(c) && supported(p, x, y, z) && p.clear(x, y + 1, z);
	}

	private static boolean boulder(Patch p, int x, int z, int dx, int dz, int water, int width, boolean small, int roll) {
		int first = -((width - (roll >>> 2 & 1)) / 2);
		// Seat the low end one block deeper on sloping ground without replacing the bank.
		int low = water + 2, y = water;
		for (int t = first; t < first + width; t++) {
			int u = x - t * dz, v = z + t * dx;
			if (!p.in(u, v)) return false;
			int floor = p.floor(u, v);
			if (floor < water || floor > water + 2) return false;
			low = Math.min(low, floor);
			y = Math.max(y, floor);
		}
		if (y - low > (small ? 0 : 1)) return false;
		for (int t = first; t < first + width; t++) {
			int u = x - t * dz, v = z + t * dx;
			int floor = p.floor(u, v);
			if (!footing(p, u, floor, v) || floor < y && !p.clear(u, y + 1, v) || !p.quiet(u, water, v)) return false;
		}
		Block stone = switch ((roll >>> 12) % 17) {
			case 0 -> Blocks.TUFF;
			case 1, 2, 3 -> Blocks.COBBLESTONE;
			case 4, 5, 6, 7, 8, 9 -> Blocks.ANDESITE;
			default -> Blocks.STONE;
		};
		for (int t = first; t < first + width; t++) {
			int u = x - t * dz, v = z + t * dx;
			boolean moss = width > 1 ? t == first : (roll & 16) == 0;
			if (p.floor(u, v) < y && !p.put(u, y, v, Blocks.MOSSY_COBBLESTONE.defaultBlockState())) return false;
			if (!p.put(u, y + 1, v, (moss ? Blocks.MOSSY_COBBLESTONE : stone).defaultBlockState())) return false;
		}
		if (!small) {
			// A low, broken shoulder rests against the slope, with moss on the spray side.
			int shoulder = (width - 2) / 2;
			for (int t = -shoulder; t <= shoulder; t++) {
				int u = x + dx - t * dz, v = z + dz + t * dx;
				if (footing(p, u, y, v)) p.put(u, y + 1, v, stone.defaultBlockState());
			}
			if (width > 2 || (roll & 32) != 0) p.put(x, y + 2, z, stone.defaultBlockState());
			if ((roll & 64) != 0) p.put(x - first * dz, y + 2, z + first * dx, Blocks.MOSS_CARPET.defaultBlockState());
		}
		return true;
	}

	private static boolean swamp(Cell c) {
		return c.fluvialWetland || (c.fluvialReach & RiverDeposit.SWAMP) != 0 || ColumnClass.place(c.fluvialClass) == ColumnClass.PLACE_BACK_SWAMP;
	}

	private static boolean woodland(Cell c) {
		return swamp(c) || c.biome == BiomeType.TAIGA || c.biome == BiomeType.TEMPERATE_FOREST
			|| c.biome == BiomeType.TEMPERATE_RAINFOREST || c.biome == BiomeType.TROPICAL_RAINFOREST;
	}

	private static Block wood(Cell c, int roll) {
		boolean stripped = (roll >>> 9) % 5 == 0;
		if (swamp(c)) return stripped ? Blocks.STRIPPED_MANGROVE_LOG : Blocks.MANGROVE_LOG;
		if (c.biome == BiomeType.TAIGA) return stripped ? Blocks.STRIPPED_SPRUCE_LOG : Blocks.SPRUCE_LOG;
		if (c.biome == BiomeType.TROPICAL_RAINFOREST) return stripped ? Blocks.STRIPPED_JUNGLE_LOG : Blocks.JUNGLE_LOG;
		if (c.biome == BiomeType.SAVANNA || c.biome == BiomeType.DESERT || (c.fluvialReach & RiverDeposit.DESERT) != 0) {
			return stripped ? Blocks.STRIPPED_ACACIA_LOG : Blocks.ACACIA_LOG;
		}
		if ((roll & 32) != 0) return stripped ? Blocks.STRIPPED_BIRCH_LOG : Blocks.BIRCH_LOG;
		return stripped ? Blocks.STRIPPED_OAK_LOG : Blocks.OAK_LOG;
	}

	private static void trunk(Patch p, int x, int z, Cell c, boolean drift, int bearing) {
		int roll = NoiseUtil.hash2D(p.seed - 239, x, z);
		boolean narrow = (c.fluvialReach & (RiverDeposit.MEDIUM | RiverDeposit.LARGE)) == 0;
		int length = Driftwood.length(bearing, narrow, roll);
		int y = p.floor(x, z);
		// The axis is unsigned. At a head the rest of the bar decides which end can carry the trunk.
		for (int side = 0; side < 2; side++) {
			int sign = ((roll + side) & 1) == 0 ? 1 : -1;
			if (!fits(p, x, y, z, bearing, sign, length, drift)) continue;
			BlockState log = wood(c, roll).defaultBlockState();
			for (int i = 0; i < length; i++) {
				int dx = Driftwood.x(bearing, i), dz = Driftwood.z(bearing, i);
				int next = i + 1 == length ? i - 1 : i + 1;
				var axis = dx == Driftwood.x(bearing, next) ? Direction.Axis.Z : Direction.Axis.X;
				if (!p.put(x + sign * dx, y + 1, z + sign * dz, log.setValue(RotatedPillarBlock.AXIS, axis))) return;
			}
			p.logs++;
			if (!drift && (roll & 12) == 0) p.put(x + sign * Driftwood.x(bearing, length / 2), y + 2,
				z + sign * Driftwood.z(bearing, length / 2), Blocks.MOSS_CARPET.defaultBlockState());
			return;
		}
	}

	private static boolean fits(Patch p, int x, int y, int z, int bearing, int sign, int length, boolean drift) {
		if (!p.in(x + sign * Driftwood.x(bearing, length - 1), z + sign * Driftwood.z(bearing, length - 1))) return false;
		for (int i = 0; i < length; i++) {
			int u = x + sign * Driftwood.x(bearing, i), v = z + sign * Driftwood.z(bearing, i);
			Cell c = p.cell(u, v);
			if (!bank(c) || bare(c) != drift || !drift && !low(c) || p.floor(u, v) != y
					|| p.water(u, v) != WaterSurfaceResolver.NO_WATER) return false;
		}
		for (int i = 0; i < length; i++) {
			int u = x + sign * Driftwood.x(bearing, i), v = z + sign * Driftwood.z(bearing, i);
			if (!supported(p, u, y, v) || !p.clear(u, y + 1, v)) return false;
		}
		return true;
	}
}
