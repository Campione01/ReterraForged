package raccoonman.reterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;

/**
 * The numbers {@link Preset#rulesVersion()} can have: by which rules the land of a world is made. The number stands in the world's own
 * preset. The preset editor writes {@link #CURRENT}, because it only makes worlds that do not exist yet; whatever reads or passes on
 * the preset of an existing world leaves the number alone, since other rules would show as a step between old and new chunks.
 *
 * <p>Each rule has a name here with the first number that has it, and asks {@code preset.rulesVersion() >= WorldRules.NAME}. Once a
 * version is published, its numbers stay.
 */
public final class WorldRules {
	/** The number's key at the top level of a preset. It is never written for {@link #ORIGINAL}. */
	public static final String KEY = "rulesVersion";
	/** A preset without the number. */
	public static final int ORIGINAL = 0;
	/** The settings of the Surface and the Miscellaneous page that shape the ground apply. */
	public static final int SURFACE_SETTINGS = 1;
	/** The scales of the Terrain page apply. */
	public static final int TERRAIN_SCALES = 1;
	/** {@link Preset#biomes()} applies. */
	public static final int BIOME_MANAGEMENT = 2;
	/** Base and vertical scale of the landforms act in their mixtures too. */
	public static final int MIXTURE_SCALES = 2;
	/** The rock lies in beds at heights of the world instead of in layers that hang from the ground. */
	public static final int ROCK_BEDS = 2;
	/** Every volcano region has one volcano, in its middle. */
	public static final int CENTRED_VOLCANOES = 2;
	/** Structures take their height from the ground, and lava keeps below the sea floor. */
	public static final int STRUCTURE_PLACES = 2;
	/** The sea floor stays above the floor of the world, whatever depth of the sea the preset has. */
	public static final int OCEAN_DEPTH = 2;
	/** Ocean climate follows the water line and separates the deep and shallow ranges. */
	public static final int COAST_BY_WATER_LINE = 2;
	/** The heights that ores and cave plants are drawn from follow the height of the world. */
	public static final int FEATURE_HEIGHTS = 2;
	/** New chunks keep the currents of their rivers. In an older world a river would flow in its new chunks alone. */
	public static final int RIVER_CURRENTS = 2;
	/** Islands have coves and headlands. */
	public static final int ISLAND_OUTLINE = 2;
	/** Scree is a mixture of stones and earth instead of gravel alone. */
	public static final int SCREE_MATERIALS = 2;
	/** A wetland chance of 0 means none. Older worlds keep the one river in ten that has one all the same. */
	public static final int NO_WETLANDS = 2;
	/** Where RTF manages the biomes, those of the caves lie in squares and layers of their own and keep away from the ground above. */
	public static final int CAVE_BIOMES = 2;
	/** River banks, valley floors and wet hollows can sustain biomes absent from the surrounding land. */
	public static final int BIOME_SITES = 3;
	/** Climate borders follow the ground so that wetter biomes can reach farther into low terrain. */
	public static final int BIOME_GROUND_BORDERS = 3;
	/** Turf and loose earth lie between the outcrops on steep slopes. */
	public static final int SLOPE_COVER = 3;
	/** Larger land can have realistic rivers. Earlier worlds keep the rivers at their former discovery limit. */
	public static final int LARGE_LANDMASSES = 4;
	/** The world can have a mountain scale reference and space above its highest terrain. */
	public static final int EXTRA_AIR = 5;
	/** River banks, their biome strips, exposed riffles and the ice between falls. */
	public static final int RIVER_FACE_COVER = 6;
	/** World height specifies only the first unavailable Y. */
	public static final int PLAIN_HEIGHT = 6;
	/** Level ice gives way gradually where a brook widens into a river. */
	public static final int RIVER_ICE_EDGE = 7;
	/** Pockets of soil extend below the turf on steep river banks. */
	public static final int BANK_SOIL_DEPTH = 7;
	/** The gravel at the head of a bar in mid-channel reaches into its sand as a tongue. */
	public static final int BAR_FRONT = 7;
	/** The turf behind a beach breaks up where the biomes are not managed. */
	public static final int BEACH_TURF = 8;
	/** A point and its tile share the beach transition and keep stony shore at the foot of a cliff. */
	public static final int COASTAL_COLUMNS = 9;
	/** Noise with extreme settings keeps its lattice up to the border of the world. */
	public static final int WIDE_LATTICES = 9;
	/** The biomes of the caves lie in uneven cells and beds, and the upper ones reach farther down in a deep world. */
	public static final int CAVE_BORDERS = 9;
	/** {@link TerrainSettings#stratovolcano} applies. */
	public static final int STRATOVOLCANOES = 9;
	/** Terrain that is stretched gets finer folds of its own. */
	public static final int SUB_OCTAVE_DETAIL = 9;
	/** A village tries another house where one would stand in the air. */
	public static final int FIT_VILLAGE_SLOPE = 9;
	/** {@link RiverSettings#waterfalls} applies. */
	public static final int WATERFALLS = 9;
	/** {@link Preset#glaciers()} applies. */
	public static final int GLACIERS = 9;
	/** The current of a river carries swimmers and mobs along. */
	public static final int FLOW_PUSHES_SWIMMERS = 9;
	/** A few single flecks show the current instead of pairs of them. */
	public static final int QUIET_FLOW_PARTICLES = 9;
	/** A bank profile uses the supplied centre column and the tile's whole-block shoulder lift. */
	public static final int BANK_PROFILES = 9;
	/** Young rock and cinders cover the floor around a live lava lake. */
	public static final int CRATER_FLOOR = 10;
	/** What a new world gets. A rule with a higher number applies in no world. */
	public static final int CURRENT = CRATER_FLOOR;
	/** Refuses the world of a later version in words the log can show: the game itself only says that a data pack failed to load. */
	static final Codec<Integer> CODEC = Codec.INT.validate(number -> {
		if (number > CURRENT) {
			return DataResult.error(() -> "This world was made by a newer version of ReTerraForged (rule version " + number + "; this version supports up to " + CURRENT + ")");
		}
		return number < ORIGINAL ? DataResult.error(() -> "There are no world rules " + number) : DataResult.success(number);
	});

	private WorldRules() {
	}
}
