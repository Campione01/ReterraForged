package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Objects;
import java.util.concurrent.Executor;

/** Keeps an accepted CPU frame across a viewport-only rebuild, not across a change of terrain inputs. */
final class Preview3DFrames<K> {
	private final PreviewSession session = new PreviewSession();
	private K accepted;
	private float acceptedScale;
	private int viewportWidth, viewportHeight;

	Request<K> request(K inputs, float sampleScale, int width, int height, boolean resize) {
		long generation = this.session.begin();
		boolean compatible = resize && this.accepted != null && Objects.equals(this.accepted, inputs);
		boolean sameSample = compatible && Float.compare(this.acceptedScale, sampleScale) == 0;
		boolean reproject = compatible && (this.viewportWidth != width || this.viewportHeight != height);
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
		this.deliver(request, client, installFrame, () -> {});
	}

	// The rejected callback releases a frame that a newer request or close made stale before presentation.
	void deliver(Request<K> request, Executor client, Runnable installFrame, Runnable rejected) {
		client.execute(() -> {
			if (!this.session.isCurrent(request.generation())) {
				rejected.run();
				return;
			}
			installFrame.run();
			this.accepted = request.inputs();
			this.acceptedScale = request.sampleScale();
		});
	}

	void close() {
		this.accepted = null;
		this.session.close();
	}

	record Request<K>(long generation, K inputs, float sampleScale, boolean keepFrame, boolean reproject, boolean generate) {
	}
}
