package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * MixinCreateWorldScreen against the mapped 1.21.1 CreateWorldScreen (Mixin applies it only in a game): every target exists with
 * the descriptor the mixin expects, the datapack completion is observed on the one handleAsync of applyNewPackConfig, the two early
 * returns of tryApplyNewDataPacks are where the RETURN inject expects them, and every way to Create passes onCreate.
 */
class CreateWorldScreenHookShapeTest {
	static final String SCREEN = "net/minecraft/client/gui/screens/worldselection/CreateWorldScreen";
	static final String APPLY_DESC = "(Lnet/minecraft/server/packs/repository/PackRepository;Lnet/minecraft/world/level/WorldDataConfiguration;Ljava/util/function/Consumer;)V";
	static final String TRY_DESC = "(Lnet/minecraft/server/packs/repository/PackRepository;ZLjava/util/function/Consumer;)V";
	static final String HANDLE_ASYNC = "Ljava/util/concurrent/CompletableFuture;handleAsync(Ljava/util/function/BiFunction;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;";

	static ClassNode read(String resource) throws Exception {
		ClassNode node = new ClassNode();
		try (InputStream input = CreateWorldScreenHookShapeTest.class.getResourceAsStream(resource)) {
			assertNotNull(input, resource);
			new ClassReader(input.readAllBytes()).accept(node, 0);
		}
		return node;
	}

	static MethodNode method(ClassNode owner, String name, String desc) {
		return owner.methods.stream().filter((m) -> m.name.equals(name) && m.desc.equals(desc)).findFirst()
			.orElseThrow(() -> new AssertionError("no " + name + desc + " in " + owner.name));
	}

	static List<MethodInsnNode> calls(MethodNode method) {
		List<MethodInsnNode> calls = new ArrayList<>();
		for (AbstractInsnNode node : method.instructions.toArray()) {
			if (node instanceof MethodInsnNode call) {
				calls.add(call);
			}
		}
		return calls;
	}

	@Test
	void theCompletionIsTheOneHandleAsyncOfApplyNewPackConfig() throws Exception {
		ClassNode screen = read("/" + SCREEN + ".class");
		MethodNode apply = method(screen, "applyNewPackConfig", APPLY_DESC);
		assertTrue((apply.access & Opcodes.ACC_PRIVATE) != 0);
		List<MethodInsnNode> futures = calls(apply).stream().filter((c) -> c.owner.equals("java/util/concurrent/CompletableFuture")).toList();
		long handleAsync = futures.stream().filter((c) -> ("L" + c.owner + ";" + c.name + c.desc).equals(HANDLE_ASYNC)).count();
		assertEquals(1, handleAsync, "exactly one handleAsync(BiFunction, Executor): the ModifyArg target");
		assertEquals("handleAsync", futures.get(futures.size() - 1).name, "it is the last stage, the one that ends the reload");
		assertTrue(futures.stream().noneMatch((c) -> c.name.equals("handle")), "Love's 1.20.1 target handle(BiFunction) does not exist here");
	}

	@Test
	void tryApplyNewDataPacksReturnsEarlyOnAnUnchangedSelectionAndConfirmsOnlyWhenAsked() throws Exception {
		ClassNode screen = read("/" + SCREEN + ".class");
		MethodNode tryApply = method(screen, "tryApplyNewDataPacks", TRY_DESC);
		AbstractInsnNode[] code = tryApply.instructions.toArray();
		int update = -1, confirm = -1, booleanGuard = -1, apply = -1;
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode call && call.name.equals("tryUpdateDataConfiguration")) {
				update = i;
			}
			if (code[i] instanceof TypeInsnNode type && type.getOpcode() == Opcodes.NEW && type.desc.endsWith("ConfirmExperimentalFeaturesScreen")) {
				confirm = i;
			}
			if (code[i] instanceof VarInsnNode load && load.getOpcode() == Opcodes.ILOAD && load.var == 2 && booleanGuard < 0) {
				booleanGuard = i;
			}
			if (code[i] instanceof MethodInsnNode call && call.name.equals("applyNewPackConfig")) {
				apply = i;
			}
		}
		assertTrue(update >= 0 && code[update + 1] instanceof JumpInsnNode, "the unchanged-selection test");
		boolean returnsAfterUpdate = false;
		for (int i = update + 2; i < code.length && i < update + 12; i++) {
			if (code[i] instanceof InsnNode insn && insn.getOpcode() == Opcodes.RETURN) {
				returnsAfterUpdate = true;
				break;
			}
		}
		assertTrue(returnsAfterUpdate, "an unchanged selection returns without reloading: the RETURN inject reports it");
		assertTrue(booleanGuard > update && confirm > booleanGuard && apply > confirm, "the confirmation needs the boolean argument; RTF passes false");
	}

	@Test
	void everyWayToCreateGoesThroughOnCreate() throws Exception {
		ClassNode screen = read("/" + SCREEN + ".class");
		MethodNode onCreate = method(screen, "onCreate", "()V");
		assertTrue((onCreate.access & Opcodes.ACC_PRIVATE) != 0);
		assertTrue(calls(onCreate).stream().anyMatch((c) -> c.name.equals("confirmWorldCreation")), "onCreate starts world creation");
		Set<String> confirmCallers = new TreeSet<>();
		Set<String> onCreateCallers = new TreeSet<>();
		for (MethodNode method : screen.methods) {
			for (MethodInsnNode call : calls(method)) {
				if (call.name.equals("confirmWorldCreation")) {
					confirmCallers.add(method.name);
				}
				if (call.owner.equals(SCREEN) && call.name.equals("onCreate")) {
					onCreateCallers.add(method.name + method.desc);
				}
			}
		}
		assertEquals(Set.of("onCreate"), confirmCallers, "world creation is confirmed only in onCreate");
		assertTrue(onCreateCallers.contains("keyPressed(III)Z"), "Enter");
		assertTrue(onCreateCallers.stream().anyMatch((m) -> m.endsWith("(Lnet/minecraft/client/gui/components/Button;)V")), "the Create button");
	}

	@Test
	void theMixinTargetsWhatTheScreenHas() throws Exception {
		ClassNode screen = read("/" + SCREEN + ".class");
		ClassNode mixin = read("/raccoonman/reterraforged/mixin/MixinCreateWorldScreen.class");
		List<String> injected = new ArrayList<>();
		for (MethodNode method : mixin.methods) {
			for (AnnotationNode annotation : method.visibleAnnotations == null ? List.<AnnotationNode>of() : method.visibleAnnotations) {
				String text = FluvialWaterHookShapeTest.flatten(annotation);
				if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/injection/ModifyArg;")) {
					assertTrue(text.contains("applyNewPackConfig") && text.contains(HANDLE_ASYNC) && text.contains("index 0"), text);
					assertEquals("(Ljava/util/function/BiFunction;)Ljava/util/function/BiFunction;", method.desc);
					injected.add("ModifyArg applyNewPackConfig");
				}
				if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/injection/Inject;")) {
					if (text.contains("tryApplyNewDataPacks")) {
						assertTrue(text.contains("RETURN"), text);
						Type[] arguments = Type.getArgumentTypes(method.desc);
						Type[] target = Type.getArgumentTypes(TRY_DESC);
						assertEquals(target.length + 1, arguments.length);
						for (int i = 0; i < target.length; i++) {
							assertEquals(target[i], arguments[i]);
						}
						injected.add("Inject tryApplyNewDataPacks");
					}
					if (text.contains("onCreate")) {
						assertTrue(text.contains("HEAD") && text.contains("cancellable"), text);
						assertEquals("(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V", method.desc);
						injected.add("Inject onCreate");
					}
				}
			}
		}
		assertEquals(List.of("Inject tryApplyNewDataPacks", "ModifyArg applyNewPackConfig", "Inject onCreate"), injected.stream().sorted((a, b) -> order(a) - order(b)).toList());

		MethodNode shadow = method(mixin, "applyNewPackConfig", APPLY_DESC);
		assertNotNull(shadow, "the shadow has applyNewPackConfig's descriptor");
		method(screen, "applyNewPackConfig", APPLY_DESC);
		FieldNode uiState = mixin.fields.stream().filter((f) -> f.name.equals("uiState")).findFirst().orElseThrow();
		FieldNode real = screen.fields.stream().filter((f) -> f.name.equals("uiState")).findFirst().orElseThrow();
		assertEquals(real.desc, uiState.desc);
		assertTrue((real.access & Opcodes.ACC_FINAL) != 0, "the shadow is @Final");
		method(screen, "onCreate", "()V");
		method(screen, "tryApplyNewDataPacks", TRY_DESC);

		try (InputStream input = CreateWorldScreenHookShapeTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			String config = new String(input.readAllBytes(), StandardCharsets.UTF_8);
			int client = config.indexOf("\"client\"");
			assertTrue(client >= 0 && config.indexOf("\"MixinCreateWorldScreen\"") > client, "registered as a client mixin");
		}
	}

	static int order(String injection) {
		return injection.startsWith("Inject try") ? 0 : injection.startsWith("ModifyArg") ? 1 : 2;
	}
}
