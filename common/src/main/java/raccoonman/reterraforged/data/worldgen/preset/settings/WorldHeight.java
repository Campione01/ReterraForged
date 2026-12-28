package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;

import net.minecraft.world.level.dimension.DimensionType;

/** The first unavailable block of a world and the height its terrain recipes were given. */
public final class WorldHeight {
	public static final int STEP = 16;
	public static final int MIN = STEP;
	public static final int MAX = 2032;
	public static final String AIR_SECTIONS = "airSections";
	public static final String REFERENCE = "heightReference";
	static final int TERRAIN_UNITS = 256;
	private static final int MAX_SECTIONS = (MAX - MIN) / STEP;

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

	public static boolean valid(int top, int depth) {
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
