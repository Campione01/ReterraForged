package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Map;

import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.NoiseChunk;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import raccoonman.reterraforged.world.worldgen.terrablender.TBCompat;

/** A program of {@link OptionalHooksTest}: looks into the classes of the game for what each hook leaves there. */
public final class OptionalHooksProbe {
	private OptionalHooksProbe() {}

	public static void main(String[] args) throws Exception {
		Map<String, Class<?>> targets = Map.of(
			"MixinClimateSampler", Climate.Sampler.class,
			"MixinNoiseChunk", NoiseChunk.class,
			"MixinParameterList", Climate.ParameterList.class,
			"MixinTargetPoint", Climate.TargetPoint.class);
		for (String mixin : TBCompat.TERRABLENDER_COMPAT_MIXINS) {
			var methods = targets.get(mixin.substring(mixin.lastIndexOf('.') + 1)).getDeclaredMethods();
			assertTrue(Arrays.stream(methods).map(method -> method.getAnnotation(MixinMerged.class))
				.anyMatch(merged -> merged != null && merged.mixin().equals(mixin)), mixin);
		}
		// Any thread may be the first to use this class, also one whose context loader does not know the mods.
		Thread.currentThread().setContextClassLoader(ClassLoader.getPlatformClassLoader());
		var scheduler = NoiseChunk.class.getDeclaredField("C2ME_PRESENT");
		scheduler.setAccessible(true);
		assertTrue(scheduler.getBoolean(null), "C2ME's scheduler");
	}
}
