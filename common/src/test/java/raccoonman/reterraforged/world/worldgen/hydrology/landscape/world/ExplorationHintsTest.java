package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jdk.jfr.consumer.RecordingStream;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.common.collect.ImmutableList;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.commands.LocateCommand;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlayRegistry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead;
import sun.misc.Unsafe;

/**
 * The parts of the game's hints that do not need a running server: players' velocities from their positions a second apart, why
 * the server thread waited, how often a player in a portal asks, and that a hint that fails never fails the game.
 */
class ExplorationHintsTest {

	@Test
	void onlyAnotherPlayerDrivingSuppliesThePassengersCourse() throws Exception {
		TestContexts.bootstrapMinecraft();
		var player = allocate(ServerPlayer.class);
		assertTrue(RealisticExploration.needsOwnCourse(player, null));

		var boat = allocate(Boat.class);
		set(Entity.class, boat, "passengers", ImmutableList.of(player));
		assertTrue(RealisticExploration.needsOwnCourse(player, boat));
		set(Entity.class, boat, "passengers", ImmutableList.of(allocate(ServerPlayer.class), player));
		assertFalse(RealisticExploration.needsOwnCourse(player, boat));
		set(Entity.class, boat, "passengers", ImmutableList.of());
		assertTrue(RealisticExploration.needsOwnCourse(player, boat));
		set(Entity.class, boat, "passengers", ImmutableList.of(allocate(Pig.class), player));
		assertTrue(RealisticExploration.needsOwnCourse(player, boat));
	}

	@Test
	void velocitiesComeFromPositionsASecondApartAndAJumpIsNoTravel() {
		PlayerMotion motion = new PlayerMotion();
		Object player = "player", overworld = "overworld", nether = "nether";
		// Seen for the first time: standing.
		assertEquals(List.of(new StartAhead.Player(100.0, 200.0, 0.0, 0.0)), motion.sample(List.of(new PlayerMotion.Sample(player, overworld, 100.0, 200.0)), 20));
		// 20 ticks later, 14 blocks east and 3 north: 14 and -3 blocks a second.
		assertEquals(List.of(new StartAhead.Player(114.0, 197.0, 14.0, -3.0)), motion.sample(List.of(new PlayerMotion.Sample(player, overworld, 114.0, 197.0)), 40));
		// 40 ticks for 20 blocks: 10 a second.
		assertEquals(10.0, motion.sample(List.of(new PlayerMotion.Sample(player, overworld, 134.0, 197.0)), 80).get(0).velocityX(), 1e-9);
		// A teleport is faster than any travel, and a change of level is no movement at all.
		assertEquals(new StartAhead.Player(5134.0, 197.0, 0.0, 0.0), motion.sample(List.of(new PlayerMotion.Sample(player, overworld, 5134.0, 197.0)), 100).get(0));
		assertEquals(new StartAhead.Player(5200.0, 197.0, 0.0, 0.0), motion.sample(List.of(new PlayerMotion.Sample(player, nether, 5200.0, 197.0)), 120).get(0));
		// A player who left is forgotten: back later, they stand still for one sample.
		assertTrue(motion.sample(List.of(), 140).isEmpty());
		assertEquals(new StartAhead.Player(5300.0, 197.0, 0.0, 0.0), motion.sample(List.of(new PlayerMotion.Sample(player, nether, 5300.0, 197.0)), 160).get(0));
		// Two players are followed apart.
		Object other = "other";
		List<StartAhead.Player> both = motion.sample(List.of(new PlayerMotion.Sample(player, nether, 5320.0, 197.0), new PlayerMotion.Sample(other, overworld, 0.0, 0.0)), 180);
		assertEquals(20.0, both.get(0).velocityX(), 1e-9);
		assertEquals(new StartAhead.Player(0.0, 0.0, 0.0, 0.0), both.get(1));
	}

	@Test
	void theReasonOfAWaitIsTheMostTellingCallerAndTheFirstFrameOutsideReTerraForged() {
		ServerThreadWaits.Frame ours = new ServerThreadWaits.Frame(ServerThreadWaits.class, "reason"), jdk = new ServerThreadWaits.Frame(Thread.class, "run");
		ServerThreadWaits.Frame cache = new ServerThreadWaits.Frame(ServerChunkCache.class, "getChunk"), generator = new ServerThreadWaits.Frame(NoiseBasedChunkGenerator.class,
			"findNearestMapStructure"), locate = new ServerThreadWaits.Frame(LocateCommand.class, "locateStructure");
		// A /locate: its structure search and its chunk cache are on the stack too.
		assertEquals("a /locate command, via net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator.findNearestMapStructure",
			ServerThreadWaits.reason(List.of(ours, generator, cache, locate, jdk)));
		// A structure search of something else: the search, subclasses of the generator included.
		assertEquals("a structure search, via " + ChunkGenerator.class.getName() + ".getStructureGeneratingAt",
			ServerThreadWaits.reason(List.of(ours, new ServerThreadWaits.Frame(ChunkGenerator.class, "getStructureGeneratingAt"), jdk)));
		assertEquals("a chunk loaded on the server thread, via net.minecraft.server.level.ServerChunkCache.getChunk", ServerThreadWaits.reason(List.of(ours, cache, jdk)));
		// Nothing known: the first frame outside ReTerraForged and the JDK names the caller.
		assertEquals(MinecraftServer.class.getName() + ".tickServer",
			ServerThreadWaits.reason(List.of(ours, new ServerThreadWaits.Frame(MinecraftServer.class, "tickServer"), jdk)));
		assertEquals("no caller outside ReTerraForged", ServerThreadWaits.reason(List.of(ours, jdk)));
		// From a real stack: this test is ReTerraForged's, so JUnit names the caller.
		assertTrue(ServerThreadWaits.reason().startsWith("org.junit."), ServerThreadWaits.reason());
	}

	@Test
	void samplingAParkedServerDoesNotRequestAVmWideThreadDump() throws Exception {
		long watchdog = Thread.currentThread().threadId();
		var dumps = new AtomicInteger();
		var parks = new AtomicInteger();
		var release = new CountDownLatch(1);
		try (var recording = new RecordingStream()) {
			recording.enable("jdk.ExecuteVMOperation").withoutThreshold();
			recording.enable("jdk.ThreadPark").withoutThreshold();
			recording.onEvent("jdk.ExecuteVMOperation", event -> {
				var caller = event.getThread("caller");
				if (caller != null && caller.getJavaThreadId() == watchdog && event.getString("operation").equals("ThreadDump")) {
					dumps.incrementAndGet();
				}
			});
			var server = Thread.ofPlatform().daemon().unstarted(() -> {
				try {
					release.await(30, TimeUnit.SECONDS);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();
				}
			});
			recording.onEvent("jdk.ThreadPark", event -> {
				if (event.getThread().getJavaThreadId() == server.threadId()) parks.incrementAndGet();
			});
			recording.startAsync();
			server.start();
			try {
				TestDeadlines.await(() -> server.getState() == Thread.State.TIMED_WAITING, 5, TimeUnit.SECONDS, "server parked");
				assertFalse(ServerThreadWaits.chunkBlocked(server), "ordinary inter-tick waits receive no chunk credit");
			} finally {
				release.countDown();
				server.join();
			}
			recording.stop();
		}
		assertTrue(parks.get() > 0, "JFR must cover the sampled park");
		assertEquals(0, dumps.get(), "watchdog sampling must not bring all Java threads to a safepoint");
	}

	@Test
	void aTimedParkUnderTheChunkExecutorCanBeAnIndirectLandmassWait() {
		String eventLoop = net.minecraft.util.thread.BlockableEventLoop.class.getName();
		String cache = ServerChunkCache.class.getName();
		StackTraceElement[] chunk = {
			new StackTraceElement("java.util.concurrent.locks.LockSupport", "parkNanos", null, -1),
			new StackTraceElement(eventLoop, "waitForTasks", null, -1),
			new StackTraceElement(eventLoop, "managedBlock", null, -1),
			new StackTraceElement(cache + "$MainThreadExecutor", "managedBlock", null, -1),
			new StackTraceElement(cache, "c2me$wrapGetChunk", null, -1),
			new StackTraceElement(cache, "getChunk", null, -1)
		};
		assertTrue(ServerThreadWaits.chunkBlocked(Thread.State.TIMED_WAITING, chunk));
		assertFalse(ServerThreadWaits.chunkBlocked(Thread.State.RUNNABLE, chunk));
		chunk[3] = new StackTraceElement(cache, "runTasks", null, -1);
		assertFalse(ServerThreadWaits.chunkBlocked(Thread.State.TIMED_WAITING, chunk), "a regular server task is not a chunk wait");
	}

	@Test
	void aPlayerInAPortalAsksOnItsFirstTickAndThenOnceASecond() {
		RealisticExploration.Session session = new RealisticExploration.Session(null);
		Object player = "player", other = "other";
		assertTrue(session.portalDue(player));
		for (int tick = 1; tick < RealisticExploration.PORTAL_TICKS; tick++) {
			session.ticks++;
			assertFalse(session.portalDue(player), "asked again at tick " + tick);
		}
		assertTrue(session.portalDue(other), "one player's portal held another's");
		session.ticks++;
		assertTrue(session.portalDue(player), "not asked again after a second");
	}

	@Test
	void playersAreSampledOnceASecondAndOnlyAChangeOfThePauseReachesTheOverlay(@TempDir Path temp) throws Exception {
		StoreLandmasses.createEmptyStore(temp);
		LandmassStore store = LandmassStore.open(temp, StoreLandmasses.identity(), message -> {
		});
		LandmassSource nothing = new LandmassSource() {
			@Override
			public List<Plan> locate(int gridX, int gridZ) {
				throw new AssertionError("a landmass was located");
			}

			@Override
			public Outcome compute(Plan plan, Work work) {
				throw new AssertionError("a landmass was computed");
			}
		};
		ExploredLandscape landscape = new ExploredLandscape(store, nothing, new CoarseLandBitmap((x, z) -> false), StoreLandmasses.UNITS, FluvialQuality.BALANCED, 8,
			message -> {
			}, message -> {
			});
		try {
			RealisticExploration.Session session = new RealisticExploration.Session(landscape);
			int sampled = 0;
			for (int tick = 1; tick <= 3 * RealisticExploration.START_AHEAD_TICKS; tick++) {
				if (session.tick()) {
					sampled++;
					assertEquals(0, tick % RealisticExploration.START_AHEAD_TICKS, "sampled at tick " + tick);
				}
			}
			assertEquals(3, sampled);
			assertFalse(landscape.overlay().status().idle());
			assertTrue(session.idle(true), "the pause did not reach the overlay");
			assertTrue(landscape.overlay().status().idle());
			assertFalse(session.idle(true), "a pause that goes on was passed on again");
			assertTrue(session.idle(false));
			assertFalse(landscape.overlay().status().idle(), "the end of the pause did not reach the overlay");
		} finally {
			landscape.close();
		}
	}

	@Test
	void aChunkMadeWithoutItsLandmassWhileTheServerStopsIsGeneratedAgainInsteadOfStored(@TempDir Path temp) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(temp);
		LandmassStore store = LandmassStore.open(temp, StoreLandmasses.identity(), message -> {
		});
		LandmassSource full = new LandmassSource() {
			@Override
			public boolean supportsCellDiscovery() {
				return true;
			}

			@Override
			public CellDiscovery discoverCell(int cellX, int cellZ, int reachBlocks) {
				throw LandmassUnavailableException.memory("The heap is full", 1L, null);
			}

			@Override
			public List<Plan> locate(int gridX, int gridZ) {
				throw new AssertionError("discovery goes by cells");
			}

			@Override
			public Outcome compute(Plan plan, Work work) {
				throw new AssertionError("a landmass was computed");
			}
		};
		MinecraftServer server = allocate(DedicatedServer.class);
		ServerLevel overworld = level(server, Level.OVERWORLD), nether = level(server, Level.NETHER);
		ChunkAccess terrain = chunk(ChunkStatus.SURFACE), carved = chunk(ChunkStatus.CARVERS);
		var levels = FluvialOverlayRegistry.global();
		try (var landscape = new ExploredLandscape(store, full, new CoarseLandBitmap((x, z) -> false), StoreLandmasses.UNITS, FluvialQuality.BALANCED, 8,
				message -> {
				}, message -> {
				})) {
			var overlay = landscape.overlay();
			var registration = levels.register(overlay, 1L, FluvialOverlayRegistry.OVERWORLD, TestContexts.preset(), server);
			landscape.attach(server);
			try {
				ExplorationHooks.serverStopping(server);
				var step = CompletableFuture.supplyAsync(() -> overlay.ownerStart(0, 0));
				for (int pass = 0; pass < 19; pass++) ExplorationHooks.serverStopPass(server);
				assertTrue(ExplorationHooks.mayStore(overworld, terrain));
				assertFalse(step.isDone(), "steps that are still scheduled could build on the answer");
				ExplorationHooks.serverStopPass(server);
				assertEquals(LazyFluvialOverlay.NO_OWNER, TestDeadlines.get(step, 30, TimeUnit.SECONDS).longValue());
				assertFalse(ExplorationHooks.mayStore(overworld, terrain));
				assertTrue(ExplorationHooks.mayStore(overworld, carved), "its neighbours can have written into it");
				assertTrue(ExplorationHooks.mayStore(nether, terrain), "that level has other terrain");
			} finally {
				levels.unregister(registration);
				ExplorationHooks.install(null);
			}
		}
	}

	/** As far as the hooks look: a level of this server, with a generator that is not ReTerraForged's. */
	private static ServerLevel level(MinecraftServer server, ResourceKey<Level> dimension) throws Exception {
		var level = allocate(ServerLevel.class);
		var cache = allocate(ServerChunkCache.class);
		set(ServerChunkCache.class, cache, "chunkMap", allocate(ChunkMap.class));
		set(ServerLevel.class, level, "chunkSource", cache);
		set(ServerLevel.class, level, "server", server);
		set(Level.class, level, "dimension", dimension);
		return level;
	}

	private static ChunkAccess chunk(ChunkStatus status) throws Exception {
		var chunk = allocate(ProtoChunk.class);
		set(ChunkAccess.class, chunk, "chunkPos", new ChunkPos(3, -4));
		chunk.setPersistedStatus(status);
		return chunk;
	}

	static <T> T allocate(Class<T> type) throws Exception {
		var access = Unsafe.class.getDeclaredField("theUnsafe");
		access.setAccessible(true);
		return type.cast(((Unsafe) access.get(null)).allocateInstance(type));
	}

	static void set(Class<?> owner, Object target, String name, Object value) throws Exception {
		var field = owner.getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	@Test
	void aHintThatFailsIsDroppedAndTheGameGoesOn() {
		AtomicInteger heard = new AtomicInteger();
		ExplorationHooks.install(new ExplorationHooks.Listener() {
			@Override
			public void serverTick(MinecraftServer server) {
				heard.incrementAndGet();
				throw new IllegalStateException("a broken hint");
			}

			@Override
			public void paused(MinecraftServer server, boolean paused) {
				heard.incrementAndGet();
				throw new IllegalStateException("a broken hint");
			}

			@Override
			public void portal(Entity entity, Level level) {
				heard.incrementAndGet();
				throw new IllegalStateException("a broken hint");
			}

			@Override
			public void teleport(Entity entity, @Nullable ServerLevel target, double x, double z) {
				heard.incrementAndGet();
				throw new IllegalStateException("a broken hint");
			}
		});
		try {
			ExplorationHooks.serverTick(null);
			ExplorationHooks.paused(null, true);
			ExplorationHooks.portal(null, null);
			ExplorationHooks.teleport(null, null, 0.0, 0.0);
			assertEquals(4, heard.get());
		} finally {
			ExplorationHooks.install(null);
		}
		// With nothing installed, as in a world with REALISTIC off, a hint is no call at all.
		ExplorationHooks.serverTick(null);
		ExplorationHooks.portal(null, null);
		assertEquals(4, heard.get());
	}
}
