package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.BiomeLocate.Answer;
import raccoonman.reterraforged.world.worldgen.LocateSearches.Presence;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler.Field;
import sun.misc.Unsafe;

/** Real searches over real terrain. The thread of a test stands for the server thread. */
@Timeout(value = 45 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class BiomeLocateServiceTest {
	private static final BlockPos INLAND = new BlockPos(60000, 64, 60000);
	private static final BlockPos ELSEWHERE = new BlockPos(21858, 64, 18012);
	private static final BlockPos FAR_AT_SEA = new BlockPos(30000, 64, -30000);
	/** What the command asks for, in blocks. */
	private static final int RADIUS = 6400, HORIZONTAL_STEP = 32, VERTICAL_STEP = 64;
	private static final int WHOLE_AREA_COLUMNS = 401 * 401;
	private static final LevelReader LEVEL = (LevelReader) Proxy.newProxyInstance(LevelReader.class.getClassLoader(),
		new Class<?>[]{LevelReader.class}, (proxy, method, args) -> switch (method.getName()) {
			case "getMinBuildHeight" -> -64;
			case "getMaxBuildHeight" -> 320;
			default -> throw new AssertionError(method);
		});

	private static Overlay overlay;
	private static GeneratorContext context;
	private static Climate.Sampler climate;
	private static BiomeSource biomes;
	private static Holder<Biome> plains;
	private static Set<Holder<Biome>> oceans;
	/** An ocean this terrain has nowhere, so that a search for it takes the whole area. */
	private static Set<Holder<Biome>> absentOcean;
	/** What this terrain has only in rivers and lakes, and only in wetlands. */
	private static Holder<Biome> river, swamp;

	private final LocateSearches locate = new LocateSearches();

	@BeforeAll
	static void buildTerrain() {
		TestContexts.bootstrapMinecraft();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		var holders = List.of(Biomes.PLAINS, Biomes.OCEAN, Biomes.DEEP_OCEAN, Biomes.WARM_OCEAN, Biomes.RIVER, Biomes.SWAMP).stream()
			.map(key -> registry.register(key, vanilla.getOrThrow(key).value(), RegistrationInfo.BUILT_IN)).toList();
		registry.freeze();
		registry.bindTags(Map.of(BiomeTags.IS_OCEAN, List.copyOf(holders.subList(1, 4))));
		plains = holders.get(0);
		oceans = Set.of(holders.get(1), holders.get(2));
		absentOcean = Set.of(holders.get(3));
		river = holders.get(4);
		swamp = holders.get(5);
		var any = Climate.Parameter.span(-2.0F, 2.0F);
		biomes = MultiNoiseBiomeSource.createFromList(new Climate.ParameterList<>(List.of(
			Pair.of(climate(-0.19F, 1.0F, any, any, 0.01F), holders.get(0)),
			Pair.of(climate(-0.455F, -0.19F, any, any, 0.0F), holders.get(1)),
			Pair.of(climate(-1.2F, -0.455F, any, any, 0.0F), holders.get(2)),
			Pair.of(Climate.parameters(2, 2, 2, 2, 2, 2, 1), holders.get(3)),
			Pair.of(climate(-0.19F, 1.0F, Climate.Parameter.point(-0.05F), Climate.Parameter.point(-0.03F), 0.0F), river),
			Pair.of(climate(-0.19F, 1.0F, Climate.Parameter.point(0.775F), Climate.Parameter.point(0.0F), 0.0F), swamp))));
		overlay = new Overlay();
		var preset = TestContexts.preset();
		context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42,
			TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, overlay);
		climate = new Climate.Sampler(new CellSampler(() -> context.lookup, Field.TEMPERATURE),
			new CellSampler(() -> context.lookup, Field.MOISTURE), new CellSampler(() -> context.lookup, Field.CONTINENT),
			new CellSampler(() -> context.lookup, Field.EROSION), DensityFunctions.zero(),
			new CellSampler(() -> context.lookup, Field.WEIRDNESS), List.of());
	}

	private static Climate.ParameterPoint climate(float inlandFrom, float inlandTo, Climate.Parameter erosion, Climate.Parameter weirdness,
			float offset) {
		var any = Climate.Parameter.span(-2.0F, 2.0F);
		return Climate.parameters(any, any, Climate.Parameter.span(inlandFrom, inlandTo), erosion, any, weirdness, offset);
	}

	@AfterAll
	static void closeTerrain() {
		context.close();
	}

	@BeforeEach
	void calmTerrain() {
		overlay.columns.set(0);
		overlay.readers.clear();
		overlay.beforeColumn = column -> { };
		overlay.requests.set(0);
		overlay.decided = (x, z) -> true;
		overlay.ownsWithoutRivers = false;
	}

	@AfterEach
	void stopServer() {
		this.locate.close();
	}

	@Test
	void theWholeAreaIsLookedAtInVanillasOrder() {
		for (var origin : List.of(INLAND, new BlockPos(-7473, -20, 18902))) {
			var vanilla = new Visited();
			var own = new Visited();
			assertNull(vanilla.findClosestBiome3d(origin, RADIUS, HORIZONTAL_STEP, VERTICAL_STEP, absentOcean::contains, climate, LEVEL));
			assertNull(BiomeLocate.nearest(own, climate, LEVEL, question(origin, absentOcean)).found());
			assertTrue(vanilla.places.size() > WHOLE_AREA_COLUMNS);
			assertArrayEquals(vanilla.places.toLongArray(), own.places.toLongArray());
		}
	}

	@Test
	void aSearchThatTakesLongerThanTheOldLimitFindsTheSamePlace() throws Exception {
		assertEquals(findSynchronously(), this.answer(INLAND, oceans).found());
		this.assertASlowComputerFindsTheSame(INLAND, oceans);
		this.assertASlowComputerFindsTheSame(FAR_AT_SEA, Set.of(plains));
	}

	private void assertASlowComputerFindsTheSame(BlockPos origin, Set<Holder<Biome>> wanted) throws InterruptedException {
		overlay.columns.set(0);
		var fast = this.answer(origin, wanted).found();
		assertNotNull(fast);
		int columns = overlay.columns.getAndSet(0);
		assertTrue(columns > 100, "the biome must not be next to the player");
		// The computer gives the search no time in the middle of its work.
		overlay.beforeColumn = column -> {
			if (column == 50) sleep(1_100L);
		};
		var player = new Player();
		assertNull(player.ask(this.locate, origin, wanted));
		this.tickUntilAnswered(player);
		overlay.beforeColumn = column -> { };
		var slow = player.answers.getFirst();
		assertTrue(slow.elapsed().compareTo(Duration.ofSeconds(1)) > 0);
		assertEquals(fast, slow.found());
		assertFalse(slow.unsettled());
		assertEquals(columns, overlay.columns.get());
	}

	@Test
	void theServerThreadNeverWaitsForAHeldSearchAndEachQuestionIsAnsweredOnce() throws Exception {
		assertTrue(LocateSearches.ANSWER_AT_ONCE_NANOS <= TimeUnit.MILLISECONDS.toNanos(5));
		var release = new CountDownLatch(1);
		overlay.beforeColumn = column -> await(release);
		var first = new Player();
		var second = new Player();
		// Any wait for the search would never end here: only this thread lets it go on.
		assertNull(first.ask(this.locate, INLAND, oceans));
		assertNull(second.ask(this.locate, ELSEWHERE, oceans));
		assertNull(first.ask(this.locate, INLAND, oceans));
		for (int tick = 0; tick < 20; tick++) this.locate.tick();
		assertTrue(first.answers.isEmpty() && second.answers.isEmpty());
		TestDeadlines.await(() -> !overlay.readers.isEmpty(), 10, TimeUnit.SECONDS, "the first search has begun");
		assertEquals(1, overlay.readers.size());
		release.countDown();
		this.tickUntilAnswered(first);
		this.tickUntilAnswered(second);
		for (int tick = 0; tick < 20; tick++) this.locate.tick();
		assertEquals(1, first.answers.size());
		assertEquals(1, second.answers.size());
		assertNotNull(first.answers.getFirst().found());
		assertNotNull(second.answers.getFirst().found());
		assertEquals(2, overlay.readers.size(), "one search for each question");
		assertFalse(overlay.readers.contains(Thread.currentThread()));
	}

	@Test
	void nobodyIsToldAboutASearchThatIsNoLongerWantedAndNoneIsLeftRunning() throws Exception {
		var gone = new Player();
		var moved = new Player();
		assertNull(gone.ask(this.locate, INLAND, absentOcean));
		assertNull(moved.ask(this.locate, INLAND, absentOcean));
		TestDeadlines.await(() -> !overlay.readers.isEmpty(), 10, TimeUnit.SECONDS, "the search of the first player has begun");
		var running = overlay.readers.iterator().next();
		gone.presence = Presence.GONE;
		moved.presence = Presence.OTHER_DIMENSION;
		this.locate.tick();
		TestDeadlines.join(running, 10, TimeUnit.SECONDS);
		assertTrue(overlay.columns.get() < WHOLE_AREA_COLUMNS);

		var stopped = new Player();
		overlay.readers.clear();
		assertNull(stopped.ask(this.locate, INLAND, absentOcean));
		TestDeadlines.await(() -> !overlay.readers.isEmpty(), 10, TimeUnit.SECONDS, "the search at server stop has begun");
		running = overlay.readers.iterator().next();
		this.locate.close();
		assertFalse(running.isAlive());
		this.locate.tick();

		assertEquals(List.of(), gone.lines);
		assertEquals(List.of("reterraforged.command.locate.dimensionChanged"), moved.lines);
		assertEquals(List.of(), stopped.lines);
		assertTrue(gone.answers.isEmpty() && moved.answers.isEmpty() && stopped.answers.isEmpty());
	}

	@Test
	void anUndecidedPlaceIsReadAsLandWithoutRiversAndTheFirstMatchWins() throws Exception {
		// Hydrology that owns every place and has put no river anywhere is what a search expects where nothing is decided.
		overlay.ownsWithoutRivers = true;
		for (var origin : List.of(INLAND, FAR_AT_SEA)) {
			Set<Holder<Biome>> wanted = origin == INLAND ? oceans : Set.of(plains);
			overlay.decided = (x, z) -> true;
			var settled = this.answer(origin, wanted);
			var nearest = settled.found().getFirst();
			assertFalse(settled.unsettled());

			for (Decided decided : List.<Decided>of((x, z) -> false, (x, z) -> x != nearest.getX() || z != nearest.getZ())) {
				overlay.decided = decided;
				var there = this.answer(origin, wanted);
				assertEquals(settled.found(), there.found());
				assertTrue(there.unsettled(), "the match lies at an undecided place");
			}
			overlay.decided = (x, z) -> x == nearest.getX() && z == nearest.getZ();
			var there = this.answer(origin, wanted);
			assertEquals(settled.found(), there.found());
			assertFalse(there.unsettled(), "the match lies at a decided place");
		}
		assertEquals(0, overlay.requests.get());
	}

	@Test
	void aRiverIsNotGuessedAndNothingIsSkippedForABiomeNoRiverMakes() throws Exception {
		for (var water : List.of(river, swamp)) {
			overlay.decided = (x, z) -> true;
			var first = this.answer(INLAND, Set.of(water));
			var nearest = first.found().getFirst();
			assertFalse(first.unsettled());

			overlay.decided = (x, z) -> x != nearest.getX() || z != nearest.getZ();
			var beyond = this.answer(INLAND, Set.of(water));
			assertNotNull(beyond.found(), "the search goes on behind an undecided place");
			assertNotEquals(nearest, beyond.found().getFirst());
			assertFalse(beyond.unsettled());

			overlay.decided = (x, z) -> false;
			var nothing = this.answer(INLAND, Set.of(water));
			assertNull(nothing.found());
			assertTrue(nothing.unsettled());
		}
		var absent = this.answer(INLAND, absentOcean);
		assertNull(absent.found());
		assertFalse(absent.unsettled());
		assertEquals(0, overlay.requests.get());

		try (var other = HydrologySearch.open(overlay, true)) {
			assertThrows(HydrologySearch.Unavailable.class, () -> climate.sample(0, 16, 0));
			assertEquals(1, overlay.requests.get(), "another search asks for the hydrology it misses");
		}
	}

	@Test
	void aFailedSearchIsToldOnceAndTheNextOneRuns() throws Exception {
		overlay.beforeColumn = column -> {
			throw new IllegalStateException("broken terrain");
		};
		var player = new Player();
		assertNull(player.ask(this.locate, INLAND, oceans));
		TestDeadlines.await(() -> {
			this.locate.tick();
			return !player.lines.isEmpty();
		}, 10, TimeUnit.SECONDS, "the failure is told");
		this.locate.tick();
		assertEquals(List.of("An unexpected error occurred trying to execute that command"), player.lines);
		assertTrue(player.answers.isEmpty());

		overlay.beforeColumn = column -> { };
		assertNotNull(this.answer(INLAND, oceans).found());
	}

	@Test
	void onlyPlayersAndTheConsoleGetALateAnswer() throws Exception {
		var server = (MinecraftServer) allocate(DedicatedServer.class);
		var players = (PlayerList) allocate(DedicatedPlayerList.class);
		set(PlayerList.class, players, "players", List.of());
		set(MinecraftServer.class, server, "playerList", players);
		var console = new CommandSourceStack(server, Vec3.ZERO, Vec2.ZERO, null, 4, "Server", Component.literal("Server"), server, null);
		assertNotNull(LocateSearches.Asker.of(console, null));
		assertNull(LocateSearches.Asker.of(console.withSuppressedOutput(), null), "functions");
		assertNull(LocateSearches.Asker.of(console.withCallback((success, result) -> { }), null), "execute store");
		assertNull(LocateSearches.Asker.of(console.withSource(new Player()), null), "command blocks and rcon");
	}

	private static Object allocate(Class<?> type) throws Exception {
		var unsafe = Unsafe.class.getDeclaredField("theUnsafe");
		unsafe.setAccessible(true);
		return ((Unsafe) unsafe.get(null)).allocateInstance(type);
	}

	private static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
		var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	private void tickUntilAnswered(Player player) throws InterruptedException {
		TestDeadlines.await(() -> {
			this.locate.tick();
			return !player.answers.isEmpty() || !player.lines.isEmpty();
		}, 30, TimeUnit.SECONDS, "the answer arrives in a later tick");
		assertEquals(List.of(), player.lines);
	}

	private Answer answer(BlockPos origin, Set<Holder<Biome>> wanted) throws InterruptedException {
		var player = new Player();
		var answer = player.ask(this.locate, origin, wanted);
		if (answer != null) return answer;
		this.tickUntilAnswered(player);
		return player.answers.getFirst();
	}

	/** Vanilla's own search for an ocean, as a command block runs it, on a computer on which no time passes. */
	private static Pair<BlockPos, Holder<Biome>> findSynchronously() {
		try (var search = HydrologySearch.open(overlay, true, () -> 0L)) {
			assertTrue(HydrologySearch.prepareOceanSearch(biomes.possibleBiomes(), oceans::contains));
			var found = biomes.findClosestBiome3d(INLAND, RADIUS, HORIZONTAL_STEP, VERTICAL_STEP, oceans::contains, climate, LEVEL);
			assertNotNull(found);
			return found;
		}
	}

	private static BiomeLocate.Question question(BlockPos origin, Set<Holder<Biome>> wanted) {
		return new BiomeLocate.Question(null, origin, wanted, RADIUS, HORIZONTAL_STEP, VERTICAL_STEP);
	}

	private static void await(CountDownLatch latch) {
		try {
			assertTrue(TestDeadlines.await(latch, 30, TimeUnit.SECONDS));
		} catch (InterruptedException interrupted) {
			throw new AssertionError(interrupted);
		}
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException interrupted) {
			throw new AssertionError(interrupted);
		}
	}

	private static final class Player implements CommandSource {
		final List<String> lines = new ArrayList<>();
		final List<Answer> answers = new ArrayList<>();
		final LocateSearches.Asker asker = new LocateSearches.Asker(this, new CommandSourceStack(this, Vec3.ZERO, Vec2.ZERO,
			null, 2, "player", Component.literal("player"), null, null), () -> this.presence);
		Presence presence = Presence.HERE;

		Answer ask(LocateSearches locate, BlockPos origin, Set<Holder<Biome>> wanted) {
			var question = question(origin, wanted);
			return locate.ask(this.asker, question, cancelled -> {
				try (var scope = HydrologySearch.openBiomeLocate(null, overlay, cancelled)) {
					return BiomeLocate.nearest(biomes, climate, LEVEL, question);
				}
			}, this.answers::add);
		}

		@Override public void sendSystemMessage(Component message) { this.lines.add(message.getString()); }
		@Override public boolean acceptsSuccess() { return true; }
		@Override public boolean acceptsFailure() { return true; }
		@Override public boolean shouldInformAdmins() { return false; }
	}

	@Test
	void aGlanceOnlyPassesOverPlacesAndTheMatchIsThatOfTheWorld() {
		var asked = new int[2];
		// Swamp at a glance from 32 blocks away, in the world only from 96.
		var ground = new BiomeSource() {
			@Override
			public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
				boolean glance = HydrologySearch.glances();
				asked[glance ? 0 : 1]++;
				int blocks = 4 * Math.max(Math.abs(x - (INLAND.getX() >> 2)), Math.abs(z - (INLAND.getZ() >> 2)));
				return blocks >= (glance ? 32 : 96) ? swamp : plains;
			}

			@Override protected Stream<Holder<Biome>> collectPossibleBiomes() { return biomes.possibleBiomes().stream(); }
			@Override protected MapCodec<? extends BiomeSource> codec() { throw new AssertionError(); }
		};
		try (var search = HydrologySearch.openBiomeLocate(null, overlay, () -> false)) {
			var found = BiomeLocate.nearest(ground, climate, LEVEL, question(INLAND, Set.of(swamp))).found();
			assertEquals(96, Math.max(Math.abs(found.getFirst().getX() - INLAND.getX()), Math.abs(found.getFirst().getZ() - INLAND.getZ())));
			assertTrue(asked[1] > 1);
			asked[1] = 0;
			assertNull(BiomeLocate.nearest(ground, climate, LEVEL, question(INLAND, absentOcean)).found());
			assertEquals(0, asked[1]);
			assertFalse(HydrologySearch.glances());
		}
	}

	/** Notes the places it is asked for, and none of them is an ocean. */
	private static final class Visited extends BiomeSource {
		final LongArrayList places = new LongArrayList();

		@Override
		public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler sampler) {
			this.places.add(BlockPos.asLong(x, y, z));
			return plains;
		}

		@Override protected Stream<Holder<Biome>> collectPossibleBiomes() { return biomes.possibleBiomes().stream(); }
		@Override protected MapCodec<? extends BiomeSource> codec() { throw new AssertionError(); }
	}

	@FunctionalInterface
	private interface Decided {
		boolean at(int x, int z);
	}

	private static final class Overlay implements FluvialOverlay, FluvialOverlay.Lazy {
		final AtomicInteger columns = new AtomicInteger();
		final AtomicInteger requests = new AtomicInteger();
		final Set<Thread> readers = ConcurrentHashMap.newKeySet();
		volatile IntConsumer beforeColumn;
		volatile Decided decided;
		/** Otherwise it owns nothing, and the terrain keeps RTF's own rivers. */
		volatile boolean ownsWithoutRivers;

		@Override
		public boolean owns(float x, float z) {
			this.readers.add(Thread.currentThread());
			this.beforeColumn.accept(this.columns.incrementAndGet());
			return this.ownsWithoutRivers;
		}

		@Override public void mark(Cell cell, float x, float z) { }
		@Override public boolean compose(Cell cell, float x, float z) { return false; }
		@Override public boolean ready(int x0, int z0, int x1, int z1) { return this.decided.at(x0, z0); }
		@Override public void request(int x0, int z0, int x1, int z1, Priority priority) { throw new AssertionError(); }
		@Override public void requireSearchReady(int x, int z) {
			if (this.decided.at(x, z)) return;
			if (HydrologySearch.request(this, x, z)) this.requests.incrementAndGet();
			throw HydrologySearch.unavailable();
		}
	}
}
