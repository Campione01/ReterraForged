package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings.ControlPoints;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Neither the sliders nor a file leave the editor with control points that have no shore between them, whose land has no heights. */
class ControlPointsTest {
	private static final List<String> SLIDERS = List.of(RTFTranslationKeys.GUI_SLIDER_ISLAND_COAST, RTFTranslationKeys.GUI_SLIDER_DEEP_OCEAN,
		RTFTranslationKeys.GUI_SLIDER_SHALLOW_OCEAN, RTFTranslationKeys.GUI_SLIDER_BEACH, RTFTranslationKeys.GUI_SLIDER_COAST, RTFTranslationKeys.GUI_SLIDER_INLAND);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theSlidersKeepAShoreWhereverTheyAreDragged() {
		Preset preset = TestContexts.preset();
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		ControlPoints points = preset.world().controlPoints;
		for (double end : new double[] { 0.0D, 1.0D }) {
			for (int round = 0; round < SLIDERS.size(); round++) SLIDERS.forEach(name -> drag(rows, name, end));
			assertShore(points);
			assertEquals(end, end == 0.0D ? points.deepOcean : points.inland, "the ends stay in reach");
		}
		var random = new Random(41L);
		for (int i = 0; i < 2_000; i++) {
			drag(rows, SLIDERS.get(random.nextInt(SLIDERS.size())), random.nextDouble());
			assertShore(points);
		}
	}

	@Test
	void islandCoastDoesNotHoldDeepOceanBack() {
		Preset preset = TestContexts.preset();
		ControlPoints points = preset.world().controlPoints;
		points.islandCoast = 0.2F;
		points.deepOcean = 0.3F;
		var rows = EditorStandIn.rows(new WorldGroup(new EditorStandIn(preset)));
		drag(rows, RTFTranslationKeys.GUI_SLIDER_DEEP_OCEAN, 0.1D);
		assertEquals(0.1F, points.deepOcean);
		assertEquals(0.2F, points.islandCoast, "the file keeps its value");
	}

	@Test
	void aFileWithoutAShoreGetsTheLeastOneAndHasLand() throws IOException {
		for (float all : new float[] { 0.0F, 0.4F, 1.0F }) {
			for (ContinentType continent : List.of(ContinentType.MULTI, ContinentType.SINGLE, ContinentType.MULTI_IMPROVED)) {
				Preset preset = TestContexts.preset();
				preset.world().continent.continentType = continent;
				preset.world().controlPoints = new ControlPoints(all, all, all, all, all, all, all);
				Preset read = PresetListPage.readFile(new StringReader(PresetFiles.text(PresetEntry.encode(preset)))).getOrThrow();
				assertShore(read.world().controlPoints);
				assertEquals(0, landWithoutHeight(read), continent + " with every point at " + all);
			}
		}
	}

	@Test
	void pointsWithAShoreStayAsTheyAre() {
		for (PresetEntry shipped : PresetEntry.builtins(null)) {
			var points = shipped.getPreset().copy();
			points.world().controlPoints.keepShore();
			assertFalse(shipped.differsFromSaved(points), shipped.getName().getString());
		}
	}

	private static int landWithoutHeight(Preset preset) {
		int[] without = { 0 };
		var context = PreviewTerrain.makeContext(preset, TestContexts.noise(preset), 14, 1, Runnable::run, null);
		context.generator.generateZoomed(0, 0, 200.0F, false).join().iterate((cell, x, z) -> {
			if (!Float.isFinite(cell.height)) without[0]++;
		});
		return without[0];
	}

	private static void assertShore(ControlPoints points) {
		String all = points.deepOcean + " " + points.shallowOcean + " " + points.beach + " " + points.coast + " " + points.inland;
		assertTrue(points.coast > points.shallowOcean, all);
		assertTrue(points.deepOcean <= points.shallowOcean && points.shallowOcean <= points.beach && points.beach <= points.coast && points.coast <= points.inland, all);
	}

	private static void drag(List<AbstractWidget> rows, String name, double value) {
		Slider slider = (Slider) EditorStandIn.row(rows, name);
		slider.setValue(value);
		slider.applyValue();
	}
}
