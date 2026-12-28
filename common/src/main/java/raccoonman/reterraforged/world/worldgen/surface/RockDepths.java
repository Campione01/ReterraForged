package raccoonman.reterraforged.world.worldgen.surface;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.placement.CaveSurface;

/** Upper bounds on the positions where a rule preceding strata may return a block. */
final class RockDepths {
	static final Reach NEVER = new Reach(0, 0);
	static final Reach ALWAYS = new Reach(Integer.MAX_VALUE, Integer.MAX_VALUE);

	interface Mask {
		Reach at(ResourceKey<Biome> biome);
	}

	/** A rule can answer within floor blocks above the floor OR ceiling blocks below the ceiling. */
	record Reach(int floor, int ceiling) implements Mask {
		@Override
		public Reach at(ResourceKey<Biome> biome) {
			return this;
		}

		Reach either(Reach other) {
			return new Reach(Math.max(floor, other.floor), Math.max(ceiling, other.ceiling));
		}

		Reach both(Reach other) {
			// Opposite guards can both hold in a thin shelf. Component-wise minima would lose it.
			if (floor <= other.floor && ceiling <= other.ceiling) return this;
			if (other.floor <= floor && other.ceiling <= ceiling) return other;
			return (long) floor + ceiling <= (long) other.floor + other.ceiling ? this : other;
		}
	}

	record Keys(Set<ResourceKey<Biome>> keys, boolean inverted) implements Mask {
		@Override
		public Reach at(ResourceKey<Biome> biome) {
			return keys.contains(biome) != inverted ? ALWAYS : NEVER;
		}
	}

	record Namespaces(Map<String, Mask> rules) implements Mask {
		@Override
		public Reach at(ResourceKey<Biome> biome) {
			return rules.getOrDefault(biome.location().getNamespace(), NEVER).at(biome);
		}
	}

	record Any(List<Mask> arms) implements Mask {
		@Override
		public Reach at(ResourceKey<Biome> biome) {
			Reach result = NEVER;
			for (Mask arm : arms) result = result.either(arm.at(biome));
			return result;
		}
	}

	record Both(Mask test, Mask child) implements Mask {
		@Override
		public Reach at(ResourceKey<Biome> biome) {
			return test.at(biome).both(child.at(biome));
		}
	}

	// SurfaceSystem.getSurfaceDepth and getSurfaceSecondary use these same two positional noises.
	// The secondary map is not clamped. Its range alone would give an unsafe limit.
	record NoiseBounds(double surface, double secondary) {
		static NoiseBounds of(RandomState state) {
			return new NoiseBounds(state.getOrCreateNoise(Noises.SURFACE).maxValue(),
				state.getOrCreateNoise(Noises.SURFACE_SECONDARY).maxValue());
		}

		Reach stone(CaveSurface side, int offset, boolean add, int range) {
			double end = range < 0 ? -secondary : secondary;
			int minSurface = add ? (int) (-surface * 2.75 + 3.0) : 0;
			int maxSurface = add ? (int) (surface * 2.75 + 3.0 + 0.25) : 0;
			long low = 1L + offset + minSurface + (int) Mth.map(-end, -1.0, 1.0, 0.0, range);
			long high = 1L + offset + maxSurface + (int) Mth.map(end, -1.0, 1.0, 0.0, range);
			if (low < Integer.MIN_VALUE || high > Integer.MAX_VALUE) return ALWAYS;
			if (high <= 0) return NEVER;
			return side == CaveSurface.CEILING ? new Reach(0, (int) high) : new Reach((int) high, 0);
		}
	}

	final int always;
	final int byDepth;
	final int never;
	private final IdentityHashMap<ResourceKey<Biome>, Reach> table = new IdentityHashMap<>();

	RockDepths(Iterable<ResourceKey<Biome>> keys, Mask rule) {
		int full = 0, empty = 0;
		for (ResourceKey<Biome> key : keys) {
			Reach reach = rule.at(key);
			if (reach.equals(ALWAYS)) full++;
			else if (reach.equals(NEVER)) empty++;
			table.put(key, reach);
		}
		always = full;
		never = empty;
		byDepth = table.size() - full - empty;
	}

	boolean skips(Holder<Biome> biome, int above, int below) {
		if (!(biome instanceof Holder.Reference<Biome> ref)) return false;
		Reach limit = table.get(ref.key());
		return limit != null && above > limit.floor && below > limit.ceiling;
	}
}
