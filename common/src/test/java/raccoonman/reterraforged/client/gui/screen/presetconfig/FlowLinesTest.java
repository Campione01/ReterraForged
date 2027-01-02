package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;

/** The flow view of a scale at which single blocks miss most of a river. */
class FlowLinesTest {
	private static final int SIZE = 64;
	private static final int VERTICES = 200;

	/** A river of this width that swings from the west edge of the view to the east one. */
	static FlowLines.Courses river(float width, float step) {
		float[] x = new float[VERTICES], z = new float[VERTICES], water = new float[VERTICES], depth = new float[VERTICES], widths = new float[VERTICES];
		for (int i = 0; i < VERTICES; i++) {
			x[i] = i * SIZE * step / (VERTICES - 1);
			z[i] = SIZE * step * (0.5F + 0.3F * (float) Math.sin(i * 0.09));
			water[i] = 90.0F - i * 0.1F;
			depth[i] = 1.0F;
			widths[i] = width;
		}
		return FlowLines.Courses.of(ChannelVectors.of(new int[] { 0, VERTICES }, x, z, water, depth, widths, new int[] { 1 }, new int[] { -1 },
			new byte[] { ChannelVectors.END_OCEAN }, new float[0], new int[0], 0, 0, 1, 1, new int[] { 0, 0 }, new int[0]));
	}

	private static ReadyPreviewBase.Viewport view(float step) {
		return new ReadyPreviewBase.Viewport(step / 2.0F, step / 2.0F, step, SIZE, SIZE);
	}

	private static int[] land() {
		int[] colors = new int[SIZE * SIZE];
		Arrays.fill(colors, RenderMode.FLOW_LAND);
		return colors;
	}

	@Test
	void aNarrowRiverIsOneLineFromEdgeToEdge() {
		for (float step : new float[] { 1.5F, 3.0F, 9.0F, 30.0F }) {
			for (float width : new float[] { step / 14.0F, step / 5.0F, step }) {
				int[] colors = land();
				FlowLines.of(List.of(river(width, step)), view(step)).draw(colors, true);
				boolean[] reached = new boolean[colors.length];
				int[] queue = new int[colors.length];
				int tail = 0, rivers = 0;
				for (int at = 0; at < colors.length; at++) {
					if (colors[at] == RenderMode.FLOW_LAND) continue;
					rivers++;
					assertEquals(RenderMode.flowChannel(width), colors[at]);
					if (at % SIZE == 0 && !reached[at]) {
						reached[at] = true;
						queue[tail++] = at;
					}
				}
				boolean across = false;
				for (int head = 0; head < tail; head++) {
					int x = queue[head] % SIZE, z = queue[head] / SIZE;
					across |= x == SIZE - 1;
					for (int nz = Math.max(0, z - 1); nz <= Math.min(SIZE - 1, z + 1); nz++) {
						for (int nx = Math.max(0, x - 1); nx <= Math.min(SIZE - 1, x + 1); nx++) {
							int at = nz * SIZE + nx;
							if (reached[at] || colors[at] == RenderMode.FLOW_LAND) continue;
							reached[at] = true;
							queue[tail++] = at;
						}
					}
				}
				assertTrue(across && tail == rivers, "a river of " + width + " blocks at " + step + " blocks a pixel is in one piece");
			}
		}
	}

	@Test
	void aRiverTooNarrowForTheScaleLeavesNoDots() {
		float step = 30.0F;
		int[] colors = land();
		int dot = 10 * SIZE + 10;
		colors[dot] = RenderMode.flowChannel(1.5);
		var lines = FlowLines.of(List.of(river(1.5F, step)), view(step));
		assertNotNull(lines);
		lines.draw(colors, true);
		assertEquals(0L, Arrays.stream(colors).filter(ReadyPreviewFacts::channel).count());
		assertEquals(RenderMode.FLOW_LAND, colors[dot]);
	}

	@Test
	void theArmsOfAMouthStayOnTheFinestLevelAndOtherWaterIsLeftAlone() {
		float step = 9.0F;
		int[] drawn = land();
		var lines = FlowLines.of(List.of(river(6.0F, step)), view(step));
		lines.draw(drawn, true);
		int beside = -1;
		for (int at = SIZE + 1; beside < 0; at++) {
			if (drawn[at] == RenderMode.FLOW_LAND && drawn[at + SIZE] != RenderMode.FLOW_LAND) beside = at;
		}
		int alone = SIZE + SIZE / 2, lake = alone + 5, sea = alone + 9, nobody = alone + 13;
		for (boolean finest : new boolean[] { true, false }) {
			int[] colors = land();
			colors[beside] = colors[alone] = RenderMode.flowChannel(20.0);
			colors[lake] = RenderMode.FLOW_LAKE;
			colors[sea] = RenderMode.FLOW_SEA;
			colors[nobody] = 0;
			lines.draw(colors, finest);
			assertEquals(finest ? RenderMode.flowChannel(20.0) : RenderMode.FLOW_LAND, colors[beside], "water that touches the river");
			assertEquals(RenderMode.FLOW_LAND, colors[alone], "a dot of its own");
			assertEquals(RenderMode.FLOW_LAKE, colors[lake]);
			assertEquals(RenderMode.FLOW_SEA, colors[sea]);
			assertEquals(0, colors[nobody], "ground of another result");
		}
		int[] lakes = new int[SIZE * SIZE];
		Arrays.fill(lakes, RenderMode.FLOW_LAKE);
		lines.draw(lakes, true);
		assertTrue(Arrays.stream(lakes).allMatch(color -> color == RenderMode.FLOW_LAKE), "a river does not cross a lake");
	}

	@Test
	void theReadingStaysThatOfTheSampledBlock() {
		float step = 9.0F;
		var lines = FlowLines.of(List.of(river(6.0F, step)), view(step));
		int[] sampled = land();
		int alone = SIZE + SIZE / 2, sea = alone + 9, mouth = sea + SIZE;
		sampled[alone] = RenderMode.flowChannel(1.0);
		sampled[sea] = RenderMode.FLOW_SEA;
		sampled[mouth] = RenderMode.FLOW_OUTLET;
		var layer = new ReadyPreviewLayers(SIZE);
		var point = new ReadyPreviewLayers.Point();
		for (int i = 0; i < sampled.length; i++) {
			point.color = i == mouth ? RenderMode.flowChannel(1.0) : sampled[i];
			point.reading = sampled[i];
			layer.write(i, point, true);
		}
		var identity = new PreviewProjection.Identity("flow", 1, "flow");
		var grid = layer.snapshot(ReadyPreviewLayers.FINEST, RenderMode.FLUVIAL_FLOW, identity, lines);
		assertTrue(Arrays.stream(grid.colors()).filter(ReadyPreviewFacts::channel).count() >= SIZE, "the river is drawn");
		assertEquals(RenderMode.FLOW_LAND, grid.colors()[alone]);
		assertEquals(RenderMode.FLOW_OUTLET, grid.reading()[mouth]);
		assertArrayEquals(sampled, grid.reading());
	}

	@Test
	void aDraftPaintsTheWholeSquareButReadsOnlyItsOwnSample() {
		var layer = new ReadyPreviewLayers(SIZE);
		var point = new ReadyPreviewLayers.Point();
		point.color = RenderMode.flowChannel(6);
		point.reading = RenderMode.FLOW_OUTLET;
		layer.write(4 * SIZE + 4, point, false);
		var grid = layer.snapshot(0, RenderMode.FLUVIAL_FLOW, new PreviewProjection.Identity("draft", 1, "draft"), null);
		assertEquals(point.color, grid.color(3, 4, 0));
		assertEquals(0, grid.reading(3, 4));
		assertEquals(point.reading, grid.reading(4, 4));
	}

	@Test
	void aViewOfSingleBlocksNeedsNoLines() {
		assertNull(FlowLines.of(List.of(river(6.0F, 1.0F)), view(1.0F)));
		assertNotEquals(RenderMode.flowChannel(6.0), RenderMode.flowChannel(20.0));
	}
}
