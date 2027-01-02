package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverCoast;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverGrowth;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SandBand;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

/** The cover of one finished column. A bank decision to keep the local soil also takes precedence over old exact layers. */
public final class RiverCover {
	private RiverCover() {}

	/** Geometry and water are final. A dressed face wins over a beach, then loose apron cover can use the remaining soil. */
	public enum Bank { FACE, BEACH, SOIL, APRON, OTHER }

	public static Bank bank(Cell cell) {
		if ((cell.fluvialFlags & Cell.BLUFF) != 0) return Bank.FACE;
		if (cell.fluvialRill == null && !cell.fluvialGorgeWall && !wet(cell)) {
			int code = WetBed.bank(cell);
			if (code == SandBand.BEACH) return Bank.BEACH;
			if (code == SandBand.SOIL) return Bank.SOIL;
		}
		return ColumnClass.place(cell.fluvialClass) == ColumnClass.PLACE_SCREE ? Bank.APRON : Bank.OTHER;
	}

	/** Exposed mineral lake shelves need the same dry neighbours as river beaches. */
	public static boolean needsPatch(Cell cell) {
		if (bank(cell) == Bank.BEACH) return true;
		return cell.fluvialSurface() && RiverDeposit.shore(cell.fluvialReach)
			&& RiverDeposit.shoreGrain(cell.fluvialReach) == ColumnClass.GRAIN_GRAVEL_SAND && !wet(cell);
	}

	static boolean applies(Cell c) {
		return c.fluvialSurface() && (c.fluvialClass != 0 || RiverDeposit.shore(c.fluvialReach) || CreekCover.special(c) || FluvialLandform.holdsWater(c.fluvialLandform)
			|| c.fluvialLandform == FluvialLandform.BANK || c.fluvialLandform == FluvialLandform.SHORE
			|| c.fluvialLandform == FluvialLandform.DELTA || c.fluvialGorgeWall
			|| (c.fluvialReach & (RiverDeposit.DRY | RiverDeposit.COAST | RiverDeposit.SWAMP)) != 0);
	}

	static boolean wet(Cell cell) {
		return FluvialLandform.holdsWater(cell.fluvialLandform) || cell.fluvialLandform == FluvialLandform.SEA;
	}

	@Nullable
	static Block top(Cell c, Levels levels, int seed, BlockPos floor, @Nullable Holder<Biome> local, @Nullable RockBeds rock) {
		boolean wet = wet(c);
		if (!wet && RiverDeposit.highDeposit(c.fluvialReach, c.fluvialClass) && !CreekCover.special(c)) return null;
		int reach = RiverDeposit.bedReach(c.fluvialReach, WetBed.cover(c));
		return paint(c, levels, seed, floor, local, rock, new RiverPatchField(false), wet, reach);
	}

	static boolean moss(Cell c, int seed, BlockPos floor, @Nullable Holder<Biome> local) {
		return c.biome != BiomeType.DESERT && c.biome != BiomeType.ALPINE && c.biome != BiomeType.TUNDRA
			&& (local == null || !local.value().coldEnoughToSnow(floor.above()))
			&& RiverPatches.soil(seed, floor.getX(), floor.getZ()) < 58 + 86 * c.moisture;
	}

	static Block rapid(Cell c, int seed, BlockPos floor, RiverPatchField field) {
		return field.paint(RiverMix.RIFFLE, c.fluvialClass, seed, floor.getX(), floor.getZ(), RiverPatchField.SOIL, -1);
	}

	/** The caller has already excluded high dry deposits and resolved the wet donor. */
	@Nullable
	static Block paint(Cell c, Levels levels, int seed, BlockPos floor, @Nullable Holder<Biome> local, @Nullable RockBeds rock,
			RiverPatchField field, boolean wet, int reach) {
		int x = floor.getX(), y = floor.getY(), z = floor.getZ();
		if (!wet && RiverDeposit.spray(c.fluvialClass) && moss(c, seed, floor, local)) return Blocks.MOSSY_COBBLESTONE;
		if (!wet && ColumnClass.rapidStone(c.fluvialClass)) return rapid(c, seed, floor, field);
		boolean snowy = c.biome == BiomeType.TUNDRA || c.biome == BiomeType.ALPINE;
		if (!wet && (snowy || local != null && local.value().coldEnoughToSnow(floor.above()))) return null;
		if (!wet && levels.riverFaceCover && ColumnClass.place(c.fluvialClass) == ColumnClass.PLACE_BAR) {
			int bar = ColumnClass.middleBar(c.fluvialClass);
			if (bar != 0) {
				int patch = bar >= ColumnClass.BAR_GRAVEL_MIX ? RiverPatches.soil(seed, 2 * x, 2 * z) : 0;
				return middleBar(bar, reach, foreign(local), patch);
			}
		}
		boolean foreign = foreign(local);
		if (CreekCover.special(c) && !snowy) return CreekCover.bed(c, foreign, seed, x, z, field);

		boolean pale = false;
		if (wet && (reach & RiverDeposit.KARST) != 0 && rock != null) {
			var layer = rock.at(rock.shift(x, z) + y);
			pale = layer.is(Blocks.DIORITE) || layer.is(Blocks.CALCITE);
		}
		int mask = -1;
		if (wet && (reach & RiverDeposit.COAST) != 0) {
			mask = RiverPatches.patch(seed, x, z, reach);
		} else if (!wet && foreign && low(c)) {
			mask = RiverPatches.margin(seed, x, z) << 8;
		}
		RiverMix mix = select(c, wet, foreign, snowy, pale, Math.max(0, mask));
		// An exact dry lift can put an ordinary shoal in the flooded band too.
		if (levels.riverFaceCover && ColumnClass.place(c.fluvialClass) == ColumnClass.PLACE_RIFFLE
				&& (wet ? mix == RiverMix.BED : ColumnClass.band(c.fluvialClass) == ColumnClass.BAND_WET_EDGE
					|| ColumnClass.band(c.fluvialClass) == ColumnClass.BAND_FLOODED && ColumnClass.raisedBoulder(c.fluvialClass))) {
			mix = RiverMix.RIFFLE;
		}
		if (mix.fixed) return mix.first;
		if (wet && mix == RiverMix.RIFFLE && WaterSurfaceResolver.surfaceY(c, levels) - y >= 4) mix = RiverMix.DEEP;
		boolean river = !RiverDeposit.shore(reach) && (c.fluvialLandform == FluvialLandform.CHANNEL || c.fluvialClass != 0);
		int source = wet ? RiverPatchField.water(c.fluvialReach, river) : RiverPatchField.SOIL;
		return field.paint(mix, c.fluvialClass, seed, x, z, source, wet ? mask : -1);
	}

	private static boolean low(Cell c) {
		return (c.fluvialReach & RiverDeposit.LOW) != 0 || ColumnClass.band(c.fluvialClass) == ColumnClass.BAND_WET_EDGE;
	}

	@Nullable
	static Block choose(Cell c, boolean wet, boolean foreign, boolean snowy, boolean pale, int depth, int patch) {
		if (!wet) {
			int bar = ColumnClass.middleBar(c.fluvialClass);
			if (bar != 0) return snowy ? null : middleBar(bar, c.fluvialReach, foreign, patch);
			if (RiverDeposit.highDeposit(c.fluvialReach, c.fluvialClass)) return null;
		}
		var mix = select(c, wet, foreign, snowy, pale, patch);
		if (depth >= 4 && mix == RiverMix.RIFFLE) mix = RiverMix.DEEP;
		return mix.pick(patch, c.fluvialClass);
	}

	private static RiverMix select(Cell c, boolean wet, boolean foreign, boolean snowy, boolean pale, int mask) {
		short cover = WetBed.cover(c);
		int reach = RiverDeposit.bedReach(c.fluvialReach, cover);
		short marks = c.fluvialClass;
		if (wet && ColumnClass.sill(marks)) return RiverMix.STONE;
		boolean red = (reach & RiverDeposit.BADLANDS) != 0;
		RiverMix sand = red ? RiverMix.RED_SAND : RiverMix.SAND;
		if (wet && !snowy && RiverDeposit.guest(reach)) return sand;
		int bed = wet && (reach & RiverDeposit.COAST) == 0 ? cover : 0;
		int grain = bed == 0 ? ColumnClass.grain(marks) : bed & 7;
		int place = bed == 0 ? ColumnClass.place(marks) : bed >> 3 & 7;
		boolean mouth = (reach & RiverDeposit.COAST) != 0;
		if (wet && mouth && RiverCoast.seaBed(c.fluvialReach, c.fluvialLandform == FluvialLandform.SEA, mask >>> 8 & 255)) {
			return RiverMix.KEEP;
		}
		int cause = wet && mouth ? 0 : RiverDeposit.cause(c.fluvialReach);
		boolean deposit = place == ColumnClass.PLACE_BAR || place == ColumnClass.PLACE_SPIT;
		boolean bar = deposit || cause == RiverTable.CAUSE_SPIT || cause == RiverTable.CAUSE_BAR && ColumnClass.band(marks) == ColumnClass.BAND_WET_EDGE;
		boolean scar = place == ColumnClass.PLACE_SCAR || cause == RiverTable.CAUSE_SCAR || cause == RiverTable.CAUSE_SLUMP;
		boolean dry = place == ColumnClass.PLACE_DRY_BED || (reach & RiverDeposit.DRY) != 0;
		boolean low = low(c);
		boolean swamp = (reach & RiverDeposit.SWAMP) != 0 || place == ColumnClass.PLACE_BACK_SWAMP;
		boolean flat = c.fluvialLandform == FluvialLandform.DELTA;
		boolean fan = place == ColumnClass.PLACE_FAN;
		boolean desert = red || c.biome == BiomeType.DESERT || (reach & RiverDeposit.DESERT) != 0;
		boolean outside = !low || (mask >>> 8 & 255) >= 115;
		if (!wet) {
			if (snowy) return RiverMix.KEEP;
			Bank bank = bank(c);
			if (bank == Bank.SOIL && (foreign || WetBed.local(c))) return RiverMix.KEEP;
			if (!foreign) {
				if (bank == Bank.BEACH) return desert ? sand : RiverMix.SAND_BAR;
				if (bank == Bank.SOIL) {
					if (RiverDeposit.guest(reach) && (low || deposit || ColumnClass.band(marks) == ColumnClass.BAND_FLOODED)) {
						return low ? RiverMix.TURF : RiverMix.CLOSED_TURF;
					}
					return scar && low ? RiverMix.SCAR : RiverMix.KEEP;
				}
			}
			if (flat && mouth) return RiverCoast.beach(c.fluvialReach) ? RiverMix.SAND : RiverMix.MUD;
			if (place == ColumnClass.PLACE_BACK_SWAMP && !RiverDeposit.guest(reach)) {
				if (foreign || ColumnClass.strength(marks) == 0) return RiverMix.KEEP;
				return low ? RiverMix.LOW_HOLLOW : RiverMix.HOLLOW;
			}
			if (dry && (reach & RiverDeposit.DESERT) != 0) {
				if (foreign && !deposit && !low) return RiverMix.KEEP;
				if (cause == RiverTable.CAUSE_ROCK) return red ? RiverMix.RED_SANDSTONE : RiverMix.SANDSTONE;
				return red ? RiverMix.RED_WADI : RiverMix.WADI;
			}
			if (RiverDeposit.guest(reach)) {
				if (foreign && !deposit && outside) return RiverMix.KEEP;
				if (deposit || place == ColumnClass.PLACE_LEVEE) return sand;
				if (RiverDeposit.tuft(reach, c.fluvialGrowth)) return foreign ? RiverMix.KEEP : RiverMix.TURF;
				if (!RiverDeposit.oasis(reach)) return sand;
				return (WetBed.growth(c) & RiverGrowth.TURF_EDGE) == 0 ? RiverMix.OASIS : RiverMix.TURF;
			}
		}
		if (RiverDeposit.oldBed(reach) && !snowy) {
			if (!wet && foreign && outside) return RiverMix.KEEP;
			if (desert) return sand;
			if (wet) return RiverMix.OLD_POOL;
			if (RiverDeposit.silt(reach)) return RiverMix.SILT;
			return low ? RiverMix.LOW_BANK : RiverMix.OLD_BED;
		}
		if (!wet) {
			if (place == ColumnClass.PLACE_LEVEE) return RiverMix.KEEP;
			if (RiverDeposit.shore(reach)) {
				if (foreign && outside) return RiverMix.KEEP;
				if (desert) return sand;
				grain = RiverDeposit.shoreGrain(reach);
				if (grain == ColumnClass.GRAIN_ROCK) return RiverMix.ROCKY_SHORE;
				if (grain == ColumnClass.GRAIN_GRAVEL_SAND) return RiverMix.BEACH;
				if (swamp) return low ? RiverMix.LOW_BANK : RiverMix.MARSH;
				return RiverMix.DAMP;
			}
			if (!low && !dry && !bar && !fan && !flat) return RiverMix.KEEP;
			if (foreign && !dry && !deposit && !flat && !fan && (!low || !scar && outside)) return RiverMix.KEEP;
			if (bar && (reach & RiverDeposit.WOODED) != 0) return swamp ? RiverMix.DAMP : RiverMix.DIRT;
		}
		if (snowy || wet && c.biome == BiomeType.TAIGA && (c.fluvialLandform == FluvialLandform.CHANNEL
				|| c.fluvialLandform == FluvialLandform.CREEK)) return RiverMix.COLD;
		if (desert || dry) {
			if (!desert) return RiverMix.DRY;
			if (red) return RiverMix.BADLANDS;
			if (!wet) return RiverMix.DESERT_BANK;
			return dry ? RiverMix.DRY_DESERT : RiverMix.DESERT;
		}
		if (pale) return RiverMix.PALE;
		if (!wet && bar && !mouth && !swamp) return grain == ColumnClass.GRAIN_FINE_SAND ? RiverMix.SAND_BAR : RiverMix.GRAVEL_BAR;
		if (fan) {
			if (c.gradient > 0.12F) return RiverMix.STEEP_FAN;
			if (foreign && outside) return RiverMix.KEEP;
			return RiverMix.FAN;
		}
		if (flat) return low ? RiverMix.SAND : RiverMix.MUD;
		if (swamp || grain == ColumnClass.GRAIN_MUD) {
			if (wet) return mouth ? RiverMix.MOUTH : RiverMix.SWAMP;
			return low ? RiverMix.LOW_BANK : RiverMix.KEEP;
		}
		if (!wet) {
			if (bar) return RiverMix.BAR;
			if (scar) return RiverMix.SCAR;
			if (cause == RiverTable.CAUSE_ROOTS || place == ColumnClass.PLACE_ROOT_SPUR) return RiverMix.ROOTS;
			if (cause == RiverTable.CAUSE_NONE || place == ColumnClass.PLACE_WATERING_PLACE) return RiverMix.KEEP;
			return RiverMix.BANK;
		}
		if (mouth || c.fluvialLandform == FluvialLandform.LAKE || place == ColumnClass.PLACE_POOL
				|| grain == ColumnClass.GRAIN_FINE_SAND) return RiverMix.POOL;
		if (place == ColumnClass.PLACE_STEP || grain == ColumnClass.GRAIN_ROCK) return RiverMix.STONE;
		if (grain == ColumnClass.GRAIN_COARSE_GRAVEL || bar) return RiverMix.RIFFLE;
		return RiverMix.BED;
	}

	static boolean foreign(@Nullable Holder<Biome> local) {
		if (local == null) return false;
		var key = local.unwrapKey().orElse(null);
		return key == null || !"minecraft".equals(key.location().getNamespace());
	}

	@Nullable
	private static Block middleBar(int part, int reach, boolean foreign, int patch) {
		Block sand = (reach & RiverDeposit.BADLANDS) != 0 ? RiverMix.RED_SAND.first : RiverMix.SAND.first;
		return switch (part) {
			case ColumnClass.BAR_HEAD -> Blocks.GRAVEL;
			case ColumnClass.BAR_CORE -> foreign ? null : RiverMix.TURF.first;
			case ColumnClass.BAR_GRAVEL_MIX -> patch < 166 ? Blocks.GRAVEL : sand;
			case ColumnClass.BAR_SAND_MIX -> patch < 90 ? Blocks.GRAVEL : sand;
			case ColumnClass.BAR_TURF_MIX -> patch < 128 ? sand : foreign ? null : RiverMix.TURF.first;
			default -> sand;
		};
	}

	/** Sandstone belongs below the sand. Keep existing water under a bed undisturbed. */
	static Block support(Block top) {
		if (top == Blocks.GRASS_BLOCK || top == Blocks.MOSS_BLOCK) return Blocks.DIRT;
		if (top == Blocks.SAND) return Blocks.SANDSTONE;
		if (top == Blocks.RED_SAND) return Blocks.RED_SANDSTONE;
		return top == Blocks.GRAVEL ? Blocks.ANDESITE : top;
	}

	static BlockState under(Block top, @Nullable ChunkAccess chunk, BlockPos.MutableBlockPos pos, int x, int y, int z) {
		// Noise can leave the planned bed under water. Dress the exposed stone without raising it.
		if (top == Blocks.SAND && chunk != null && FallingBlock.isFree(chunk.getBlockState(pos.set(x, y + 1, z)))) {
			return supported(top, chunk, pos, x, y, z);
		}
		return support(top).defaultBlockState();
	}

	static BlockState supported(Block top, @Nullable ChunkAccess chunk, BlockPos.MutableBlockPos pos, int x, int y, int z) {
		if (!(top instanceof FallingBlock)) return top.defaultBlockState();
		var solid = support(top).defaultBlockState();
		if (chunk == null || y <= chunk.getMinBuildHeight()) return unsupported(top);
		pos.set(x, y - 1, z);
		var below = chunk.getBlockState(pos);
		if (below.isAir()) chunk.setBlockState(pos, solid, false);
		else if (FallingBlock.isFree(below)) return unsupported(top);
		return top.defaultBlockState();
	}

	private static BlockState unsupported(Block top) {
		return (top == Blocks.SAND ? Blocks.CLAY : support(top)).defaultBlockState();
	}
}
