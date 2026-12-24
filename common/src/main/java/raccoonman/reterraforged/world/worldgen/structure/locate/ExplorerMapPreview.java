package raccoonman.reterraforged.world.worldgen.structure.locate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import raccoonman.reterraforged.world.worldgen.structure.CartographerMap;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview.PaintProgress;

/** Connects the loot ledger's preview state to the shared map-data cursor. */
final class ExplorerMapPreview {
	private MapBiomePreview fallback;
	private int pixel;

	boolean completeOrQueue(ServerLevel level, MapItemSavedData data) {
		return this.completeOrQueue(level, data, data instanceof PaintProgress progress ? progress : null);
	}

	boolean completeOrQueue(ServerLevel level, MapItemSavedData data, @Nullable PaintProgress progress) {
		if (progress != null) {
			int cursor = progress.reterraforged$previewPixel();
			if (cursor == PaintProgress.COMPLETE) return true;
			if (CartographerMap.queuePreview(level, data, progress)) return false;
			this.pixel = Math.max(0, cursor);
		}
		if (this.fallback == null) {
			this.fallback = new MapBiomePreview(new MapBiomePreview.Area(data.centerX, data.centerZ, data.scale));
		}
		this.pixel = this.fallback.paintFallback(level, data, this.pixel);
		if (progress != null) progress.reterraforged$setPreviewPixel(this.pixel);
		return this.pixel == PaintProgress.COMPLETE;
	}
}
