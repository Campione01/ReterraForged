package raccoonman.reterraforged.compat.hooks;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.MixinService;

/** Changes to the code of a class by mixins or other transformers. On any side and thread. */
public final class TransformedClass {

	private static final String OURS = "raccoonman.reterraforged.mixin.";

	private TransformedClass() {
	}

	public static boolean hasMixin(Class<?> type, String prefix) {
		for (Method method : type.getDeclaredMethods()) {
			MixinMerged merged = method.getAnnotation(MixinMerged.class);
			if (merged != null && merged.mixin().startsWith(prefix)) return true;
		}
		return false;
	}

	/** A class we mix into bears our mark if marks are visible. When we leave the target alone, another class must bear it. */
	public static @Nullable String change(Class<?> type, Class<?> marked, Predicate<String> sameFormula) {
		return change(type, marked, (mixin, method) -> sameFormula.test(mixin));
	}

	public static @Nullable String change(Class<?> type, Class<?> marked, BiPredicate<String, String> sameFormula) {
		boolean seesOurs = false;
		String other = null;
		try {
			for (Method method : type.getDeclaredMethods()) {
				MixinMerged merged = method.getAnnotation(MixinMerged.class);
				if (merged == null || method.isAnnotationPresent(Accessor.class) || method.isAnnotationPresent(Invoker.class)) continue;
				if (type == marked && merged.mixin().startsWith(OURS)) {
					seesOurs = true;
				} else if (!sameFormula.test(merged.mixin(), method.getName())) {
					other = merged.mixin();
				}
			}
			if (other != null) return other;
			if (type != marked) seesOurs = hasMixin(marked, OURS);
		} catch (LinkageError unreadable) {
			return unreadable.toString();
		}
		return seesOurs ? change(Type.getInternalName(type), MixinService.getService().getBytecodeProvider()) : "no marks to read";
	}

	/**
	 * Compares the instructions of all methods with those in the jar. Access, annotations, line numbers and frames do not count: access
	 * transformers and the loader itself change them.
	 *
	 * @param name with slashes
	 * @param provider that of Mixin's service: it gives the class after the transformers of all mods and before any mixin
	 * @return what is different, or why it cannot be told; null when the code is that of the jar
	 */
	public static @Nullable String change(String name, IClassBytecodeProvider provider) {
		try {
			ClassNode file = ClassFiles.read(name), now = provider.getClassNode(name, true);
			if (file == null || now == null) {
				return "no class file of " + name;
			}
			Map<String, byte[]> original = methods(file), current = methods(now);
			if (!original.keySet().equals(current.keySet())) {
				return "other methods in " + name;
			}
			for (var method : original.entrySet()) {
				if (!Arrays.equals(method.getValue(), current.get(method.getKey()))) {
					return "other code in " + name + "." + method.getKey();
				}
			}
			return null;
		} catch (Exception | LinkageError unreadable) {
			// The transformers of other mods run in there, so anything can come out of it.
			return unreadable.toString();
		}
	}

	private static Map<String, byte[]> methods(ClassNode type) {
		Map<String, byte[]> methods = new TreeMap<>();
		for (MethodNode method : type.methods) {
			methods.put(method.name + method.desc, code(method));
		}
		return methods;
	}

	/** The method alone in a class file that is written the same way for the same instructions. */
	private static byte[] code(MethodNode method) {
		// Read once more without frames and lines, whose labels would split what is equal.
		var bare = new ClassNode();
		new ClassReader(write(method)).accept(bare, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
		MethodNode only = bare.methods.getFirst();
		only.access = Opcodes.ACC_STATIC;
		only.maxStack = only.maxLocals = 0;
		return write(only);
	}

	private static byte[] write(MethodNode method) {
		var plain = new MethodNode(method.access, method.name, method.desc, null, null);
		plain.instructions = method.instructions;
		plain.tryCatchBlocks = method.tryCatchBlocks;
		plain.maxStack = method.maxStack;
		plain.maxLocals = method.maxLocals;
		var writer = new ClassWriter(0);
		writer.visit(Opcodes.V21, Opcodes.ACC_ABSTRACT, "Method", null, "java/lang/Object", null);
		plain.accept(writer);
		writer.visitEnd();
		return writer.toByteArray();
	}
}
