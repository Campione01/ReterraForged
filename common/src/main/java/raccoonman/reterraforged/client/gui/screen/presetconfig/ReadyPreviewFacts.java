package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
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

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.EmptyBlockGetter;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.PreviewFlowArea;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverCoast;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.GlacierBlocks;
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
	private final PreviewProjection.Identity identity;
	private final PreviewProjection.Request request;
	private final BooleanSupplier current;
	private final GeneratorContext terrain;
	private final ReadyPreviewBase base;
	private final PreviewProjection.RawBase cachedBase;
	private final FilterMark.Divides divides;
	// Scratch of the blocking calls, which one thread makes at a time.
	private final ReadyPreviewSource.Probe blocking = new ReadyPreviewSource.Probe();
	private int blockingIsland;
	private final IntFunction<PreviewFlowArea> readFlow;
	private final AtomicReferenceArray<Object> flow;
	private final AtomicReferenceArray<FlowLines.Courses> courses;
	private float runoffArea = Float.NaN;

	ReadyPreviewFacts(List<RealisticFluvialOverlay.Island> islands, PreviewProjection.Identity identity, BooleanSupplier current,
		GeneratorContext terrain, ReadyPreviewBase base, IntFunction<PreviewFlowArea> readFlow) {
		this.islands = islands;
		this.identity = identity;
		this.request = new PreviewProjection.Request(PreviewProjection.Status.READY, identity);
		this.current = current;
		this.terrain = terrain;
		this.base = base;
		this.cachedBase = base::exactHeightIfReady;
		this.divides = new Incoming(terrain.generator.getHeightmap());
		this.readFlow = readFlow;
		this.flow = new AtomicReferenceArray<>(islands.size());
		this.courses = new AtomicReferenceArray<>(islands.size());
	}

	// The exact views need the same incoming terrain for both the divide and the work on a lake floor.
	private record Incoming(Heightmap map) implements FilterMark.Divides, PreviewProjection.RawBase {
		@Override public double at(int x, int z) {
			Cell cell = new Cell();
			map.applyTerrain(cell, x, z);
			return cell.height * (double) map.levels().worldHeight;
		}

		@Override public FilterMark.Divide at(int x, int z, double level) {
			return FilterMark.Divide.on(at(x, z), level);
		}
	}

	@Override
	public boolean sample(PreviewProjection.Request request, int x, int z, PreviewProjection.Pixel pixel) {
		pixel.clear();
		this.runoffArea = Float.NaN;
		if (!this.accepts(request)) return false;
		int index = this.base.islandAt(x, z);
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
			out.reading = flow.mouth ? RenderMode.FLOW_OUTLET : out.color;
			out.solid = flow.solidY;
			out.fluid = flow.waterY;
			out.runoff = flow.runoffArea;
			return true;
		}
		int index = this.base.islandAt(x, z);
		if (index < 0 || !this.factsAt(this.cachedBase, index, x, z, probe.snowy, probe.pixel)) return false;
		if (mode.fluvialFacts()) this.show(mode, index, x, z, probe, probe.pixel, out);
		out.solid = probe.pixel.solidY();
		out.fluid = probe.pixel.waterY();
		out.runoff = this.areaAt(index, x, z);
		return true;
	}

	/**
	 * Geometry and colour share the incoming height. Flow without geometry needs only the stored result and conditional lake divides.
	 */
	@Override
	public boolean coarse(RenderMode mode, boolean geometry, int x, int z, ReadyPreviewSource.Probe probe, ReadyPreviewLayers.Point out) {
		out.clear();
		int index = this.base.islandAt(x, z);
		if (index < 0) return false;
		var coarse = probe.coarse;
		boolean heights = geometry || mode != RenderMode.FLUVIAL_FLOW;
		if (!this.base.sampleOwned(index, x, z, coarse, heights)) return false;
		if (heights) {
			out.solid = coarse.solidTopY();
			out.fluid = coarse.waterTopY();
		}
		out.runoff = this.areaAt(index, x, z);
		if (mode == RenderMode.FLUVIAL_FLOW) {
			out.color = flowColor(coarse.wet(), coarse.channelWidth(), out.runoff);
			out.reading = this.mouth(index, x, z, coarse.wet()) ? RenderMode.FLOW_OUTLET : out.color;
			return true;
		}
		if (showIce(mode, coarse.glacier(), probe.pixel, out)) return true;
		if (mode.fluvialFacts()) {
			probe.provisional.height = coarse.baseHeight();
			probe.pixel.barFront = this.terrain.levels.barFront;
			var island = this.islands.get(index);
			if (PreviewProjection.sample(this.identity, this.request, probe.provisional, island.reader(), island.rills(),
					probe.snowy, this.base.quantizer(index), x, z, probe.pixel)) {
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

	// Two views that ask at once may each read an island's courses; both read the same.
	@Override
	public @Nullable FlowLines flowLines(ReadyPreviewBase.Viewport view, Runnable checkCurrent) {
		if (view.step() <= 1.0F) return null;
		int minX = view.blockX(0), minZ = view.blockZ(0), maxX = view.blockX(view.columns() - 1), maxZ = view.blockZ(view.rows() - 1);
		var shown = new ArrayList<FlowLines.Courses>();
		for (int i = 0; i < this.islands.size(); i++) {
			checkCurrent.run();
			var island = this.islands.get(i);
			if (maxX < island.minX() || minX > island.maxX() || maxZ < island.minZ() || minZ > island.maxZ()) continue;
			var known = this.courses.get(i);
			if (known == null) {
				known = FlowLines.Courses.of(island.reader().vectors(), checkCurrent);
				checkCurrent.run();
				this.courses.set(i, known);
			}
			shown.add(known);
		}
		return FlowLines.of(shown, view, checkCurrent);
	}

	private boolean accepts(PreviewProjection.Request request) {
		return this.current.getAsBoolean() && request.status() == PreviewProjection.Status.READY && this.identity.equals(request.identity());
	}

	private boolean factsAt(PreviewProjection.RawBase raw, int index, int x, int z, boolean snowy, PreviewProjection.Pixel pixel) {
		var island = this.islands.get(index);
		pixel.barFront = this.terrain.levels.barFront;
		return PreviewProjection.sample(this.identity, this.request, raw, island.reader(), island.rills(), snowy, this.base.quantizer(index), x, z, pixel, this.divides);
	}

	private static boolean showIce(RenderMode mode, long ice, PreviewProjection.Pixel pixel, ReadyPreviewLayers.Point out) {
		if (ice == 0 || mode != RenderMode.FLUVIAL_LANDFORM) return false;
		var top = GlacierBlocks.top(ice);
		out.color = mode.fluvialColor(pixel, top.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
		out.reading = BuiltInRegistries.BLOCK.getId(top.getBlock());
		return true;
	}

	private void show(RenderMode mode, int index, int x, int z, ReadyPreviewSource.Probe probe, PreviewProjection.Pixel pixel, ReadyPreviewLayers.Point out) {
		if (showIce(mode, pixel.glacier(), pixel, out)) return;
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
		int index = this.base.islandAt(x, z);
		if (index < 0) return false;
		double height = raw.at(x, z);
		if (!Double.isFinite(height)) return false;
		var island = this.islands.get(index);
		island.reader().samplePreviewPoint(x, z, height, probe.point, probe.detail, this.base.quantizer(index), island.rills(), probe.snowy, this.divides);
		if (!probe.point.owned) return false;
		out.wet = PreviewProjection.water(probe.point, probe.detail);
		out.mouth = this.mouth(index, x, z, out.wet);
		out.channelWidth = probe.detail.channelWidth;
		out.solidY = probe.point.solidTopY;
		out.waterY = probe.point.waterY;
		out.runoffArea = this.areaAt(index, x, z);
		return true;
	}

	private boolean mouth(int index, int x, int z, WetKind wet) {
		return (wet == WetKind.RIVER || wet == WetKind.OPEN_BRANCH) && RiverCoast.near(this.islands.get(index).reader(), x, z);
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
	 * @param reading {@link RenderMode#fluvialReading}, but in the view of the landforms the registry number of the block on top where a river has laid
	 *                it, and in the flow view the colour of the water at the sampled block, since the rivers are drawn wider than they are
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
	 *
	 * @param firstX where the first sample lies, see {@link ReadyPreviewBase.Viewport}
	 */
	static @Nullable Grid render(@Nullable FluvialPreviewCoordinator.ReadyFacts ready, RenderMode mode, float firstX,
		float firstZ, float step, int size, BooleanSupplier current) {
		return render(ready, mode, firstX, firstZ, step, size, current, null);
	}

	static @Nullable Grid render(@Nullable FluvialPreviewCoordinator.ReadyFacts ready, RenderMode mode, float firstX,
		float firstZ, float step, int size, BooleanSupplier current, @Nullable CellLookup climate) {
		if (ready == null || !current.getAsBoolean()) return null;
		if (size < 1 || size > PreviewScale.MAP_SAMPLE_RESOLUTION || !(step > 0) || !Float.isFinite(step)) {
			throw new IllegalArgumentException("Invalid fluvial fact frame");
		}
		var view = new ReadyPreviewBase.Viewport(firstX, firstZ, step, size, size);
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
				sampleFlow(flow, request, view, current, colors, solid, fluid, runoffArea, reading, climate);
			} else {
				var pixel = new PreviewProjection.Pixel();
				var shown = new ReadyPreviewLayers.Point();
				for (int z = 0; z < size; z++) {
					if (!current.getAsBoolean()) throw new CancellationException("READY preview superseded");
					int bz = view.blockZ(z);
					for (int x = 0; x < size; x++) {
						int bx = view.blockX(x);
						if (frame instanceof ReadyPreviewFacts facts) facts.blocking.climate(climate, x, z);
						if (!frame.sample(request, bx, bz, pixel)) continue;
						int at = z * size + x;
						if (mode == RenderMode.FLUVIAL_FLOW) {
							// A frame without flow detail still knows what is wet; its channels share one width.
							reading[at] = colors[at] = flowColor(pixel.facts().wet, Double.NaN);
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
				if (mode == RenderMode.FLUVIAL_FLOW) finishFlow(colors, size, null, true);
			}
			if (!current.getAsBoolean()) throw new CancellationException("READY preview superseded");
			return new Grid(mode, size, ready.identity(), colors, solid, fluid, runoffArea, reading);
		}
	}

	private static void sampleFlow(FlowFrame frame, PreviewProjection.Request request, ReadyPreviewBase.Viewport view, BooleanSupplier current, int[] colors, int[] solid,
		int[] fluid, float[] runoffArea, int[] reading, @Nullable CellLookup climate) {
		var point = new FlowPoint();
		int size = view.columns();
		for (int z = 0; z < size; z++) {
			if (!current.getAsBoolean()) throw new CancellationException("READY preview superseded");
			int bz = view.blockZ(z);
			for (int x = 0; x < size; x++) {
				int bx = view.blockX(x);
				if (frame instanceof ReadyPreviewFacts facts) facts.blocking.climate(climate, x, z);
				if (!frame.flow(request, bx, bz, point)) continue;
				int at = z * size + x;
				colors[at] = flowColor(point.wet, point.channelWidth, point.runoffArea);
				reading[at] = point.mouth ? RenderMode.FLOW_OUTLET : colors[at];
				solid[at] = point.solidY;
				fluid[at] = point.waterY;
				runoffArea[at] = point.runoffArea;
			}
		}
		var lines = frame instanceof ReadyPreviewFacts facts ? facts.flowLines(view, () -> {
			if (!current.getAsBoolean()) throw new CancellationException("READY preview superseded");
		}) : null;
		finishFlow(colors, size, lines, true);
	}

	/** Adjacent pixels can be many blocks apart. The yellow edge belongs only to the drawing. */
	static void finishFlow(int[] colors, int size, @Nullable FlowLines lines, boolean finest) {
		if (lines != null) lines.draw(colors, finest);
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

	/** Whether the flow view paints a river in this colour, whatever its width. */
	static boolean channel(int color) {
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
	boolean mouth;
	double channelWidth = Double.NaN;
	float runoffArea = Float.NaN;
	int solidY = Round6Contracts.NO_Y, waterY = Round6Contracts.NO_Y;

	void clear() {
		this.wet = WetKind.DRY;
		this.mouth = false;
		this.channelWidth = Double.NaN;
		this.runoffArea = Float.NaN;
		this.solidY = this.waterY = Round6Contracts.NO_Y;
	}
}
