package raccoonman.reterraforged.world.worldgen.structure;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.MapColor.Brightness;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateChunkAccess;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;

/** Resumable explorer-map sampling. Finished colors are handed off independently of the sampler. */
public final class MapBiomePreview {
	private static final int SIZE = MapItem.IMAGE_WIDTH;
	private static final int HALF_SIZE = SIZE / 2;
	private static final int PIXELS = SIZE * SIZE;
	private static final Brightness[] WATER_BANDS = {
		Brightness.LOW, Brightness.NORMAL, Brightness.HIGH, Brightness.NORMAL, Brightness.LOW
	};

	private final Area area;
	private final boolean[] water = new boolean[PIXELS];
	private final byte[] colors = new byte[PIXELS];
	private final BlockPos.MutableBlockPos samplePosition = new BlockPos.MutableBlockPos();
	private @Nullable BiomeManager biomes;
	private int sampled;
	private int shaded;

	public MapBiomePreview(Area area) {
		this.area = area;
	}

	public record Area(int centerX, int centerZ, byte scale) {
		public static Area of(BlockPos target, byte scale) {
			int blocks = SIZE * (1 << scale);
			int x = Mth.floor((target.getX() + 64.0D) / blocks) * blocks + blocks / 2 - 64;
			int z = Mth.floor((target.getZ() + 64.0D) / blocks) * blocks + blocks / 2 - 64;
			return new Area(x, z, scale);
		}
	}

	/** Coordinates the persisted paint cursor with the map's saved colors. */
	public interface PaintProgress {
		int UNSTARTED = -2;
		int COMPLETE = -1;

		int reterraforged$previewPixel();

		void reterraforged$setPreviewPixel(int pixel);
	}

	public static boolean isPendingPaint(int pixel) {
		return pixel >= 0 && pixel < PIXELS;
	}

	/** Samples or shades another worker slice. A cold point is queued and resumed at the same pixel. */
	@Nullable Pixels render(ServerLevel level, int limit, BooleanSupplier cancelled) {
		if (level.getServer().isSameThread()) throw new IllegalStateException("Preview sampling is background work");
		if (this.biomes == null) this.biomes = previewBiomes(level);
		return this.renderSlice(HydrologySearch.open(level, false), limit, cancelled);
	}

	/** Without a worker queue, sample the same raster in the remaining server tick budget. */
	public int paintFallback(ServerLevel level, MapItemSavedData map, int pixel) {
		return this.paintFallback(level, map, pixel, System::nanoTime, LocateTickAccounting.deadlineNanos(level));
	}

	int paintFallback(ServerLevel level, MapItemSavedData map, int pixel, LongSupplier clock, long deadline) {
		this.biomes = level.getBiomeManager();
		BooleanSupplier expired = () -> clock.getAsLong() - deadline >= 0L;
		Pixels pixels = this.renderSlice(
			HydrologySearch.openLocate(level, LevelStructureLocateService::deferHydrologyRequest, clock, deadline),
			PIXELS * 2, expired);
		if (pixels == null) return pixel;
		int next = pixel + pixels.paintUnexplored(level, map, pixel, PIXELS, expired);
		return next == PIXELS ? PaintProgress.COMPLETE : next;
	}

	private @Nullable Pixels renderSlice(HydrologySearch.Scope search, int limit, BooleanSupplier cancelled) {
		int steps = 0;
		try (search) {
			int scale = 1 << this.area.scale();
			int startX = this.area.centerX() / scale - HALF_SIZE;
			int startZ = this.area.centerZ() / scale - HALF_SIZE;
			while (this.sampled < PIXELS && steps < limit && !cancelled.getAsBoolean()) {
				int x = (startX + this.sampled % SIZE) * scale;
				int z = (startZ + this.sampled / SIZE) * scale;
				this.water[this.sampled] = this.biomes.getBiome(this.samplePosition.set(x, 0, z)).is(BiomeTags.WATER_ON_MAP_OUTLINES);
				this.sampled++;
				steps++;
			}
		} catch (HydrologySearch.Unavailable | HydrologySearch.Limit pending) {
			return null;
		}
		while (this.sampled == PIXELS && this.shaded < PIXELS && steps < limit && !cancelled.getAsBoolean()) {
			int x = this.shaded % SIZE;
			int z = this.shaded / SIZE;
			if (x != 0 && x != SIZE - 1 && z != 0 && z != SIZE - 1) this.colors[this.shaded] = this.shade(x, z);
			this.shaded++;
			steps++;
		}
		return this.shaded == PIXELS ? new Pixels(this.colors) : null;
	}

	private static BiomeManager previewBiomes(ServerLevel level) {
		LocateChunkAccess chunks = (LocateChunkAccess) level.getChunkSource();
		// Keep vanilla biome zoom and the published biome-palette preference, without a blocking chunk lookup.
		return level.getBiomeManager().withDifferentSource((x, y, z) -> {
			ChunkAccess chunk = chunks.reterraforged$readyPreviewBiomes(QuartPos.toSection(x), QuartPos.toSection(z));
			return chunk == null ? level.getUncachedNoiseBiome(x, y, z) : chunk.getNoiseBiome(x, y, z);
		});
	}

	/** A finished raster, whose backing colors are never changed after publication. */
	static final class Pixels {
		private final byte[] colors;

		private Pixels(byte[] colors) {
			this.colors = colors;
		}

		int paintUnexplored(ServerLevel level, MapItemSavedData data, int start, int limit, long deadline) {
			return this.paintUnexplored(level, data, start, limit, () -> System.nanoTime() - deadline >= 0L);
		}

		private int paintUnexplored(ServerLevel level, MapItemSavedData data, int start, int limit, BooleanSupplier expired) {
			int end = Math.min(start + limit, PIXELS);
			int pixel = start;
			int written = 0;
			for (; pixel < end && !expired.getAsBoolean(); pixel++) {
				if (this.colors[pixel] != 0 && data.colors[pixel] == 0) {
					data.updateColor(pixel % SIZE, pixel / SIZE, this.colors[pixel]);
					written++;
				}
			}
			LocateTickAccounting.recordMapWork(level, written, 0, 0);
			return pixel - start;
		}
	}

	private byte shade(int x, int z) {
		int pixel = z * SIZE + x;
		int adjacentWater = 0;
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				if ((dx != 0 || dz != 0) && this.water[pixel + dz * SIZE + dx]) adjacentWater++;
			}
		}
		if (!this.water[pixel]) {
			return adjacentWater == 0 ? 0 : MapColor.COLOR_BROWN.getPackedId(adjacentWater > 3 ? Brightness.NORMAL : Brightness.LOWEST);
		}
		if (adjacentWater == 8) {
			if (z % 2 != 0) return 0;
			int band = (x + (int) (Mth.sin((float) z) * 7.0F)) / 8 % WATER_BANDS.length;
			return MapColor.COLOR_ORANGE.getPackedId(WATER_BANDS[band]);
		}
		Brightness brightness = adjacentWater > 5 ? Brightness.NORMAL : adjacentWater > 1 ? Brightness.LOW : Brightness.LOWEST;
		return MapColor.COLOR_ORANGE.getPackedId(brightness);
	}
}
