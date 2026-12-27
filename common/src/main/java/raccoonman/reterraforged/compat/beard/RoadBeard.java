package raccoonman.reterraforged.compat.beard;

import static raccoonman.reterraforged.compat.beard.BeardReach.method;

import java.lang.invoke.MethodHandle;

import raccoonman.reterraforged.compat.hooks.OptionalHooks;

/** The road fills strictly below its target. Above it the stamp can only carve. */
final class RoadBeard implements BeardReach.Reader {
	private static final String ACCESS = "net.shiroha233.roadweaver.beardifier.RoadBeardifierAccess";
	private static final String ROAD = "net.shiroha233.roadweaver.worldgen.road.";
	private final MethodHandle plan, stamp, empty, targetY;

	RoadBeard() throws ReflectiveOperationException {
		String getter = "roadweaver$getRoadChunkPlan";
		OptionalHooks.requireBeard("roadweaver", ACCESS, getter, "()Lnet/shiroha233/roadweaver/worldgen/road/RoadChunkPlan;");
		this.plan = method(ACCESS, getter);
		this.stamp = method(ROAD + "RoadChunkPlan", "densityStamp");
		this.empty = method(ROAD + "RoadDensityStamp", "isEmpty");
		this.targetY = method(ROAD + "RoadDensityStamp", "targetY", int.class, int.class);
	}

	@Override
	public int endOf(Object beard, int minY, int topY) throws Throwable {
		Object plan = this.plan.invoke(beard);
		if (plan == null) return Integer.MIN_VALUE;
		Object stamp = this.stamp.invoke(plan);
		if ((boolean) this.empty.invoke(stamp)) return Integer.MIN_VALUE;
		int highest = Integer.MIN_VALUE;
		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				highest = Math.max(highest, (int) this.targetY.invoke(stamp, x, z));
			}
		}
		return highest < minY ? topY : Math.min(highest, topY);
	}
}
