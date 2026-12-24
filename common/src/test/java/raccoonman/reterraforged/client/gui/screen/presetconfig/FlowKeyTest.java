package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;

/** The flow view's key has a swatch for every colour the view paints water in, wetlands included, each under its own name. */
class FlowKeyTest {
	@Test
	void everyStillWaterColourHasItsOwnSwatch() {
		Set<Integer> swatches = PresetEditorPage.FLOW_KEYS.stream().map(PresetEditorPage.FlowKey::color).collect(Collectors.toSet());
		for (WetKind wet : List.of(WetKind.LAKE, WetKind.OXBOW, WetKind.WETLAND)) {
			assertTrue(swatches.contains(ReadyPreviewFacts.flowColor(wet, Double.NaN, 1.0e6F)), wet + " has a swatch");
		}
		assertTrue(swatches.contains(RenderMode.FLOW_OUTLET), "river mouths");
		assertEquals(PresetEditorPage.FLOW_KEYS.size(), swatches.size(), "no two entries share a colour");
	}

	@Test
	void wetlandsAreNamedApartFromLakes() {
		var labels = PresetEditorPage.FLOW_KEYS.stream().collect(Collectors.toMap(PresetEditorPage.FlowKey::label, PresetEditorPage.FlowKey::color));
		assertEquals(RenderMode.FLOW_WETLAND, labels.get(RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_WETLAND));
		assertEquals(RenderMode.FLOW_LAKE, labels.get(RTFTranslationKeys.GUI_LABEL_PREVIEW_FLOW_LAKE));
	}
}
