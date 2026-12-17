package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import raccoonman.reterraforged.world.worldgen.HydrologySearch;

class LocateSearchHookShapeTest {
	private static final String WRAP_METHOD = "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;";
	private static final String WRAP_OPERATION = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;";

	@Test
	void automaticStructureSearchReturnsNullBeforeWritingAReference() throws Exception {
		var hook = hook("MixinChunkGenerator", "boundStructureSearch");
		assertWraps(hook, WRAP_METHOD, "findNearestMapStructure");
		int incomplete = callIndex(hook, Type.getInternalName(HydrologySearch.class), "incomplete");
		int command = callIndex(hook, Type.getInternalName(HydrologySearch.class), "isCommand");
		int reference = callIndex(hook, "raccoonman/reterraforged/mixin/MixinChunkGenerator", "tryAddReference");
		assertTrue(incomplete < command && command < reference);
		assertTrue(hasOpcodeBetween(hook, Opcodes.ACONST_NULL, command, reference));
		assertTrue(hasOpcodeBetween(hook, Opcodes.ARETURN, command, reference));
		assertSearchExceptionsShareHandler(hook);
	}

	@Test
	void abortedBiomePreviewReturnsNormallyToTheMapCaller() throws Exception {
		var preview = hook("MixinMapItem", "limitBiomePreview");
		assertWraps(preview, WRAP_METHOD, "renderBiomePreviewMap");
		var handler = assertSearchExceptionsShareHandler(preview);
		int index = preview.instructions.indexOf(handler);
		assertTrue(hasOpcodeBetween(preview, Opcodes.RETURN, index, preview.instructions.size()));

		var vanilla = read("/net/minecraft/world/item/MapItem.class").methods.stream()
			.filter(method -> method.name.equals("renderBiomePreviewMap")).findFirst().orElseThrow();
		int sampling = callIndex(vanilla, "net/minecraft/server/level/ServerLevel", "getBiome");
		int painting = callIndex(vanilla, "net/minecraft/world/level/saveddata/maps/MapItemSavedData", "setColor");
		assertTrue(sampling < painting);
	}

	@Test
	void locateCommandsCatchTheSearchLimitsAndCreateCommandErrors() throws Exception {
		for (String kind : List.of("Biome", "Structure")) {
			var hook = hook("MixinLocateCommand", "reportIncomplete" + kind + "Search");
			assertWraps(hook, WRAP_OPERATION, "locate" + kind);
			var handler = assertSearchExceptionsShareHandler(hook);
			int create = callIndexAfter(hook, "com/mojang/brigadier/exceptions/SimpleCommandExceptionType",
				"create", hook.instructions.indexOf(handler));
			assertTrue(hasOpcodeBetween(hook, Opcodes.ATHROW, create, hook.instructions.size()));
		}
	}

	@Test
	void missingServiceKeepsVanillaLootAndDolphinSearchAndAdvancesSavedQueries() throws Exception {
		String service = "raccoonman/reterraforged/world/worldgen/structure/locate/StructureLocateService";
		String operation = "com/llamalad7/mixinextras/injector/wrapoperation/Operation";
		var loot = hook("MixinExplorationMapFunction", "openExplorationMap");
		int get = callIndex(loot, service, "get");
		int fallback = callIndexAfter(loot, operation, "call", get);
		assertTrue(fallback < callIndex(loot, service.replace("StructureLocateService", "PendingExplorerMaps"), "open"));
		var goal = "MixinDolphinSwimToTreasureGoal";
		var canUse = hook(goal, "awaitTreasure");
		int ready = callIndex(canUse, service.replace("StructureLocateService", "DolphinTreasureSearch"), "ready");
		assertTrue(hasOpcodeBetween(canUse, Opcodes.IFNULL, callIndex(canUse, service, "get"), ready));
		for (String name : List.of("consumeTreasure", "useClaimedTreasure")) {
			var hook = hook(goal, name);
			assertTrue(callIndex(hook, service, "get") < callIndex(hook, operation, "call"));
		}
		var maps = read("/raccoonman/reterraforged/world/worldgen/structure/locate/PendingExplorerMaps.class");
		var search = maps.methods.stream().filter(method -> method.name.equals("search")).findFirst().orElseThrow();
		int lookup = callIndex(search, service.replace("StructureLocateService", "LevelStructureLocateService"), "forMaps");
		assertTrue(lookup < callIndex(search, service, "request"));
		assertTrue(Stream.of(search.instructions.toArray()).noneMatch(node ->
			node instanceof MethodInsnNode call && call.name.equals("findNearestMapStructure")));
	}

	private static MethodNode hook(String mixin, String name) throws Exception {
		var owner = read("/raccoonman/reterraforged/mixin/" + mixin + ".class");
		return owner.methods.stream().filter(method -> method.name.equals("reterraforged$" + name)).findFirst().orElseThrow();
	}

	private static void assertWraps(MethodNode hook, String annotation, String target) {
		var wrapper = Stream.of(hook.visibleAnnotations, hook.invisibleAnnotations).filter(Objects::nonNull).flatMap(List::stream)
			.filter(node -> node.desc.equals(annotation)).findFirst().orElseThrow();
		int method = wrapper.values.indexOf("method");
		assertTrue(method >= 0);
		assertEquals(List.of(target), wrapper.values.get(method + 1));
	}

	private static ClassNode read(String resource) throws Exception {
		try (var input = LocateSearchHookShapeTest.class.getResourceAsStream(resource)) {
			assertNotNull(input, resource);
			var result = new ClassNode();
			new ClassReader(input).accept(result, 0);
			return result;
		}
	}

	private static LabelNode assertSearchExceptionsShareHandler(MethodNode hook) {
		var limit = exceptionHandler(hook, HydrologySearch.Limit.class);
		assertEquals(limit, exceptionHandler(hook, HydrologySearch.Unavailable.class));
		return limit;
	}

	private static LabelNode exceptionHandler(MethodNode hook, Class<? extends RuntimeException> type) {
		return hook.tryCatchBlocks.stream().filter(block -> Type.getInternalName(type).equals(block.type)).map(block -> block.handler)
			.findFirst().orElseThrow();
	}

	private static int callIndex(MethodNode method, String owner, String name) {
		return callIndexAfter(method, owner, name, -1);
	}

	private static int callIndexAfter(MethodNode method, String owner, String name, int after) {
		for (int i = after + 1; i < method.instructions.size(); i++) {
			if (method.instructions.get(i) instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name)) return i;
		}
		throw new AssertionError(method.name + " does not call " + name);
	}

	private static boolean hasOpcodeBetween(MethodNode method, int opcode, int after, int before) {
		for (int i = after + 1; i < before; i++) {
			if (method.instructions.get(i).getOpcode() == opcode) return true;
		}
		return false;
	}
}
