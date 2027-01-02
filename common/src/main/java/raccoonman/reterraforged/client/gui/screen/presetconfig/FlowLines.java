package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;

/**
 * The rivers of the flow view where a pixel spans more than one block. A pixel reads a single block and misses most of a narrow river, so
 * the rivers are drawn from their stored courses, as wide and down to the same narrowness as {@link PreviewWaterShade} shows them in the
 * other views. A river left out at this scale leaves no dots behind.
 */
final class FlowLines {
	// A pixel centre exactly half a pixel from the course still belongs to it, or a line would break there.
	private static final double TOUCHES = 1.0e-6;
	private static final int CHORDS = 128;

	private final int size;
	// The colour of the river over each pixel, 0 beside one.
	private final int[] rivers;

	// Include both endpoints. The shown width never decreases along a stream, even through a narrow gorge.
	private record Span(int first, int last, float minX, float minZ, float maxX, float maxZ) {
		static Span of(ChannelVectors v, int first, int last) {
			float minX = v.x[first], minZ = v.z[first], maxX = minX, maxZ = minZ;
			for (int q = first + 1; q <= last; q++) {
				minX = Math.min(minX, v.x[q]);
				minZ = Math.min(minZ, v.z[q]);
				maxX = Math.max(maxX, v.x[q]);
				maxZ = Math.max(maxZ, v.z[q]);
			}
			return new Span(first, last, minX, minZ, maxX, maxZ);
		}

		boolean visible(ReadyPreviewBase.Viewport view, float widest) {
			if (PreviewWaterShade.strength(widest, view.step()) < PreviewWaterShade.HIDDEN) return false;
			double half = 0.5 * PreviewWaterShade.drawnWidth(widest, view.step()) / view.step() + TOUCHES;
			return view.columnAt(maxX) + half >= 0 && view.columnAt(minX) - half <= view.columns() - 1 && view.rowAt(maxZ) + half >= 0 && view.rowAt(minZ) - half <= view.rows() - 1;
		}
	}

	/** Cache widths over the whole network, including tributaries that join outside the view. */
	record Courses(ChannelVectors vectors, float[] shown, List<Span> spans) {
		static Courses of(ChannelVectors v) {
			return of(v, () -> {});
		}

		static Courses of(ChannelVectors v, Runnable checkCurrent) {
			boolean[] dry = PreviewWaterShade.dry(v, checkCurrent);
			float[] shown = PreviewWaterShade.shownWidths(v, dry, checkCurrent);
			var spans = new ArrayList<Span>();
			for (int s = 0; s < v.streamCount; s++) {
				if ((s & 255) == 0) checkCurrent.run();
				if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE && v.kind[s] != ChannelVectors.KIND_OPEN_BRANCH) continue;
				int last = v.start[s + 1] - 1;
				for (int first = v.start[s]; first < last; first += CHORDS) {
					if (first != v.start[s]) checkCurrent.run();
					if (dry == null || !dry[first]) spans.add(Span.of(v, first, Math.min(first + CHORDS, last)));
				}
			}
			return new Courses(v, shown, spans);
		}
	}

	private FlowLines(int size, int[] rivers) {
		this.size = size;
		this.rivers = rivers;
	}

	/** Null where every pixel is one block, since the samples then show the rivers themselves. */
	static @Nullable FlowLines of(List<Courses> islands, ReadyPreviewBase.Viewport view) {
		return of(islands, view, () -> {});
	}

	static @Nullable FlowLines of(List<Courses> islands, ReadyPreviewBase.Viewport view, Runnable checkCurrent) {
		if (view.step() <= 1.0F) return null;
		int size = view.columns();
		float[] widest = new float[size * size];
		for (Courses courses : islands) {
			var v = courses.vectors();
			for (int i = 0; i < courses.spans().size(); i++) {
				var span = courses.spans().get(i);
				boolean visible = span.visible(view, courses.shown()[span.last()]);
				if (visible || (i & 127) == 0) checkCurrent.run();
				if (!visible) continue;
				for (int q = span.first(); q < span.last(); q++) {
					float width = Math.max(courses.shown()[q], courses.shown()[q + 1]);
					if (!(PreviewWaterShade.strength(width, view.step()) >= PreviewWaterShade.HIDDEN)) continue;
					draw(widest, size, view.columnAt(v.x[q]), view.rowAt(v.z[q]), view.columnAt(v.x[q + 1]), view.rowAt(v.z[q + 1]),
						0.5 * PreviewWaterShade.drawnWidth(width, view.step()) / view.step() + TOUCHES, width, checkCurrent);
				}
			}
		}
		int[] rivers = new int[widest.length];
		for (int at = 0; at < widest.length; at++) {
			if ((at & 4095) == 0) checkCurrent.run();
			if (widest[at] > 0.0F) rivers[at] = RenderMode.flowChannel(widest[at]);
		}
		return new FlowLines(size, rivers);
	}

	private static void draw(float[] widest, int size, double ax, double az, double bx, double bz, double half, float width, Runnable checkCurrent) {
		int x0 = (int) Math.max(0.0, Math.ceil(Math.min(ax, bx) - half)), x1 = (int) Math.min(size - 1.0, Math.floor(Math.max(ax, bx) + half));
		int z0 = (int) Math.max(0.0, Math.ceil(Math.min(az, bz) - half)), z1 = (int) Math.min(size - 1.0, Math.floor(Math.max(az, bz) + half));
		for (int z = z0; z <= z1; z++) {
			if (z > z0 && (z & 31) == 0) checkCurrent.run();
			for (int x = x0; x <= x1; x++) {
				int at = z * size + x;
				if (widest[at] < width && PreviewWaterShade.pointToSegment(x, z, ax, az, bx, bz) <= half) widest[at] = width;
			}
		}
	}

	/**
	 * Draws the rivers over the land of a sampled frame.
	 *
	 * @param finest whether every pixel has a sample of its own. River water that touches a drawn river then stays, as the arms of a mouth,
	 *               which no course describes
	 */
	void draw(int[] colors, boolean finest) {
		boolean[] kept = new boolean[colors.length];
		int[] queue = new int[colors.length];
		int tail = 0;
		for (int at = 0; at < colors.length; at++) {
			if (this.rivers[at] == 0 || colors[at] != RenderMode.FLOW_LAND && !ReadyPreviewFacts.channel(colors[at])) continue;
			colors[at] = this.rivers[at];
			kept[at] = true;
			queue[tail++] = at;
		}
		for (int head = 0; finest && head < tail; head++) {
			int x = queue[head] % this.size, z = queue[head] / this.size;
			for (int nz = Math.max(0, z - 1); nz <= Math.min(this.size - 1, z + 1); nz++) {
				for (int nx = Math.max(0, x - 1); nx <= Math.min(this.size - 1, x + 1); nx++) {
					int at = nz * this.size + nx;
					if (kept[at] || !ReadyPreviewFacts.channel(colors[at])) continue;
					kept[at] = true;
					queue[tail++] = at;
				}
			}
		}
		for (int at = 0; at < colors.length; at++) {
			if (!kept[at] && ReadyPreviewFacts.channel(colors[at])) colors[at] = RenderMode.FLOW_LAND;
		}
	}
}
