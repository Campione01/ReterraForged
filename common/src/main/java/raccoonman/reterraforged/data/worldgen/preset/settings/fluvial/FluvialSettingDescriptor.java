package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.ToDoubleFunction;

public record FluvialSettingDescriptor(
	String id, String translationKey, SettingGroup group, SettingImpact impact, NumericKind kind,
	double minimum, double maximum, ToDoubleFunction<FluvialErosionSettings> getter,
	BiConsumer<FluvialErosionSettings, Double> setter
) {
	public static final List<FluvialSettingDescriptor> SETTINGS = List.of(
		setting("quality", SettingGroup.BASICS, NumericKind.CHOICE, 0, FluvialQuality.values().length - 1,
			s -> s.quality.ordinal(), (s, v) -> s.quality = FluvialQuality.values()[v.intValue()]),
		setting("maximumComputedIslands", SettingGroup.BASICS, NumericKind.INTEGER, 1, 5,
			s -> s.maximumComputedIslands, (s, v) -> s.maximumComputedIslands = v.intValue()),
		setting("erosionStrength", SettingGroup.SHAPE, NumericKind.DECIMAL, FluvialErosionSettings.STRENGTH_MIN,
			FluvialErosionSettings.STRENGTH_MAX, s -> s.erosionStrength, (s, v) -> s.erosionStrength = v),
		setting("valleyWidth", SettingGroup.SHAPE, NumericKind.DECIMAL, FluvialErosionSettings.VALLEY_WIDTH_MIN,
			FluvialErosionSettings.VALLEY_WIDTH_MAX, s -> s.valleyWidth, (s, v) -> s.valleyWidth = v),
		setting("lakeAmount", SettingGroup.LAKES, NumericKind.DECIMAL, FluvialErosionSettings.LAKE_AMOUNT_MIN,
			FluvialErosionSettings.LAKE_AMOUNT_MAX, s -> s.lakeAmount, (s, v) -> s.lakeAmount = v),
		setting("evolutionSeed", SettingGroup.BASICS, NumericKind.INTEGER, Integer.MIN_VALUE, Integer.MAX_VALUE,
			s -> s.evolutionSeed, (s, v) -> s.evolutionSeed = v.intValue())
	);
	public static final List<FluvialSettingDescriptor> NUMERIC_SETTINGS = SETTINGS.stream()
		.filter(setting -> setting.kind() != NumericKind.CHOICE).toList();

	private static FluvialSettingDescriptor setting(String id, SettingGroup group, NumericKind kind,
		double minimum, double maximum, ToDoubleFunction<FluvialErosionSettings> getter,
		BiConsumer<FluvialErosionSettings, Double> setter) {
		return new FluvialSettingDescriptor(id, "reterraforged.gui.slider.fluvial." + id, group, SettingImpact.REALISTIC_OVERRIDE,
			kind, minimum, maximum, getter, setter);
	}

	public boolean affectsSettingsFingerprint() {
		return true;
	}

	public double get(FluvialErosionSettings settings) {
		return this.getter.applyAsDouble(settings);
	}

	public double defaultValue() {
		return get(FluvialErosionSettings.makeDefault());
	}

	public void set(FluvialErosionSettings settings, double value) {
		if (!valid(value)) {
			throw new IllegalArgumentException(this.id + " is outside its supported range");
		}
		this.setter.accept(settings, this.kind == NumericKind.INTEGER ? (double) Math.round(value) : value);
	}

	public static Optional<String> validate(FluvialErosionSettings settings) {
		if (settings.quality == null) return Optional.of("quality is required");
		if (settings.runoffProfile == null) return Optional.of("runoffProfile is required");
		for (FluvialSettingDescriptor descriptor : SETTINGS) {
			if (!descriptor.valid(descriptor.get(settings))) {
				return Optional.of(descriptor.id + " is outside its supported range");
			}
		}
		return Optional.empty();
	}

	private boolean valid(double value) {
		return Double.isFinite(value) && value >= this.minimum && value <= this.maximum
			&& (this.kind != NumericKind.CHOICE || value == Math.rint(value));
	}

	public enum SettingImpact { LEGACY_ONLY, REALISTIC_INPUT, REALISTIC_OVERRIDE, REALISTIC_IGNORED }
	public enum SettingGroup { BASICS, SHAPE, LAKES }
	public enum NumericKind { INTEGER, DECIMAL, CHOICE }
}
