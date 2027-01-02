package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.CellLookup;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SideSteps;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverCoverPreview;

/**
 * What the progressive READY layer reads of one READY result, open for as long as that result is shown. The point reads may run on
 * several workers at once, each with its own {@link Probe}; none of them generates terrain.
 */
interface ReadyPreviewSource extends AutoCloseable {
	/** Provisional values from the result's stored data. False, with {@code out} cleared, where the result owns no ground. */
	boolean coarse(RenderMode mode, boolean geometry, int x, int z, Probe probe, ReadyPreviewLayers.Point out);

	/**
	 * Provisional ground, water and ownership of the view's pixels {@code (column * stride, row * stride)}, read into {@code out} by a
	 * batch on the workers; see {@link ReadyPreviewBase#sampleCoarseGrid}.
	 */
	Batch coarseGrid(ReadyPreviewBase.Viewport view, int stride, ReadyPreviewBase.CoarseGrid out, Executor workers);

	/**
	 * The values the blocking frame gives the point, from exact heights already cached. False, with {@code out} cleared, where the
	 * result owns no ground or the point's exact height is not cached.
	 */
	boolean exact(RenderMode mode, int x, int z, Probe probe, ReadyPreviewLayers.Point out);

	/** Computes the view's exact tiles from its centre outward and announces each on the tile worker; cancel the future to stop. */
	CompletableFuture<Void> requestTiles(ReadyPreviewBase.Viewport viewport, Consumer<ReadyPreviewBase.TileUpdate> tileReady);

	/** The side in blocks of the native tiles {@link #requestTiles} generates. */
	int exactTileSide();

	/** The rivers of the flow view that the samples of this view would miss; null where they miss none. */
	default @Nullable FlowLines flowLines(ReadyPreviewBase.Viewport view, Runnable checkCurrent) {
		return null;
	}

	@Override
	void close();

	/** A running batch: {@code cancel} stops its writes, which have all stopped once {@code completion} settles. */
	record Batch(Runnable cancel, CompletionStage<?> completion) {}

	/** One worker's scratch for the point reads. */
	final class Probe {
		final ReadyPreviewBase.CoarsePoint coarse = new ReadyPreviewBase.CoarsePoint();
		final PreviewProjection.Pixel pixel = new PreviewProjection.Pixel();
		final Round6Contracts.PointFacts point = new Round6Contracts.PointFacts();
		final FluvialReader.PointDetail detail = new FluvialReader.PointDetail();
		final FlowPoint flow = new FlowPoint();
		final Provisional provisional = new Provisional();
		RiverCoverPreview cover;
		boolean snowy;

		void climate(@Nullable CellLookup frame, int column, int row) {
			this.snowy = frame != null && SideSteps.snowy(frame.lookup(column, row));
		}
	}

	/** The provisional raw height of the point being read, as a base for the reader. */
	final class Provisional implements PreviewProjection.RawBase {
		double height = Double.NaN;

		@Override
		public double at(int x, int z) {
			return this.height;
		}
	}
}
