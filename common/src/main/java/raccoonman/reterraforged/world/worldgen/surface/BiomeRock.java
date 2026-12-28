package raccoonman.reterraforged.world.worldgen.surface;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import com.google.common.collect.MapMaker;
import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceRules.RuleSource;
import net.minecraft.world.level.levelgen.SurfaceRules.SurfaceRule;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

/** Follow the existing bound rule to its final strata instance and compile the preceding choices once. */
final class BiomeRock {
	private record Prefix(int size, long first, RockDepths.Mask mask) {}
	private record Binding(Prefix prefix, Class<?> bound) {}
	private static final Prefix EMPTY = new Prefix(0, Integer.MIN_VALUE, RockDepths.NEVER);
	private static final Plan NONE = new Plan(List.of(), 0, null);

	// A generator may prepend freshly constructed tests to the same namespaced source at every chunk.
	// Only their effective depth bounds matter. Keep the expensive inner plan on the stable source.
	private final ConcurrentMap<RuleSource, ConcurrentMap<Binding, Plan>> cache = new MapMaker().weakKeys().makeMap();

	SurfaceRule bind(RuleSource source, SurfaceRules.Context context, SurfaceRule original, DeepRock.Column column) {
		try {
			Prefix prefix = EMPTY;
			if (DeepRock.vanilla(source, "SequenceRuleSource")) {
				List<?> arms = (List<?>) DeepRock.read(source, "sequence");
				if (arms.size() > 1 && RockRuleTree.kind(arms.getLast(), RockRuleTree.NAMESPACED)) {
					var tree = tree(context);
					var before = tree.any(arms.subList(0, arms.size() - 1));
					prefix = new Prefix(arms.size(), tree.first, before);
					source = (RuleSource) arms.getLast();
				}
			}
			RuleSource stable = source;
			var plans = cache.computeIfAbsent(stable, ignored -> new ConcurrentHashMap<>());
			// The same source can bind as namespace dispatch or as a sequence, depending on the chunk.
			var binding = new Binding(prefix, original.getClass());
			Plan plan = plans.computeIfAbsent(binding, key -> inspect(key.prefix, stable, original, context, column.reterraforged$registryForRock()));
			if (plan == NONE) return original;
			SurfaceRule strata = original;
			for (Step step : plan.path) {
				strata = step.next(strata);
				if (strata == null) return original;
			}
			return plan.bind(context, column, original, strata);
		} catch (ReflectiveOperationException | ClassCastException | IllegalArgumentException unavailable) {
			return original;
		}
	}

	private static RockRuleTree tree(SurfaceRules.Context context) {
		return new RockRuleTree(context.context, RockDepths.NoiseBounds.of(context.randomState));
	}

	private record Plan(List<Step> path, int first, RockDepths depths) {
		SurfaceRule bind(SurfaceRules.Context context, DeepRock.Column column, SurfaceRule original, SurfaceRule strata) {
			SurfaceRules.Condition above = SurfaceRules.abovePreliminarySurface().apply(context);
			if (depths.always == 0 && depths.byDepth == 0) {
				return (x, y, z) -> y >= first && !above.test() ? strata.tryApply(x, y, z) : original.tryApply(x, y, z);
			}
			return (x, y, z) -> {
				if (y >= first && !above.test() && depths.skips(context.biome.get(), column.reterraforged$floorDepth(), column.reterraforged$ceilingDepth())) {
					return strata.tryApply(x, y, z);
				}
				return original.tryApply(x, y, z);
			};
		}
	}

	private record Step(Method accessor, int size) {
		SurfaceRule next(SurfaceRule bound) throws ReflectiveOperationException {
			if (!accessor.getDeclaringClass().isInstance(bound)) return null;
			Object value = accessor.invoke(bound);
			if (size == 0) return (SurfaceRule) value;
			List<?> children = (List<?>) value;
			return children.size() == size ? (SurfaceRule) children.getLast() : null;
		}

		static Step last(SurfaceRule bound, int size) throws ReflectiveOperationException {
			if (!DeepRock.vanilla(bound, "SequenceRule")) throw new IllegalArgumentException("different bound sequence");
			return new Step(DeepRock.accessor(bound, "rules"), size);
		}
	}

	private static Plan inspect(Prefix prefix, RuleSource source, SurfaceRule original, SurfaceRules.Context context, Registry<Biome> registry) {
		try {
			var tree = tree(context);
			var path = new ArrayList<Step>();
			var before = new ArrayList<RockDepths.Mask>();
			SurfaceRule bound = original;
			if (prefix != EMPTY) {
				before.add(prefix.mask);
				Step outer = Step.last(bound, prefix.size);
				path.add(outer);
				bound = outer.next(bound);
			}
			Object node = source;
			while (!(node instanceof StrataRule)) {
				if (bound == null) return decline("bound sequence differs");
				Step step;
				if (RockRuleTree.kind(node, RockRuleTree.NAMESPACED)) {
					Map<?, ?> sources = (Map<?, ?>) DeepRock.read(node, "sources");
					if (RockRuleTree.kind(bound, RockRuleTree.BOUND_NAMESPACED)) {
						if (!((Map<?, ?>) DeepRock.read(bound, "rules")).keySet().equals(sources.keySet())) return decline("different namespace keys");
						before.add(tree.namespaces(node));
						step = new Step(DeepRock.accessor(bound, "baseRule"), 0);
					} else if (sources.size() == 1 && sources.get("minecraft") instanceof RuleSource minecraft
							&& DeepRock.vanilla(bound, "SequenceRule")) {
						// ModernFix binds the sole namespace before the base. Its rule now runs without a namespace test.
						before.add(tree.rule(minecraft));
						step = Step.last(bound, 2);
					} else {
						return decline("different namespace dispatch");
					}
					node = DeepRock.read(node, "base");
				} else {
					List<?> arms = RockRuleTree.children(node);
					if (arms == null || arms.isEmpty()) return decline("no terminal strata");
					boolean reference = RockRuleTree.kind(node, RockRuleTree.REFERENCE);
					if (reference && arms.size() != 1) return decline("opaque bound reference list");
					before.add(tree.any(arms.subList(0, arms.size() - 1)));
					node = arms.getLast();
					if (arms.size() == 1) continue;
					step = Step.last(bound, arms.size());
				}
				path.add(step);
				bound = step.next(bound);
			}
			if (bound == null || path.isEmpty()) return decline("no bound strata");
			long first = Math.max(prefix.first, tree.first);
			if (first > Integer.MAX_VALUE) return decline("no interval above gradients");
			var depths = new RockDepths(registry.registryKeySet(), new RockDepths.Any(before));
			if (depths.never == 0 && depths.byDepth == 0) {
				RTFCommon.LOGGER.debug("Deep rock bypass unavailable (preceding rules can answer for all {} biome keys)", depths.always);
				return NONE;
			}
			DeepRock.report(first, depths.always, depths.byDepth, depths.never);
			return new Plan(List.copyOf(path), (int) first, depths);
		} catch (ReflectiveOperationException | ClassCastException | IllegalArgumentException unavailable) {
			return decline("unrecognised rule shape");
		}
	}

	private static Plan decline(String why) {
		RTFCommon.LOGGER.debug("Deep rock bypass unavailable ({})", why);
		return NONE;
	}
}
