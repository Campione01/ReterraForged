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
	/** What a new world gets. A rule with a higher number applies in no world. */
	public static final int CURRENT = 1;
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
