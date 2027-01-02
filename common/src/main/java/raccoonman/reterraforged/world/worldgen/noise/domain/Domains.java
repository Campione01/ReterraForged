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
	/** Maximum displacement of either coordinate, including the intermediate step of a compound warp. */
	public static float displacement(Domain domain) {
		return switch (domain) {
			case DirectWarp d -> 0.0F;
			case DomainWarp d -> Math.max(extent(d.mappedX()), extent(d.mappedZ())) * extent(d.distance());
			case DirectionWarp d -> extent(d.strength());
			case AddWarp d -> displacement(d.input1()) + displacement(d.input2());
			case CompoundWarp d -> displacement(d.input1()) + displacement(d.input2());
			default -> Float.POSITIVE_INFINITY;
		};
	}

	private static float extent(Noise noise) {
		return Math.max(Math.abs(noise.minValue()), Math.abs(noise.maxValue()));
	}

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

	/** The ends of getX over a box. UNKNOWN unless the domain moves by two mapped fields. */
	public static long warpedX(Domain domain, long boxX, long boxZ, int seed) {
		return domain instanceof DomainWarp warp ? warped(boxX, warp.mappedX(), warp.distance(), boxX, boxZ, seed) : NoiseRange.UNKNOWN;
	}

	/** The ends of getZ over a box. UNKNOWN unless the domain moves by two mapped fields. */
	public static long warpedZ(Domain domain, long boxX, long boxZ, int seed) {
		return domain instanceof DomainWarp warp ? warped(boxZ, warp.mappedZ(), warp.distance(), boxX, boxZ, seed) : NoiseRange.UNKNOWN;
	}

	private static long warped(long axis, Noise offset, Noise distance, long boxX, long boxZ, int seed) {
		long reach = NoiseRange.bound(distance, boxX, boxZ, seed);
		return NoiseRange.plus(axis, NoiseRange.product(NoiseRange.bound(offset, boxX, boxZ, seed), reach));
	}

	/** The terrain bounds of a noise that is sampled where the domain moves the box. UNKNOWN for an unsupported domain. */
	public static long terrainBounds(Noise noise, Domain domain, long boxX, long boxZ, int seed, boolean local) {
		if (domain instanceof DomainWarp warp) {
			long distance = TerrainNoiseBounds.of(warp.distance(), boxX, boxZ, seed, local);
			long dx = NoiseRange.product(TerrainNoiseBounds.of(warp.mappedX(), boxX, boxZ, seed, local), distance);
			long dz = NoiseRange.product(TerrainNoiseBounds.of(warp.mappedZ(), boxX, boxZ, seed, local), distance);
			return TerrainNoiseBounds.of(noise, NoiseRange.plus(boxX, dx), NoiseRange.plus(boxZ, dz), seed, local);
		}
		if (domain instanceof DirectionWarp warp
				&& NoiseRange.finite(TerrainNoiseBounds.of(warp.direction(), boxX, boxZ, seed, false))) {
			long delta = NoiseRange.product(TerrainNoiseBounds.of(warp.strength(), boxX, boxZ, seed, false), NoiseRange.of(-1, 1));
			return TerrainNoiseBounds.of(noise, NoiseRange.plus(boxX, delta), NoiseRange.plus(boxZ, delta), seed, local);
		}
		return NoiseRange.UNKNOWN;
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
