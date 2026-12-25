package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.SurfaceSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Erosion;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Smoothing;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class FilterSettingsPageControlsTest {
	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void filterPageBuildsFourteenPhacelleAndThreeSeparateSmoothingControls() {
		Erosion erosion = new Erosion();
		Smoothing smoothing = new Smoothing(2, 1.8F, 0.75F);
		List<Slider> erosionControls = FilterSettingsPage.createErosionControls(erosion);
		List<Slider> smoothingControls = FilterSettingsPage.createSmoothingControls(smoothing);

		assertEquals(14, erosionControls.size());
		assertEquals(3, smoothingControls.size());
		List<Double> erosionMins = List.of(0.01D, 0.001D, 0.001D, 1.0D, 0.01D, 0.01D, 0.01D, 0.0D, 0.0D, 0.1D, 0.0D, 0.01D, 0.01D, 0.01D);
		List<Double> erosionMaxs = List.of(4.0D, 200.0D, 1.0D, 8.0D, 5.0D, 1.0D, 5.0D, 1.0D, 1.0D, 5.0D, 5.0D, 5.0D, 200.0D, 200.0D);
		for (int i = 0; i < erosionControls.size(); i++) {
			assertEquals((double) erosionMins.get(i).floatValue(), erosionControls.get(i).getMin(), "minimum for erosion control " + i);
			assertEquals((double) erosionMaxs.get(i).floatValue(), erosionControls.get(i).getMax(), "maximum for erosion control " + i);
		}
		assertEquals(0.0D, smoothingControls.get(0).getMin());
		assertEquals(5.0D, smoothingControls.get(0).getMax());
		assertEquals(0.0D, smoothingControls.get(1).getMin());
		assertEquals(5.0D, smoothingControls.get(1).getMax());
		assertEquals(0.0D, smoothingControls.get(2).getMin());
		assertEquals(1.0D, smoothingControls.get(2).getMax());

		List<Double> expectedErosionValues = List.of(0.233D, 81.0D, 0.2D, 8.0D, 0.636D, 0.254D, 1.918D, 0.5D, 0.0D, 0.529D, 1.559D, 0.760D, 100.0D, 50.0D);
		for (int i = 0; i < erosionControls.size(); i++) {
			assertEquals(expectedErosionValues.get(i), erosionControls.get(i).getLerpedValue(), 0.0001D, "default erosion value for control " + i);
		}
		assertEquals(2.0D, smoothingControls.get(0).getLerpedValue(), 0.0001D);
		assertEquals(1.8D, smoothingControls.get(1).getLerpedValue(), 0.0001D);
		assertEquals(0.75D, smoothingControls.get(2).getLerpedValue(), 0.0001D);

		erosionControls.get(6).setValue(1.0D);
		erosionControls.get(6).applyValue();
		smoothingControls.get(2).setValue(0.0D);
		smoothingControls.get(2).applyValue();
		assertEquals(5.0F, erosion.phacelleScale);
		assertEquals(0.0F, smoothing.smoothingRate);
		assertEquals(1.918F, new Erosion().phacelleScale, "editing Phacelle does not alter other presets");
		assertEquals(0.75F, new FilterSettings.Smoothing(2, 1.8F, 0.75F).smoothingRate);
	}

	@Test
	void everyFilterControlWritesItsOwnSetting() {
		Erosion erosion = new Erosion();
		Smoothing smoothing = new Smoothing(2, 1.8F, 0.75F);
		List<Slider> erosionControls = FilterSettingsPage.createErosionControls(erosion);
		List<Slider> smoothingControls = FilterSettingsPage.createSmoothingControls(smoothing);
		for (Slider control : erosionControls) {
			control.setValue(0.0D);
			control.applyValue();
		}
		for (Slider control : smoothingControls) {
			control.setValue(0.0D);
			control.applyValue();
		}
		assertEquals(0.01F, erosion.scale);
		assertEquals(0.001F, erosion.strengthMultiplier);
		assertEquals(0.001F, erosion.gullySharpness);
		assertEquals(1, erosion.octaves);
		assertEquals(0.01F, erosion.lacunarity);
		assertEquals(0.01F, erosion.gain);
		assertEquals(0.01F, erosion.phacelleScale);
		assertEquals(0.0F, erosion.phacelleOffset);
		assertEquals(0.0F, erosion.phacelleNormalization);
		assertEquals(0.1F, erosion.slopeOnset);
		assertEquals(0.0F, erosion.slopeOnsetLength);
		assertEquals(0.01F, erosion.slopeOnsetPower);
		assertEquals(0.01F, erosion.roundingMin);
		assertEquals(0.01F, erosion.roundingMax);
		assertEquals(0, smoothing.iterations);
		assertEquals(0.0F, smoothing.smoothingRadius);
		assertEquals(0.0F, smoothing.smoothingRate);
	}

	@Test
	void surfaceDecoratorActivationChangesOnlyTheEightMaterialControls() {
		List<Slider> material = List.of(
			PresetWidgets.createIntSlider(30, 0, 256, "test", (slider, value) -> value),
			PresetWidgets.createIntSlider(140, -1024, 1024, "test", (slider, value) -> value),
			PresetWidgets.createIntSlider(40, 0, 256, "test", (slider, value) -> value),
			PresetWidgets.createIntSlider(95, -1024, 1024, "test", (slider, value) -> value),
			PresetWidgets.createFloatSlider(0.65F, 0, 3, "test", (slider, value) -> value),
			PresetWidgets.createFloatSlider(0.475F, 0, 3, "test", (slider, value) -> value),
			PresetWidgets.createFloatSlider(0.4F, 0, 3, "test", (slider, value) -> value),
			PresetWidgets.createFloatSlider(0.55F, 0, 1, "test", (slider, value) -> value)
		);
		Slider phacelle = FilterSettingsPage.createErosionControls(new Erosion()).get(6);

		assertEquals(1.0D, material.get(7).getMax());
		SurfaceSettingsPage.setMaterialControlsActive(false, material.get(0), material.get(1), material.get(2), material.get(3),
			material.get(4), material.get(5), material.get(6), material.get(7));
		assertTrue(material.stream().noneMatch(widget -> widget.active), "all Rock, Dirt and Scree material thresholds are disabled");
		assertTrue(phacelle.active, "the decorator toggle does not disable Phacelle controls");

		SurfaceSettingsPage.setMaterialControlsActive(true, material.get(0), material.get(1), material.get(2), material.get(3),
			material.get(4), material.get(5), material.get(6), material.get(7));
		assertTrue(material.stream().allMatch(widget -> widget.active), "all material thresholds return when enabled");
		assertFalse(material.isEmpty());
	}
}
