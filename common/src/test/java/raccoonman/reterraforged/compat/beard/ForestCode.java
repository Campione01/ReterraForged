package raccoonman.reterraforged.compat.beard;

import java.util.List;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** What the transformer of The Twilight Forest leaves in the game's beardifier. */
public final class ForestCode {
	public static final String LIST = "twilightforest_customStructureDensities";
	static final String BEARD = "net/minecraft/world/level/levelgen/Beardifier";
	static final String ITERATOR = "Lit/unimi/dsi/fastutil/objects/ObjectListIterator;";
	static final String HOOKS = "twilightforest/asmhooks/WorldgenHooks";
	static final String HOOK_DESC = "(DLnet/minecraft/world/level/levelgen/DensityFunction$FunctionContext;Lit/unimi/dsi/fastutil/objects/ObjectListIterator;)D";

	private ForestCode() {}

	public static void addTo(ClassNode beard) {
		addField(beard);
		insert(compute(beard), instructions());
	}

	static void addField(ClassNode beard) {
		beard.fields.add(new FieldNode(Opcodes.ACC_PUBLIC, LIST, ITERATOR, null, null));
	}

	public static MethodNode compute(ClassNode beard) {
		return beard.methods.stream().filter(method -> method.name.equals("compute")).findFirst().orElseThrow();
	}

	static List<AbstractInsnNode> instructions() {
		return List.of(new VarInsnNode(Opcodes.ALOAD, 1), new VarInsnNode(Opcodes.ALOAD, 0),
			new FieldInsnNode(Opcodes.GETFIELD, BEARD, LIST, ITERATOR),
			new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "getCustomDensity", HOOK_DESC, false));
	}

	/** Before each return of a double, in this order. */
	static void insert(MethodNode method, List<AbstractInsnNode> instructions) {
		int returns = 0;
		for (AbstractInsnNode end : method.instructions.toArray()) {
			if (end.getOpcode() != Opcodes.DRETURN) continue;
			returns++;
			for (AbstractInsnNode instruction : instructions) method.instructions.insertBefore(end, instruction.clone(null));
		}
		if (returns == 0) throw new IllegalStateException(method.name + " returns no double");
		method.maxStack = Math.max(method.maxStack, 6);
	}
}
