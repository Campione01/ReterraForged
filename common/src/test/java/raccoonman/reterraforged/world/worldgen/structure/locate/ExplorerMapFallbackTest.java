package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.WorldGenContext;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.SyntheticOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.structure.CartographerMap;
import raccoonman.reterraforged.world.worldgen.structure.CartographyWork;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview.PaintProgress;
import sun.misc.Unsafe;

class ExplorerMapFallbackTest {
	private static final MapId ID = new MapId(17);
	private static final MapId CHILD = new MapId(18);
	private static RandomSpreadStructurePlacement placement;
	private static ChunkPos first;
	private static ChunkPos cold;
	private static MappedRegistry<Biome> palette;
	private static RegistryAccess structures;
	private static Holder<Structure> treasure;
	private static RegistryAccess registries;
	private static BiomeManager biomes;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		placement = new RandomSpreadStructurePlacement(32, 8, RandomSpreadType.LINEAR, 101);
		first = placement.getPotentialStructureChunk(42, 0, 0);
		cold = placement.getPotentialStructureChunk(42, -32, -32);
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		var vanilla = VanillaRegistries.createLookup();
		var starts = new MappedRegistry<Structure>(Registries.STRUCTURE, Lifecycle.stable());
		treasure = starts.register(BuiltinStructures.BURIED_TREASURE, vanilla.lookupOrThrow(Registries.STRUCTURE)
			.getOrThrow(BuiltinStructures.BURIED_TREASURE).value(), RegistrationInfo.BUILT_IN);
		structures = new RegistryAccess.ImmutableRegistryAccess(List.of(starts)).freeze();
		palette = registry;
		var ocean = vanilla.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.OCEAN);
		var water = registry.register(Biomes.OCEAN, ocean.value(), RegistrationInfo.BUILT_IN);
		registry.register(Biomes.PLAINS, vanilla.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		registry.freeze();
		registry.bindTags(Map.of(BiomeTags.WATER_ON_MAP_OUTLINES, List.of(water)));
		biomes = new BiomeManager((x, y, z) -> water, 42);
	}

	@Test
	void disabledServiceFinishesReloadedSearchPreviewAndLockedChild() throws Exception {
		var level = level();
		var maps = search();
		level.candidates = true;
		maps.step(ID, level);
		assertNull(StructureLocateService.get(level));
		assertEquals(0, level.searches);
		var accounting = new LocateTickAccounting(0, level.clock::get);
		try (var scope = accounting.open()) {
			level.clock.set(4_000_000);
			var budget = new LocateBudget(accounting, level.clock::get);
			assertEquals(1_000_000, budget.deadline - level.clock.get());
			level.recovery.drain(budget);
			assertEquals(List.of(first), level.probes);
			assertFalse(budget.hasTime());
			assertEquals(5_000_000, accounting.snapshot().nanos());
		}
		accounting.advanceTo(1);
		try (var scope = accounting.open()) {
			level.recovery.drain(new LocateBudget(accounting, level.clock::get));
			assertEquals(List.of(first, cold), level.probes);
			assertEquals(0, level.tickets);
		}
		TestDeadlines.await(() -> {
			level.drain();
			return level.future != null;
		}, 5, TimeUnit.SECONDS, "waiting for the single cold candidate ticket");
		assertEquals(1, level.tickets);
		assertFalse(level.future.isDone());
		level.drain();
		maps.step(ID, level);
		assertEquals(1, level.tickets);
		assertTrue(level.data.isEmpty());

		var chunk = chunk(cold);
		var pieces = new PiecesContainer(List.of(new BuriedTreasurePieces.BuriedTreasurePiece(cold.getWorldPosition())));
		var start = new StructureStart(treasure.value(), cold, 0, pieces);
		chunk.setStartForStructure(treasure.value(), start);
		level.future.complete(ChunkResult.of(chunk));
		TestDeadlines.await(() -> {
			level.drain();
			maps.step(ID, level);
			return level.getMapData(ID) != null;
		}, 5, TimeUnit.SECONDS, "waiting for the saved map target");
		assertEquals(1, start.getReferences());
		assertEquals(1, level.searches);
		assertEquals(List.of(first, cold), level.probes);
		set(net.minecraft.server.MinecraftServer.class, level.getServer(), "tickCount", 3);
		level.drain();
		assertEquals(0, level.tickets);
		var saved = maps.save(new CompoundTag(), registries);
		var entries = saved.getList("Maps", Tag.TAG_COMPOUND);
		assertEquals("PREVIEW", entries.getCompound(0).getString("State"));
		var child = entries.getCompound(0).copy();
		child.putInt("Id", CHILD.id());
		child.putString("State", "DERIVE");
		child.putInt("Parent", ID.id());
		child.putString("Operation", "LOCK");
		entries.add(child);
		var reloaded = PendingExplorerMaps.load(saved, registries);
		var parent = level.getMapData(ID);
		parent.setColor(2, 2, (byte) 77);
		reloaded.step(CHILD, level);
		assertNull(level.getMapData(CHILD));
		for (int i = 0; i < 100 && !reloaded.save(new CompoundTag(), registries).getList("Maps", Tag.TAG_COMPOUND).isEmpty(); i++) {
			reloaded.step(ID, level);
			reloaded.step(CHILD, level);
		}
		assertEquals(1, level.searches);
		assertEquals(77, parent.colors[258]);
		assertNotEquals(0, parent.colors[260]);
		assertNotNull(level.getMapData(CHILD));
		assertTrue(level.getMapData(CHILD).locked);
		assertArrayEquals(parent.colors, level.getMapData(CHILD).colors);
		assertEquals(2, reloaded.save(new CompoundTag(), registries).getList("Results", Tag.TAG_COMPOUND).size());
	}

	@Test
	void directBackendHitIsAdoptedOnceByParentAndLockedChild() throws Exception {
		var level = level();
		var direct = new BlockPos(407, 63, -215);
		level.direct = direct;
		var saved = search().save(new CompoundTag(), registries);
		var entries = saved.getList("Maps", Tag.TAG_COMPOUND);
		var child = entries.getCompound(0).copy();
		child.putInt("Id", CHILD.id());
		child.putString("State", "DERIVE");
		child.putInt("Parent", ID.id());
		child.putString("Operation", "LOCK");
		entries.add(child);
		var maps = PendingExplorerMaps.load(saved, registries);
		maps.step(ID, level);
		level.drain();
		level.drain();
		assertEquals(1, level.searches);
		assertEquals(0, level.references);
		maps.step(ID, level);
		assertNotNull(level.getMapData(ID));
		for (int i = 0; i < 100 && level.getMapData(CHILD) == null; i++) {
			maps.step(ID, level);
			maps.step(CHILD, level);
		}
		assertTrue(level.getMapData(CHILD).locked);
		var results = maps.save(new CompoundTag(), registries).getList("Results", Tag.TAG_COMPOUND);
		assertEquals(2, results.size());
		for (int i = 0; i < results.size(); i++) assertEquals(direct.asLong(), results.getCompound(i).getLong("Target"));
		assertEquals(2, level.searches); // Read-only discovery, then the backend claim.
		assertEquals(1, level.references);
		assertTrue(level.probes.isEmpty());
	}

	@Test
	void directWarmupDoesNotConsumeAReferenceOrReuseASkipKnownClaim() throws Exception {
		var level = level();
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, BlockPos.ZERO, 50, true);
		level.direct = first.getWorldPosition();
		level.recovery.warm(query, 1);
		level.drain();
		assertEquals(0, level.references);
		var one = level.recovery.request(query, () -> { });
		var two = level.recovery.request(query, () -> { });
		level.drain();
		assertEquals(level.direct, level.recovery.claim(one).target().position());
		assertEquals(StructureLocateService.Status.CANCELLED, level.recovery.claim(one).status());
		assertEquals(StructureLocateService.Status.PENDING, level.recovery.peek(two).status());
		level.direct = cold.getWorldPosition();
		level.drain();
		assertEquals(level.direct, level.recovery.claim(two).target().position());
		assertEquals(2, level.references);
	}

	/** Whole landmasses would be computed for maps that nobody may ever buy. */
	@Test
	void landIsComputedForMapsOnlyWhereSomebodyAsksOrAVillagerMayLookAhead() throws Exception {
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, BlockPos.ZERO, 50, true);
		var rivers = new Undecided();
		var level = level(rivers);
		level.candidates = true;
		level.recovery.warm(query, 1);
		for (int i = 0; i < 20; i++) level.drain();
		assertEquals(0, level.searches, "a player who walks by");

		assertNotNull(level.recovery.prefetch(query));
		TestDeadlines.await(() -> {
			level.drain();
			return !rivers.requests.isEmpty();
		}, 5, TimeUnit.SECONDS, "a villager that is about to offer a map");
		assertEquals(Set.of(FluvialOverlay.Priority.IDLE), Set.copyOf(rivers.requests));

		level.recovery.request(query, () -> { });
		TestDeadlines.await(() -> {
			level.drain();
			return rivers.requests.contains(FluvialOverlay.Priority.START_AHEAD);
		}, 5, TimeUnit.SECONDS, "a player who opens the trades");
	}

	@Test
	void aVillagerLooksNoFurtherWhileIdleGenerationIsOff() throws Exception {
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, BlockPos.ZERO, 50, true);
		var rivers = new Undecided();
		var level = level(rivers);
		level.candidates = true;
		var before = level.recovery.prefetch(query);
		assertTrue(level.recovery.prefetchActive(before));
		rivers.looksAhead = false;
		assertNull(level.recovery.prefetch(query));
		for (int i = 0; i < 20; i++) level.drain();
		assertFalse(level.recovery.prefetchActive(before), "the villager may be too far from any player to give it up");
		assertEquals(0, rivers.questions.get());
		assertTrue(rivers.requests.isEmpty());

		level.recovery.request(query, () -> { });
		TestDeadlines.await(() -> {
			level.drain();
			return rivers.requests.contains(FluvialOverlay.Priority.START_AHEAD);
		}, 5, TimeUnit.SECONDS, "a player who opens the trades");
	}

	/** Rivers of which nothing is computed yet. */
	private static final class Undecided implements FluvialOverlay, FluvialOverlay.Lazy {
		final Queue<Priority> requests = new ConcurrentLinkedQueue<>();
		final AtomicInteger questions = new AtomicInteger();
		volatile boolean looksAhead = true;

		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell cell, float x, float z) { }
		@Override public boolean compose(Cell cell, float x, float z) { return false; }
		@Override public boolean ready(int minX, int minZ, int maxX, int maxZ) { return false; }
		@Override public void request(int minX, int minZ, int maxX, int maxZ, Priority priority) { this.requests.add(priority); }
		@Override public boolean looksAhead() { return this.looksAhead; }

		@Override
		public RangeStatus classifyRange(int minX, int minZ, int maxX, int maxZ) {
			this.questions.incrementAndGet();
			return RangeStatus.NEEDS_PREPARATION;
		}
	}

	@Test
	void directAnswersConsumeNothingBeforeClaimAcrossCancelReloadAndSave() throws Exception {
		var level = level();
		var service = level.recovery;
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, BlockPos.ZERO, 50, true);
		level.direct = first.getWorldPosition();
		var cancelled = service.request(query, () -> { });
		level.drain();
		assertEquals(StructureLocateService.Status.FOUND, service.peek(cancelled).status());
		assertEquals(StructureLocateService.Status.PENDING, service.claim(cancelled, target -> false).status());
		service.cancel(cancelled);
		assertEquals(StructureLocateService.Status.CANCELLED, service.claim(cancelled).status());
		assertEquals(0, level.references);

		var invalidated = service.request(query, () -> { });
		level.drain();
		assertEquals(StructureLocateService.Status.FOUND, service.peek(invalidated).status());
		service.resourcesReloaded();
		level.drain();
		assertEquals(StructureLocateService.Status.CANCELLED, service.claim(invalidated).status());
		assertEquals(0, level.references);

		var maps = search();
		maps.step(ID, level);
		level.drain();
		var saved = maps.save(new CompoundTag(), registries);
		assertEquals("SEARCH", saved.getList("Maps", Tag.TAG_COMPOUND).getCompound(0).getString("State"));
		service.close();
		assertEquals(0, level.references);
		var restored = PendingExplorerMaps.load(saved, registries);
		var next = level();
		next.direct = level.direct;
		restored.step(ID, next);
		next.drain();
		assertEquals(0, next.references);
		next.direct = cold.getWorldPosition();
		restored.step(ID, next);
		assertEquals(1, next.references);
		var entry = restored.save(new CompoundTag(), registries).getList("Maps", Tag.TAG_COMPOUND).getCompound(0);
		assertEquals(next.direct.asLong(), entry.getLong("Target"));
	}

	@Test
	void sharedNotificationDoesNotMergeIndependentHandles() throws Exception {
		var level = level();
		level.direct = first.getWorldPosition();
		var service = level.recovery;
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, BlockPos.ZERO, 50, false);
		Runnable callback = () -> { };
		var firstOwner = service.request(query, callback);
		var secondOwner = service.request(query, callback);
		service.cancel(firstOwner);
		assertEquals(StructureLocateService.Status.CANCELLED, service.peek(firstOwner).status());
		assertEquals(StructureLocateService.Status.PENDING, service.peek(secondOwner).status());
		var thirdOwner = service.request(query, callback);
		level.drain();
		assertEquals(StructureLocateService.Status.FOUND, service.claim(secondOwner).status());
		assertEquals(StructureLocateService.Status.CANCELLED, service.claim(secondOwner).status());
		assertEquals(StructureLocateService.Status.FOUND, service.claim(thirdOwner).status());
		assertEquals(0, level.references);
	}

	@Test
	void closingInvalidatesFoundHandles() throws Exception {
		var level = level();
		level.direct = first.getWorldPosition();
		var service = level.recovery;
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, BlockPos.ZERO, 50, false);
		var request = service.request(query, () -> { });
		level.drain();
		assertEquals(StructureLocateService.Status.FOUND, service.peek(request).status());
		service.close();
		assertEquals(StructureLocateService.Status.CANCELLED, service.peek(request).status());
		assertEquals(StructureLocateService.Status.CANCELLED, service.progress(request).status());
		assertEquals(StructureLocateService.Status.CANCELLED, service.claim(request).status());
	}

	@Test
	void sixteenNaturalWaitsLeaveRoomForAReadySeventeenthMap() throws Exception {
		var level = level();
		level.candidates = true;
		level.denyPreview = true;
		var maps = new PendingExplorerMaps();
		for (int i = 1; i <= 17; i++) {
			var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, new BlockPos(i * 512, 0, 0), 0, true);
			maps.rememberSearch(new MapId(i), Level.OVERWORLD, query, (byte) 1, MapDecorationTypes.RED_X, new ItemStack(Items.MAP));
		}
		var restored = PendingExplorerMaps.load(maps.save(new CompoundTag(), registries), registries);
		for (int i = 1; i <= 16; i++) restored.step(new MapId(i), level);
		var next = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, new BlockPos(17 * 512, 0, 0), 0, true);
		assertFalse(level.recovery.canRequestMap(next));
		TestDeadlines.await(() -> {
			level.drain();
			return level.denials == 16;
		}, 5, TimeUnit.SECONDS, "waiting for sixteen passive candidates");
		assertTrue(level.recovery.canRequestMap(next));
		var ready = placement.getPotentialStructureChunk(42, 17 * 32, 0);
		level.natural = withTreasure(ready);
		restored.step(ID, level);
		TestDeadlines.await(() -> {
			level.drain();
			restored.step(ID, level);
			return level.getMapData(ID) != null;
		}, 5, TimeUnit.SECONDS, "ready seventeenth map");
		assertEquals(1, level.natural.getStartForStructure(treasure.value()).getReferences());
		assertEquals(16, level.denials);
		assertEquals(0, level.tickets);
		assertNull(level.future);

		level.natural = withTreasure(placement.getPotentialStructureChunk(42, 32, 0));
		for (int i = 0; i < 40; i++) level.drain();
		restored.step(new MapId(1), level);
		assertNotNull(level.getMapData(new MapId(1)));
		assertEquals(17, level.searches);
		assertEquals(16, level.denials);
	}

	private static ProtoChunk withTreasure(ChunkPos position) {
		var chunk = chunk(position);
		var pieces = new PiecesContainer(List.of(new BuriedTreasurePieces.BuriedTreasurePiece(position.getWorldPosition())));
		chunk.setStartForStructure(treasure.value(), new StructureStart(treasure.value(), position, 0, pieces));
		return chunk;
	}

	@Test
	void deniedPreviewOnlyObservesNaturalStartsAtLowFrequency() throws Exception {
		var level = level();
		level.candidates = true;
		level.denyPreview = true;
		var maps = search();
		maps.step(ID, level);
		TestDeadlines.await(() -> {
			level.drain();
			return level.denials > 0;
		}, 5, TimeUnit.SECONDS, "waiting for preview refusal");
		assertEquals(List.of(first, cold), level.probes);
		int checks = level.presenceChecks;
		for (int i = 0; i < 19; i++) level.drain();
		assertEquals(checks, level.presenceChecks);
		assertEquals(List.of(first, cold), level.probes);
		level.drain();
		assertEquals(List.of(first, cold, cold), level.probes);
		maps.step(ID, level);
		assertTrue(level.data.isEmpty());

		level.natural = withTreasure(cold);
		var start = level.natural.getStartForStructure(treasure.value());
		for (int i = 0; i < 20; i++) level.drain();
		maps.step(ID, level);
		assertNotNull(level.getMapData(ID));
		assertEquals(1, start.getReferences());
		assertEquals(1, level.denials);
		assertEquals(0, level.tickets);
		assertNull(level.future);
	}

	@Test
	void previewKeepsTheAsyncQueueAndResumesAnExistingCursorWhenDisabled() throws Exception {
		var level = level();
		level.service = new Service();
		var map = MapItemSavedData.createFresh(0, 0, (byte) 1, true, true, Level.OVERWORLD);
		var preview = new ExplorerMapPreview();
		var cursor = new Cursor();
		assertFalse(preview.completeOrQueue(level, map, cursor));
		assertEquals(0, cursor.pixel);
		assertSame(level.service, level.work.service());
		cursor.pixel = 259;
		level.service = null;
		for (int i = 0; i < 100 && !preview.completeOrQueue(level, map, cursor); i++) {
			assertTrue(cursor.pixel >= 259);
		}
		assertEquals(PaintProgress.COMPLETE, cursor.pixel);
		assertEquals(0, map.colors[258]);
		assertNotEquals(0, map.colors[260]);
	}

	@Test
	void incompleteBackendRetainsTheQueryAndOnlyACompletedMissRestoresTheMap() throws Exception {
		var level = level();
		var maps = search();
		var saved = maps.save(new CompoundTag(), registries);
		level.incomplete = true;
		maps.step(ID, level);
		level.drain();
		assertFalse(HydrologySearch.active());
		assertEquals(saved, maps.save(new CompoundTag(), registries));
		level.incomplete = false;
		level.drain();
		maps.step(ID, level);
		assertEquals(2, level.searches);
		var original = maps.resolveStack(PendingExplorerMaps.pendingStack(ID), level);
		assertTrue(original.is(Items.MAP));
		assertEquals(3, original.getCount());
	}

	@Test
	void aBudgetSpentInsideADrainLosesNothingAndALaterDrainRestoresTheMap() throws Exception {
		var level = level();
		var maps = search();
		var saved = maps.save(new CompoundTag(), registries);
		level.incomplete = true;
		maps.step(ID, level);
		level.drain();
		assertEquals(1, level.searches);
		level.incomplete = false;
		// The backend call uses more than the whole tick allowance, so the drain stops right after the capture.
		level.spend = 6_000_000;
		var budget = new LocateBudget(null, level.clock::get);
		level.recovery.drain(budget);
		assertFalse(budget.hasTime());
		assertEquals(2, level.searches);
		maps.step(ID, level);
		assertEquals(saved, maps.save(new CompoundTag(), registries));
		assertTrue(maps.resolveStack(PendingExplorerMaps.pendingStack(ID), level).is(Items.FILLED_MAP));
		level.spend = 0;
		level.drain();
		maps.step(ID, level);
		assertEquals(2, level.searches);
		var original = maps.resolveStack(PendingExplorerMaps.pendingStack(ID), level);
		assertTrue(original.is(Items.MAP));
		assertEquals(3, original.getCount());
	}

	@Test
	void enabledServiceKeepsPendingAndClaimsExhaustionWithoutSyncSearch() throws Exception {
		var level = level();
		level.service = new Service();
		var maps = search();
		var saved = maps.save(new CompoundTag(), registries);
		maps.step(ID, level);
		assertEquals(saved, maps.save(new CompoundTag(), registries));
		level.service.status = StructureLocateService.Status.EXHAUSTED;
		maps.step(ID, level);
		assertTrue(maps.resolveStack(PendingExplorerMaps.pendingStack(ID), level).is(Items.MAP));
		assertEquals(0, level.searches);
		assertEquals(1, level.service.claims);
	}

	private static PendingExplorerMaps search() {
		var maps = new PendingExplorerMaps();
		var query = new StructureLocateService.Query(StructureTags.ON_TREASURE_MAPS, BlockPos.ZERO, 50, true);
		maps.rememberSearch(ID, Level.OVERWORLD, query, (byte) 1, MapDecorationTypes.RED_X, new ItemStack(Items.MAP, 3));
		return PendingExplorerMaps.load(maps.save(new CompoundTag(), registries), registries);
	}

	private static final class Cursor implements PaintProgress {
		int pixel = UNSTARTED;
		@Override public int reterraforged$previewPixel() { return this.pixel; }
		@Override public void reterraforged$setPreviewPixel(int pixel) { this.pixel = pixel; }
	}

	private static final class Service implements StructureLocateService {
		Status status = Status.PENDING;
		int claims;
		@Override public void warm(Query query, int desired) { }
		@Override public void drainCompleted() { }
		@Override public void cancel(Request request) { }
		@Override public Request request(Query query, Runnable notification) { return new Request() { }; }
		@Override public Claim peek(Request request) { return new Claim(this.status, null); }
		@Override public Claim claim(Request request, Predicate<Target> accept) { this.claims++; return this.peek(request); }
	}

	private static ProtoChunk chunk(ChunkPos pos) {
		return new ProtoChunk(pos, UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), palette, null);
	}

	private static final class TestLevel extends ServerLevel implements StructureLocateService.Host, CartographerMap.LevelHost,
			LocateChunkAccess, LocateChunkPresence.Host {
		Service service;
		CartographyWork work;
		Map<MapId, MapItemSavedData> data;
		boolean incomplete;
		boolean candidates;
		BlockPos direct;
		int references;
		boolean denyPreview;
		int denials;
		int presenceChecks;
		ChunkAccess natural;
		int searches;
		int tickets;
		List<ChunkPos> probes;
		AtomicLong clock;
		long spend;
		LevelStructureLocateService recovery;
		CompletableFuture<ChunkResult<ChunkAccess>> future;

		void drain() {
			this.recovery.drain(new LocateBudget(null, this.clock::get));
		}

		@Override public LevelStructureLocateService reterraforged$mapRecovery(boolean create) { return this.recovery; }
		@Override public long getSeed() { return 42; }
		@Override public long getGameTime() { return 0; }
		@Override public RegistryAccess registryAccess() { return structures; }
		@Override public StructureManager structureManager() {
			return new StructureManager(null, null, null) {
				@Override public void addReference(StructureStart start) { references++; start.addReference(); }
			};
		}

		@Override public LocateChunkPresence reterraforged$locateChunkPresence() {
			this.presenceChecks++;
			return null;
		}
		@Override public ChunkAccess reterraforged$readyPreviewBiomes(int x, int z) { throw new AssertionError(); }
		@Override public ChunkAccess reterraforged$readyLocateStarts(ChunkPos chunk) {
			this.clock.addAndGet(1_000_000);
			this.probes.add(chunk);
			if (this.natural != null && chunk.equals(this.natural.getPos())) return this.natural;
			return chunk.equals(first) ? chunk(first) : null;
		}
		@Override public void reterraforged$addLocateTicket(ChunkPos chunk, long id) {
			assertFalse(this.denyPreview);
			assertEquals(cold, chunk);
			assertEquals(1, ++this.tickets);
		}
		@Override public void reterraforged$removeLocateTicket(ChunkPos chunk, long id) {
			assertEquals(cold, chunk);
			assertEquals(0, --this.tickets);
		}
		@Override public CompletableFuture<ChunkResult<ChunkAccess>> reterraforged$locateStarts(ChunkPos chunk) {
			assertEquals(cold, chunk);
			assertEquals(1, this.tickets);
			assertNull(this.future);
			return this.future = new CompletableFuture<>();
		}

		private TestLevel() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }
		@Override public StructureLocateService reterraforged$structureLocateService() { return this.service; }
		@Override public CartographyWork reterraforged$cartographyWork() { return this.work; }
		@Override public BiomeManager getBiomeManager() { return biomes; }
		@Override public MapItemSavedData getMapData(MapId id) { return this.data.get(id); }
		@Override public void setMapData(MapId id, MapItemSavedData data) { this.data.put(id, data); }

		@Override
		public BlockPos findNearestMapStructure(TagKey<Structure> destination, BlockPos origin, int radius, boolean skipKnown) {
			assertTrue(LevelStructureLocateService.capturing(this, origin, radius, skipKnown));
			assertFalse(HydrologySearch.isCommand());
			if (this.incomplete) {
				this.searches++;
				HydrologySearch.skip();
			}
			if (this.candidates) {
				assertTrue(LevelStructureLocateService.capture(this, origin, radius, skipKnown, Map.of(placement, Set.of(treasure)), 42));
			}
			this.searches++;
			this.clock.addAndGet(this.spend);
			if (this.direct != null && skipKnown) this.references++;
			return this.direct;
		}
	}

	private static TestLevel level() throws Exception {
		return level(new SyntheticOverlay(SyntheticOverlay.Mode.MASK_ONLY, 0, 0, new Levels(384, 63)));
	}

	private static TestLevel level(FluvialOverlay overlay) throws Exception {
		var field = Unsafe.class.getDeclaredField("theUnsafe");
		field.setAccessible(true);
		var unsafe = (Unsafe) field.get(null);
		var level = (TestLevel) unsafe.allocateInstance(TestLevel.class);
		var cache = (ServerChunkCache) unsafe.allocateInstance(ServerChunkCache.class);
		var chunks = (ChunkMap) unsafe.allocateInstance(ChunkMap.class);
		var generator = (NoiseBasedChunkGenerator) unsafe.allocateInstance(NoiseBasedChunkGenerator.class);
		set(ChunkMap.class, chunks, "worldGenContext", new WorldGenContext(level, generator, null, null, null));
		set(ServerChunkCache.class, cache, "chunkMap", chunks);
		set(ServerLevel.class, level, "chunkSource", cache);
		set(ServerLevel.class, level, "server", unsafe.allocateInstance(DedicatedServer.class));
		set(Level.class, level, "dimension", Level.OVERWORLD);
		level.data = new HashMap<>();
		level.work = new CartographyWork();
		level.probes = new ArrayList<>();
		level.clock = new AtomicLong();
		level.recovery = new LevelStructureLocateService(level, (GeneratorContext) unsafe.allocateInstance(GeneratorContext.class),
			overlay, level, ring -> List.of(), null, (world, chunk) -> {
				if (!level.denyPreview) return RoadWeaverPreview.begin(world, chunk);
				level.denials++;
				return null;
			});
		return level;
	}

	private static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
		var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}
}
