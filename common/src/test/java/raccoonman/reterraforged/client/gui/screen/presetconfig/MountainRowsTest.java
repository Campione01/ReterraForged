package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** The two rows of the Terrain tab for mountains that differ by region: off at first, seen by the preview, kept in the file. */
class MountainRowsTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void bothRowsWriteThePresetAndAskForANewPreview() throws IOException {
		var preset = TestContexts.preset();
		var general = preset.terrain().general;
		var editor = new EditorStandIn(preset);
		var rows = EditorStandIn.rows(new TerrainGroup(editor));
		var relief = (CycleButton<?>) EditorStandIn.row(rows, RTFTranslationKeys.GUI_BUTTON_EXTENDED_RELIEF);
		var variation = (Slider) EditorStandIn.row(rows, RTFTranslationKeys.GUI_SLIDER_REGIONAL_MOUNTAIN_VARIATION);
		assertEquals(false, relief.getValue());
		assertEquals(0.0D, variation.scaleValue(variation.getValue()));

		relief.mouseScrolled(0, 0, 0, -1);
		variation.setValue(0.5D);
		variation.applyValue();
		assertEquals(List.of(Change.MAP, Change.MAP), editor.changes);
		String file = PresetFiles.text(PresetEntry.encode(preset));
		var read = PresetListPage.readFile(new StringReader(file)).getOrThrow().terrain().general;
		assertTrue(read.extendedRelief && general.extendedRelief);
		assertEquals(0.5F, read.regionalMountainVariation);

		relief.mouseScrolled(0, 0, 0, -1);
		variation.setValue(0.0D);
		variation.applyValue();
		file = PresetFiles.text(PresetEntry.encode(preset));
		assertFalse(file.contains("extendedRelief") || file.contains("regionalMountainVariation"), "a preset without them has the text it had before");
	}
}
