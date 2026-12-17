package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMaterialV2;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;

/** Vanilla blocks for the solid material spans of a REALISTIC column. */
enum FluvialMaterialPalette {
	//     Bed             Bar          Bank              Floodplain   Oxbow              Mud
	DESERT(Blocks.SAND, Blocks.SAND, Blocks.SANDSTONE, Blocks.SAND, Blocks.SAND, Blocks.CLAY),
	BADLANDS(Blocks.RED_SAND, Blocks.RED_SAND, Blocks.TERRACOTTA, Blocks.RED_SAND, Blocks.RED_SAND, Blocks.CLAY),
	COLD(Blocks.GRAVEL, Blocks.GRAVEL, Blocks.STONE, Blocks.GRAVEL, Blocks.GRAVEL, Blocks.CLAY),
	SWAMP(Blocks.CLAY, Blocks.SAND, Blocks.MUD, Blocks.MUD, Blocks.CLAY, Blocks.MUD),
	TEMPERATE(Blocks.GRAVEL, Blocks.SAND, Blocks.COARSE_DIRT, Blocks.DIRT, Blocks.CLAY, Blocks.MUD),
	COAST(Blocks.SAND, Blocks.SAND, Blocks.SAND, Blocks.SAND, Blocks.SAND, Blocks.SAND);

	private static final Material[] MATERIALS = Material.values();
	private final BlockState bed, bar, bank, floodplain, wetland, mud;

	FluvialMaterialPalette(Block bed, Block bar, Block bank, Block floodplain, Block wetland, Block mud) {
		this.bed = bed.defaultBlockState();
		this.bar = bar.defaultBlockState();
		this.bank = bank.defaultBlockState();
		this.floodplain = floodplain.defaultBlockState();
		this.wetland = wetland.defaultBlockState();
		this.mud = mud.defaultBlockState();
	}

	static FluvialMaterialPalette at(Holder<Biome> biome, BlockPos floor) {
		if (biome.is(Biomes.DESERT)) return DESERT;
		if (biome.is(BiomeTags.IS_BADLANDS)) return BADLANDS;
		if (biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP)) return SWAMP;
		if (biome.is(BiomeTags.IS_BEACH) || biome.is(BiomeTags.IS_OCEAN) || biome.is(Biomes.STONY_SHORE)) return COAST;
		return biome.value().coldEnoughToSnow(floor) ? COLD : TEMPERATE;
	}

	@Nullable
	BlockState block(int code, BlockState rock) {
		if (code == PointMaterialV2.BARE_BEDROCK_BED) return rock;
		return switch (MATERIALS[code]) {
			case BASE -> null;
			case BEDROCK_GORGE_WALL -> rock;
			case BED_GRAVEL, DRY_PALEOCHANNEL -> this.bed;
			case TERRACE_GRAVEL -> this.bar;
			case COLLUVIAL_SLOPE, TALUS -> this.bank;
			case ALLUVIAL_PLAIN -> this.floodplain;
			case OXBOW_WETLAND -> this.wetland;
			case WETLAND_MUD -> this.mud;
		};
	}
}
