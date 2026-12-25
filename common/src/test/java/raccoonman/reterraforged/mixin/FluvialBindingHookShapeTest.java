package raccoonman.reterraforged.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * The world-binding hook in MixinRandomState and MixinChunkMap, read from their class files (Mixin only applies them in a game): the
 * level's context is made with the explicit overlay overload; the binding is asked only past the REALISTIC check; initialize and
 * clearGeneratorContext withdraw the previous registration first; unbinding then closes the session the level owns; closing the
 * chunk map withdraws it before closing the context. The exploration hooks (server tick, pause, portal) name no hydrology class.
 */
class FluvialBindingHookShapeTest {
	static final String CONTEXT = "raccoonman/reterraforged/world/worldgen/GeneratorContext";
	static final String BINDING = "raccoonman/reterraforged/world/worldgen/hydrology/landscape/world/FluvialWorldBinding";
	static final String MODE = "raccoonman/reterraforged/data/worldgen/preset/settings/HydrologyMode";
	static final String UNBIND = "reterraforged$RTFRandomState$unbindFluvialOverlay";

	static ClassNode read(String name) throws Exception {
		ClassNode node = new ClassNode();
		try (InputStream input = FluvialBindingHookShapeTest.class.getResourceAsStream("/raccoonman/reterraforged/mixin/" + name + ".class")) {
			assertNotNull(input, name);
			new ClassReader(input.readAllBytes()).accept(node, 0);
		}
		return node;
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

	static MethodNode method(ClassNode owner, String name, String descriptorPrefix) {
		return owner.methods.stream().filter(m -> m.name.equals(name) && m.desc.startsWith(descriptorPrefix)).findFirst()
			.orElseThrow(() -> new AssertionError("no " + name + descriptorPrefix + " in " + owner.name));
	}

	@Test
	void theRandomStateBindsThroughTheExplicitOverloadPastTheRealisticCheck() throws Exception {
		ClassNode state = read("MixinRandomState");
		int explicit = 0, old = 0;
		for (MethodNode method : state.methods) {
			for (MethodInsnNode call : calls(method)) {
				if (call.owner.equals(CONTEXT) && call.name.equals("makeCached")) {
					if (call.desc.contains("FluvialOverlay")) {
						explicit++;
					} else {
						old++;
					}
				}
			}
		}
		assertEquals(1, explicit, "makeCached with the overlay");
		assertEquals(0, old, "makeCached without the overlay would consult the registry");

		MethodNode initialize = method(state, "initializeContext", "(");
		int realistic = -1, decision = -1;
		AbstractInsnNode[] code = initialize.instructions.toArray();
		for (int i = 0; i < code.length; i++) {
			if (realistic < 0 && code[i] instanceof FieldInsnNode field && field.owner.equals(MODE) && field.name.equals("REALISTIC")) {
				realistic = i;
			}
			if (decision < 0 && code[i] instanceof MethodInsnNode call
					&& call.owner.equals("java/util/function/BiFunction") && call.name.equals("apply")) {
				decision = i;
			}
		}
		assertTrue(realistic >= 0 && decision > realistic, "the REALISTIC check comes before opening the landscape");
		assertEquals("reterraforged$RTFRandomState$closeGeneratorContext", calls(initialize).getFirst().name,
				"initialize withdraws the old context before opening a new one");
		assertTrue(initialize.tryCatchBlocks.stream().anyMatch(block -> block.type == null), "failed initialization has a cleanup path");
		MethodNode unbind = method(state, UNBIND, "()V");
		assertTrue(calls(unbind).stream().anyMatch(c -> c.name.equals("unregister")), "unbinding unregisters");
	}

	@Test
	void theActualNoiseGeneratorHolderReachesTheBinding() throws Exception {
		ClassNode state = read("MixinRandomState");
		MethodNode initialize = method(state, "reterraforged$RTFRandomState$initialize",
			"(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;");
		assertTrue(calls(initialize).stream().anyMatch(call ->
			call.owner.equals("net/minecraft/world/level/levelgen/NoiseBasedChunkGenerator")
			&& call.name.equals("generatorSettings") && call.desc.equals("()Lnet/minecraft/core/Holder;")),
			"mirror detection starts from the level's actual noise settings holder");
		assertTrue(calls(initialize).stream().anyMatch(call -> call.name.equals("reterraforged$builtBiomeSource")),
			"the lakes' land climate starts from the biome source the generator was built with");
		MethodNode binding = method(state, "bindFluvialOverlay", "(");
		assertTrue(calls(binding).stream().anyMatch(call -> call.owner.equals(BINDING) && call.name.equals("bind")
			&& call.desc.contains("Lnet/minecraft/core/Holder;")), "the real level path must provide that holder");
	}

	@Test
	void bindingTheLandTemperatureRequiresAnOwnedRegistration() throws Exception {
		MethodNode initialize = method(read("MixinRandomState"), "initializeContext", "(");
		AbstractInsnNode[] code = initialize.instructions.toArray();
		int bindClimate = -1;
		JumpInsnNode ownerCheck = null;
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode call) {
				if (call.owner.equals(BINDING + "$Result") && call.name.equals("registration")
						&& call.getNext() instanceof JumpInsnNode jump && jump.getOpcode() == org.objectweb.asm.Opcodes.IFNULL) {
					ownerCheck = jump;
				}
				if (call.name.equals("bindLandTemperature")) {
					bindClimate = i;
				}
			}
		}
		assertNotNull(ownerCheck, "only an owned registration can bind the climate");
		assertTrue(initialize.instructions.indexOf(ownerCheck) < bindClimate
			&& initialize.instructions.indexOf(ownerCheck.label) > bindClimate, "the mirror skips the climate binding");
	}

	@Test
	void unbindingWithdrawsTheRegistrationThenClosesTheSessionTheLevelOwns() throws Exception {
		ClassNode state = read("MixinRandomState");
		List<MethodInsnNode> calls = calls(method(state, UNBIND, "()V"));
		int unregister = -1, close = -1;
		for (int i = 0; i < calls.size(); i++) {
			if (calls.get(i).name.equals("unregister")) {
				unregister = i;
			}
			if (calls.get(i).owner.equals(BINDING) && calls.get(i).name.equals("closeQuietly")) {
				close = i;
			}
		}
		assertTrue(unregister >= 0 && close > unregister, "unregister, then close the session");
		MethodNode initialize = method(state, "initializeContext", "(");
		assertTrue(java.util.Arrays.stream(initialize.instructions.toArray()).anyMatch(node ->
				node instanceof FieldInsnNode field && field.name.equals("fluvialBinding")
				&& field.getOpcode() == org.objectweb.asm.Opcodes.PUTFIELD), "retain the owned binding result");
	}

	@Test
	void theGamesHintsReachNoHydrologyClassBeforeAWorldThatFollowsExplorationListens() throws Exception {
		List<String> forbidden = List.of("raccoonman/reterraforged/world/worldgen/hydrology/", "raccoonman/reterraforged/world/worldgen/cell/fluvial/",
			"raccoonman/reterraforged/world/worldgen/surface/fluvial/");
		for (String hook : List.of("/raccoonman/reterraforged/mixin/MixinExplorationServer.class", "/raccoonman/reterraforged/mixin/MixinNetherPortalBlock.class",
			"/raccoonman/reterraforged/mixin/MixinIntegratedServer.class", "/raccoonman/reterraforged/server/ExplorationHooks.class",
			"/raccoonman/reterraforged/server/ExplorationHooks$Listener.class")) {
			byte[] bytes;
			try (InputStream input = FluvialBindingHookShapeTest.class.getResourceAsStream(hook)) {
				assertNotNull(input, hook);
				bytes = input.readAllBytes();
			}
			String constants = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
			for (String name : forbidden) {
				assertFalse(constants.contains(name), hook + " names a class of " + name);
			}
		}
		// Each injected handler hands its arguments to ExplorationHooks and calls nothing else of the mod.
		for (String mixin : List.of("MixinExplorationServer", "MixinNetherPortalBlock", "MixinIntegratedServer")) {
			ClassNode node = read(mixin);
			MethodNode handler = node.methods.stream().filter(m -> m.name.startsWith("reterraforged$explore")).findFirst().orElseThrow(() -> new AssertionError(mixin));
			List<String> ours = calls(handler).stream().filter(c -> c.owner.startsWith("raccoonman/")).map(c -> c.owner + "." + c.name).toList();
			assertEquals(1, ours.size(), mixin + " calls " + ours);
			assertTrue(ours.get(0).startsWith("raccoonman/reterraforged/server/ExplorationHooks."), mixin + " calls " + ours);
		}
	}

	// Every value of the method's annotations, flattened: the injector's target method and its @At.
	static String annotations(MethodNode method) {
		StringBuilder text = new StringBuilder();
		for (List<org.objectweb.asm.tree.AnnotationNode> nodes : java.util.Arrays.asList(method.visibleAnnotations, method.invisibleAnnotations)) {
			for (org.objectweb.asm.tree.AnnotationNode node : nodes == null ? List.<org.objectweb.asm.tree.AnnotationNode>of() : nodes) {
				flatten(node, text);
			}
		}
		return text.toString();
	}

	private static void flatten(Object value, StringBuilder text) {
		if (value instanceof org.objectweb.asm.tree.AnnotationNode node) {
			text.append('@').append(node.desc).append('(');
			if (node.values != null) {
				for (Object part : node.values) {
					flatten(part, text);
					text.append(' ');
				}
			}
			text.append(')');
		} else if (value instanceof List<?> list) {
			list.forEach(part -> flatten(part, text));
		} else {
			text.append(value);
		}
	}

	@Test
	void watchdogPollingUsesAnOptionalSleepHookOnTheDedicatedWatchdog() throws Exception {
		MethodNode hook = method(read("MixinServerWatchdog"), "reterraforged$sampleChunkWait", "(J)J");
		String injector = annotations(hook);
		assertTrue(injector.contains("ModifyArg") && injector.contains("run") && injector.contains("require 0")
			&& injector.contains("Ljava/lang/Thread;sleep(J)V"), injector);
		assertEquals(List.of("watchdogSleep"), calls(hook).stream().filter(call -> call.owner.equals("raccoonman/reterraforged/server/ExplorationHooks"))
			.map(call -> call.name).toList());
		try (InputStream input = getClass().getResourceAsStream("/net/minecraft/server/dedicated/ServerWatchdog.class")) {
			assertNotNull(input);
			ClassNode watchdog = new ClassNode();
			new ClassReader(input).accept(watchdog, 0);
			assertEquals(1L, calls(method(watchdog, "run", "()V")).stream().filter(call -> call.owner.equals("java/lang/Thread")
				&& call.name.equals("sleep") && call.desc.equals("(J)V")).count());
		}
	}

	@Test
	void theRingSearchAndTheWatchdogAskOnlyTheirOwnSeamAndTheRingLookupIsTheRealisticContextsAlone() throws Exception {
		ClassNode rings = read("MixinChunkGeneratorStructureState");
		MethodNode wrap = method(rings, "reterraforged$placeRingsFromOwnTerrain", "(");
		String injector = annotations(wrap);
		assertTrue(injector.contains("WrapOperation") && injector.contains("generateRingPositions")
			&& injector.contains("Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)"), injector);
		List<String> ours = calls(wrap).stream().filter(c -> c.owner.startsWith("raccoonman/")).map(c -> c.owner + "." + c.name).toList();
		assertTrue(ours.contains("raccoonman/reterraforged/world/worldgen/structure/StrongholdRingLookup.forRings"), ours.toString());
		assertTrue(ours.stream().allMatch(c -> c.endsWith(".forRings") || c.endsWith(".generatorContext")), "the ring search asks more of the mod: " + ours);
		assertTrue(!wrap.desc.contains("Lnet/minecraft/") && calls(wrap).stream().noneMatch(c -> c.owner.startsWith("net/minecraft/")),
			"it does not ask which structure set is placed, so a set of any mod takes the terrain");

		ClassNode watchdog = read("MixinServerWatchdog");
		MethodNode grace = method(watchdog, "reterraforged$landmassWaitsAreNoHang", "(JJ)J");
		String modify = annotations(grace);
		assertTrue(modify.contains("ModifyExpressionValue") && modify.contains("run") && modify.contains("Lnet/minecraft/Util;getNanos()J"), modify);
		assertEquals(List.of("raccoonman/reterraforged/server/ExplorationHooks.watchdogGrace"),
			calls(grace).stream().filter(c -> c.owner.startsWith("raccoonman/")).map(c -> c.owner + "." + c.name).toList());
		assertTrue(calls(grace).stream().noneMatch(c -> c.owner.startsWith("raccoonman/") && !c.name.equals("watchdogGrace")));

		// Neither names a hydrology class: with REALISTIC off they load none.
		for (String hook : List.of("MixinChunkGeneratorStructureState", "MixinServerWatchdog")) {
			byte[] bytes;
			try (InputStream input = FluvialBindingHookShapeTest.class.getResourceAsStream("/raccoonman/reterraforged/mixin/" + hook + ".class")) {
				bytes = input.readAllBytes();
			}
			String constants = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
			assertFalse(constants.contains("raccoonman/reterraforged/world/worldgen/hydrology/") || constants.contains("raccoonman/reterraforged/world/worldgen/cell/fluvial/"), hook);
		}

		// The random state puts the ring lookup into the context it made only past the check that it binds an overlay.
		ClassNode state = read("MixinRandomState");
		MethodNode installs = state.methods.stream().filter(m -> java.util.Arrays.stream(m.instructions.toArray()).anyMatch(node -> node instanceof org.objectweb.asm.tree.TypeInsnNode type
			&& type.getOpcode() == org.objectweb.asm.Opcodes.NEW && type.desc.equals("raccoonman/reterraforged/world/worldgen/structure/StrongholdRingLookup"))).findFirst()
			.orElseThrow(() -> new AssertionError("no StrongholdRingLookup is made"));
		AbstractInsnNode[] code = installs.instructions.toArray();
		int made = -1, put = -1, nullCheck = -1, context = -1;
		for (int i = 0; i < code.length; i++) {
			if (code[i] instanceof MethodInsnNode call && call.owner.equals(CONTEXT) && call.name.equals("makeCached")) {
				context = i;
			}
			if (context >= 0 && nullCheck < 0 && (code[i].getOpcode() == org.objectweb.asm.Opcodes.IFNULL || code[i].getOpcode() == org.objectweb.asm.Opcodes.IFNONNULL)) {
				nullCheck = i;
			}
			if (made < 0 && code[i] instanceof org.objectweb.asm.tree.TypeInsnNode type && type.getOpcode() == org.objectweb.asm.Opcodes.NEW
				&& type.desc.endsWith("/StrongholdRingLookup")) {
				made = i;
			}
			if (made >= 0 && put < 0 && code[i] instanceof FieldInsnNode field && field.owner.equals(CONTEXT) && field.name.equals("lookup")
				&& field.getOpcode() == org.objectweb.asm.Opcodes.PUTFIELD) {
				put = i;
			}
		}
		assertTrue(context >= 0 && nullCheck > context && made > nullCheck && put > made, "make the context, check the overlay, then replace its lookup: " + context + " "
			+ nullCheck + " " + made + " " + put);
	}

	@Test
	void theWatchdogMixinIsADedicatedServersAndTheRingMixinEveryones() throws Exception {
		String config;
		try (InputStream input = FluvialBindingHookShapeTest.class.getResourceAsStream("/reterraforged-common.mixins.json")) {
			config = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
		}
		com.google.gson.JsonObject json = com.google.gson.JsonParser.parseString(config).getAsJsonObject();
		java.util.function.Function<String, List<String>> list = key -> json.has(key) ? json.getAsJsonArray(key).asList().stream().map(e -> e.getAsString()).toList() : List.of();
		assertEquals(List.of("MixinServerWatchdog"), list.apply("server"));
		assertTrue(list.apply("mixins").contains("MixinChunkGeneratorStructureState"));
		assertFalse(list.apply("mixins").contains("MixinServerWatchdog") || list.apply("client").contains("MixinServerWatchdog"));
	}

	@Test
	void closingTheChunkMapWithdrawsTheRegistrationBeforeClosingTheContext() throws Exception {
		MethodNode terminal = method(read("MixinChunkMap"), "reterraforged$closeGeneratorContext", "(");
		assertTrue(terminal.tryCatchBlocks.stream().anyMatch(block -> block.type == null), "vanilla close failure still releases our context");
		assertTrue(calls(terminal).stream().anyMatch(call -> call.name.equals("closeGeneratorContext")));
		MethodNode close = method(read("MixinRandomState"), "reterraforged$RTFRandomState$closeGeneratorContext", "()V");
		List<String> methods = calls(close).stream().map(call -> call.name).toList();
		assertTrue(methods.indexOf(UNBIND) >= 0 && methods.indexOf("closeQuietly") > methods.indexOf(UNBIND),
				"withdraw the registration before closing the context");
	}
}
