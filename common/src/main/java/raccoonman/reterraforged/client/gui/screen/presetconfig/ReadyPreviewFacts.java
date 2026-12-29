package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.registries.BuiltInRegistries;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewFlowArea;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverCoverPreview;

/**
 * Result-bound sampler and one compact, explicitly requested preview layer. Outside the fact views the frame still carries the
 * READY solid and water tops, so the 3D preview draws the ground and the water above it apart in every view. The blocking frame reads
 * exact heights as it goes; the progressive layer reads the same points from stored data first and from cached exact tiles later.
 */
final class ReadyPreviewFacts implements PreviewProjection.Frame, FlowFrame, ReadyPreviewSource {
	// A flow sidecar that was looked for and is absent.
	private static final Object NO_FLOW = new Object();
	private final List<RealisticFluvialOverlay.Island> islands;
	private final RealisticFluvialOverlay.IslandOwners owners;
	private final PreviewProjection.Identity identity;
	private final PreviewProjection.Request request;
	private final BooleanSupplier current;
	private final GeneratorContext terrain;
	private final ReadyPreviewBase base;
	private final PreviewProjection.RawBase cachedBase;
	// Scratch of the blocking calls, which one thread makes at a time.
	private final ReadyPreviewSource.Probe blocking = new ReadyPreviewSource.Probe();
	private int blockingIsland;
	private final IntFunction<PreviewFlowArea> readFlow;
	private final AtomicReferenceArray<Object> flow;
	private final IntFunction<PreviewFlowArea> flowByIsland = this::flowArea;
	private float runoffArea = Float.NaN;

	ReadyPreviewFacts(List<RealisticFluvialOverlay.Island> islands, PreviewProjection.Identity identity, BooleanSupplier current,
		GeneratorContext terrain, ReadyPreviewBase base, IntFunction<PreviewFlowArea> readFlow) {
		this.islands = islands;
		this.owners = new RealisticFluvialOverlay.IslandOwners(islands);
		this.identity = identity;
		this.request = new PreviewProjection.Request(PreviewProjection.Status.READY, identity);
		this.current = current;
		this.terrain = terrain;
		this.base = base;
		this.cachedBase = base::exactHeightIfReady;
		this.readFlow = readFlow;
		this.flow = new AtomicReferenceArray<>(islands.size());
	}

	@Override
	public boolean sample(PreviewProjection.Request request, int x, int z, PreviewProjection.Pixel pixel) {
		pixel.clear();
		this.runoffArea = Float.NaN;
		if (!this.accepts(request)) return false;
		int index = this.island(x, z);
		if (index < 0 || !this.factsAt(this.base, index, x, z, this.blocking.snowy, pixel)) return false;
		this.blockingIsland = index;
		this.runoffArea = this.areaAt(index, x, z);
		return true;
	}

	@Override
	public boolean flow(PreviewProjection.Request request, int x, int z, FlowPoint out) {
		out.clear();
		return this.accepts(request) && this.flowAt(this.base, x, z, this.blocking, out);
	}

	@Override
	public boolean exact(RenderMode mode, int x, int z, ReadyPreviewSource.Probe probe, ReadyPreviewLayers.Point out) {
		out.clear();
		if (mode == RenderMode.FLUVIAL_FLOW) {
			var flow = probe.flow;
			if (!this.flowAt(this.cachedBase, x, z, probe, flow)) return false;
			out.color = flowColor(flow.wet, flow.channelWidth, flow.runoffArea);
			out.solid = flow.solidY;
			out.fluid = flow.waterY;
			out.runoff = flow.runoffArea;
			return true;
		}
		int index = this.island(x, z);
		if (index < 0 || !this.factsAt(this.cachedBase, index, x, z, probe.snowy, probe.pixel)) return false;
		if (mode.fluvialFacts()) this.show(mode, index, x, z, probe, probe.pixel, out);
		out.solid = probe.pixel.solidY();
		out.fluid = probe.pixel.waterY();
		out.runoff = this.areaAt(index, x, z);
		return true;
	}

	/**
	 * The stored ground and water stand for the exact tops. The fact views colour the point through the reader with the stored ground
	 * less its stored correction as the raw height, and the flow view reads its stored channels, lakes and areas.
	 */
	@Override
	public boolean coarse(RenderMode mode, boolean geometry, int x, int z, ReadyPreviewSource.Probe probe, ReadyPreviewLayers.Point out) {
		out.clear();
		int index = this.island(x, z);
		if (index < 0) return false;
		if (mode == RenderMode.FLUVIAL_FLOW) {
			var stored = probe.stored;
			if (this.base.sampleFlow(x, z, this.flowByIsland, stored)) {
				out.color = flowColor(stored.wet(), stored.channelWidth(), stored.runoffArea());
				out.runoff = stored.runoffArea();
			}
			if (!geometry) return true;
		}
		var coarse = probe.coarse;
		this.base.sampleCoarse(x, z, coarse);
		out.solid = coarse.solidTopY();
		out.fluid = coarse.waterTopY();
		if (mode == RenderMode.FLUVIAL_FLOW) return true;
		out.runoff = this.areaAt(index, x, z);
		if (mode.fluvialFacts()) {
			probe.provisional.height = coarse.height() - coarse.correction();
			probe.pixel.barFront = this.terrain.levels.barFront;
			if (Double.isFinite(probe.provisional.height) && PreviewProjection.sample(this.identity, this.request,
					probe.provisional, this.islands.get(index).reader(), this.base.quantizer(), x, z, probe.pixel)) {
				this.show(mode, index, x, z, probe, probe.pixel, out);
			}
		}
		return true;
	}

	@Override
	public ReadyPreviewSource.Batch coarseGrid(ReadyPreviewBase.Viewport view, int stride, ReadyPreviewBase.CoarseGrid out, Executor workers) {
		var job = this.base.sampleCoarseGrid(view, stride, out, workers);
		return new ReadyPreviewSource.Batch(job::cancel, job.completion());
	}

	@Override
	public CompletableFuture<Void> requestTiles(ReadyPreviewBase.Viewport viewport, Consumer<ReadyPreviewBase.TileUpdate> tileReady) {
		return this.base.requestTiles(viewport, tileReady);
	}

	@Override
	public int exactTileSide() {
		return this.base.nativeTileSide();
	}

	private boolean accepts(PreviewProjection.Request request) {
		return this.current.getAsBoolean() && request.status() == PreviewProjection.Status.READY && this.identity.equals(request.identity());
	}

	/** The first island that owns the block, as the world reads it, or -1. */
	private int island(int x, int z) {
		return this.owners.indexAt(x, z);
	}

	private boolean factsAt(PreviewProjection.RawBase raw, int index, int x, int z, boolean snowy, PreviewProjection.Pixel pixel) {
		var island = this.islands.get(index);
		pixel.barFront = this.terrain.levels.barFront;
		return PreviewProjection.sample(this.identity, this.request, raw, island.reader(), island.rills(), snowy, this.base.quantizer(), x, z, pixel);
	}

	private void show(RenderMode mode, int index, int x, int z, ReadyPreviewSource.Probe probe, PreviewProjection.Pixel pixel, ReadyPreviewLayers.Point out) {
		if (mode != RenderMode.FLUVIAL_LANDFORM || pixel.surface() == null) {
			out.color = mode.fluvialColor(pixel);
			out.reading = mode.fluvialReading(pixel);
			return;
		}
		if (probe.cover == null) probe.cover = new RiverCoverPreview();
		out.color = mode.fluvialColor(pixel, probe.cover.color(this.terrain, this.islands.get(index), pixel.surface(), x, pixel.solidY(), z));
		out.reading = probe.cover.top() == null ? mode.fluvialReading(pixel) : BuiltInRegistries.BLOCK.getId(probe.cover.top());
	}

	// What the flow view needs of a point, read with this raw base.
	private boolean flowAt(PreviewProjection.RawBase raw, int x, int z, ReadyPreviewSource.Probe probe, FlowPoint out) {
		out.clear();
		int index = this.island(x, z);
		if (index < 0) return false;
		double height = raw.at(x, z);
		if (!Double.isFinite(height)) return false;
		var island = this.islands.get(index);
		island.reader().samplePoint(x, z, height, probe.point, probe.detail, this.base.quantizer(), island.rills(), probe.snowy);
		if (!probe.point.owned) return false;
		out.wet = PreviewProjection.water(probe.point, probe.detail);
		out.channelWidth = probe.detail.channelWidth;
		out.solidY = probe.point.solidTopY;
		out.waterY = probe.point.waterY;
		out.runoffArea = this.areaAt(index, x, z);
		return true;
	}

	private float areaAt(int index, int x, int z) {
		PreviewFlowArea area = this.flowArea(index);
		return area == null ? Float.NaN : area.at(x, z);
	}

	// Workers share the sidecars; each is read once, on first use.
	private @Nullable PreviewFlowArea flowArea(int index) {
		Object known = this.flow.get(index);
		if (known == null) {
			synchronized (this.flow) {
				known = this.flow.get(index);
				if (known == null) {
					PreviewFlowArea read = this.readFlow.apply(index);
					known = read == null ? NO_FLOW : read;
					this.flow.set(index, known);
				}
			}
		}
		return known instanceof PreviewFlowArea area ? area : null;
	}

	@Override
	public void close() {
		try {
			this.base.close();
		} finally {
			GeneratorContext.closeQuietly(this.terrain);
		}
	}

	/**
	 * One frame of READY facts. Its colours belong to the view it was sampled for and are zero outside the fact views; its solid
	 * and water tops hold for every view of the same result.
	 *
	 * @param reading {@link RenderMode#fluvialReading}, but in the view of the landforms the registry number of the block on top where a river has laid it
	 */
	record Grid(RenderMode mode, int size, PreviewProjection.Identity identity, int[] colors, int[] solid, int[] fluid, float[] runoffArea, int[] reading) {
		int reading(int x, int z) { return this.reading[z * this.size + x]; }
		/** Runoff-weighted upstream area in square blocks; NaN means no prepared value. */
		float runoffArea(int x, int z) { return this.runoffArea[z * this.size + x]; }
		int color(int x, int z, int fallback) { return this.colors[z * this.size + x] == 0 ? fallback : this.colors[z * this.size + x]; }
		int solid(int x, int z) { return this.solid[z * this.size + x]; }
		int fluid(int x, int z) { return this.fluid[z * this.size + x]; }

		/** Whether the colours are those of this view. */
		boolean colours(RenderMode view) {
			return view.fluvialFacts() && this.mode == view;
		}
	}

	/**
	 * The geometry of every view, and the colours of a fact view, read in one blocking pass from exact heights. The previews draw
	 * through {@link ReadyPreviewJob}, whose finished frame equals this one.
	 */
	static @Nullable Grid render(@Nullable FluvialPreviewCoordinator.ReadyFacts ready, RenderMode mode, float originX,
		float originZ, float step, int size, BooleanSupplier current) {
		return render(ready, mode, originX, originZ, step, size, current, null);
	}

	static @Nullable Grid render(@Nullable FluvialPreviewCoordinator.ReadyFacts ready, RenderMode mode, float originX,
		float originZ, float step, int size, BooleanSupplier current, @Nullable CellLookup climate) {
		if (ready == null || !current.getAsBoolean()) return null;
		if (size < 1 || size > PreviewScale.MAP_SAMPLE_RESOLUTION || !(step > 0) || !Float.isFinite(step)) {
			throw new IllegalArgumentException("Invalid fluvial fact frame");
		}
		var request = new PreviewProjection.Request(PreviewProjection.Status.READY, ready.identity());
		try (var frame = ready.result().previewFacts(ready.identity(), current)) {
			if (frame == null) return null;
			int count = size * size;
			int[] colors = new int[count], solid = new int[count], fluid = new int[count], reading = new int[count];
			Arrays.fill(solid, Round6Contracts.NO_Y);
			Arrays.fill(fluid, Round6Contracts.NO_Y);
			float[] runoffArea = new float[count];
			Arrays.fill(runoffArea, Float.NaN);
			if (mode == RenderMode.FLUVIAL_FLOW && frame instanceof FlowFrame flow) {
				sampleFlow(flow, request, originX, originZ, step, size, current, colors, solid, fluid, runoffArea, climate);
			} else {
				var pixel = new PreviewProjection.Pixel();
				var shown = new ReadyPreviewLayers.Point();
				for (int z = 0; z < size; z++) {
					if (!current.getAsBoolean()) throw new CancellationException("READY preview superseded");
					int bz = (int) Math.floor(originZ + (z + 0.5) * step);
					for (int x = 0; x < size; x++) {
						int bx = (int) Math.floor(originX + (x + 0.5) * step);
						if (frame instanceof ReadyPreviewFacts facts) facts.blocking.climate(climate, x, z);
						if (!frame.sample(request, bx, bz, pixel)) continue;
						int at = z * size + x;
						if (mode == RenderMode.FLUVIAL_FLOW) {
							// A frame without flow detail still knows what is wet; its channels share one width.
							colors[at] = flowColor(pixel.facts().wet, Double.NaN);
						} else if (mode.fluvialFacts()) {
							if (frame instanceof ReadyPreviewFacts facts) {
								facts.show(mode, facts.blockingIsland, bx, bz, facts.blocking, pixel, shown);
							} else {
								shown.color = mode.fluvialColor(pixel);
								shown.reading = mode.fluvialReading(pixel);
							}
							colors[at] = shown.color;
							reading[at] = shown.reading;
						}
						solid[at] = pixel.solidY();
						fluid[at] = pixel.waterY();
						if (frame instanceof ReadyPreviewFacts readyFacts) runoffArea[at] = readyFacts.runoffArea;
					}
				}
				if (mode == RenderMode.FLUVIAL_FLOW) markOutlets(colors, size);
			}
			if (!current.getAsBoolean()) throw new CancellationException("READY preview superseded");
			return new Grid(mode, size, ready.identity(), colors, solid, fluid, runoffArea, reading);
		}
	}

	private static void sampleFlow(FlowFrame frame, PreviewProjection.Request request, float originX, float originZ, float step, int size,
		BooleanSupplier current, int[] colors, int[] solid, int[] fluid, float[] runoffArea, @Nullable CellLookup climate) {
		var point = new FlowPoint();
		for (int z = 0; z < size; z++) {
			if (!current.getAsBoolean()) throw new CancellationException("READY preview superseded");
			int bz = (int) Math.floor(originZ + (z + 0.5) * step);
			for (int x = 0; x < size; x++) {
				int bx = (int) Math.floor(originX + (x + 0.5) * step);
				if (frame instanceof ReadyPreviewFacts facts) facts.blocking.climate(climate, x, z);
				if (!frame.flow(request, bx, bz, point)) continue;
				int at = z * size + x;
				colors[at] = flowColor(point.wet, point.channelWidth, point.runoffArea);
				solid[at] = point.solidY;
				fluid[at] = point.waterY;
				runoffArea[at] = point.runoffArea;
			}
		}
		markOutlets(colors, size);
	}

	/** The flow view's colour of one sampled point, its channels brighter the more area drains into them. */
	static int flowColor(WetKind wet, double channelWidth, float runoffArea) {
		return switch (wet) {
			case RIVER, OPEN_BRANCH -> RenderMode.flowChannel(channelWidth, runoffArea);
			case LAKE, OXBOW -> RenderMode.FLOW_LAKE;
			case WETLAND -> RenderMode.FLOW_WETLAND;
			case SEA -> RenderMode.FLOW_SEA;
			case DRY -> RenderMode.FLOW_LAND;
		};
	}

	static int flowColor(WetKind wet, double channelWidth) {
		return flowColor(wet, channelWidth, Float.NaN);
	}

	/** A channel pixel beside the sea is a river mouth; the pass reads the channel colours before it marks any. */
	static void markOutlets(int[] colors, int size) {
		boolean[] mouth = new boolean[colors.length];
		for (int z = 0; z < size; z++) {
			for (int x = 0; x < size; x++) {
				if (!channel(colors[z * size + x])) continue;
				search:
				for (int dz = -1; dz <= 1; dz++) {
					for (int dx = -1; dx <= 1; dx++) {
						int nx = x + dx, nz = z + dz;
						if ((dx != 0 || dz != 0) && nx >= 0 && nz >= 0 && nx < size && nz < size && colors[nz * size + nx] == RenderMode.FLOW_SEA) {
							mouth[z * size + x] = true;
							break search;
						}
					}
				}
			}
		}
		for (int i = 0; i < colors.length; i++) {
			if (mouth[i]) colors[i] = RenderMode.FLOW_OUTLET;
		}
	}

	private static boolean channel(int color) {
		return color != 0 && color != RenderMode.FLOW_LAND && color != RenderMode.FLOW_SEA && color != RenderMode.FLOW_LAKE
			&& color != RenderMode.FLOW_WETLAND && color != RenderMode.FLOW_OUTLET;
	}
}

/** A preview frame that also reads what the flow view needs of a point: how it is wet, how wide its channel is and how much area drains into it. */
interface FlowFrame {
	boolean flow(PreviewProjection.Request request, int x, int z, FlowPoint out);
}

/** Caller-owned scratch for one flow sample. */
final class FlowPoint {
	WetKind wet = WetKind.DRY;
	double channelWidth = Double.NaN;
	float runoffArea = Float.NaN;
	int solidY = Round6Contracts.NO_Y, waterY = Round6Contracts.NO_Y;

	void clear() {
		this.wet = WetKind.DRY;
		this.channelWidth = Double.NaN;
		this.runoffArea = Float.NaN;
		this.solidY = this.waterY = Round6Contracts.NO_Y;
	}
}
