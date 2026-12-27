package raccoonman.reterraforged.test.beardaccess.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.levelgen.Beardifier;

@Mixin(Beardifier.class)
public interface PieceAccessor {
	@Accessor("pieceIterator")
	ObjectListIterator<Beardifier.Rigid> stranger$getPieces();
}
