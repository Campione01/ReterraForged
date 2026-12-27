package raccoonman.reterraforged.world.worldgen.biome.territory;

import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;

/** The nine climates that a biome can be at home in: four belts, each open or wooded, and the deserts. */
public enum LandClimate {
	SNOW_OPEN(BiomeClimate.SNOW),
	SNOW_WOODED(BiomeClimate.SNOW),
	COLD_OPEN(BiomeClimate.COLD),
	COLD_WOODED(BiomeClimate.COLD),
	TEMPERATE_OPEN(BiomeClimate.TEMPERATE),
	TEMPERATE_WOODED(BiomeClimate.TEMPERATE),
	WARM_OPEN(BiomeClimate.WARM),
	WARM_WOODED(BiomeClimate.WARM),
	HOT_AND_DRY(BiomeClimate.HOT_AND_DRY);

	private static final LandClimate[] ALL = values();
	/** By temperature level: the first humidity level that is wooded. The hottest level has one climate for all of them. */
	private static final int[] WOODED_FROM = {2, 2, 2, 3};

	private final BiomeClimate belt;

	LandClimate(BiomeClimate belt) {
		this.belt = belt;
	}

	/** The belt it lies in, which a player can switch off for a mod. */
	public BiomeClimate belt() {
		return this.belt;
	}

	boolean isWooded() {
		return (this.ordinal() & 1) != 0;
	}

	/** 0 to 4, the ordinal of {@code Temperature}. */
	int temperatureLevel() {
		return this.ordinal() / 2;
	}

	/**
	 * The climate of a place.
	 *
	 * @param temperatureLevel 0 to 4, the ordinal of {@code Temperature}
	 * @param humidityLevel 0 to 4, the ordinal of {@code Humidity}
	 */
	public static LandClimate of(int temperatureLevel, int humidityLevel) {
		if (temperatureLevel == WOODED_FROM.length) {
			return HOT_AND_DRY;
		}
		return ALL[2 * temperatureLevel + (humidityLevel >= WOODED_FROM[temperatureLevel] ? 1 : 0)];
	}
}
