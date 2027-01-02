package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Erosion;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Phacelle;
import raccoonman.reterraforged.data.worldgen.preset.settings.FilterSettings.Smoothing;

/** What wears the finished land down, by droplets or into gullies, and what smooths it. The map does not show it, but a computation reads all of it. */
final class FilterGroup extends SettingsGroup {
	private enum ErosionMode { DROPLETS, PHACELLE }

	private static final int MAX_ITERATIONS = 5;
	private static final float MAX_RADIUS = 5.0F;
	private static final float MAX_RATE = 1.0F;

	private final FilterSettings filters;
	private final FoldButton fold;
	private final CycleButton<ErosionMode> mode;
	// Only the kind that acts belongs in the preset. This group is there as long as the preset is edited and keeps the other one.
	@Nullable
	private Phacelle otherGullies;
	@Nullable
	private Smoothing unboundedSmoothing;
	private List<Slider> erosion;
	private List<Slider> smoothing;

	FilterGroup(SettingsHost editor) {
		super(editor);
		this.filters = editor.preset().filters();
		this.fold = new FoldButton(editor, RTFTranslationKeys.GUI_SECTION_FILTERS);
		this.mode = PresetWidgets.createEnumCycle(List.of(ErosionMode.values()), this.filters.erosion.isPhacelle() ? ErosionMode.PHACELLE : ErosionMode.DROPLETS,
			RTFTranslationKeys.GUI_BUTTON_EROSION_MODE, (button, value) -> this.choose(value));
		this.makeSliders();
	}

	private void choose(ErosionMode mode) {
		Erosion erosion = this.filters.erosion;
		if (mode == ErosionMode.PHACELLE) {
			this.boundSmoothing();
			erosion.phacelle = this.otherGullies != null ? this.otherGullies : new Phacelle();
			this.otherGullies = null;
		} else {
			this.otherGullies = erosion.phacelle;
			erosion.phacelle = null;
			if (this.unboundedSmoothing != null) {
				this.filters.smoothing = this.unboundedSmoothing;
				this.unboundedSmoothing = null;
			}
		}
		this.makeSliders();
		this.editor.changed(Change.COMPUTATION);
		this.editor.showRows();
	}

	// A droplet file edited by hand can go beyond the smoothing that gullies allow.
	private void boundSmoothing() {
		Smoothing current = this.filters.smoothing;
		int iterations = Math.clamp(current.iterations, 0, MAX_ITERATIONS);
		float radius = bounded(current.smoothingRadius, MAX_RADIUS);
		float rate = bounded(current.smoothingRate, MAX_RATE);
		if (iterations == current.iterations && radius == current.smoothingRadius && rate == current.smoothingRate) return;
		this.unboundedSmoothing = current;
		this.filters.smoothing = new Smoothing(iterations, radius, rate);
	}

	private static float bounded(float value, float max) {
		return Float.isNaN(value) ? 0.0F : Math.clamp(value, 0.0F, max);
	}

	private void makeSliders() {
		this.erosion = this.filters.erosion.isPhacelle() ? this.gullies(this.filters.erosion.phacelle) : this.droplets(this.filters.erosion);
		this.smoothing = this.smoothing(this.filters.smoothing);
	}

	@Override
	void show(Rows rows) {
		if (!rows.unfolded(this.fold)) return;
		rows.heading(RTFTranslationKeys.GUI_LABEL_EROSION).add(this.mode).add(this.erosion.toArray(AbstractWidget[]::new));
		rows.heading(RTFTranslationKeys.GUI_LABEL_SMOOTHING).add(this.smoothing.toArray(AbstractWidget[]::new));
	}

	private List<Slider> droplets(Erosion erosion) {
		return List.of(
			this.whole(erosion.dropletsPerChunk, 10, 250, RTFTranslationKeys.GUI_SLIDER_EROSION_DROPLETS_PER_CHUNK, Change.COMPUTATION, value -> erosion.dropletsPerChunk = value)
				.covering(erosion.dropletsPerChunk, 0),
			this.whole(erosion.dropletLifetime, 1, 32, RTFTranslationKeys.GUI_SLIDER_EROSION_DROPLET_LIFETIME, Change.COMPUTATION, value -> erosion.dropletLifetime = value)
				.covering(erosion.dropletLifetime, 0),
			this.real(erosion.dropletVolume, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_DROPLET_VOLUME, Change.COMPUTATION, value -> erosion.dropletVolume = value),
			this.real(erosion.dropletVelocity, 0.1F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_DROPLET_VELOCITY, Change.COMPUTATION, value -> erosion.dropletVelocity = value)
				.covering(erosion.dropletVelocity, 0),
			this.real(erosion.erosionRate, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_RATE, Change.COMPUTATION, value -> erosion.erosionRate = value),
			this.real(erosion.depositeRate, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_DEPOSITE_RATE, Change.COMPUTATION, value -> erosion.depositeRate = value));
	}

	private List<Slider> gullies(Phacelle erosion) {
		return List.of(
			this.real(erosion.scale, 0.01F, 4.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_SCALE, Change.COMPUTATION, value -> erosion.scale = value),
			this.real(erosion.strengthMultiplier, 0.001F, 200.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_STRENGTH_MULTIPLIER, Change.COMPUTATION, value -> erosion.strengthMultiplier = value),
			this.real(erosion.gullySharpness, 0.001F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_GULLY_SHARPNESS, Change.COMPUTATION, value -> erosion.gullySharpness = value),
			this.whole(erosion.octaves, 1, 8, RTFTranslationKeys.GUI_SLIDER_EROSION_OCTAVES, Change.COMPUTATION, value -> erosion.octaves = value),
			this.real(erosion.lacunarity, 0.01F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_LACUNARITY, Change.COMPUTATION, value -> erosion.lacunarity = value),
			this.real(erosion.gain, 0.01F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_GAIN, Change.COMPUTATION, value -> erosion.gain = value),
			this.real(erosion.phacelleScale, 0.01F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_PHACELLE_SCALE, Change.COMPUTATION, value -> erosion.phacelleScale = value),
			this.real(erosion.phacelleOffset, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_PHACELLE_OFFSET, Change.COMPUTATION, value -> erosion.phacelleOffset = value),
			this.real(erosion.phacelleNormalization, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_PHACELLE_NORMALIZATION, Change.COMPUTATION, value -> erosion.phacelleNormalization = value),
			this.real(erosion.slopeOnset, 0.1F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_SLOPE_ONSET, Change.COMPUTATION, value -> erosion.slopeOnset = value),
			this.real(erosion.slopeOnsetLength, 0.0F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_SLOPE_ONSET_LENGTH, Change.COMPUTATION, value -> erosion.slopeOnsetLength = value),
			this.real(erosion.slopeOnsetPower, 0.01F, 5.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_SLOPE_ONSET_POWER, Change.COMPUTATION, value -> erosion.slopeOnsetPower = value),
			this.real(erosion.roundingMin, 0.01F, 200.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_ROUNDING_MIN, Change.COMPUTATION, value -> erosion.roundingMin = value),
			this.real(erosion.roundingMax, 0.01F, 200.0F, RTFTranslationKeys.GUI_SLIDER_EROSION_ROUNDING_MAX, Change.COMPUTATION, value -> erosion.roundingMax = value));
	}

	private List<Slider> smoothing(Smoothing smoothing) {
		return List.of(
			this.whole(smoothing.iterations, 0, MAX_ITERATIONS, RTFTranslationKeys.GUI_SLIDER_SMOOTHING_ITERATIONS, Change.COMPUTATION, value -> this.editSmoothing(edited -> edited.iterations = value)),
			this.real(smoothing.smoothingRadius, 0.0F, MAX_RADIUS, RTFTranslationKeys.GUI_SLIDER_SMOOTHING_RADIUS, Change.COMPUTATION,
				value -> this.editSmoothing(edited -> edited.smoothingRadius = value)),
			this.real(smoothing.smoothingRate, 0.0F, MAX_RATE, RTFTranslationKeys.GUI_SLIDER_SMOOTHING_RATE, Change.COMPUTATION, value -> this.editSmoothing(edited -> edited.smoothingRate = value))
				.covering(smoothing.smoothingRate, Slider.ANY));
	}

	// Both kinds share the smoothing, but one slider must not put the bounds in place of the other values of the file.
	private void editSmoothing(Consumer<Smoothing> edit) {
		if (this.unboundedSmoothing != null) edit.accept(this.unboundedSmoothing);
		edit.accept(this.filters.smoothing);
	}
}
