package raccoonman.reterraforged.world.worldgen.structure;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview.Area;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview.PaintProgress;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview.Pixels;
import raccoonman.reterraforged.world.worldgen.structure.locate.LevelStructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.LocateTickAccounting;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocateService.Query;

/** Main-thread work and preview cache owned by one dimension. */
public final class CartographyWork {
	private static final int MAX_PREVIEWS = 128;
	private static final int MAX_VISITED_AREAS = 64;
	private static final int MAX_ADVANCES_PER_TICK = 32;
	private static final int MAX_PIXELS_PER_TICK = 4096;
	private static final int PAINT_SLICE = 1024;
	private static final int RENDER_SLICE = 1024;
	private static final long WARM_COOLDOWN = 200L;
	private static final int AREA_SHIFT = 8;

	private final Map<Area, PreviewJob> previews = new LinkedHashMap<>(16, 0.75F, true);
	private final ConcurrentLinkedQueue<PreviewResult> previewResults = new ConcurrentLinkedQueue<>();
	private final LinkedHashSet<Area> previewWarmups = new LinkedHashSet<>();
	private final LinkedHashMap<MapItemSavedData, Area> previewPaints = new LinkedHashMap<>();
	private final LinkedHashMap<MapItemSavedData, FallbackPreview> fallbackPreviews = new LinkedHashMap<>();
	private final Set<PendingOffer> pending = new LinkedHashSet<>();
	private final Map<Long, Long> warmedAreas = new LinkedHashMap<>(16, 0.75F, true);
	private final Map<ServerPlayer, Long> playerAreas = new WeakHashMap<>();
	private StructureLocateService service;
	private long deadline;
	private int remainingPixels;
	private int publications;
	private long publicationTick = Long.MIN_VALUE;
	private int playerAreaCursor = -1;
	private @Nullable BlockPos pendingWoodlandWarmup;

	public interface PendingOffer {
		void advance(ServerLevel level, CartographyWork work);
	}

	private static final class PreviewJob {
		@Nullable MapBiomePreview sampler;
		@Nullable Pixels pixels;
		boolean inFlight;
		boolean failed;
		volatile boolean cancelled;
	}

	private record PreviewResult(Area area, PreviewJob job, @Nullable Pixels pixels, boolean failed) { }

	private static final class FallbackPreview {
		final PaintProgress progress;
		@Nullable MapBiomePreview sampler;

		FallbackPreview(PaintProgress progress) {
			this.progress = progress;
		}

		boolean advance(ServerLevel level, MapItemSavedData map) {
			int pixel = this.progress.reterraforged$previewPixel();
			if (!MapBiomePreview.isPendingPaint(pixel)) return false;
			if (this.sampler == null) this.sampler = new MapBiomePreview(new Area(map.centerX, map.centerZ, map.scale));
			int next = this.sampler.paintFallback(level, map, pixel);
			this.progress.reterraforged$setPreviewPixel(next);
			return MapBiomePreview.isPendingPaint(next);
		}
	}

	void bind(StructureLocateService service) {
		if (this.service == service) return;
		this.invalidatePreviews();
		this.service = service;
	}

	void invalidatePreviews() {
		for (PreviewJob job : this.previews.values()) job.cancelled = true;
		this.previews.clear();
		this.previewResults.clear();
		this.previewWarmups.clear();
		this.warmedAreas.clear();
		this.playerAreas.clear();
		this.playerAreaCursor = -1;
		this.pendingWoodlandWarmup = null;
	}

	void clear() {
		this.bind(null);
		this.pending.clear();
		this.previewPaints.clear();
		this.fallbackPreviews.clear();
	}

	public StructureLocateService service() {
		return this.service;
	}

	public void enqueue(PendingOffer offer) {
		this.pending.add(offer);
	}

	public void dequeue(PendingOffer offer) {
		this.pending.remove(offer);
	}

	void paintPreview(@Nullable MapItemSavedData map) {
		if (map != null) {
			PaintProgress progress = (PaintProgress) map;
			if (progress.reterraforged$previewPixel() == PaintProgress.UNSTARTED) {
				progress.reterraforged$setPreviewPixel(0);
			}
			if (MapBiomePreview.isPendingPaint(progress.reterraforged$previewPixel())) this.resumePreview(map);
		}
	}

	void resumePreview(MapItemSavedData map) {
		this.previewPaints.computeIfAbsent(map, data -> new Area(data.centerX, data.centerZ, data.scale));
	}

	void resumePreview(MapItemSavedData map, PaintProgress progress, boolean async, boolean managed) {
		if (async) {
			this.resumePreview(map);
		} else if (!managed) {
			this.fallbackPreviews.computeIfAbsent(map, data -> new FallbackPreview(progress));
		}
	}

	boolean hasFallbacks() {
		return !this.fallbackPreviews.isEmpty();
	}

	void tickFallbacks(ServerLevel level) {
		int visits = Math.min(this.fallbackPreviews.size(), MAX_ADVANCES_PER_TICK);
		while (visits-- > 0 && LocateTickAccounting.canWork(level)) {
			var paint = this.fallbackPreviews.pollFirstEntry();
			if (paint.getValue().advance(level, paint.getKey())) {
				this.fallbackPreviews.put(paint.getKey(), paint.getValue());
			}
		}
	}

	void warmTarget(BlockPos target) {
		Area area = Area.of(target, CartographerMap.SCALE);
		PreviewJob preview = this.previews.get(area);
		if (preview != null && (preview.pixels != null || preview.failed)) return;
		if (this.previewWarmups.size() < MAX_PREVIEWS) this.previewWarmups.add(area);
	}

	private PreviewJob requestPreview(ServerLevel level, Area area) {
		PreviewJob job = this.previews.computeIfAbsent(area, key -> new PreviewJob());
		if (this.previews.size() > MAX_PREVIEWS) {
			PreviewJob oldest = this.previews.remove(this.previews.keySet().iterator().next());
			oldest.cancelled = true;
		}
		if (job.pixels == null && !job.inFlight && !job.failed) {
			job.inFlight = LevelStructureLocateService.submitPreview(() -> this.renderPreview(level, area, job));
		}
		return job;
	}

	private void renderPreview(ServerLevel level, Area area, PreviewJob job) {
		if (job.cancelled) return;
		Pixels pixels = null;
		boolean failed = true;
		try {
			if (job.sampler == null) job.sampler = new MapBiomePreview(area);
			pixels = job.sampler.render(level, RENDER_SLICE, () -> job.cancelled);
			if (pixels != null) job.sampler = null;
			failed = false;
		} finally {
			if (!job.cancelled) this.previewResults.add(new PreviewResult(area, job, pixels, failed));
		}
	}

	private void drainPreviewResults() {
		while (this.hasTime()) {
			PreviewResult result = this.previewResults.poll();
			if (result == null) return;
			PreviewJob job = this.previews.get(result.area);
			if (job == result.job) {
				job.inFlight = false;
				job.failed = result.failed;
				job.pixels = result.pixels;
			}
		}
	}

	public boolean canPublish(ServerLevel level) {
		if (this.publicationTick != level.getGameTime()) {
			this.publicationTick = level.getGameTime();
			this.publications = 0;
		}
		return this.publications < MAX_ADVANCES_PER_TICK && LocateTickAccounting.canWork(level);
	}

	public void published() {
		this.publications++;
	}

	void advanceOffers(ServerLevel level, long deadline) {
		long offerDeadline = Math.min(deadline, LocateTickAccounting.deadlineNanos(level));
		int count = Math.min(this.pending.size(), MAX_ADVANCES_PER_TICK);
		for (int i = 0; i < count && !this.pending.isEmpty() && System.nanoTime() - offerDeadline < 0L; i++) {
			var iterator = this.pending.iterator();
			PendingOffer offer = iterator.next();
			iterator.remove();
			offer.advance(level, this);
		}
	}

	int tick(ServerLevel level, long deadline) {
		this.deadline = Math.min(deadline, LocateTickAccounting.deadlineNanos(level));
		this.remainingPixels = MAX_PIXELS_PER_TICK;
		this.drainPreviewResults();
		if (this.playerAreaCursor == -1 && level.getGameTime() % 20L == 0L) this.playerAreaCursor = 0;
		if (this.playerAreaCursor != -1) {
			try (var timing = LocateTickAccounting.open(level, "preview-player-areas")) {
				this.warmPlayerAreas(level);
			}
		}
		int paints = Math.min(this.previewPaints.size(), MAX_ADVANCES_PER_TICK);
		for (int i = 0; i < paints && this.remainingPixels > 0 && this.hasTime(); i++) {
			var paint = this.previewPaints.pollFirstEntry();
			MapItemSavedData map = paint.getKey();
			PaintProgress progress = (PaintProgress) map;
			int pixel = progress.reterraforged$previewPixel();
			if (!MapBiomePreview.isPendingPaint(pixel)) continue;
			PreviewJob preview = this.requestPreview(level, paint.getValue());
			if (preview.pixels != null && this.remainingPixels > 0 && this.hasTime()) {
				try (var timing = LocateTickAccounting.open(level, "preview-paint")) {
					int used = preview.pixels.paintUnexplored(level, map, pixel, Math.min(this.remainingPixels, PAINT_SLICE), this.deadline);
					pixel += used;
					this.remainingPixels -= used;
					progress.reterraforged$setPreviewPixel(MapBiomePreview.isPendingPaint(pixel) ? pixel : PaintProgress.COMPLETE);
				}
			}
			if (MapBiomePreview.isPendingPaint(pixel)) this.previewPaints.put(map, paint.getValue());
		}
		int warmups = Math.min(this.previewWarmups.size(), MAX_ADVANCES_PER_TICK);
		for (int i = 0; i < warmups && this.hasTime(); i++) {
			var iterator = this.previewWarmups.iterator();
			Area area = iterator.next();
			iterator.remove();
			PreviewJob preview = this.requestPreview(level, area);
			if (preview.pixels == null && !preview.failed) this.previewWarmups.add(area);
		}
		int pixels = MAX_PIXELS_PER_TICK - this.remainingPixels;
		this.remainingPixels = 0;
		return pixels;
	}

	private boolean hasTime() {
		return System.nanoTime() - this.deadline < 0L;
	}

	private void warmArea(ServerLevel level, BlockPos position) {
		if (!shouldWarm(this.warmedAreas, area(position), level.getGameTime())) return;
		int x = (position.getX() >> AREA_SHIFT) << AREA_SHIFT;
		int z = (position.getZ() >> AREA_SHIFT) << AREA_SHIFT;
		int halfArea = 1 << (AREA_SHIFT - 1);
		BlockPos origin = new BlockPos(x + halfArea, 64, z + halfArea);
		this.service.warm(new Query(StructureTags.ON_OCEAN_EXPLORER_MAPS, origin, 100, true), 20);
		this.pendingWoodlandWarmup = origin;
		this.warmWoodland();
	}

	private void warmWoodland() {
		if (this.pendingWoodlandWarmup != null && this.hasTime()) {
			this.service.warm(new Query(StructureTags.ON_WOODLAND_EXPLORER_MAPS, this.pendingWoodlandWarmup, 100, true), 4);
			this.pendingWoodlandWarmup = null;
		}
	}

	private static boolean shouldWarm(Map<Long, Long> areas, long key, long now) {
		Long last = areas.get(key);
		if (last != null && now >= last && now - last < WARM_COOLDOWN) return false;
		areas.put(key, now);
		if (areas.size() > MAX_VISITED_AREAS) areas.remove(areas.keySet().iterator().next());
		return true;
	}

	private void warmPlayerAreas(ServerLevel level) {
		this.warmWoodland();
		var players = level.players();
		for (int i = 0; i < MAX_ADVANCES_PER_TICK && this.playerAreaCursor < players.size() && this.hasTime(); i++) {
			ServerPlayer player = players.get(this.playerAreaCursor++);
			BlockPos position = player.blockPosition();
			long key = area(position);
			Long previous = this.playerAreas.put(player, key);
			if (previous == null || previous.longValue() != key) this.warmArea(level, position);
		}
		if (this.playerAreaCursor >= players.size() && this.pendingWoodlandWarmup == null) this.playerAreaCursor = -1;
	}

	private static long area(BlockPos position) {
		return ChunkPos.asLong(position.getX() >> AREA_SHIFT, position.getZ() >> AREA_SHIFT);
	}
}
