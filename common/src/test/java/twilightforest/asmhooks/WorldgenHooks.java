package twilightforest.asmhooks;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.levelgen.DensityFunction;

/** Stands in for the mod: what the list of a beard adds, with the iterator at its start again afterwards. */
public final class WorldgenHooks {
	private WorldgenHooks() {}

	public static double getCustomDensity(double density, DensityFunction.FunctionContext at, ObjectListIterator<DensityFunction> list) {
		if (list == null) return density;
		double added = 0;
		while (list.hasNext()) added += list.next().compute(at);
		list.back(Integer.MAX_VALUE);
		return density + added;
	}
}
