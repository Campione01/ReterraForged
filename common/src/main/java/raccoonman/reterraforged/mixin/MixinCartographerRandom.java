package raccoonman.reterraforged.mixin;

import java.util.concurrent.atomic.AtomicLong;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.MarsagliaPolarGaussian;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState.GaussianAccess;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState.RandomAccess;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState.RandomCursor;

@Mixin(LegacyRandomSource.class)
abstract class MixinCartographerRandom implements RandomAccess {
	@Shadow @Final private static long MULTIPLIER;
	@Shadow @Final private AtomicLong seed;
	@Shadow @Final private MarsagliaPolarGaussian gaussianSource;

	@Override
	public RandomCursor reterraforged$saveCartographerRandom() {
		long publicSeed = this.seed.get() ^ MULTIPLIER;
		return ((GaussianAccess) (Object) this.gaussianSource).reterraforged$saveCartographerGaussian(publicSeed);
	}

	@Override
	public void reterraforged$loadCartographerRandom(RandomCursor cursor) {
		((GaussianAccess) (Object) this.gaussianSource).reterraforged$loadCartographerGaussian(cursor);
	}
}
