package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

/** The flow diagnostics view and the READY geometry that the 3D pane uses in every view. */
class FlowDiagnosticsTest {
	private static final PreviewProjection.Identity IDENTITY = new PreviewProjection.Identity("hash", 1L, "hash");

	@Test
	void theFourReadyViewsStayAndFlowJoinsThem() {
		for (RenderMode mode : new RenderMode[] { RenderMode.FLUVIAL_EROSION, RenderMode.FLUVIAL_LANDFORM, RenderMode.FLUVIAL_PALEOCHANNEL,
			RenderMode.FLUVIAL_DEPOSIT, RenderMode.FLUVIAL_FLOW }) {
			assertTrue(mode.fluvialFacts(), mode.name());
		}
		assertFalse(RenderMode.HYPSOMETRIC.fluvialFacts());
	}

	@Test
	void widerChannelsAreBrighter() {
		int narrow = ReadyPreviewFacts.flowColor(WetKind.RIVER, 1.0);
		int wide = ReadyPreviewFacts.flowColor(WetKind.RIVER, 24.0);
		assertTrue(brightness(wide) > brightness(narrow), "a wider channel carries more water");
		assertEquals(RenderMode.flowChannel(64.0), RenderMode.flowChannel(RenderMode.FLOW_FULL_WIDTH), "the scale stops at its widest");
		assertEquals(narrow, ReadyPreviewFacts.flowColor(WetKind.OPEN_BRANCH, Double.NaN), "an unknown width reads as the narrowest");
		assertEquals(RenderMode.FLOW_LAKE, ReadyPreviewFacts.flowColor(WetKind.LAKE, Double.NaN));
		assertEquals(RenderMode.FLOW_LAKE, ReadyPreviewFacts.flowColor(WetKind.OXBOW, Double.NaN));
		assertEquals(RenderMode.FLOW_LAND, ReadyPreviewFacts.flowColor(WetKind.DRY, 5.0));
		assertNotEquals(RenderMode.FLOW_SEA, RenderMode.FLOW_LAND);
	}

	@Test
	void largerCatchmentsAreBrighter() {
		float[] areas = { 2048.0F, 32768.0F, 524288.0F, 4194304.0F };
		int last = -1;
		for (float area : areas) {
			int colour = ReadyPreviewFacts.flowColor(WetKind.RIVER, 2.0, area);
			assertTrue(brightness(colour) > last, "a larger area is brighter: " + area);
			last = brightness(colour);
		}
		assertNotEquals(ReadyPreviewFacts.flowColor(WetKind.RIVER, 2.0, 2048.0F), ReadyPreviewFacts.flowColor(WetKind.RIVER, 2.0, Float.NaN),
			"a known area replaces the width");
		assertEquals(ReadyPreviewFacts.flowColor(WetKind.RIVER, 2.0, 2048.0F), ReadyPreviewFacts.flowColor(WetKind.RIVER, 30.0, 2048.0F),
			"the width no longer matters once the area is known");
		assertEquals(RenderMode.flowChannel(1.0, (float) RenderMode.FLOW_DIM_AREA), RenderMode.flowChannel(1.0, 1.0F), "the scale stops at its dimmest");
		assertEquals(ReadyPreviewFacts.flowColor(WetKind.RIVER, 2.0, 4194304.0F), ReadyPreviewFacts.flowColor(WetKind.RIVER, 2.0, 1.0e12F),
			"the scale stops at its brightest");
		assertTrue(brightness(ReadyPreviewFacts.flowColor(WetKind.OPEN_BRANCH, 1.0, 1.0e6F)) > brightness(ReadyPreviewFacts.flowColor(WetKind.OPEN_BRANCH, 1.0, 4096.0F)));
	}

	@Test
	void withoutAnAreaTheChannelWidthColoursTheChannel() {
		assertEquals(RenderMode.flowChannel(24.0), ReadyPreviewFacts.flowColor(WetKind.RIVER, 24.0, Float.NaN));
		assertEquals(RenderMode.flowChannel(24.0), ReadyPreviewFacts.flowColor(WetKind.RIVER, 24.0, 0.0F), "no area is not a catchment");
		assertEquals(RenderMode.flowChannel(24.0), ReadyPreviewFacts.flowColor(WetKind.RIVER, 24.0, Float.POSITIVE_INFINITY));
		assertTrue(brightness(ReadyPreviewFacts.flowColor(WetKind.RIVER, 24.0, Float.NaN)) > brightness(ReadyPreviewFacts.flowColor(WetKind.RIVER, 1.0, Float.NaN)));
	}

	@Test
	void lakesWetlandsAndLandIgnoreTheArea() {
		assertEquals(RenderMode.FLOW_LAKE, ReadyPreviewFacts.flowColor(WetKind.LAKE, Double.NaN, 1.0e6F));
		assertEquals(RenderMode.FLOW_LAKE, ReadyPreviewFacts.flowColor(WetKind.OXBOW, Double.NaN, 1.0e6F));
		assertEquals(RenderMode.FLOW_WETLAND, ReadyPreviewFacts.flowColor(WetKind.WETLAND, Double.NaN, 1.0e6F));
		assertEquals(RenderMode.FLOW_SEA, ReadyPreviewFacts.flowColor(WetKind.SEA, Double.NaN, 1.0e6F));
		assertEquals(RenderMode.FLOW_LAND, ReadyPreviewFacts.flowColor(WetKind.DRY, 5.0, 1.0e6F));
	}

	@Test
	void aChannelBesideTheSeaIsARiverMouth() {
		int river = RenderMode.flowChannel(4.0);
		int size = 4;
		int[] colors = {
			RenderMode.FLOW_LAND, river, RenderMode.FLOW_LAND, RenderMode.FLOW_LAND,
			RenderMode.FLOW_LAND, river, RenderMode.FLOW_LAKE, RenderMode.FLOW_LAND,
			RenderMode.FLOW_LAND, river, RenderMode.FLOW_SEA, RenderMode.FLOW_SEA,
			0, RenderMode.FLOW_SEA, RenderMode.FLOW_SEA, RenderMode.FLOW_SEA };
		ReadyPreviewFacts.markOutlets(colors, size);
		assertEquals(river, colors[1], "a channel away from the sea stays a channel");
		assertEquals(RenderMode.FLOW_OUTLET, colors[size + 1], "the sea touches it at a corner");
		assertEquals(RenderMode.FLOW_OUTLET, colors[2 * size + 1]);
		assertEquals(RenderMode.FLOW_LAKE, colors[size + 2], "a lake beside the sea is no river mouth");
		assertEquals(0, colors[3 * size], "an unsampled pixel stays unsampled");
	}

	@Test
	void flowFramesColourChannelsAndKeepTheirHeights() {
		var grid = ReadyPreviewFacts.render(ready(new FakeFrame()), RenderMode.FLUVIAL_FLOW, 0, 0, 1, 4, () -> true);
		assertNotNull(grid);
		assertTrue(grid.colours(RenderMode.FLUVIAL_FLOW));
		assertFalse(grid.colours(RenderMode.FLUVIAL_EROSION), "the colours belong to the view they were sampled for");
		assertFalse(grid.colours(RenderMode.HYPSOMETRIC));
		assertEquals(RenderMode.FLOW_OUTLET, grid.color(1, 2, 0), "column 1 runs into the sea in row 3");
		assertEquals(RenderMode.flowChannel(2.0), grid.color(1, 0, 0));
		assertEquals(70, grid.solid(1, 0));
		assertEquals(71, grid.fluid(1, 0), "the water stands above the bed");
		assertEquals(Round6Contracts.NO_Y, grid.fluid(0, 0), "dry ground has no water");
		assertEquals(Round6Contracts.NO_Y, grid.solid(3, 0), "nothing owns the last column");
		assertEquals(-5, grid.color(3, 0, -5));
	}

	@Test
	void flowFramesCarryTheRunoffAreaIntoTheGridAndTheColours() {
		var grid = ReadyPreviewFacts.render(ready(new FakeFrame(true)), RenderMode.FLUVIAL_FLOW, 0, 0, 1, 4, () -> true);
		assertNotNull(grid);
		assertEquals(5000.0F, grid.runoffArea(1, 0));
		assertEquals(500000.0F, grid.runoffArea(1, 1));
		assertTrue(Float.isNaN(grid.runoffArea(0, 0)), "dry ground has no area");
		assertTrue(Float.isNaN(grid.runoffArea(3, 0)), "an unsampled pixel has no area");
		assertEquals(RenderMode.flowChannel(2.0, 5000.0F), grid.color(1, 0, 0));
		assertEquals(RenderMode.flowChannel(2.0, 500000.0F), grid.color(1, 1, 0));
		assertTrue(brightness(grid.color(1, 1, 0)) > brightness(grid.color(1, 0, 0)), "the larger catchment is brighter");
		assertEquals(RenderMode.FLOW_OUTLET, grid.color(1, 2, 0), "the river mouth stays yellow");
		var plain = ReadyPreviewFacts.render(ready(new FakeFrame()), RenderMode.FLUVIAL_FLOW, 0, 0, 1, 4, () -> true);
		assertNotNull(plain);
		assertTrue(Float.isNaN(plain.runoffArea(1, 0)), "a frame without areas leaves them unknown");
	}

	@Test
	void everyViewGetsTheReadyGeometryButOnlyFactViewsGetColours() {
		var grid = ReadyPreviewFacts.render(ready(new FakeFrame()), RenderMode.HYPSOMETRIC, 0, 0, 1, 4, () -> true);
		assertNotNull(grid, "the 3D pane draws READY ground and water outside the fact views");
		assertFalse(grid.colours(RenderMode.HYPSOMETRIC));
		assertEquals(-5, grid.color(1, 0, -5), "a plain view keeps its own colours");
		assertNull(ReadyPreviewFacts.render(null, RenderMode.HYPSOMETRIC, 0, 0, 1, 4, () -> true), "no READY result, no grid");
		assertNull(ReadyPreviewFacts.render(ready(new FakeFrame()), RenderMode.HYPSOMETRIC, 0, 0, 1, 4, () -> false), "a superseded frame");
	}

	private static void assertNull(Object value, String message) {
		assertEquals(null, value, message);
	}

	private static int brightness(int abgr) {
		return (abgr & 0xFF) + ((abgr >>> 8) & 0xFF) + ((abgr >>> 16) & 0xFF);
	}

	private static FluvialPreviewCoordinator.ReadyFacts ready(FakeFrame frame) {
		FluvialResult result = new FluvialResult() {
			@Override
			public FluvialResultIdentity identity() {
				return new FluvialResultIdentity("manifest", "hash", 1L, "input", "settings");
			}

			@Override
			public boolean ownsAnchor(int x, int z) {
				return true;
			}

			@Override
			public FluvialOverlay overlay() {
				return null;
			}

			@Override
			public FluvialBundle bundle() {
				return java.util.List::of;
			}

			@Override
			public void release() {
			}

			@Override
			public PreviewProjection.Frame previewFacts(PreviewProjection.Identity identity, BooleanSupplier current) {
				return frame;
			}
		};
		return new FluvialPreviewCoordinator.ReadyFacts(result, IDENTITY);
	}

	// A 4 by 4 frame: a river down column 1 to the sea in the bottom rows, dry ground elsewhere, and an unowned last column.
	private static final class FakeFrame implements PreviewProjection.Frame, FlowFrame {
		private final boolean areas;

		FakeFrame() {
			this(false);
		}

		FakeFrame(boolean areas) {
			this.areas = areas;
		}

		@Override
		public boolean sample(PreviewProjection.Request request, int x, int z, PreviewProjection.Pixel pixel) {
			pixel.clear();
			return x < 3;
		}

		@Override
		public boolean flow(PreviewProjection.Request request, int x, int z, FlowPoint out) {
			out.clear();
			if (x >= 3) return false;
			out.solidY = 70;
			if (z == 3) {
				out.wet = WetKind.SEA;
				out.waterY = 63;
			} else if (x == 1) {
				out.wet = WetKind.RIVER;
				out.channelWidth = 2.0;
				out.waterY = 71;
				if (this.areas) out.runoffArea = z == 0 ? 5000.0F : 500000.0F;
			}
			return true;
		}

		@Override
		public void close() {
		}
	}
}
