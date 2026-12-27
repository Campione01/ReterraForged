package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.biome.BiomeParameter;
import raccoonman.reterraforged.world.worldgen.biome.Continentalness;
import raccoonman.reterraforged.world.worldgen.biome.Erosion;
import raccoonman.reterraforged.world.worldgen.biome.Weirdness;

/**
 * How much of the land each mod can expect: what {@link LandChoice} gives it on each kind of land, times how much there is of that kind. The
 * land is that of RTF's default preset, whatever the player makes of it: 147,775 places in four worlds, 1,709 blocks apart. Climate and ground
 * do not depend on each other there.
 */
final class ExpectedShares {
	/** Parts of the land by {@link LandClimate}. */
	private static final double[] CLIMATES = {7.8, 3.4, 5.9, 9.8, 10.7, 11.3, 17.6, 18.2, 15.3};
	private static final double ALL_CLIMATES = Arrays.stream(CLIMATES).sum();
	private static final Weirdness[] SLICES = {Weirdness.VALLEY, Weirdness.LOW_SLICE_VARIANT_ASCENDING, Weirdness.MID_SLICE_VARIANT_ASCENDING,
		Weirdness.HIGH_SLICE_VARIANT_ASCENDING, Weirdness.PEAK_VARIANT};
	/** Parts of the land outside volcanoes by {@link Erosion}, and by the slices in a row, each with the one of the other sign. */
	private static final double[][] GROUNDS = {
		{0, 0, 0, 0, 0},
		{0, 2.2, 3.2, 2.4, 0.6},
		{0, 1.7, 2.5, 1.3, 0.1},
		{0, 2.1, 8.1, 2.1, 0},
		{0, 2.7, 61.6, 1.1, 0.2},
		{0, 0.6, 0.6, 0.3, 0},
		{0.8, 0, 0, 0, 0}
	};
	private static final double ALL_GROUNDS = Arrays.stream(GROUNDS).flatMapToDouble(Arrays::stream).sum();
	/** The parts of the land that volcanoes have, and ground as low as {@link LandChoice} takes for wet. */
	private static final double VOLCANOES = 0.06, LOW_GROUND = 0.056;
	private static final long INLAND = middle(Continentalness.FAR_INLAND);

	private ExpectedShares() {
	}

	/** By mod id, together 1. A mod that gets nothing is missing, and what nobody may have counts for the game. */
	static Map<String, Double> of(LandBiomes land, BiomeSettings settings, HolderGetter<Biome> biomes, int rulesVersion) {
		SurfaceBiomes.Snapshot standard = SurfaceBiomes.Snapshot.of(land, Presets.makeRTFDefault());
		LandChoice choice = new LandChoice(land, settings, standard.mountainUsagePerMille(), standard.volcanoUsagePerMille(), biomes);
		Map<String, Double> parts = new TreeMap<>();
		for (LandClimate climate : LandClimate.values()) {
			double all = CLIMATES[climate.ordinal()] / ALL_CLIMATES;
			double left = all * (1 - VOLCANOES) + choice.addVolcanicParts(climate, all * VOLCANOES, parts);
			double wet = climate.isWooded() ? left * LOW_GROUND : 0;
			choice.addParts(climate, INLAND, LandChoice.WET_EROSION, LandChoice.WET_WEIRDNESS, wet, parts);
			for (Erosion erosion : Erosion.values()) {
				for (int slice = 0; slice < SLICES.length; slice++) {
					double part = GROUNDS[erosion.ordinal()][slice] / ALL_GROUNDS;
					if (part > 0) {
						// The valley slice is the available estimate before any river has been solved.
						if (rulesVersion >= WorldRules.BIOME_SITES && SLICES[slice] == Weirdness.VALLEY) {
							LandClimate destination = climate == LandClimate.HOT_AND_DRY ? LandClimate.WARM_OPEN : LandClimate.of(climate.temperatureLevel(), 4);
							choice.addValleyParts(destination, (left - wet) * part, parts);
						} else {
							choice.addParts(climate, INLAND, middle(erosion), middle(SLICES[slice]), (left - wet) * part, parts);
						}
					}
				}
			}
		}
		return parts;
	}

	private static long middle(BiomeParameter level) {
		return Climate.quantizeCoord(level.mid());
	}
}
