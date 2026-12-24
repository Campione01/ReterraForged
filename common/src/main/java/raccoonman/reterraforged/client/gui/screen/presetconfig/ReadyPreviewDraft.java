package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.TimeUnit;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.RTFCommon;

/**
 * The READY layer of a pane's next frame, shown before RTF's own tile of that frame arrives: the READY colours and the computed islands
 * where the result owns ground, and nothing elsewhere, which the tile fills in when it comes. From the request on, it also tells the
 * pane that the frame of a READY view is still to come, so the pane says it is refining at once. Client thread only.
 */
final class ReadyPreviewDraft {
	/** The ground of a READY island before RTF's tile gives it the view's colours: the island's shape and water in a neutral tone. */
	static final int LAND = RenderMode.FLOW_LAND;
	/** A pixel the draft leaves to RTF's tile: transparent, over the pane's empty ground. */
	static final int NONE = 0;
	// The map frame's black edge, as the full frame paints it.
	private static final int STROKE = 2;
	private static final int EDGE = 0xFF000000;
	private static final long NO_REQUEST = Long.MIN_VALUE;
	// Logs when the draft and the full frame of a READY view go on display, when set.
	private static final boolean TIMING = Boolean.getBoolean("reterraforged.readyPreviewTiming");
	private final String pane;
	private long awaited = NO_REQUEST, shown = NO_REQUEST;
	private long requested;

	ReadyPreviewDraft(String pane) {
		this.pane = pane;
	}

	/** A frame was requested. The frame of a READY view is awaited from now on, and its draft may go on display before it. */
	void request(long generation, boolean ready) {
		this.awaited = ready ? generation : NO_REQUEST;
		this.shown = NO_REQUEST;
		this.requested = System.nanoTime();
	}

	/** Whether this request's draft may still go on display: its frame is awaited, and neither is on display yet. */
	boolean accepts(long generation) {
		return this.awaited != NO_REQUEST && this.awaited == generation && this.shown != generation;
	}

	/** This request's draft is on display. */
	void show(long generation) {
		this.shown = generation;
		if (TIMING) this.log("draft shown");
	}

	/** Whether a draft is on display in place of a frame. */
	boolean showing() {
		return this.shown != NO_REQUEST;
	}

	/** The request's frame is on display. Returns whether the request's draft was, so that the frame keeps the draft's READY copy. */
	boolean framed(long generation) {
		boolean drafted = this.shown != NO_REQUEST && this.shown == generation;
		if (this.awaited != NO_REQUEST && this.awaited == generation) {
			if (TIMING) this.log("frame with RTF's tile shown");
			this.awaited = NO_REQUEST;
		}
		if (drafted) this.shown = NO_REQUEST;
		return drafted;
	}

	/** The request's frame failed: it is no longer awaited, and a draft on display stays as it is. */
	void failed(long generation) {
		if (this.awaited != NO_REQUEST && this.awaited == generation) this.awaited = NO_REQUEST;
		if (this.shown != NO_REQUEST && this.shown == generation) this.shown = NO_REQUEST;
	}

	/** Whether the frame of a READY view is still to come. */
	boolean waiting() {
		return this.awaited != NO_REQUEST;
	}

	/**
	 * The draft's pixel of a map frame, as the texture stores it: the black edge every frame has; inside it the view's READY colour where
	 * it has one, else the ground and water of an owned pixel; the islands' outline over both; and nothing where the result owns no ground.
	 */
	static int mapPixel(int x, int z, int size, @Nullable ReadyPreviewFacts.Grid facts, @Nullable RealisticMarks marks, int outline) {
		if (x < STROKE || z < STROKE || x >= size - STROKE || z >= size - STROKE) return EDGE;
		int color = facts == null ? NONE : facts.color(x, z, NONE);
		if (marks == null) return color;
		if (color == NONE && marks.owned(x, z)) color = RealisticMarks.blendWater(LAND, marks.waterShade(x, z));
		return marks.outline(x, z) ? outline : color;
	}

	private void log(String what) {
		RTFCommon.LOGGER.info("READY preview {}: {} {} ms after the request", this.pane, what,
			TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - this.requested));
	}
}
