package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;

import net.minecraft.world.level.dimension.DimensionType;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;

/** The first unavailable block of a world and the height its terrain recipes were given. */
public final class WorldHeight {
	public static final int STEP = 16;
	public static final int MIN = STEP;
	public static final int MAX = 2032;
	public static final String AIR_SECTIONS = "airSections";
	public static final String REFERENCE = "heightReference";
	static final int TERRAIN_UNITS = 256;
	private static final int MAX_SECTIONS = (MAX - MIN) / STEP;
	private static final int CLEAR_BLOCKS = 32;
	// Highest X summit across 50 surveyed lands, expressed as a fraction of the mountain amplitude, rounded up.
	private static final double SUMMIT_SHARE = 0.903;

	// Codec.INT alone truncates fractional JSON numbers.
	static final Codec<Integer> SECTIONS = Codec.of(Codec.INT, Codec.DOUBLE.flatMap(value ->
		value >= 0 && value <= MAX_SECTIONS && value == Math.rint(value)
			? DataResult.success(value.intValue()) : DataResult.error(() -> "Invalid air section count " + value)));
	static final Codec<Integer> REFERENCE_HEIGHT = Codec.of(Codec.INT, Codec.DOUBLE.flatMap(value ->
		value >= 0 && value == Math.rint(value) && value <= Integer.MAX_VALUE
			? DataResult.success(value.intValue()) : DataResult.error(() -> "Invalid height reference " + value)))
		.validate(value -> value == 0 || value >= TERRAIN_UNITS
			? DataResult.success(value) : DataResult.error(() -> "Invalid height reference " + value));

	private WorldHeight() {}

	public static int ground(WorldSettings.Properties properties) {
		return properties.worldHeight;
	}

	public static int get(WorldSettings.Properties properties) {
		return ground(properties) + STEP * properties.airSections;
	}

	public static int span(WorldSettings.Properties properties) {
		return properties.worldDepth + get(properties);
	}

	public static int reference(WorldSettings.Properties properties) {
		return properties.heightReference == 0 ? ground(properties) : properties.heightReference;
	}

	public static float factor(WorldSettings.Properties properties) {
		return properties.heightReference == 0 ? 1.0F : (float) ground(properties) / properties.heightReference;
	}

	/** On the first drag, short presets switch to the same terrain units as the density gradient. */
	public static void set(WorldSettings.Properties properties, int height) {
		int original = reference(properties);
		if (!valid(height, properties.worldDepth) || height != original && height > largest(properties)) {
			throw new IllegalArgumentException("Invalid world height " + height);
		}
		properties.heightReference = height == original ? 0 : Math.max(TERRAIN_UNITS, original);
		properties.worldHeight = height;
		refresh(properties);
	}

	/** The height nearest to this one that {@link #set} takes; the present one while the world's depth allows none. */
	public static int nearest(WorldSettings.Properties properties, int height) {
		int original = reference(properties);
		int stop = Math.clamp(height / STEP * STEP, MIN, MAX);
		if (height != original || !valid(original, properties.worldDepth)) stop = Math.min(stop, largest(properties));
		return valid(stop, properties.worldDepth) ? stop : ground(properties);
	}

	/** Reassess a new world's settings. Decoding an existing world never calls this. */
	public static void refresh(WorldSettings.Properties properties) {
		double peak = summit(properties, properties.terrainScaler(), factor(properties));
		int ground = ground(properties);
		if (!valid(ground, properties.worldDepth)) {
			// No world can be made at this height or depth, and its preset has to stay readable.
			properties.airSections = 0;
			return;
		}
		int top = peak < ground ? ground : Math.min(MAX, ((int) Math.min(peak, MAX) + CLEAR_BLOCKS + STEP) / STEP * STEP);
		properties.airSections = Math.max(0, (top - ground) / STEP);
	}

	public static int largest(WorldSettings.Properties properties) {
		double peak = summit(properties, TERRAIN_UNITS, 1.0);
		int original = Math.max(TERRAIN_UNITS, reference(properties));
		if (peak < original) return MAX;
		double limit = (MAX - CLEAR_BLOCKS) * (double) original / peak;
		return Math.clamp((int) Math.ceil(limit / STEP) - 1, 1, MAX / STEP) * STEP;
	}

	// At the reference height. Allow the whole base to rise when budgeting space, though only relief grows.
	private static double summit(WorldSettings.Properties properties, int unit, double gain) {
		TerrainSettings terrain = properties.heightTerrain;
		if (terrain == null) return 0;
		var general = terrain.general;
		double variation = Math.clamp(general.regionalMountainVariation, 0, 1);
		// Extended relief fits the whole blended surface under the selected ground height.
		if (variation > 0 && general.extendedRelief) return 0;
		double height = terrain.mountains.verticalScale * (1 + 0.20 * variation);
		double chain = general.legacyMountainScaling ? 0.7 : 1.3 * Math.max(1, height);
		double foot = properties.seaLevel * terrain.mountains.baseScale * (1 + 0.15 * variation);
		double mountain = foot * Math.max(1, gain) + unit * SUMMIT_SHARE * chain * general.globalVerticalScale * height * gain;
		if (terrain.volcano.weight <= 0) return mountain;
		return Math.max(mountain, VolcanoPopulator.maximumFoot(terrain.volcano, properties.seaLevel, unit, gain));
	}

	private static boolean valid(int top, int depth) {
		long span = (long) top + depth;
		return top >= MIN && top <= MAX && top % STEP == 0 && depth % STEP == 0
			&& depth <= -DimensionType.MIN_Y && span >= DimensionType.MIN_HEIGHT && span <= DimensionType.Y_SIZE;
	}

	static DataResult<WorldSettings.Properties> validate(WorldSettings.Properties properties) {
		if (properties.airSections == 0 && properties.heightReference == 0) return DataResult.success(properties);
		if (properties.airSections < 0 || properties.airSections > MAX_SECTIONS
			|| !valid(ground(properties), properties.worldDepth) || !valid(get(properties), properties.worldDepth)) {
			return DataResult.error(() -> "Invalid world height with extra air");
		}
		return DataResult.success(properties);
	}
}
