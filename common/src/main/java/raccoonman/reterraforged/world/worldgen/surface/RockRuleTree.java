package raccoonman.reterraforged.world.worldgen.surface;

import static raccoonman.reterraforged.world.worldgen.surface.DeepRock.read;
import static raccoonman.reterraforged.world.worldgen.surface.DeepRock.vanilla;
import static raccoonman.reterraforged.world.worldgen.surface.RockDepths.ALWAYS;
import static raccoonman.reterraforged.world.worldgen.surface.RockDepths.NEVER;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import net.minecraft.world.level.levelgen.placement.CaveSurface;
import raccoonman.reterraforged.world.worldgen.surface.RockDepths.Mask;

/** Read only the arms that can be reached below the preliminary surface. */
final class RockRuleTree {
	static final String NAMESPACED = "terrablender.worldgen.surface.NamespacedSurfaceRuleSource";
	static final String BOUND_NAMESPACED = "terrablender.worldgen.surface.NamespacedSurfaceRuleSource$NamespacedRule";
	static final String MERGED = "dev.worldgen.lithostitched.impl.worldgen.surface.rule.TransientMergedRule";
	static final String REFERENCE = "dev.worldgen.lithostitched.impl.worldgen.surface.rule.ReferenceRule";
	private static final String BIOME = "dev.worldgen.lithostitched.impl.worldgen.surface.condition.BiomeCondition";
	private static final String ALL_OF = "dev.worldgen.lithostitched.impl.worldgen.surface.condition.AllOfCondition";

	private final WorldGenerationContext heights;
	private final RockDepths.NoiseBounds noise;
	long first = Integer.MIN_VALUE;

	RockRuleTree(WorldGenerationContext heights, RockDepths.NoiseBounds noise) {
		this.heights = heights;
		this.noise = noise;
	}

	static boolean kind(Object value, String type) {
		return value.getClass().getName().equals(type);
	}

	static List<?> children(Object rule) throws ReflectiveOperationException {
		if (vanilla(rule, "SequenceRuleSource")) return (List<?>) read(rule, "sequence");
		if (kind(rule, MERGED)) return (List<?>) read(rule, "rules");
		if (kind(rule, REFERENCE)) {
			var rules = new ArrayList<SurfaceRules.RuleSource>();
			for (Holder<?> holder : (HolderSet<?>) read(rule, "rules")) {
				if (!holder.isBound() || !(holder.value() instanceof SurfaceRules.RuleSource child)) return null;
				rules.add(child);
			}
			return rules;
		}
		return null;
	}

	Mask any(List<?> rules) throws ReflectiveOperationException {
		var possible = new ArrayList<Mask>();
		for (Object rule : rules) {
			Mask arm = rule(rule);
			if (arm == ALWAYS) return ALWAYS;
			if (arm != NEVER) possible.add(arm);
		}
		return union(possible);
	}

	private static Mask union(List<Mask> masks) {
		return switch (masks.size()) {
			case 0 -> NEVER;
			case 1 -> masks.getFirst();
			default -> new RockDepths.Any(List.copyOf(masks));
		};
	}

	Mask namespaces(Object source) throws ReflectiveOperationException {
		var arms = new HashMap<String, Mask>();
		for (var pair : ((Map<?, ?>) read(source, "sources")).entrySet()) {
			Mask arm = rule(pair.getValue());
			if (arm != NEVER) arms.put((String) pair.getKey(), arm);
		}
		return arms.isEmpty() ? NEVER : new RockDepths.Namespaces(Map.copyOf(arms));
	}

	Mask rule(Object source) throws ReflectiveOperationException {
		if (vanilla(source, "TestRuleSource")) {
			Mask gate = condition(read(source, "ifTrue"), false);
			if (gate == NEVER) return NEVER;
			return both(gate, rule(read(source, "thenRun")));
		}
		if (kind(source, NAMESPACED)) {
			return union(List.of(namespaces(source), rule(read(source, "base"))));
		}
		List<?> nested = children(source);
		// Includes bandlands, unconditional blocks and opaque rules.
		return nested == null ? ALWAYS : any(nested);
	}

	private static Mask both(Mask left, Mask right) {
		if (left == NEVER || right == NEVER) return NEVER;
		if (left == ALWAYS) return right;
		if (right == ALWAYS) return left;
		return new RockDepths.Both(left, right);
	}

	Mask condition(Object test, boolean inverted) throws ReflectiveOperationException {
		if (vanilla(test, "NotConditionSource")) return condition(read(test, "target"), !inverted);
		if (test == SurfaceRules.abovePreliminarySurface()) return inverted ? ALWAYS : NEVER;
		if (vanilla(test, "VerticalGradientConditionSource") && !inverted) {
			long low = ((VerticalAnchor) read(test, "trueAtAndBelow")).resolveY(heights);
			long high = ((VerticalAnchor) read(test, "falseAtAndAbove")).resolveY(heights);
			first = Math.max(first, Math.max(low + 1, high));
			return NEVER;
		}
		if (vanilla(test, "StoneDepthCheck") && !inverted) {
			return noise.stone((CaveSurface) read(test, "surfaceType"), (int) read(test, "offset"),
				(boolean) read(test, "addSurfaceDepth"), (int) read(test, "secondaryDepthRange"));
		}
		if (vanilla(test, "BiomeConditionSource")) {
			// This vanilla condition is a class, not a record. The predicate uses exactly this set.
			Field field = test.getClass().getDeclaredField("biomes");
			if (!field.trySetAccessible()) throw new IllegalAccessException("biomes");
			Set<ResourceKey<Biome>> keys = new HashSet<>();
			for (Object entry : (List<?>) field.get(test)) {
				if (!(entry instanceof ResourceKey<?> key)) return ALWAYS;
				var biome = key.cast(Registries.BIOME);
				if (biome.isEmpty()) return ALWAYS;
				keys.add(biome.get());
			}
			return new RockDepths.Keys(Set.copyOf(keys), inverted);
		}
		if (kind(test, BIOME)) {
			HolderSet<?> biomes = (HolderSet<?>) read(test, "biomes");
			return keyMask(biomes, inverted);
		}
		if (kind(test, ALL_OF)) {
			List<?> tests = (List<?>) read(test, "conditions");
			if (inverted) {
				var alternatives = new ArrayList<Mask>();
				for (Object child : tests) alternatives.add(condition(child, true));
				return union(alternatives);
			}
			Mask mask = ALWAYS;
			for (Object child : tests) {
				mask = both(mask, condition(child, false));
				if (mask == NEVER) break;
			}
			return mask;
		}
		// In particular Y, water, noise, temperature and their negations have no depth bound.
		return ALWAYS;
	}

	private static Mask keyMask(HolderSet<?> biomes, boolean inverted) {
		var keys = new HashSet<ResourceKey<Biome>>();
		for (Holder<?> biome : biomes) {
			if (!(biome instanceof Holder.Reference<?> ref) || !ref.isBound()) return ALWAYS;
			var key = ref.key().cast(Registries.BIOME);
			if (key.isEmpty()) return ALWAYS;
			keys.add(key.get());
		}
		return new RockDepths.Keys(Set.copyOf(keys), inverted);
	}
}
