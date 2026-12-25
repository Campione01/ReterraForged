package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.commands.LocateCommand;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.server.ExplorationHooks;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.StartAhead;

/**
 * The parts of the game's hints that do not need a running server: players' velocities from their positions a second apart, why
 * the server thread waited, how often a player in a portal asks, and that a hint that fails never fails the game.
 */
class ExplorationHintsTest {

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
