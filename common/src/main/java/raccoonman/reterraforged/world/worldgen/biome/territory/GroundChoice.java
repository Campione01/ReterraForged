package raccoonman.reterraforged.world.worldgen.biome.territory;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;

/** Selects from the existing pools. The point passed to caves and to the source is always the original one. */
final class GroundChoice {
	private GroundChoice() {}

	static LandClimate valley(int temperature, int humidity) {
		return temperature == LandClimate.HOT_AND_DRY.temperatureLevel() ? LandClimate.WARM_OPEN
			: LandClimate.of(temperature, 4);
	}

	@Nullable
	static Holder<Biome> choose(LandChoice choice, LandChoice.Site base, Climate.TargetPoint point, float territory,
			float area, float formation, float warmth, @Nullable BiomeGround ground) {
		if (ground != null && !base.mountains() && formation == Formation.NONE && point.continentalness() > BiomeHomes.LAND) {
			int temperature = BiomeHomes.temperatureLevel(point.temperature());
			int humidity = BiomeHomes.humidityLevel(point.humidity());
			if (ground.site() != Site.NONE) {
				boolean hollow = ground.site() == Site.WET_HOLLOW;
				LandClimate floor = valley(temperature, humidity);
				if (hollow || floor != LandClimate.of(temperature, humidity)) {
					Holder<Biome> companion = choice.companion(floor, territory, warmth, point.continentalness(), hollow ? temperature : -1);
					if (companion != null) return companion;
				}
			} else if (ground.neighbour() != null && temperature != 0) {
				var other = ground.neighbour();
				var climate = other.climate();
				int belt = BiomeHomes.temperatureLevel(climate.temperature());
				int rain = BiomeHomes.humidityLevel(climate.humidity());
				LandChoice.Site across = choice.site(belt, rain, climate.continentalness(), climate.erosion(), climate.weirdness());
				if (belt != 0 && climate.continentalness() > BiomeHomes.LAND && across.land() && !across.mountains()) {
					return choice.biome(across, other.territory(), other.area(), Formation.NONE, other.warmth());
				}
			}
		}
		return choice.biome(base, territory, area, formation, warmth);
	}
}
