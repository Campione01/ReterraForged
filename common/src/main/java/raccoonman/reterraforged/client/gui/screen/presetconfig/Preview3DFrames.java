package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** Keeps an accepted CPU frame across a viewport-only rebuild, not across a change of terrain inputs. */
final class Preview3DFrames<K> {
	private final PreviewSession session = new PreviewSession();
	private K accepted;
	private float acceptedScale;
	private long acceptedGeneration;
	private volatile long revision;
	private boolean painting;
	private int viewportWidth, viewportHeight;

	Request<K> request(K inputs, float sampleScale, int width, int height, boolean resize) {
		boolean compatible = resize && this.accepted != null && Objects.equals(this.accepted, inputs);
		boolean sameSample = compatible && Float.compare(this.acceptedScale, sampleScale) == 0;
		boolean reproject = compatible && (this.viewportWidth != width || this.viewportHeight != height);
		// A pure resize must not stop the exact pass that is still refining these same samples.
		long generation = sameSample && this.session.isCurrent(this.acceptedGeneration) ? this.acceptedGeneration : this.session.begin();
		if (reproject || !sameSample) this.invalidate();
		// A content edit may keep displaying its predecessor while sampling, but a later resize cannot adopt it.
		if (!compatible) this.accepted = null;
		this.viewportWidth = width;
		this.viewportHeight = height;
		return new Request<>(generation, inputs, sampleScale, compatible, reproject, !sameSample);
	}

	PreviewSession session() {
		return this.session;
	}

	void deliver(Request<K> request, Executor client, Runnable installFrame) {
		client.execute(() -> {
			if (!this.session.isCurrent(request.generation())) return;
			installFrame.run();
			this.accepted = request.inputs();
			this.acceptedScale = request.sampleScale();
			this.acceptedGeneration = request.generation();
		});
	}

	/** A turn, a fresh READY copy or a new tile supersedes the worker's pixels without cancelling the land. */
	void invalidate() {
		this.revision++;
	}

	boolean painting() {
		return this.painting;
	}

	/** The caller keeps the latest inputs until this one slot is free, even while a cancelled worker is finishing. */
	<T> boolean paint(long generation, Executor worker, Executor client, Function<BooleanSupplier, T> raster, Consumer<T> install, Consumer<Throwable> failed) {
		if (this.painting || !this.session.isCurrent(generation)) return false;
		long revision = this.revision;
		BooleanSupplier current = () -> this.revision == revision && this.session.isCurrent(generation);
		this.painting = true;
		CompletableFuture.supplyAsync(() -> current.getAsBoolean() ? raster.apply(current) : null, worker).whenComplete((result, failure) -> client.execute(() -> {
			this.painting = false;
			if (!current.getAsBoolean()) return;
			if (failure != null) failed.accept(failure);
			else if (result != null) install.accept(result);
		}));
		return true;
	}

	void close() {
		this.accepted = null;
		this.session.close();
	}

	record Request<K>(long generation, K inputs, float sampleScale, boolean keepFrame, boolean reproject, boolean generate) {
	}
}
