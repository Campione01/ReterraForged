package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.Color;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;

/** An immutable picture and the frontmost column at each pixel. Only the worker touches the scratch images. */
record Preview3DRaster(Source source, FitIslandView.Projection projection, PreviewPicking picking, int[] pixels, @Nullable ResourceKey<Biome>[] atlas) {
	record Source(long generation, PreviewFrame frame, @Nullable ReadyPreviewFacts.Grid facts, @Nullable RealisticMarks marks,
		RenderMode mode, boolean linkedAtlas, PreviewTurn turn, int width, int height) {

		// Each published READY version has its own immutable grid, including the final exact copy.
		boolean matches(@Nullable Source other) {
			return other != null && this.generation == other.generation && this.frame == other.frame && this.facts == other.facts && this.marks == other.marks
				&& this.mode == other.mode && this.linkedAtlas == other.linkedAtlas && this.turn == other.turn && this.width == other.width && this.height == other.height;
		}

		float surface(int x, int z) {
			Tile tile = this.frame.tile();
			float height = PreviewFrame.columnHeight(this.facts, tile == null ? null : tile.lookup(x, z), this.frame.levels(), this.frame.realistic(), x, z);
			if (this.facts != null && this.facts.solid(x, z) != Integer.MIN_VALUE && this.facts.fluid(x, z) != Integer.MIN_VALUE) {
				height = Math.max(height, this.frame.levels().scale(this.facts.fluid(x, z)));
			}
			return height;
		}

		private FitIslandView.Projection project(BooleanSupplier current) {
			int size = this.frame.size();
			if (!this.frame.fitted()) return unfitted(this.width, this.height, size);
			int maxLift = 0;
			for (int z = 0; z < size; z++) {
				check(current);
				for (int x = 0; x < size; x++) {
					float height = this.surface(x, z);
					if (!Float.isNaN(height)) maxLift = Math.max(maxLift, Math.abs(NoiseUtil.round(height * 2 * this.frame.heightScaleFactor())));
				}
			}
			return FitIslandView.Projection.fitted(size, maxLift);
		}
	}

	static FitIslandView.Projection unfitted(int width, int height, int size) {
		return new FitIslandView.Projection(width, height, PreviewScale.isometricHalfWidth(width, size), PreviewScale.isometricHalfHeight(width, size));
	}

	static Preview3DRaster paint(Source source, @Nullable FitIslandView.Projection fitted, BooleanSupplier current) {
		PreviewFrame frame = source.frame();
		var projection = fitted == null ? source.project(current) : fitted;
		var picking = new PreviewPicking(projection.width(), projection.height());
		int[] pixels = new int[projection.width() * projection.height()];
		Arrays.fill(pixels, Integer.reverseBytes(PreviewCanvas.GROUND << 8 | 0xFF));
		int size = frame.size();
		float heightScale = projection.halfWidth() * 2 * frame.heightScaleFactor();
		Tile tile = frame.tile();
		RenderMode mode = source.mode();
		BiomeMap biomes = frame.biomes(mode);
		var grid = source.facts();
		var marks = source.marks();
		boolean coloured = grid != null && grid.colours(mode);
		float[] hsb = new float[3];

		for (int depth = 0; depth < size; depth++) {
			check(current);
			for (int across = 0; across < size; across++) {
				int index = source.turn().cell(across, depth, size);
				int x = index % size, z = index / size;
				Cell cell = tile == null ? null : tile.lookup(x, z);
				boolean placed = grid != null && grid.solid(x, z) != Integer.MIN_VALUE;
				if (cell == null && !placed) continue;
				int baseColor = cell == null ? ReadyPreviewDraft.LAND : biomes != null ? biomes.color(x, z) : frame.heights().color(mode, cell,
					tile.lookup(Math.min(x + 1, size - 1), z), tile.lookup(x, Math.min(z + 1, size - 1)), frame.sampleScale());
				boolean cutOff = cell != null && frame.heights().cutsOff(mode, cell);
				if (coloured) baseColor = grid.color(x, z, baseColor);
				if (marks != null && !cutOff) {
					if (!marks.owned(x, z)) baseColor = UncomputedShade.apply(baseColor, x, z);
					if (!coloured) baseColor = PreviewFrame.shadeWater(mode, cell, frame.levels(), baseColor, marks.waterShade(x, z));
					if (marks.outline(x, z)) baseColor = PreviewCanvas.ISLAND_OUTLINE;
				}
				int color = cutOff || mode == RenderMode.ATLAS ? baseColor : jitterColor(baseColor, x, z, hsb);
				float solid = PreviewFrame.columnHeight(grid, cell, frame.levels(), frame.realistic(), x, z);
				int lift = NoiseUtil.round(solid * heightScale);
				var column = PreviewPicking.column(projection, across - size / 2, depth - size / 2, lift);
				int edge = frame.realistic() ? 0xFF25354A : 0xFF4A3525;
				boolean atlasLand = mode == RenderMode.ATLAS && cell != null
					&& !AtlasRelief.water(cell, (cell.height - frame.levels().water) * frame.levels().worldHeight);
				if (atlasLand) {
					int side = AtlasRelief.side(color);
					picking.paint(column, index, pixels, color, side, side);
				} else {
					picking.paint(column, index, pixels, color, sideColor(depth == size - 1 ? edge : color, 0.75F),
						sideColor(across == size - 1 ? edge : color, 0.60F));
				}
				if (placed && grid.fluid(x, z) != Integer.MIN_VALUE) {
					int fluidLift = NoiseUtil.round(frame.levels().scale(grid.fluid(x, z)) * heightScale);
					int water = mode == RenderMode.ATLAS && cell != null ? PreviewFrame.shadeWater(mode, cell, frame.levels(), color, 1.0F)
						: coloured && mode == RenderMode.FLUVIAL_FLOW ? color : RealisticMarks.blendWater(color, 0.55F);
					picking.water(column, column.ground() - Math.max(lift, fluidLift), index, pixels, water);
				}
			}
		}
		if (frame.fitted()) pixels = filter(pixels, projection, source.width(), source.height(), current);
		BiomeMap atlas = source.linkedAtlas() ? frame.atlas() : null;
		var mask = atlas == null ? null : mask(source, atlas, picking, projection, current);
		return new Preview3DRaster(source, projection, picking, pixels, mask);
	}

	/** Filtering the entire fitted raster keeps thin coastlines at small sizes. */
	private static int[] filter(int[] pixels, FitIslandView.Projection projection, int width, int height, BooleanSupplier current) {
		try (var raster = new NativeImage(projection.width(), projection.height(), false); var scaled = new NativeImage(width, height, false)) {
			for (int y = 0; y < projection.height(); y++) {
				check(current);
				for (int x = 0; x < projection.width(); x++) raster.setPixelRGBA(x, y, pixels[y * projection.width() + x]);
			}
			raster.resizeSubRectTo(0, 0, projection.width(), projection.height(), scaled);
			int[] result = new int[width * height];
			for (int y = 0; y < height; y++) {
				check(current);
				for (int x = 0; x < width; x++) result[y * width + x] = scaled.getPixelRGBA(x, y);
			}
			return result;
		}
	}

	private static ResourceKey<Biome>[] mask(Source source, BiomeMap biomes, PreviewPicking picking, FitIslandView.Projection projection, BooleanSupplier current) {
		int width = source.width(), height = source.height(), size = source.frame().size();
		@SuppressWarnings("unchecked")
		ResourceKey<Biome>[] ids = new ResourceKey[width * height];
		for (int y = 0; y < height; y++) {
			check(current);
			int row = PreviewPicking.sample(y, height, projection.height());
			for (int x = 0; x < width; x++) {
				int cell = picking.cellAt(PreviewPicking.sample(x, width, projection.width()), row);
				if (cell < 0 || source.marks() != null && source.marks().outline(cell % size, cell / size)) continue;
				ids[y * width + x] = biomes.biome(cell % size, cell / size);
			}
		}
		return ids;
	}

	private static void check(BooleanSupplier current) {
		if (!current.getAsBoolean()) throw new CancellationException("3D preview superseded");
	}

	private static int jitterColor(int color, int x, int z, float[] hsb) {
		Color.RGBtoHSB((color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF, hsb);
		float jitter = (((x * 31 + z * 17) % 100) / 100.0F) * 0.06F - 0.03F;
		hsb[2] = Math.max(0.0F, Math.min(1.0F, hsb[2] + jitter));
		return (color & 0xFF000000) | (Color.HSBtoRGB(hsb[0], hsb[1], hsb[2]) & 0x00FFFFFF);
	}

	private static int sideColor(int color, float factor) {
		int alpha = (color >> 24) & 0xFF;
		int red = Math.max(0, (int) (((color >> 16) & 0xFF) * factor));
		int green = Math.max(0, (int) (((color >> 8) & 0xFF) * factor));
		int blue = Math.max(0, (int) ((color & 0xFF) * factor));
		return (alpha << 24) | (red << 16) | (green << 8) | blue;
	}
}
