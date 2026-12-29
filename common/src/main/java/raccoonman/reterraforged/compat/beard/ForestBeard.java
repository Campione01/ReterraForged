package raccoonman.reterraforged.compat.beard;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;

import it.unimi.dsi.fastutil.objects.ObjectListIterator;
import net.minecraft.world.level.levelgen.Beardifier;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import raccoonman.reterraforged.compat.hooks.OptionalHooks;

/** The Twilight Forest adds a list of densities before each return of the game's method. How high those reach is not known. */
final class ForestBeard implements BeardReach.Reader {
	private static final String BEARD = Type.getInternalName(Beardifier.class);
	private static final String ITERATOR = Type.getDescriptor(ObjectListIterator.class);
	private static final String CONTEXT = "Lnet/minecraft/world/level/levelgen/DensityFunction$FunctionContext;";
	private static final String LIST = "twilightforest_customStructureDensities";
	private static final String HOOKS = "twilightforest/asmhooks/WorldgenHooks";
	private static final String HOOK = "getCustomDensity", HOOK_DESC = "(D" + CONTEXT + ITERATOR + ")D";
	private final MethodHandle densities;

	ForestBeard() throws ReflectiveOperationException {
		OptionalHooks.requireBeard("twilightforest", HOOKS, HOOK, HOOK_DESC);
		this.densities = MethodHandles.publicLookup().findGetter(Beardifier.class, LIST, ObjectListIterator.class);
	}

	/** Takes the mod's four instructions out of {@code compute}. False, and nothing taken out, unless they stand before every return. */
	static boolean takeOut(MethodNode method) {
		if (!method.name.equals("compute") || !method.desc.equals("(" + CONTEXT + ")D")) return false;
		List<AbstractInsnNode> added = new ArrayList<>();
		for (AbstractInsnNode end : method.instructions) {
			if (end.getOpcode() != Opcodes.DRETURN) continue;
			if (!(end.getPrevious() instanceof MethodInsnNode hook && hook.getOpcode() == Opcodes.INVOKESTATIC && !hook.itf
					&& hook.owner.equals(HOOKS) && hook.name.equals(HOOK) && hook.desc.equals(HOOK_DESC))) return false;
			if (!(hook.getPrevious() instanceof FieldInsnNode list && list.getOpcode() == Opcodes.GETFIELD
					&& list.owner.equals(BEARD) && list.name.equals(LIST) && list.desc.equals(ITERATOR))) return false;
			if (!(list.getPrevious() instanceof VarInsnNode beard && beard.getOpcode() == Opcodes.ALOAD && beard.var == 0)) return false;
			if (!(beard.getPrevious() instanceof VarInsnNode at && at.getOpcode() == Opcodes.ALOAD && at.var == 1)) return false;
			added.addAll(List.of(at, beard, list, hook));
		}
		added.forEach(method.instructions::remove);
		return !added.isEmpty();
	}

	@Override
	public int endOf(Object beard, int minY, int topY) throws Throwable {
		var densities = (ObjectListIterator<?>) this.densities.invoke(beard);
		// The mod's own reading rewinds this iterator afterwards, so it is only looked at from where it stands.
		return densities == null || !densities.hasNext() && !densities.hasPrevious() ? Integer.MIN_VALUE : topY;
	}
}
