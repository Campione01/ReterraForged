package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

/** The map of the left preview that colours the biomes by their mods. */
final class BiomeModMap {
	private static final float HEIGHT_STRENGTH = 0.1F;

	private BiomeModMap() {
	}

	/** What the maps of a page are made of. */
	record Source(BiomeOverview overview, BiomeModColors colors) implements BiomeMap.Look {
		@Override
		@Nullable
		public BiomeMap.Shade shade(@Nullable ResourceKey<Biome> biome) {
			return this.colors.biome(biome);
		}

		@Override
		public int ground(Cell cell, Levels levels) {
			return cell.terrain.isSubmerged() ? RenderMode.waterColor() : RenderMode.beachColor();
		}

		@Override
		public float brightness(BiomeMap.Shade shade, float height) {
			return shade.brightness() * (1.0F - HEIGHT_STRENGTH) + HEIGHT_STRENGTH * height;
		}

		/** The mod whose biome stands at a sample; empty where no biome is known. */
		String modName(BiomeMap map, int x, int z) {
			ResourceKey<Biome> biome = map.biome(x, z);
			return biome == null ? "" : this.overview.modName(biome);
		}
	}

	/** @param size of the frame's side in samples; {@code cells} is asked from 0 on */
	static BiomeMap of(CellLookup cells, int size, Levels levels, BiomeOverview.Placement placement, Source source) {
		return of(cells, size, levels, placement, source, () -> true);
	}

	static BiomeMap of(CellLookup cells, int size, Levels levels, BiomeOverview.Placement placement, Source source, BooleanSupplier current) {
		if (cells instanceof BiomeGround.Frame frame) {
			return BiomeMap.of(cells, size, levels, (cell, x, z) -> placement.biome(cell, frame, x, z), source, current);
		}
		return BiomeMap.of(cells, size, levels, (cell, x, z) -> placement.biome(cell), source, current);
	}
}
