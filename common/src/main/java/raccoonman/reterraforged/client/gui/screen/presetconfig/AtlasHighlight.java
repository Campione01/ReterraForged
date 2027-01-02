package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;

/** The displayed colours and frontmost biome IDs, frozen before the first hover. Zero preserves the frame and island lines. */
final class AtlasHighlight {
	private final int width, height;
	private final int[] colors;
	@Nullable
	private final BiomeMap map;
	@Nullable
	private final ResourceKey<Biome>[] visible;

	AtlasHighlight(BiomeMap map, int size) {
		this.width = this.height = size;
		this.colors = new int[size * size];
		this.map = map;
		this.visible = null;
	}

	AtlasHighlight(Preview3DRaster picture) {
		this.width = picture.source().width();
		this.height = picture.source().height();
		this.colors = picture.pixels();
		this.map = null;
		this.visible = picture.atlas();
	}

	void save(int x, int z, int color) {
		this.colors[z * this.width + x] = color;
	}

	@Nullable
	ResourceKey<Biome> biome(int x, int y) {
		int at = y * this.width + x;
		if (this.colors[at] == 0) return null;
		return this.map == null ? this.visible[at] : this.map.biome(x, y);
	}

	/** Nearest-neighbour lookup in the exact texture the GUI blits. Stroke widths are measured on the physical display. */
	int[] paint(int[] pixels, int width, int height, int scale, ResourceKey<Biome> selection, long now, BooleanSupplier current) {
		return AtlasGold.overlay(pixels, width, height, scale, (x, y) -> {
			int u = PreviewPicking.sample(x, width, this.width), v = PreviewPicking.sample(y, height, this.height);
			var id = this.biome(u, v);
			if (id == null) return 0;
			int color = this.colors[v * this.width + u];
			return id == selection ? color : 0x01000000 | color & 0xFFFFFF;
		}, now, current);
	}
}
