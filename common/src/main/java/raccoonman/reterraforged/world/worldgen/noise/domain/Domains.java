package raccoonman.reterraforged.world.worldgen.noise.domain;

import com.mojang.serialization.Codec;

import com.mojang.serialization.MapCodec;
import raccoonman.reterraforged.platform.RegistryUtil;
import raccoonman.reterraforged.registries.RTFBuiltInRegistries;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;
import raccoonman.reterraforged.world.worldgen.noise.module.NoiseRange;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;
import raccoonman.reterraforged.world.worldgen.noise.module.TerrainNoiseBounds;

public class Domains {

	public static void bootstrap() {
		register("domain", DomainWarp.CODEC);
		register("direction", DirectionWarp.CODEC);
		register("compound", CompoundWarp.CODEC);
		register("add", AddWarp.CODEC);
		register("direct", DirectWarp.CODEC);
	}

	public static Domain domainPerlin(int seed, int scale, int octaves, float strength) {
		return domain(
			Noises.perlin(seed, scale, octaves), 
			Noises.perlin(seed + 1, scale, octaves), 
			Noises.constant(strength)
		);
	}
	
	public static Domain domainSimplex(int seed, int scale, int octaves, float strength) {
		return domain(
			Noises.simplex(seed, scale, octaves), 
			Noises.simplex(seed + 1, scale, octaves), 
			Noises.constant(strength)
		);
	}
	
	public static Domain domain(Noise x, Noise z, Noise distance) {
		return new DomainWarp(x, z, distance);
	}
	
	/** Checks the actual mapped fields as well as their source axes, without evaluating a noise node. */
	public static boolean isTerrainSelectorWarp(Domain domain) {
		return domain instanceof DomainWarp warp
			&& Noises.isTerrainSelectorWarp(warp.x(), warp.z(), warp.mappedX(), warp.mappedZ(), warp.distance());
	}

	public static NoiseRange.Box warpedBounds(Domain domain, NoiseRange.Box box, int seed) {
		if (!(domain instanceof DomainWarp warp)) return null;
		var distance = NoiseRange.bound(warp.distance(), box, seed);
		var x = box.x().plus(NoiseRange.bound(warp.mappedX(), box, seed).times(distance));
		var z = box.z().plus(NoiseRange.bound(warp.mappedZ(), box, seed).times(distance));
		return x.finite() && z.finite() ? new NoiseRange.Box(x, z) : null;
	}

	public static NoiseRange.Box terrainBounds(Domain domain, NoiseRange.Box box, int seed, boolean local) {
		if (domain instanceof DomainWarp warp) {
			var distance = TerrainNoiseBounds.of(warp.distance(), box, seed, local);
			var dx = TerrainNoiseBounds.of(warp.mappedX(), box, seed, local).times(distance);
			var dz = TerrainNoiseBounds.of(warp.mappedZ(), box, seed, local).times(distance);
			return new NoiseRange.Box(box.x().plus(dx), box.z().plus(dz));
		}
		if (domain instanceof DirectionWarp warp && TerrainNoiseBounds.of(warp.direction(), box, seed, false).finite()) {
			var delta = TerrainNoiseBounds.of(warp.strength(), box, seed, false).times(new NoiseRange(-1, 1));
			return new NoiseRange.Box(box.x().plus(delta), box.z().plus(delta));
		}
		return null;
	}
	
	public static Domain direction(Noise direction, Noise distance) {
		return new DirectionWarp(direction, distance);
	}
	
	public static Domain compound(Domain input1, Domain input2) {
		return new CompoundWarp(input1, input2);
	}
	
	public static Domain add(Domain input1, Domain input2) {
		return new AddWarp(input1, input2);
	}
	
	public static Domain direct() {
		return new DirectWarp();
	}
	
	private static void register(String name, MapCodec<? extends Domain> value) {
		RegistryUtil.register(RTFBuiltInRegistries.DOMAIN_TYPE, name, value);
	}
}
