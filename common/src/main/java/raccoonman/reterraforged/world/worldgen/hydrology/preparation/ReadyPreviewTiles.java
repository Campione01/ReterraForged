package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.TileUpdate;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase.Viewport;

/** One worker and one replaceable viewport. Reveal tile jobs as the worker gets to them. */
final class ReadyPreviewTiles implements AutoCloseable {
	private final NativeAdaptivePlacementBase base;
	private final FluvialOverlay overlay;
	private final BooleanSupplier current;
	private volatile Request requested;
	private boolean working;
	private boolean closed;

	ReadyPreviewTiles(NativeAdaptivePlacementBase base, FluvialOverlay overlay, BooleanSupplier current) {
		this.base = base;
		this.overlay = overlay;
		this.current = current;
	}

	CompletableFuture<Void> request(Viewport viewport, int priorityX, int priorityZ, Consumer<TileUpdate> tileReady) {
		var next = new Request(Objects.requireNonNull(viewport), priorityX, priorityZ, Objects.requireNonNull(tileReady),
			new CompletableFuture<>());
		Request obsolete;
		synchronized (this) {
			if (this.closed) throw new IllegalStateException("READY preview is closed");
			obsolete = this.requested;
			this.requested = next;
			if (!this.working) {
				this.working = true;
				Thread.ofPlatform().daemon().name("RTF READY preview").start(this::drain);
			}
		}
		cancel(obsolete);
		return next.done();
	}

	void cancel() {
		Request obsolete;
		synchronized (this) {
			obsolete = this.requested;
			this.requested = null;
		}
		cancel(obsolete);
	}

	private static void cancel(Request request) {
		if (request != null) request.done().cancel(false);
	}

	private void drain() {
		while (true) {
			Request next;
			synchronized (this) {
				next = this.requested;
				if (next == null) {
					this.working = false;
					return;
				}
			}
			try {
				this.refine(next);
				this.check(next);
				next.done().complete(null);
			} catch (CancellationException obsolete) {
				cancel(next);
			} catch (RuntimeException | Error failure) {
				next.done().completeExceptionally(failure);
			} finally {
				synchronized (this) {
					if (this.requested == next) this.requested = null;
				}
			}
		}
	}

	private void check(Request request) {
		if (this.requested != request || request.done().isCancelled() || !this.current.getAsBoolean()) {
			throw new CancellationException("READY preview viewport superseded");
		}
	}

	private void refine(Request request) {
		this.check(request);
		var viewport = request.viewport();
		int side = this.base.tileSide();
		List<Span> columns = spans(viewport.columns(), viewport::blockX, side);
		List<Span> rows = spans(viewport.rows(), viewport::blockZ, side);
		int centerX = nearest(columns, request.priorityX(), side);
		int centerZ = nearest(rows, request.priorityZ(), side);
		this.refineTile(request, columns.get(centerX), rows.get(centerZ), side);
		int lastColumn = columns.size() - 1, lastRow = rows.size() - 1;
		int radiusLimit = Math.max(Math.max(centerX, lastColumn - centerX), Math.max(centerZ, lastRow - centerZ));
		for (int radius = 1; radius <= radiusLimit; radius++) {
			// Walk the outside of each ring once. Spans omit every native tile skipped by a sparse grid.
			int west = centerX - radius, east = centerX + radius;
			int north = centerZ - radius, south = centerZ + radius;
			int left = Math.max(0, west), right = Math.min(lastColumn, east);
			if (north >= 0) {
				for (int x = left; x <= right; x++) this.refineTile(request, columns.get(x), rows.get(north), side);
			}
			if (south <= lastRow) {
				for (int x = left; x <= right; x++) this.refineTile(request, columns.get(x), rows.get(south), side);
			}
			int top = Math.max(0, north + 1), bottom = Math.min(lastRow, south - 1);
			if (west >= 0) {
				for (int z = top; z <= bottom; z++) this.refineTile(request, columns.get(west), rows.get(z), side);
			}
			if (east <= lastColumn) {
				for (int z = top; z <= bottom; z++) this.refineTile(request, columns.get(east), rows.get(z), side);
			}
		}
	}

	private void refineTile(Request request, Span columns, Span rows, int side) {
		this.check(request);
		if (!this.hasOwnedSample(request, columns, rows)) return;
		synchronized (this.base) {
			this.check(request);
			this.base.prefetch(columns.tile(), rows.tile(), () -> this.check(request));
		}
		this.check(request);
		request.tileReady().accept(new TileUpdate(columns.tile() * side, rows.tile() * side, side,
			columns.from(), columns.to(), rows.from(), rows.to()));
	}

	private boolean hasOwnedSample(Request request, Span columns, Span rows) {
		var viewport = request.viewport();
		for (int row = rows.from(); row < rows.to(); row++) {
			this.check(request);
			int z = viewport.blockZ(row);
			for (int col = columns.from(); col < columns.to(); col++) {
				int x = viewport.blockX(col);
				if (NativeAdaptivePlacementBase.unaliased(x, z) && this.overlay.owns(x, z)) return true;
			}
		}
		return false;
	}

	private static List<Span> spans(int samples, IntUnaryOperator block, int side) {
		List<Span> spans = new ArrayList<>();
		int first = 0, tile = Math.floorDiv(block.applyAsInt(0), side);
		for (int i = 1; i < samples; i++) {
			int next = Math.floorDiv(block.applyAsInt(i), side);
			if (next != tile) {
				spans.add(new Span(tile, first, i));
				first = i;
				tile = next;
			}
		}
		spans.add(new Span(tile, first, samples));
		return spans;
	}

	private static int nearest(List<Span> spans, int coordinate, int side) {
		int focus = Math.floorDiv(coordinate, side);
		int best = 0;
		long distance = Long.MAX_VALUE;
		for (int i = 0; i < spans.size(); i++) {
			long next = Math.abs((long) spans.get(i).tile() - focus);
			if (next < distance) {
				best = i;
				distance = next;
			}
		}
		return best;
	}

	@Override
	public void close() {
		Request obsolete;
		synchronized (this) {
			this.closed = true;
			obsolete = this.requested;
			this.requested = null;
		}
		cancel(obsolete);
		synchronized (this.base) {
			this.base.close();
		}
	}

	private record Span(int tile, int from, int to) {}

	private record Request(Viewport viewport, int priorityX, int priorityZ, Consumer<TileUpdate> tileReady,
		CompletableFuture<Void> done) {}
}
