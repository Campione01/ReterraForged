package raccoonman.reterraforged.world.worldgen.surface;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ConcurrentMap;

import com.google.common.collect.MapMaker;

import net.minecraft.core.Registry;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldGenerationContext;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

/**
 * The interval below the preliminary surface in which every rule before strata declines.
 * A stone depth alone cannot prove it: a cave can expose another floor, and the badlands
 * bands have no stone depth test. The original column walk still updates the context.
 */
public final class DeepRock {
	/** Live fields of the existing surface context. */
	public interface Column {
		Registry<Biome> reterraforged$registryForRock();
		int reterraforged$floorDepth();
		int reterraforged$ceilingDepth();
	}

	private final BiomeRock perBiome = new BiomeRock();
	static final long UNKNOWN = Long.MAX_VALUE;
	private static final Plan NONE = new Plan(0, 0, null);

	// One SurfaceSystem per world. Compare sources by identity, including after a data pack reload.
	private final ConcurrentMap<SurfaceRules.RuleSource, Plan> plans = new MapMaker().weakKeys().makeMap();

	public SurfaceRules.SurfaceRule bind(SurfaceRules.RuleSource source, SurfaceRules.Context context, SurfaceRules.SurfaceRule original) {
		Plan plan = plans.get(source);
		if (plan == null) {
			Plan candidate = inspect(source, original, context.context);
			Plan previous = plans.putIfAbsent(source, candidate);
			plan = previous == null ? candidate : previous;
			if (previous == null && candidate != NONE && (Object) context instanceof Column column && column.reterraforged$registryForRock() != null) {
				report(plan.first, 0, 0, column.reterraforged$registryForRock().size());
			}
		}
		if (plan == NONE) {
			if ((Object) context instanceof Column column && column.reterraforged$registryForRock() != null) {
				return perBiome.bind(source, context, original, column);
			}
			return original;
		}
		if (!plan.rules.getDeclaringClass().isInstance(original)) return original;
		try {
			List<?> sequence = (List<?>) plan.rules.invoke(original);
			if (sequence.size() != plan.size) return original;
			SurfaceRules.SurfaceRule strata = (SurfaceRules.SurfaceRule) sequence.getLast();
			SurfaceRules.Condition above = SurfaceRules.abovePreliminarySurface().apply(context);
			int first = plan.first;
			return (x, y, z) -> y >= first && !above.test() ? strata.tryApply(x, y, z) : original.tryApply(x, y, z);
		} catch (ReflectiveOperationException unavailable) {
			return original;
		}
	}

	static void report(long first, int always, int byDepth, int never) {
		RTFCommon.LOGGER.debug("Deep rock bypass for {} <= Y < preliminary minimum (biome keys asking original always={}, by depth={}, never={})",
			first, always, byDepth, never);
	}

	private record Plan(int first, int size, Method rules) {}

	private static Plan inspect(SurfaceRules.RuleSource source, SurfaceRules.SurfaceRule original, WorldGenerationContext heights) {
		if (!vanilla(source, "SequenceRuleSource") || !vanilla(original, "SequenceRule")) return NONE;
		try {
			List<?> sequence = (List<?>) read(source, "sequence");
			if (sequence.size() < 2 || !(sequence.getLast() instanceof StrataRule)) return NONE;
			long first = threshold(sequence.subList(0, sequence.size() - 1), heights);
			if (first > Integer.MAX_VALUE) return NONE;
			// Use the instance bound by the game. Applying strata a second time could split its column state.
			return new Plan((int) first, sequence.size(), accessor(original, "rules"));
		} catch (ReflectiveOperationException unavailable) {
			return NONE;
		}
	}

	/** The first Y above all gradient arms. Other conditions can still hold anywhere in a stone run. */
	static long threshold(List<?> rules, WorldGenerationContext heights) throws ReflectiveOperationException {
		long first = Integer.MIN_VALUE;
		for (Object rule : rules) {
			if (vanilla(rule, "SequenceRuleSource")) {
				first = Math.max(first, threshold((List<?>) read(rule, "sequence"), heights));
			} else if (vanilla(rule, "TestRuleSource")) {
				Object condition = read(rule, "ifTrue");
				boolean inverted = false;
				while (vanilla(condition, "NotConditionSource")) {
					inverted = !inverted;
					condition = read(condition, "target");
				}
				if (inverted) return UNKNOWN;
				// The enclosing test is false throughout the interval. Its child is never evaluated.
				if (condition == SurfaceRules.abovePreliminarySurface()) continue;
				if (!vanilla(condition, "VerticalGradientConditionSource")) return UNKNOWN;
				int lower = ((VerticalAnchor) read(condition, "trueAtAndBelow")).resolveY(heights);
				int upper = ((VerticalAnchor) read(condition, "falseAtAndAbove")).resolveY(heights);
				first = Math.max(first, Math.max((long) lower + 1, upper));
			} else {
				return UNKNOWN;
			}
		}
		return first;
	}

	static boolean vanilla(Object record, String name) {
		Class<?> type = record.getClass();
		return type.getDeclaringClass() == SurfaceRules.class && type.getSimpleName().equals(name);
	}

	// The private vanilla records expose neither their children nor the bound sequence on the public interfaces.
	static Method accessor(Object record, String name) throws ReflectiveOperationException {
		Method method = record.getClass().getDeclaredMethod(name);
		if (!method.trySetAccessible()) throw new IllegalAccessException(name);
		return method;
	}

	static Object read(Object record, String name) throws ReflectiveOperationException {
		return accessor(record, name).invoke(record);
	}
}
