package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import net.minecraft.world.level.levelgen.MarsagliaPolarGaussian;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState.GaussianAccess;
import raccoonman.reterraforged.world.worldgen.structure.CartographerTradeState.RandomCursor;

@Mixin(MarsagliaPolarGaussian.class)
abstract class MixinCartographerGaussian implements GaussianAccess {
	@Shadow private boolean haveNextNextGaussian;
	@Shadow private double nextNextGaussian;

	@Override
	public RandomCursor reterraforged$saveCartographerGaussian(long seed) {
		return new RandomCursor(seed, this.haveNextNextGaussian, this.nextNextGaussian);
	}

	@Override
	public void reterraforged$loadCartographerGaussian(RandomCursor cursor) {
		this.haveNextNextGaussian = cursor.hasGaussian();
		this.nextNextGaussian = cursor.gaussian();
	}
}
