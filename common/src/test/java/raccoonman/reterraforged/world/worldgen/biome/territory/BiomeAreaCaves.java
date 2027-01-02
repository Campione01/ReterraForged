package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.util.List;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;

/** The production cave rule, also usable in an offline test without the game's sampler mixin. */
public final class BiomeAreaCaves {
	private final CaveChoice caves;
	private final Holder<Biome> surface;

	public BiomeAreaCaves(HolderGetter<Biome> biomes) {
		var any = Climate.Parameter.span(-1, 1);
		var range = Climate.parameters(any, any, any, any, Climate.Parameter.span(0.2F, 0.9F), any, 0);
		this.caves = new CaveChoice(List.of(new LandBiomes.Cave(Biomes.LUSH_CAVES, List.of(range))),
			new SurfaceBiomes.Snapshot.Caves(225, 64, SurfaceBiomes.Snapshot.PER_MILLE, 750, true, 64), biomes);
		this.surface = biomes.getOrThrow(Biomes.PLAINS);
	}

	public Holder<Biome> at(int x, int y, int z, int ground) {
		var cave = this.caves.biome(42L, x, y, z, ground, Climate.target(0, 0, 0, 0, 0, 0));
		return cave == null ? this.surface : cave;
	}
}
