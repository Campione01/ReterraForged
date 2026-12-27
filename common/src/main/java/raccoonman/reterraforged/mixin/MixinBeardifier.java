package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import raccoonman.reterraforged.world.worldgen.densityfunction.StructureBeard;

@Mixin(Beardifier.class)
abstract class MixinBeardifier implements StructureBeard {
	@Shadow
	@Final
	protected ObjectListIterator<Beardifier.Rigid> pieceIterator;
	@Shadow
	@Final
	protected ObjectListIterator<JigsawJunction> junctionIterator;

	@Override
	public int reterraforged$endY() {
		long highest = Long.MIN_VALUE;
		while (this.pieceIterator.hasNext()) {
			Beardifier.Rigid piece = this.pieceIterator.next();
			highest = Math.max(highest, Math.max(piece.box().maxY(), (long) piece.box().minY() + piece.groundLevelDelta()));
		}
		this.pieceIterator.back(Integer.MAX_VALUE);
		while (this.junctionIterator.hasNext()) {
			highest = Math.max(highest, this.junctionIterator.next().getSourceGroundY());
		}
		this.junctionIterator.back(Integer.MAX_VALUE);
		return highest == Long.MIN_VALUE ? Integer.MIN_VALUE : (int) Math.min(Integer.MAX_VALUE, highest + Beardifier.BEARD_KERNEL_RADIUS);
	}
}
