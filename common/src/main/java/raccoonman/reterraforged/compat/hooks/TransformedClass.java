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
		return change(type, marked, sameFormula, method -> false);
	}

	/** @param knownCode as in {@link #change(String, IClassBytecodeProvider, Predicate)} */
	public static @Nullable String change(Class<?> type, Class<?> marked, BiPredicate<String, String> sameFormula, Predicate<MethodNode> knownCode) {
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
		return seesOurs ? change(Type.getInternalName(type), MixinService.getService().getBytecodeProvider(), knownCode) : "no marks to read";
	}

	public static @Nullable String change(String name, IClassBytecodeProvider provider) {
		return change(name, provider, method -> false);
	}

	/**
	 * Compares the instructions of all methods with those in the jar. Access, annotations, line numbers and frames do not count: access
	 * transformers and the loader itself change them.
	 *
	 * @param name with slashes
	 * @param provider that of Mixin's service: it gives the class after the transformers of all mods and before any mixin
	 * @param knownCode asked once for each method that differs: takes the instructions of a known transformer out of it and says whether they
	 *        were there. What is left has to be the code of the jar
	 * @return what is different, or why it cannot be told; null when the code is that of the jar
	 */
	public static @Nullable String change(String name, IClassBytecodeProvider provider, Predicate<MethodNode> knownCode) {
		try {
			ClassNode file = ClassFiles.read(name), now = provider.getClassNode(name, true);
			if (file == null || now == null) {
				return "no class file of " + name;
			}
			Map<String, MethodNode> original = methods(file), current = methods(now);
			if (!original.keySet().equals(current.keySet())) {
				return "other methods in " + name;
			}
			for (var entry : original.entrySet()) {
				byte[] code = code(entry.getValue());
				MethodNode method = current.get(entry.getKey());
				if (!Arrays.equals(code, code(method)) && !(knownCode.test(method) && Arrays.equals(code, code(method)))) {
					return "other code in " + name + "." + entry.getKey();
				}
			}
			return null;
		} catch (Exception | LinkageError unreadable) {
			// The transformers of other mods run in there, so anything can come out of it.
			return unreadable.toString();
		}
	}

	private static Map<String, MethodNode> methods(ClassNode type) {
		Map<String, MethodNode> methods = new TreeMap<>();
		for (MethodNode method : type.methods) {
			methods.put(method.name + method.desc, method);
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
		// The labels keep their places of an earlier writing, and instructions may have gone since.
		plain.instructions.resetLabels();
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
