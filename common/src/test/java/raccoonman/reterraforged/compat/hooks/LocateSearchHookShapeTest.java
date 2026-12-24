package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import raccoonman.reterraforged.world.worldgen.HydrologySearch;

class LocateSearchHookShapeTest {
	private static final String WRAP_METHOD = "Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;";
	private static final String WRAP_OPERATION = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;";
	private static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
	private static final String CALLBACK = "org/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable";
	private static final String OPERATION = "com/llamalad7/mixinextras/injector/wrapoperation/Operation";
	private static final String WORLDGEN = "raccoonman/reterraforged/world/worldgen/";
	private static final String SEARCH = Type.getInternalName(HydrologySearch.class);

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
	void theCommandGivesItsSearchAwayOnlyAfterTheScopeThatTakesItOverHasClosed() throws Exception {
		var command = hook("MixinLocateCommand", "reportIncompleteStructureSearch");
		int open = callIndex(command, SEARCH, "open");
		assertTrue(((MethodInsnNode) command.instructions.get(open)).desc.contains("WantedStructures"));
		int game = callIndexAfter(command, OPERATION, "call", open);
		int closed = callIndexAfter(command, SEARCH + "$Scope", "close", game);
		int left = callIndexAfter(command, WORLDGEN + "structure/locate/WantedStructures", "search", closed);
		assertTrue(left < callIndex(command, WORLDGEN + "LocateSearches", "ask"));
	}

	@Test
	void theGeneratorAsksItsThreadAndNotTheWantedSetWhetherItsSearchIsTakenOver() throws Exception {
		var bound = hook("MixinChunkGenerator", "boundStructureSearch");
		int limited = callIndex(bound, SEARCH, "openSearch");
		assertTrue(callIndexAfter(bound, OPERATION, "call", callIndex(bound, SEARCH, "wanted")) < limited);
		assertFalse(hasOpcodeBetween(bound, Opcodes.INSTANCEOF, -1, limited));

		var capture = hook("MixinChunkGenerator", "captureResolvedPlacements");
		var at = assertInjects(capture, "findNearestMapStructure");
		assertEquals("Ljava/util/Map;isEmpty()Z", value(at, "target"));
		assertEquals(0, value(at, "ordinal"));
		int placed = callIndexAfter(capture, WORLDGEN + "structure/locate/WantedStructures", "placed", callIndex(capture, SEARCH, "wanted"));
		assertTrue(placed < callIndex(capture, CALLBACK, "setReturnValue"));

		String generator = "net/minecraft/world/level/chunk/ChunkGenerator";
		var vanilla = method("/" + generator + ".class", "findNearestMapStructure");
		int empty = callIndex(vanilla, "java/util/Map", "isEmpty");
		assertTrue(callIndex(vanilla, generator + "StructureState", "getPlacementsForStructure") < empty, "all placements are known");
		assertTrue(empty < callIndex(vanilla, generator, "getNearestGeneratedStructure"), "and none was searched");
	}

	@Test
	void aSearchBesideTheServerThreadNeitherWaitsForAChunkNorAsksForIt() throws Exception {
		var guard = hook("MixinServerChunkCache", "readReadySearchChunk");
		assertEquals("HEAD", value(assertInjects(guard, "getChunk"), "value"));
		int active = callIndex(guard, SEARCH, "active");
		assertTrue(callIndex(guard, "java/lang/Thread", "currentThread") < active);
		int checked = callIndexAfter(guard, SEARCH, "checkTime", active);
		int loaded = callIndexAfter(guard, "raccoonman/reterraforged/mixin/MixinServerChunkCache", "getVisibleChunkIfPresent", checked);
		assertTrue(hasOpcodeBetween(guard, Opcodes.IFEQ, checked, loaded), "only the server thread looks for a loaded chunk");
		assertTrue(callIndexAfter(guard, SEARCH, "requireReady", loaded) < callIndex(guard, SEARCH, "skip"), "and nobody gets another one");
	}

	@Test
	void theLandIsReadWithoutTheTileOfTheChunk() throws Exception {
		String tiles = WORLDGEN + "densityfunction/tile/TileCache";
		var terrain = method("/raccoonman/reterraforged/mixin/MixinNoiseChunk.class", "NoiseChunk");
		int land = callIndex(terrain, SEARCH, "readsLand");
		int queued = callIndex(terrain, tiles, "queueAtChunk");
		assertTrue(hasOpcodeBetween(terrain, Opcodes.IFNE, land, queued));
		assertTrue(queued < callIndex(terrain, tiles, "provideAtChunk"));

		var treasure = hook("MixinStructure", "treasureBiomes");
		int read = callIndexAfter(treasure, WORLDGEN + "cell/heightmap/WorldLookup", "applyCell", callIndex(treasure, SEARCH, "readsLand"));
		assertTrue(hasOpcodeBetween(treasure, Opcodes.ARETURN, read, callIndex(treasure, tiles, "provideAtChunk")));
	}

	@Test
	void aColumnThatIsOnlyLookedUpMeetsNoStructureRule() throws Exception {
		var rules = method("/raccoonman/reterraforged/mixin/MixinStructure.class", "isValidBiome");
		assertEquals("HEAD", value(assertInjects(rules, "isValidBiome"), "value"));
		int column = callIndex(rules, WORLDGEN + "structure/locate/StructureLocate", "asksForColumn");
		assertTrue(hasOpcodeBetween(rules, Opcodes.RETURN, column, callIndex(rules, "net/minecraft/core/RegistryAccess", "lookupOrThrow")));
	}

	@Test
	void theServerServesItsSearchesEveryTickAndEndsThemBeforeItStops() throws Exception {
		String searches = WORLDGEN + "LocateSearches";
		var service = hook("MixinMinecraftServer", "locateSearches");
		assertTrue(hasOpcodeBetween(service, Opcodes.IFNONNULL, -1, callIndex(service, searches, "<init>")), "made once");
		var tick = hook("MixinMinecraftServer", "serviceStructureLocate");
		assertEquals("HEAD", value(assertInjects(tick, "tickChildren"), "value"));
		int maps = callIndex(tick, WORLDGEN + "structure/locate/LevelStructureLocateService", "tick");
		assertTrue(hasOpcodeBetween(tick, Opcodes.IFNULL, maps, callIndex(tick, searches, "tick")));
		var stop = hook("MixinMinecraftServer", "stopLocateSearches");
		assertEquals("HEAD", value(assertInjects(stop, "stopServer"), "value"));
		assertTrue(hasOpcodeBetween(stop, Opcodes.IFNULL, -1, callIndex(stop, searches, "close")));
	}

	@Test
	void missingServiceKeepsVanillaLootAndDolphinSearchAndAdvancesSavedQueries() throws Exception {
		String service = WORLDGEN + "structure/locate/StructureLocateService";
		var loot = hook("MixinExplorationMapFunction", "openExplorationMap");
		int get = callIndex(loot, service, "get");
		int fallback = callIndexAfter(loot, OPERATION, "call", get);
		assertTrue(fallback < callIndex(loot, service.replace("StructureLocateService", "PendingExplorerMaps"), "open"));
		var goal = "MixinDolphinSwimToTreasureGoal";
		var canUse = hook(goal, "awaitTreasure");
		int ready = callIndex(canUse, service.replace("StructureLocateService", "DolphinTreasureSearch"), "ready");
		assertTrue(hasOpcodeBetween(canUse, Opcodes.IFNULL, callIndex(canUse, service, "get"), ready));
		for (String name : List.of("consumeTreasure", "useClaimedTreasure")) {
			var hook = hook(goal, name);
			assertTrue(callIndex(hook, service, "get") < callIndex(hook, OPERATION, "call"));
		}
		var maps = read("/raccoonman/reterraforged/world/worldgen/structure/locate/PendingExplorerMaps.class");
		var search = maps.methods.stream().filter(method -> method.name.equals("search")).findFirst().orElseThrow();
		int lookup = callIndex(search, service.replace("StructureLocateService", "LevelStructureLocateService"), "forMaps");
		assertTrue(lookup < callIndex(search, service, "request"));
		assertTrue(Stream.of(search.instructions.toArray()).noneMatch(node ->
			node instanceof MethodInsnNode call && call.name.equals("findNearestMapStructure")));
	}

	private static MethodNode hook(String mixin, String name) throws Exception {
		return method("/raccoonman/reterraforged/mixin/" + mixin + ".class", "reterraforged$" + name);
	}

	private static MethodNode method(String resource, String name) throws Exception {
		return read(resource).methods.stream().filter(method -> method.name.equals(name)).findFirst().orElseThrow();
	}

	private static void assertWraps(MethodNode hook, String annotation, String target) {
		assertEquals(List.of(target), value(annotation(hook, annotation), "method"));
	}

	/** Returns the point where the hook is injected. */
	private static AnnotationNode assertInjects(MethodNode hook, String target) {
		var inject = annotation(hook, INJECT);
		assertEquals(List.of(target), value(inject, "method"));
		return (AnnotationNode) ((List<?>) value(inject, "at")).getFirst();
	}

	private static AnnotationNode annotation(MethodNode hook, String type) {
		return Stream.of(hook.visibleAnnotations, hook.invisibleAnnotations).filter(Objects::nonNull).flatMap(List::stream)
			.filter(node -> node.desc.equals(type)).findFirst().orElseThrow();
	}

	private static Object value(AnnotationNode annotation, String name) {
		int index = annotation.values.indexOf(name);
		assertTrue(index >= 0, name);
		return annotation.values.get(index + 1);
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
