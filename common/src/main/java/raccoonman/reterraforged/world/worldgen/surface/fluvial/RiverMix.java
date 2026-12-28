package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;

/** Cumulative percentages within a deposit. A null block leaves the biome's surface in place. */
enum RiverMix {
	KEEP(null),
	SAND(Blocks.SAND),
	RED_SAND(Blocks.RED_SAND),
	SANDSTONE(Blocks.SANDSTONE),
	RED_SANDSTONE(Blocks.RED_SANDSTONE),
	MUD(Blocks.MUD),
	DIRT(Blocks.DIRT),
	TURF(Blocks.GRASS_BLOCK),
	GULLY(72, Blocks.GRASS_BLOCK, Blocks.COARSE_DIRT),
	MEADOW(70, Blocks.MUD, Blocks.CLAY),
	OASIS(16, Blocks.DIRT, Blocks.GRASS_BLOCK),
	CLOSED_TURF(5, Blocks.DIRT, Blocks.GRASS_BLOCK),
	LOW_HOLLOW(36, Blocks.MUD, null),
	HOLLOW(25, Blocks.MUD, null),
	WADI(72, Blocks.SAND, Blocks.GRAVEL),
	RED_WADI(72, Blocks.RED_SAND, Blocks.GRAVEL),
	OLD_POOL(28, Blocks.CLAY, Blocks.MUD),
	SILT(55, Blocks.MUD, null),
	LOW_BANK(35, Blocks.MUD, null),
	OLD_BED(18, Blocks.MUD, null),
	ROCKY_SHORE(75, Blocks.GRAVEL, Blocks.ANDESITE),
	BEACH(55, Blocks.SAND, Blocks.GRAVEL),
	MARSH(20, Blocks.MUD, null),
	DAMP(25, Blocks.MUD, null),
	COLD(68, Blocks.GRAVEL, 88, Blocks.ANDESITE, Blocks.COBBLED_DEEPSLATE),
	DRY(85, Blocks.SAND, Blocks.GRAVEL),
	DESERT_BANK(75, Blocks.SAND, Blocks.SANDSTONE),
	DESERT(70, Blocks.SAND, 85, Blocks.SANDSTONE, Blocks.PACKED_MUD),
	DRY_DESERT(70, Blocks.SAND, 85, Blocks.SANDSTONE, Blocks.TERRACOTTA),
	BADLANDS(70, Blocks.RED_SAND, 85, Blocks.RED_SANDSTONE, Blocks.TERRACOTTA),
	PALE(45, Blocks.DIORITE, 65, Blocks.CALCITE, 90, Blocks.GRAVEL, Blocks.SAND),
	SAND_BAR(40, Blocks.GRAVEL, Blocks.SAND),
	GRAVEL_BAR(65, Blocks.GRAVEL, Blocks.SAND),
	STEEP_FAN(35, Blocks.COBBLESTONE, 80, Blocks.GRAVEL, Blocks.ANDESITE),
	FAN(45, Blocks.SAND, 80, Blocks.COARSE_DIRT, Blocks.GRAVEL),
	MOUTH(40, Blocks.CLAY, Blocks.MUD),
	SWAMP(41, Blocks.CLAY, 81, Blocks.MUD, 92, Blocks.SAND, Blocks.GRAVEL),
	SCAR(40, Blocks.DIRT, 70, Blocks.COARSE_DIRT, Blocks.ROOTED_DIRT),
	ROOTS(60, Blocks.ROOTED_DIRT, Blocks.MUD),
	BANK(60, Blocks.COARSE_DIRT, Blocks.ROOTED_DIRT),
	BAR(65, Blocks.SAND, Blocks.GRAVEL),
	POOL(20, Blocks.CLAY, 90, Blocks.SAND, Blocks.GRAVEL),
	STONE(35, Blocks.MOSSY_COBBLESTONE, 55, Blocks.COBBLESTONE, 80, Blocks.ANDESITE, Blocks.TUFF),
	DEEP(40, Blocks.GRAVEL, 60, Blocks.COBBLESTONE, 85, Blocks.ANDESITE, Blocks.TUFF),
	RIFFLE(45, Blocks.GRAVEL, 70, Blocks.COBBLESTONE, 90, Blocks.ANDESITE, Blocks.TUFF),
	BED(65, Blocks.GRAVEL, 85, Blocks.ANDESITE, 95, Blocks.COARSE_DIRT, Blocks.SAND);

	final Block first;
	final boolean fixed;
	private final Block second, third, last;
	private final int a, b, c;

	RiverMix(Block block) {
		this(100, block, block);
	}

	RiverMix(int a, Block first, Block second) {
		this(a, first, 100, second, second);
	}

	RiverMix(int a, Block first, int b, Block second, Block third) {
		this(a, first, b, second, 100, third, third);
	}

	RiverMix(int a, Block first, int b, Block second, int c, Block third, Block last) {
		this.fixed = a == 100;
		this.first = first;
		this.second = second;
		this.third = third;
		this.last = last;
		this.a = a;
		this.b = b;
		this.c = c;
	}

	Block pick(int patch, short marks) {
		if (this == GULLY) return (patch & 255) < 184 ? this.first : this.second;
		int p = (patch & 255) * 100 >>> 8;
		if (this == HOLLOW || this == LOW_HOLLOW) {
			return p * ColumnClass.STRENGTH_MAX < this.a * ColumnClass.strength(marks) ? this.first : null;
		}
		return p < this.a ? this.first : p < this.b ? this.second : p < this.c ? this.third : this.last;
	}
}
