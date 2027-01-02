package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

import it.unimi.dsi.fastutil.floats.FloatConsumer;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.util.Mth;
import net.minecraft.world.level.dimension.DimensionType;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.SeabedMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.ShoreProfileMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.noise.function.DistanceFunction;

/** The continents, the points of the way from the sea to the land, and the measures of the world. */
final class WorldGroup extends SettingsGroup {
	private static final int HEIGHT_STEP = WorldHeight.STEP;
	// The deepest floor WorldHeight.valid takes, in blocks below zero.
	static final int GREATEST_DEPTH = -DimensionType.MIN_Y;
	// In blocks: the continents halve the scale in whole numbers.
	private static final int LEAST_CONTINENT = 2;

	private final WorldSettings.Properties properties;

	private final CycleButton<ContinentType> continentType;
	private final CycleButton<DistanceFunction> continentShape;
	private final Slider continentScale;
	private final Slider continentJitter;
	private final Slider continentSkipping;
	private final Slider continentSizeVariance;
	private final Slider continentNoiseOctaves;
	private final Slider continentNoiseGain;
	private final Slider continentNoiseLacunarity;

	private final Slider islandInland;
	private final Slider islandCoast;
	private final Slider deepOcean;
	private final Slider shallowOcean;
	private final Slider beach;
	private final Slider coast;
	private final Slider inland;

	private final CycleButton<SpawnType> spawnType;
	private final Slider worldHeight;
	private final Slider worldDepth;
	private final Slider seaLevel;
	private final Slider oceanDepth;
	private final CycleButton<SeabedMode> seabedMode;
	private final CycleButton<ShoreProfileMode> shoreProfile;
	private final Slider shoreDepth;
	private final CycleButton<Boolean> fitVillageSlope;

	WorldGroup(SettingsHost editor) {
		super(editor);
		WorldSettings world = editor.preset().world();
		WorldSettings.Continent continent = world.continent;
		this.continentType = PresetWidgets.createEnumCycle(List.of(ContinentType.MULTI, ContinentType.SINGLE, ContinentType.MULTI_IMPROVED), continent.continentType,
			RTFTranslationKeys.GUI_BUTTON_CONTINENT_TYPE, (button, value) -> {
				continent.continentType = value;
				this.useFor(value);
				editor.changed(Change.MAP);
			});
		this.continentShape = this.choice(Arrays.asList(DistanceFunction.values()), continent.continentShape, RTFTranslationKeys.GUI_BUTTON_CONTINENT_SHAPE, Change.MAP,
			value -> continent.continentShape = value);
		this.continentScale = this.whole(continent.continentScale, 100, 10000, RTFTranslationKeys.GUI_SLIDER_CONTINENT_SCALE, Change.MAP, value -> continent.continentScale = value)
			.covering(continent.continentScale, LEAST_CONTINENT);
		this.continentJitter = this.real(continent.continentJitter, 0.5F, 1.0F, RTFTranslationKeys.GUI_SLIDER_CONTINENT_JITTER, Change.MAP,
			value -> continent.continentJitter = value).covering(continent.continentJitter, 0.0D);
		this.continentSkipping = this.real(continent.continentSkipping, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_CONTINENT_SKIPPING, Change.MAP,
			value -> continent.continentSkipping = value);
		this.continentSizeVariance = this.real(continent.continentSizeVariance, 0.0F, 0.75F, RTFTranslationKeys.GUI_SLIDER_CONTINENT_SIZE_VARIANCE, Change.MAP,
			value -> continent.continentSizeVariance = value);
		this.continentNoiseOctaves = this.whole(continent.continentNoiseOctaves, 1, 6, RTFTranslationKeys.GUI_SLIDER_CONTINENT_NOISE_OCTAVES, Change.MAP,
			value -> continent.continentNoiseOctaves = value).covering(continent.continentNoiseOctaves, 0.0D);
		this.continentNoiseGain = this.real(continent.continentNoiseGain, 0.0F, 0.5F, RTFTranslationKeys.GUI_SLIDER_CONTINENT_NOISE_GAIN, Change.MAP,
			value -> continent.continentNoiseGain = value);
		this.continentNoiseLacunarity = this.real(continent.continentNoiseLacunarity, 1.0F, 10.0F, RTFTranslationKeys.GUI_SLIDER_CONTINENT_NOISE_LACUNARITY, Change.MAP,
			value -> continent.continentNoiseLacunarity = value).covering(continent.continentNoiseLacunarity, 0.0D);
		this.useFor(continent.continentType);

		WorldSettings.ControlPoints points = world.controlPoints;
		this.islandInland = this.point(points.islandInland, RTFTranslationKeys.GUI_SLIDER_ISLAND_INLAND, value -> Math.min(value, this.islandCoast().getValue()),
			value -> points.islandInland = value);
		this.islandCoast = this.point(points.islandCoast, RTFTranslationKeys.GUI_SLIDER_ISLAND_COAST, value -> Math.min(value, this.deepOcean().getValue()),
			value -> points.islandCoast = value);
		this.deepOcean = this.point(points.deepOcean, RTFTranslationKeys.GUI_SLIDER_DEEP_OCEAN, value -> Math.min(value, this.shallowOcean().getValue()),
			value -> points.deepOcean = value);
		this.shallowOcean = this.point(points.shallowOcean, RTFTranslationKeys.GUI_SLIDER_SHALLOW_OCEAN, value -> Mth.clamp(value, this.deepOcean().getValue(),
			Math.min(this.beach().getValue(), this.coast().getValue() - WorldSettings.ControlPoints.LEAST_SHORE)), value -> points.shallowOcean = value);
		this.beach = this.point(points.beach, RTFTranslationKeys.GUI_SLIDER_BEACH, value -> Mth.clamp(value, this.shallowOcean().getValue(), this.coast().getValue()),
			value -> points.beach = value);
		this.coast = this.point(points.coast, RTFTranslationKeys.GUI_SLIDER_COAST, value -> Mth.clamp(value,
			Math.max(this.beach().getValue(), this.shallowOcean().getValue() + WorldSettings.ControlPoints.LEAST_SHORE), this.inland().getValue()), value -> points.coast = value);
		this.inland = this.point(points.inland, RTFTranslationKeys.GUI_SLIDER_INLAND, value -> Math.max(value, this.coast().getValue()), value -> points.inland = value);

		WorldSettings.Properties properties = this.properties = world.properties;
		this.spawnType = this.choice(Arrays.asList(SpawnType.values()), properties.spawnType, RTFTranslationKeys.GUI_BUTTON_SPAWN_TYPE, Change.MAP,
			value -> properties.spawnType = value);
		this.worldHeight = PresetWidgets.createIntSlider(properties.worldHeight, WorldHeight.MIN, WorldHeight.MAX, RTFTranslationKeys.GUI_SLIDER_WORLD_HEIGHT, (slider, value) -> {
			int height = stepped(slider, value);
			if (height != properties.worldHeight && WorldHeight.valid(height, properties.worldDepth)) {
				properties.worldHeight = height;
				editor.changed(Change.MAP);
			}
			return slider.getSliderValue(properties.worldHeight);
		}).stepsOf(HEIGHT_STEP);
		this.worldDepth = PresetWidgets.createIntSlider(properties.worldDepth, 0, 1024, RTFTranslationKeys.GUI_SLIDER_WORLD_DEPTH, (slider, value) -> {
			// The slider can reach above zero, and the top may have come down since.
			int depth = Math.max(stepped(slider, value), WorldHeight.MIN - properties.worldHeight);
			boolean other = properties.worldDepth != depth;
			properties.worldDepth = depth;
			this.showOceanDepth();
			if (other) editor.changed(Change.MAP);
			return slider.getSliderValue(depth);
		}).covering(properties.worldDepth, WorldHeight.MIN - properties.worldHeight, GREATEST_DEPTH).stepsOf(HEIGHT_STEP);
		this.seaLevel = this.whole(properties.seaLevel, 0, 255, RTFTranslationKeys.GUI_SLIDER_SEA_LEVEL, Change.MAP, value -> {
			properties.seaLevel = value;
			this.showOceanDepth();
		}).covering(properties.seaLevel, -properties.worldDepth);
		// Not to the depth of a file: the world has no room for more, see showOceanDepth.
		this.oceanDepth = PresetWidgets.createIntSlider(properties.oceanDepth, 0, properties.maximumOceanDepth(), RTFTranslationKeys.GUI_SLIDER_OCEAN_DEPTH, (slider, value) -> {
			properties.oceanDepth = (int) slider.scaleValue(value);
			editor.changed(Change.MAP);
			return value;
		});
		this.seabedMode = this.choice(Arrays.asList(SeabedMode.values()), properties.seabedMode, RTFTranslationKeys.GUI_BUTTON_SEABED_MODE, Change.MAP,
			value -> properties.seabedMode = value);
		this.shoreProfile = this.choice(Arrays.asList(ShoreProfileMode.values()), properties.shoreProfile, RTFTranslationKeys.GUI_BUTTON_SHORE_PROFILE, Change.MAP, value -> {
			properties.shoreProfile = value;
			editor.showRows();
		});
		this.shoreDepth = this.whole(properties.shoreDepth, 0, 32, RTFTranslationKeys.GUI_SLIDER_SHORE_DEPTH, Change.MAP, value -> properties.shoreDepth = value);
		var structures = editor.preset().structures();
		this.fitVillageSlope = this.toggle(structures.fitVillageSlope, RTFTranslationKeys.GUI_STRUCTURES_FIT_VILLAGE_SLOPE, Change.WORLD, value -> structures.fitVillageSlope = value);
	}

	@Override
	void show(Rows rows) {
		rows.heading(RTFTranslationKeys.GUI_LABEL_CONTINENT)
			.add(this.continentType, this.continentShape, this.continentScale, this.continentJitter, this.continentSkipping, this.continentSizeVariance,
				this.continentNoiseOctaves, this.continentNoiseGain, this.continentNoiseLacunarity);
		rows.heading(RTFTranslationKeys.GUI_LABEL_CONTROL_POINTS)
			.addNamed(this.islandInland, RTFTranslationKeys.GUI_SLIDER_ISLAND_INLAND)
			.addNamed(this.islandCoast, RTFTranslationKeys.GUI_SLIDER_ISLAND_COAST)
			.add(this.deepOcean, this.shallowOcean, this.beach, this.coast, this.inland);
		rows.heading(RTFTranslationKeys.GUI_LABEL_PROPERTIES)
			.add(this.spawnType, this.worldHeight, this.worldDepth, this.seaLevel, this.oceanDepth, this.seabedMode, this.shoreProfile);
		if (this.properties.shoreProfile == ShoreProfileMode.LEGACY_DEPTH) rows.add(this.shoreDepth);
		rows.add(this.fitVillageSlope);
	}

	@Override
	void spawnSelected() {
		this.spawnType.setValue(SpawnType.USER_SELECTED);
	}

	private void useFor(ContinentType type) {
		this.continentShape.active = type == ContinentType.MULTI || type == ContinentType.SINGLE;
		boolean improved = type == ContinentType.MULTI_IMPROVED;
		for (Slider slider : List.of(this.continentSkipping, this.continentSizeVariance, this.continentNoiseOctaves, this.continentNoiseGain, this.continentNoiseLacunarity)) {
			slider.active = improved;
		}
	}

	/** A point that stays between its neighbours, which {@code within} asks for when it is moved. */
	private Slider point(float now, String name, DoubleUnaryOperator within, FloatConsumer write) {
		return PresetWidgets.createFloatSlider(now, 0.0F, 1.0F, name, (slider, value) -> {
			value = within.applyAsDouble(value);
			write.accept((float) slider.scaleValue(value));
			this.editor.changed(Change.MAP);
			return value;
		});
	}

	// The points hold one another, so the ones made first ask for the ones made later.
	private Slider islandCoast() {
		return this.islandCoast;
	}

	private Slider deepOcean() {
		return this.deepOcean;
	}

	private Slider shallowOcean() {
		return this.shallowOcean;
	}

	private Slider beach() {
		return this.beach;
	}

	private Slider coast() {
		return this.coast;
	}

	private Slider inland() {
		return this.inland;
	}

	/** The preset keeps a depth the world has no room for, so that it is there again when the world gets deeper. */
	private void showOceanDepth() {
		this.oceanDepth.setMax(this.properties.maximumOceanDepth(), this.properties.oceanDepth);
	}

	private static int stepped(Slider slider, double value) {
		return (int) slider.scaleValue(value) / HEIGHT_STEP * HEIGHT_STEP;
	}
}
