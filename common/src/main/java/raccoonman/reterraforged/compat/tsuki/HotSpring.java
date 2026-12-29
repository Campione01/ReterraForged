package raccoonman.reterraforged.compat.tsuki;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.feature.Feature;

/** The hot spring of the Tsuki mod, a pool in a box of stone. Its placement takes the height before it moves aside and asks for no dry ground. */
public final class HotSpring {
	/** Null without the mod. First read when a feature is placed, long after the registries are full. */
	public static final @Nullable Feature<?> FEATURE = BuiltInRegistries.FEATURE.get(ResourceLocation.fromNamespaceAndPath("tsuki", "hot_spring"));
	/** Its box, from the origin towards +x and +z. */
	public static final int SIDE = 16;

	private HotSpring() {
	}

	/** Whether it takes the column this far from its origin: some four to seven round pools, which leave the corners of the box alone. */
	public static boolean takes(int dx, int dz) {
		int x = 2 * dx + 1 - SIDE, z = 2 * dz + 1 - SIDE;
		return x * x + z * z <= (SIDE + 1) * (SIDE + 1);
	}
}
