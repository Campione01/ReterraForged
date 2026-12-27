package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.service.IClassBytecodeProvider;

import net.minecraft.world.level.levelgen.Beardifier;

/** What a mod can do to the game's beardifier by a transformer of its own. */
class TransformedClassTest {
	private static final String NAME = Type.getInternalName(Beardifier.class);

	private static String change(Consumer<ClassNode> transformer) {
		return TransformedClass.change(NAME, new Provider() {
			@Override
			public ClassNode getClassNode(String name, boolean runTransformers) throws IOException {
				assertTrue(runTransformers, "ModLauncher gives no other");
				var node = ClassFiles.read(name);
				transformer.accept(node);
				return node;
			}
		});
	}

	private static MethodNode compute(ClassNode node) {
		return node.methods.stream().filter(method -> method.name.equals("compute")).findFirst().orElseThrow();
	}

	@Test
	void theClassOfTheGameIsUnchangedWhateverItsAccessAndDebugData() {
		assertNull(change(node -> {}));
		assertNull(change(node -> {
			for (var method : node.methods) {
				method.access = method.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED | Opcodes.ACC_FINAL) | Opcodes.ACC_PUBLIC;
				for (var instruction : method.instructions.toArray()) {
					if (instruction instanceof LineNumberNode || instruction instanceof FrameNode) method.instructions.remove(instruction);
				}
				method.localVariables = null;
			}
		}));
		// As a loader writes a class it has read: other frames, another order of its constants.
		assertNull(TransformedClass.change(NAME, new Provider() {
			@Override
			public ClassNode getClassNode(String name, boolean runTransformers) throws IOException {
				var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
				writer.newUTF8("something first");
				ClassFiles.read(name).accept(writer);
				var node = new ClassNode();
				new ClassReader(writer.toByteArray()).accept(node, ClassReader.EXPAND_FRAMES);
				return node;
			}
		}));
	}

	@Test
	void everyOtherCodeIsAChange() {
		assertEquals("other code in " + NAME + "." + "compute(Lnet/minecraft/world/level/levelgen/DensityFunction$FunctionContext;)D",
			change(node -> compute(node).instructions.insert(new InsnNode(Opcodes.NOP))));
		assertEquals("other methods in " + NAME, change(node -> node.methods.add(new MethodNode(Opcodes.ACC_ABSTRACT, "road", "()D", null, null))));
		assertEquals("other methods in " + NAME, change(node -> node.methods.remove(compute(node))));
		assertFalse(change(node -> compute(node).instructions.clear()) == null, "code that cannot be written");
	}

	@Test
	void whatCannotBeReadCountsAsChanged() {
		for (Exception failure : new Exception[] {new IOException("no file"), new ClassNotFoundException("gone"), new IllegalArgumentException("not supported")}) {
			assertEquals(failure.toString(), TransformedClass.change(NAME, new Provider() {
				@Override
				public ClassNode getClassNode(String name, boolean runTransformers) throws IOException, ClassNotFoundException {
					if (failure instanceof IOException io) throw io;
					if (failure instanceof ClassNotFoundException missing) throw missing;
					throw (RuntimeException) failure;
				}
			}));
		}
		assertEquals("no class file of " + NAME, TransformedClass.change(NAME, new Provider() {
			@Override public ClassNode getClassNode(String name, boolean runTransformers) { return null; }
		}));
		assertEquals("no class file of no/such/Class", TransformedClass.change("no/such/Class", new Provider() {
			@Override public ClassNode getClassNode(String name, boolean runTransformers) { return new ClassNode(); }
		}));
	}

	private abstract static class Provider implements IClassBytecodeProvider {
		@Override
		public ClassNode getClassNode(String name) throws ClassNotFoundException, IOException {
			return this.getClassNode(name, true);
		}

		@Override
		public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags) throws ClassNotFoundException, IOException {
			return this.getClassNode(name, runTransformers);
		}
	}
}
