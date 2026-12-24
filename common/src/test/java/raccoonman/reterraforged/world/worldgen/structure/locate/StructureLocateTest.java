package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.placement.ConcentricRingsStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidStructure;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.compat.roadweaver.RoadWeaverPreview;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.LocateSearches;
import raccoonman.reterraforged.world.worldgen.LocateSearches.Presence;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocate.Answer;

/** Searches for structures of the game over RTF's terrain. The thread of a test stands for the server thread. */
@Timeout(value = 90 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class StructureLocateTest {
	private static final BlockPos INLAND = new BlockPos(60000, 64, 60000);
	/** In steps of a placement's spacing, as the command counts its 100. */
	private static final int RADIUS = 12;
	private static final int WHOLE_AREA = (2 * RADIUS + 1) * (2 * RADIUS + 1);

	@TempDir
	static Path folder;
	private static StructureLocateWorld world;
	private static LocateChunkPresence nothingStored;
	private static List<Holder<Structure>> villages;
	private static StructureSet villageSet;

	private final LocateSearches locate = new LocateSearches();

	@BeforeAll
	static void buildWorld() throws Exception {
		world = new StructureLocateWorld(folder);
		nothingStored = LocateChunkPresence.open(folder.resolve("region"), Runnable::run);
		villages = Stream.of(BuiltinStructures.VILLAGE_PLAINS, BuiltinStructures.VILLAGE_DESERT, BuiltinStructures.VILLAGE_SAVANNA,
			BuiltinStructures.VILLAGE_SNOWY, BuiltinStructures.VILLAGE_TAIGA).map(world::structure).toList();
		villageSet = new StructureSet(villages.stream().map(StructureSet::entry).toList(), new Spread());
	}

	@AfterAll
	static void closeWorld() throws Exception {
		world.close();
	}

	@AfterEach
	void stopServer() throws InterruptedException {
		this.locate.close();
		TestDeadlines.await(() -> world.hydrology.leases.get() == 0, 10, TimeUnit.SECONDS, "every lease is given back");
		assertEquals(Set.of(), world.tickets);
	}

	@Test
	void theGameWouldFindTheSamePlaceAndChunksAreMadeOnlyWhereHydrologyIsDecided() throws Exception {
		var portals = List.of(world.structure(BuiltinStructures.RUINED_PORTAL_STANDARD));
		var portalSet = new StructureSet(portals.getFirst(), new Spread());
		for (boolean decided : new boolean[] {true, false}) {
			world.use(villageSet, portalSet);
			world.hydrology.decided = decided;
			for (var wanted : List.of(villages, portals, List.of(villages.get(2), portals.getFirst()))) {
				world.made.clear();
				var answer = this.answer(wanted, villageSet, portalSet);
				assertNotNull(answer.found());
				assertEquals(!decided, answer.unsettled());
				assertEquals(decided, world.made.contains(new ChunkPos(answer.found().getFirst())));
				if (!decided) assertEquals(List.of(), List.copyOf(world.made));
				assertEquals(world.findAsTheGame(HolderSet.direct(wanted), INLAND, RADIUS), answer.found());
			}
			assertEquals(decided, world.hydrology.tiles.get() > 0);
		}
	}

	@Test
	void aPlaceWithoutAValidStartIsPassedOver() throws Exception {
		world.use(villageSet);
		var first = this.answer(villages, villageSet).found();
		var chunk = new ChunkPos(first.getFirst());
		world.withoutStarts.add(chunk);
		world.made.clear();
		var next = this.answer(villages, villageSet);
		assertNotEquals(first, next.found());
		assertTrue(world.made.contains(chunk));
		assertFalse(next.unsettled());
		assertEquals(world.findAsTheGame(HolderSet.direct(villages), INLAND, RADIUS), next.found());

		world.withoutStarts.clear();
		for (Set<ChunkPos> failing : List.of(world.broken, world.cancelled)) {
			failing.add(chunk);
			assertEquals(next.found(), this.answer(villages, villageSet).found());
			failing.clear();
		}
	}

	@Test
	void aStoredChunkTellsWhatStartsInIt() throws Exception {
		world.use(villageSet);
		var plains = villages.getFirst();
		// Where the search looks first.
		var place = new Spread().getPotentialStructureChunk(StructureLocateWorld.SEED, new ChunkPos(INLAND).x, new ChunkPos(INLAND).z);
		var stored = LocateChunkPresence.open(folder.resolve("region"), Runnable::run);
		stored.onStartsAvailable(place);
		int version = SharedConstants.getCurrentVersion().getDataVersion().getVersion();
		var placements = placements(List.of(plains), villageSet);

		world.stored.put(place, storedStart(plains, version, "minecraft:village_plains"));
		var known = this.answer(this.search(placements, stored, Map.of()));
		assertEquals(new Spread().getLocatePos(place), known.found().getFirst());
		assertFalse(known.unsettled());
		assertEquals(0, world.hydrology.tiles.get());

		world.stored.put(place, storedStart(plains, version, StructureStart.INVALID_START_ID));
		assertNotEquals(place, new ChunkPos(this.answer(this.search(placements, stored, Map.of())).found().getFirst()));
		assertFalse(world.made.contains(place), "a stored chunk is not made for its starts");

		var checked = this.answer(this.search(placements, nothingStored, Map.of()));
		world.stored.put(place, storedStart(plains, version - 1, "minecraft:village_plains"));
		assertEquals(checked.found(), this.answer(this.search(placements, stored, Map.of())).found(), "another version tells nothing");
	}

	private static CompoundTag storedStart(Holder<Structure> structure, int dataVersion, String startId) {
		var start = new CompoundTag();
		start.putString("id", startId);
		var starts = new CompoundTag();
		starts.put(structure.getRegisteredName(), start);
		var structures = new CompoundTag();
		structures.put("starts", starts);
		var chunk = new CompoundTag();
		chunk.putInt(SharedConstants.DATA_VERSION_TAG, dataVersion);
		chunk.put("structures", structures);
		return chunk;
	}

	@Test
	void aSearchThatFindsNothingLooksAtTheWholeAreaWithoutATile() throws Exception {
		var placement = new Spread();
		var nowhere = Holder.<Structure>direct(new DesertPyramidStructure(new Structure.StructureSettings(HolderSet.direct(world.nowhere))));
		var set = new StructureSet(nowhere, placement);
		for (boolean decided : new boolean[] {true, false}) {
			world.use(set);
			world.hydrology.decided = decided;
			placement.asked.set(0);
			var answer = this.answer(List.of(nowhere), set);
			assertNull(answer.found());
			assertFalse(answer.unsettled());
			assertEquals(WHOLE_AREA, placement.asked.get());
			assertEquals(0, world.hydrology.tiles.get());
			assertEquals(List.of(), List.copyOf(world.made));
		}
	}

	@Test
	void theRingsAreWaitedForAndTheirNearestChunkWins() throws Exception {
		var stronghold = world.structure(BuiltinStructures.STRONGHOLD);
		var around = new ChunkPos(INLAND);
		var first = new ChunkPos(around.x - 90, around.z);
		var nearest = new ChunkPos(around.x + 40, around.z - 30);
		var rings = new FixedRings(List.of(first, nearest, new ChunkPos(around.x + 60, around.z + 60)));
		var set = new StructureSet(stronghold, rings);
		for (boolean decided : new boolean[] {true, false}) {
			world.use(set);
			world.hydrology.decided = decided;
			var positions = new CompletableFuture<List<ChunkPos>>();
			var player = new Player();
			assertNull(player.ask(this.locate, this.search(placements(List.of(stronghold), set), nothingStored, Map.of(rings, positions))));
			for (int tick = 0; tick < 5; tick++) this.locate.tick();
			assertEquals(List.of(), player.answers);
			positions.complete(rings.positions);
			var answer = this.tickUntilAnswered(player);
			assertEquals(rings.getLocatePos(nearest), answer.found().getFirst());
			assertEquals(stronghold, answer.found().getSecond());
			assertEquals(!decided, answer.unsettled());
			assertEquals(decided ? List.of(first, nearest) : List.of(), List.copyOf(world.made), "one that is farther than a found one is not made");
		}
	}

	@Test
	void aCheckThatFailsCostsOnlyItsOwnStructure() throws Exception {
		world.use(villageSet);
		var broken = Holder.<Structure>direct(new Broken(new Structure.StructureSettings(villages.getFirst().value().biomes())));
		var brokenSet = new StructureSet(broken, new Spread());
		var alone = this.answer(villages, villageSet);
		var wanted = Stream.concat(Stream.of(broken), villages.stream()).toList();
		assertEquals(alone.found(), this.answer(wanted, brokenSet, villageSet).found());
	}

	@Test
	void theBiomesOfAStructureOfAnotherModRuleOutPlacesButNotTheWholeSearch() throws Exception {
		var placement = new Spread();
		var missing = new OfAnotherMod(HolderSet.direct(world.nowhere), false);
		assertNull(this.answer(missing, placement, false).found());
		assertEquals(2 * WHOLE_AREA, placement.asked.get(), "a second look before it is not found");
		assertEquals(WHOLE_AREA, missing.checks.get(), "and only then its own check");

		placement.asked.set(0);
		var plains = new OfAnotherMod(villages.getFirst().value().biomes(), false);
		var found = this.answer(plains, placement, false).found();
		assertNotNull(found);
		assertTrue(placement.asked.get() < WHOLE_AREA, "no second look");
		assertEquals(world.findAsTheGame(HolderSet.direct(found.getSecond()), INLAND, RADIUS), found);
	}

	@Test
	void aStructureOfAnotherModIsFoundEvenIfItNoLongerKeepsToItsBiomes() throws Exception {
		for (boolean decided : new boolean[] {true, false}) {
			var answer = this.answer(new OfAnotherMod(HolderSet.direct(world.nowhere), true), new Spread(), decided);
			assertNotNull(answer.found());
			assertEquals(!decided, answer.unsettled());
			assertEquals(world.findAsTheGame(HolderSet.direct(answer.found().getSecond()), INLAND, RADIUS), answer.found());
		}
	}

	@Test
	void theChunkSystemGetsItsTicketBackWhenNobodyWaitsAnyMore() throws Exception {
		world.use(villageSet);
		for (Presence presence : List.of(Presence.OTHER_DIMENSION, Presence.GONE)) {
			var player = this.playerWaitingForTheChunkSystem();
			player.presence = presence;
			this.locate.tick();
			this.assertTicketIsBackAndHydrologyStaysForTheChunk();
			assertEquals(presence == Presence.GONE ? List.of() : List.of("reterraforged.command.locate.dimensionChanged"), player.lines);
			assertEquals(List.of(), player.answers);
		}
		// One search runs at a time, so this one also shows that the others have ended.
		assertNotNull(this.answer(villages, villageSet).found());

		var player = this.playerWaitingForTheChunkSystem();
		this.locate.close();
		this.assertTicketIsBackAndHydrologyStaysForTheChunk();
		this.locate.tick();
		assertEquals(List.of(), player.lines);
		assertEquals(List.of(), player.answers);
	}

	private Player playerWaitingForTheChunkSystem() throws InterruptedException {
		world.chunkSystemReady = new CompletableFuture<>();
		var player = new Player();
		assertNull(player.ask(this.locate, this.search(placements(villages, villageSet), nothingStored, Map.of())));
		TestDeadlines.await(() -> {
			this.locate.tick();
			return !world.tickets.isEmpty();
		}, 30, TimeUnit.SECONDS, "the chunk system is asked");
		// The ticket counts from the next tick on.
		this.locate.tick();
		assertTrue(world.hydrology.leases.get() > 0);
		return player;
	}

	private void assertTicketIsBackAndHydrologyStaysForTheChunk() throws InterruptedException {
		assertEquals(Set.of(), world.tickets);
		assertTrue(world.hydrology.leases.get() > 0, "the chunk system still reads the hydrology of the chunk");
		world.chunkSystemReady.complete(null);
		TestDeadlines.await(() -> world.hydrology.leases.get() == 0, 10, TimeUnit.SECONDS, "the lease is given back");
	}

	private Answer answer(List<Holder<Structure>> wanted, StructureSet... sets) throws InterruptedException {
		return this.answer(this.search(placements(wanted, sets), nothingStored, Map.of()));
	}

	private Answer answer(OfAnotherMod structure, Spread placement, boolean decided) throws InterruptedException {
		var holder = Holder.<Structure>direct(structure);
		var set = new StructureSet(holder, placement);
		world.use(set);
		world.hydrology.decided = decided;
		return this.answer(List.of(holder), set);
	}

	private Answer answer(StructureLocate search) throws InterruptedException {
		var player = new Player();
		var answer = player.ask(this.locate, search);
		return answer != null ? answer : this.tickUntilAnswered(player);
	}

	private Answer tickUntilAnswered(Player player) throws InterruptedException {
		TestDeadlines.await(() -> {
			this.locate.tick();
			return !player.answers.isEmpty() || !player.lines.isEmpty();
		}, 60, TimeUnit.SECONDS, "the answer arrives in a later tick");
		assertEquals(List.of(), player.lines);
		return player.answers.getFirst();
	}

	private StructureLocate search(Map<StructurePlacement, Set<Holder<Structure>>> placements, LocateChunkPresence presence,
			Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> rings) {
		return new StructureLocate(world.level, world.context, LocateCursor.Plan.capture(placements, StructureLocateWorld.SEED, INLAND, RADIUS),
			world.level.chunks, new Rings(rings), presence, RoadWeaverPreview::begin, Set.of(OfAnotherMod.class.getName()));
	}

	/** As the generator's search collects them. */
	private static Map<StructurePlacement, Set<Holder<Structure>>> placements(Collection<Holder<Structure>> wanted, StructureSet... sets) {
		Map<StructurePlacement, Set<Holder<Structure>>> placements = new LinkedHashMap<>();
		for (Holder<Structure> structure : wanted) {
			for (StructureSet set : sets) {
				if (set.structures().stream().noneMatch(entry -> entry.structure().equals(structure))) continue;
				placements.computeIfAbsent(set.placement(), key -> new LinkedHashSet<>()).add(structure);
			}
		}
		return placements;
	}

	private static final class Player implements CommandSource {
		final List<String> lines = new ArrayList<>();
		final List<Answer> answers = new ArrayList<>();
		final LocateSearches.Asker asker = new LocateSearches.Asker(this, new CommandSourceStack(this, Vec3.ZERO, Vec2.ZERO,
			null, 2, "player", Component.literal("player"), null, null), () -> this.presence);
		Presence presence = Presence.HERE;

		Answer ask(LocateSearches locate, StructureLocate search) {
			return locate.ask(this.asker, search.question(), search, this.answers::add);
		}

		@Override public void sendSystemMessage(Component message) { this.lines.add(message.getString()); }
		@Override public boolean acceptsSuccess() { return true; }
		@Override public boolean acceptsFailure() { return true; }
		@Override public boolean shouldInformAdmins() { return false; }
	}

	private record Rings(Map<ConcentricRingsStructurePlacement, CompletableFuture<List<ChunkPos>>> reterraforged$locateRings)
			implements LocateChunkAccess.Rings {
		@Override
		public List<ChunkPos> reterraforged$readyLocateRings(ConcentricRingsStructurePlacement placement) {
			throw new AssertionError();
		}
	}

	private static final class FixedRings extends ConcentricRingsStructurePlacement {
		final List<ChunkPos> positions;

		FixedRings(List<ChunkPos> positions) {
			super(32, 3, 0, HolderSet.direct());
			this.positions = positions;
		}

		@Override
		protected boolean isPlacementChunk(ChunkGeneratorStructureState state, int x, int z) {
			return this.positions.contains(new ChunkPos(x, z));
		}
	}

	/** Places close together, so that the first ones lie in few tiles. */
	private static final class Spread extends RandomSpreadStructurePlacement {
		final AtomicInteger asked = new AtomicInteger();

		Spread() {
			super(6, 2, RandomSpreadType.LINEAR, 101);
		}

		@Override
		public boolean isStructureChunk(ChunkGeneratorStructureState state, int x, int z) {
			this.asked.incrementAndGet();
			return super.isStructureChunk(state, x, z);
		}
	}

	/** Of another mod whose rule is known: it starts like a desert pyramid, in its biomes. A newer version of that mod starts it in any biome. */
	private static final class OfAnotherMod extends DesertPyramidStructure {
		/** How often it has checked the terrain of the level to the end. */
		final AtomicInteger checks = new AtomicInteger();
		private final boolean newer;

		OfAnotherMod(HolderSet<Biome> biomes, boolean newer) {
			super(new StructureSettings(biomes));
			this.newer = newer;
		}

		@Override
		public Optional<GenerationStub> findValidGenerationPoint(GenerationContext context) {
			var start = this.newer ? this.findGenerationPoint(context) : super.findValidGenerationPoint(context);
			if (context.chunkGenerator() == world.generator) this.checks.incrementAndGet();
			return start;
		}
	}

	/** Belongs to another mod and fails wherever it is asked. */
	private static final class Broken extends Structure {
		Broken(StructureSettings settings) {
			super(settings);
		}

		@Override
		protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
			throw new IllegalStateException("This check always fails");
		}

		@Override
		public StructureType<?> type() {
			return StructureType.DESERT_PYRAMID;
		}
	}
}
