package raccoonman.reterraforged.world.worldgen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.serialization.Lifecycle;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ResourceOrTagKeyArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.server.hydrology.HydrologyCommands;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.BiomeAreaLocate.Question;
import raccoonman.reterraforged.world.worldgen.LocateSearches.Presence;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAreaCaves;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeGround;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.BiomeAreaSamples;

@Timeout(value = 30 * TestDeadlines.WATCHDOG_MULTIPLIER, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@ExtendWith(TestDeadlines.class)
class BiomeAreaLocateTest {
	private static final LevelHeightAccessor HEIGHT = LevelHeightAccessor.create(-64, 384);
	private static Holder<Biome> plains, forest, lush, dripstone;
	private static BiomeAreaCaves caves;

	@BeforeAll
	static void setup() {
		TestContexts.bootstrapMinecraft();
		var biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		plains = biomes.getOrThrow(Biomes.PLAINS);
		forest = biomes.getOrThrow(Biomes.FOREST);
		lush = biomes.getOrThrow(Biomes.LUSH_CAVES);
		dripstone = biomes.getOrThrow(Biomes.DRIPSTONE_CAVES);
		caves = new BiomeAreaCaves(biomes);
	}

	private static CommandSourceStack source(int permission) {
		return new CommandSourceStack(CommandSource.NULL, Vec3.ZERO, Vec2.ZERO, null, permission, "fixture",
			Component.literal("fixture"), null, null);
	}

	@Test
	void theCommandIsRegisteredForOperatorsAndFreezesTheRequestedTag() throws Exception {
		var dispatcher = new CommandDispatcher<CommandSourceStack>();
		HydrologyCommands.register(dispatcher);
		var root = dispatcher.getRoot().getChild("rtf").getChild("locate");
		assertFalse(root.canUse(source(1)));
		assertTrue(root.canUse(source(2)));
		for (String command : List.of("cancel", "biome lush_caves", "biome minecraft:lush_caves 1", "biome #minecraft:is_overworld 64")) {
			var result = dispatcher.parse("rtf locate " + command, source(2));
			assertFalse(result.getReader().canRead(), command);
			assertNotNull(result.getContext().getCommand());
		}
		for (int side : new int[] {0, 65}) {
			assertTrue(dispatcher.parse("rtf locate biome lush_caves " + side, source(2)).getReader().canRead());
		}

		var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		var first = registry.register(Biomes.LUSH_CAVES, lush.value(), RegistrationInfo.BUILT_IN);
		var second = registry.register(Biomes.DRIPSTONE_CAVES, dripstone.value(), RegistrationInfo.BUILT_IN);
		registry.freeze();
		registry.bindTags(Map.of(BiomeTags.IS_OVERWORLD, List.of(first, second)));
		var argument = ResourceOrTagKeyArgument.resourceOrTagKey(Registries.BIOME);
		var tag = argument.parse(new StringReader("#minecraft:is_overworld"));
		var captured = BiomeAreaCommand.wanted(registry, tag);
		registry.bindTags(Map.of(BiomeTags.IS_OVERWORLD, List.of(first)));
		assertEquals(Set.of(Biomes.LUSH_CAVES, Biomes.DRIPSTONE_CAVES), captured);
		assertEquals(Set.of(Biomes.LUSH_CAVES), BiomeAreaCommand.wanted(registry, tag));
		assertEquals(Set.of(Biomes.LUSH_CAVES), BiomeAreaCommand.wanted(registry, argument.parse(new StringReader("lush_caves"))));
		assertTrue(BiomeAreaCommand.wanted(registry, argument.parse(new StringReader("missing:absent"))).isEmpty());
	}

	private static Question question(BlockPos origin, int side) {
		return new Question(null, origin, Set.of(Biomes.LUSH_CAVES, Biomes.DRIPSTONE_CAVES), side);
	}

	private static BiomeAreaLocate.Answer at(Question question, BiomeResolver biomes) {
		return BiomeAreaLocate.find(question, HEIGHT, biomes, null, null, 0);
	}

	@Test
	void mixedTagMembersAndDifferentHeightsNeverCompleteASquare() {
		var query = question(new BlockPos(-1, 1, -1), BiomeAreaLocate.DEFAULT_SIDE_BLOCKS);
		var seen = new HashSet<BlockPos>();
		var answer = at(query, (x, y, z, sampler) -> {
			seen.add(new BlockPos(x, y, z));
			if (y == 0) return x == 0 && z == 0 ? dripstone : lush;
			if (y == 1) return x == 0 && z == 0 ? plains : lush;
			return y == -1 ? lush : plains;
		});
		assertEquals(Biomes.LUSH_CAVES, answer.hit().id());
		assertEquals(new BlockPos(-4, -4, -4), answer.hit().position());
		assertTrue(seen.contains(new BlockPos(0, 0, 0)));
		for (int z = -2; z <= 0; z++) {
			for (int x = -2; x <= 0; x++) assertTrue(seen.contains(new BlockPos(x, -1, z)));
		}
	}

	@Test
	void eachBlockSideRoundsUpToWholeQuartsAndAllBuildHeightsAreReachable() {
		for (int blocks : new int[] {1, 4, 5, 9, 12, 64}) {
			var seen = new HashSet<BlockPos>();
			var answer = at(question(BlockPos.ZERO, blocks), (x, y, z, sampler) -> {
				seen.add(new BlockPos(x, y, z));
				return lush;
			});
			int quarts = (blocks + 3) / 4;
			assertEquals(quarts * quarts, seen.size());
			assertEquals(BlockPos.ZERO, answer.hit().position());
		}
		for (int originY : new int[] {-120, 5, 512}) {
			var visits = new ArrayList<Integer>();
			var answer = at(question(new BlockPos(0, originY, 0), 1), (x, y, z, sampler) -> {
				visits.add(y);
				return plains;
			});
			assertNull(answer.hit());
			assertEquals(96, visits.size());
			assertEquals(96, new HashSet<>(visits).size());
			assertTrue(visits.containsAll(List.of(-16, 79)));
			assertEquals(Math.clamp(originY >> 2, -16, 79), visits.getFirst().intValue());
		}
	}

	@Test
	void aMissingNeighbourMakesTheAnswerProvisionalAndCancellationStopsInsideTheSquare() {
		var query = question(BlockPos.ZERO, 64);
		try (var scope = HydrologySearch.openStructureLocate(null, null, () -> false)) {
			var answer = at(query, (x, y, z, sampler) -> {
				if (x < 0 && !HydrologySearch.readsLand()) throw HydrologySearch.unavailable();
				return lush;
			});
			assertNotNull(answer.hit());
			assertTrue(answer.unsettled());
			assertFalse(HydrologySearch.readsLand());
		}
		var count = new AtomicInteger();
		try (var scope = HydrologySearch.openStructureLocate(null, null, () -> count.get() >= 4)) {
			assertThrows(HydrologySearch.Limit.class, () -> at(query, (x, y, z, sampler) -> {
				count.incrementAndGet();
				return lush;
			}));
			assertEquals(4, count.get());
		}
	}

	@Test
	void theCaveMatchesGeneratedQuartsAcrossASteepTileSeam() {
		var preset = TestContexts.preset();
		var levels = new Levels(preset);
		FluvialOverlay cliff = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) { cell.erosionMask = true; }
			@Override public boolean compose(Cell cell, float x, float z) {
				cell.height = levels.water(x < 0 ? 4 : 96);
				return true;
			}
		};
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, TestContexts.BATCH_COUNT, false, cliff);
		try {
			var west = world.cache.provide(-1, 0);
			var east = world.cache.provide(0, 0);
			int expected = Integer.MIN_VALUE;
			for (int y = 316; y >= -64; y -= 4) {
				boolean square = true;
				for (int z = 28; z <= 36; z += 4) {
					for (int x = -4; x <= 4; x += 4) {
						int ground = levels.scale((x < 0 ? west : east).lookup(x, z).height);
						square &= caves.at(x, y, z, ground).is(Biomes.LUSH_CAVES);
					}
				}
				if (square) {
					expected = y;
					break;
				}
			}
			assertTrue(expected >= -64 && expected < levels.waterY);
			var query = question(new BlockPos(0, 316, 32), 12);
			try (var scope = HydrologySearch.openStructureLocate(null, cliff, () -> false)) {
				var answer = BiomeAreaLocate.find(query, HEIGHT, (qx, qy, qz, sampler) -> {
					int x = QuartPos.toBlock(qx), y = QuartPos.toBlock(qy), z = QuartPos.toBlock(qz);
					double height = sampler.depth().compute(new DensityFunction.SinglePointContext(x, y, z));
					return caves.at(x, y, z, levels.scale((float) height));
				}, sampler(world), world.cache, 0);
				assertFalse(answer.unsettled());
				assertEquals(new BlockPos(0, expected, 32), answer.hit().position());
			}
		} finally {
			world.close();
		}
	}

	private static Climate.Sampler sampler(GeneratorContext world) {
		var height = new CellSampler(() -> world.lookup, CellSampler.Field.HEIGHT);
		var zero = DensityFunctions.zero();
		return new Climate.Sampler(zero, zero, zero, zero, height, zero, List.of());
	}

	@Test
	void withoutHydrologyTheSearchUsesAnIsolatedFilteredTile() {
		var preset = TestContexts.preset();
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, TestContexts.BATCH_COUNT, false, null);
		try (var scope = HydrologySearch.openStructureLocate(null, null, () -> false)) {
			var answer = BiomeAreaLocate.find(question(BlockPos.ZERO, 1), HEIGHT, (x, y, z, climate) -> {
				assertTrue(climate.depth() instanceof CellSampler.CacheChunk);
				return lush;
			}, sampler(world), world.cache, 0);
			assertFalse(answer.unsettled());
			assertNotNull(answer.hit());
			assertNull(world.cache.provideIfFinished(0, 0));
		} finally {
			world.close();
		}
	}

	private record Border(int x, int z, BiomeGround vote) {}

	// Read directly, without warming CellSamples. At x = 8 within a tile the previous probe, 32 blocks west, is on another tile.
	private static Border border(GeneratorContext world, boolean filtered) {
		var cells = new CellSampler.Cache2d();
		var tiles = filtered ? new BiomeAreaSamples(sampler(world), world.cache) : null;
		for (var tile : BlockPos.spiralAround(BlockPos.ZERO, 32, Direction.EAST, Direction.SOUTH)) {
			int x = 64 * tile.getX() + 8, z = 64 * tile.getZ() + 32;
			var cell = cells.getAndUpdate(world.lookup, x, z, true);
			var vote = world.lookup.biomeGround(cell, x, z);
			if (vote.neighbour() == null) continue;
			if (tiles != null && ((CellSampler.CacheChunk) tiles.at(x >> 2, z >> 2).depth()).at(x, z).neighbour() == null) continue;
			return new Border(x, z, vote);
		}
		throw new AssertionError("No border with agreeing neighbours");
	}

	@Test
	void aColdLeadFindsTheNeighbourAndKeepsItsVoteForOrdinaryReads() {
		var preset = TestContexts.preset().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, TestContexts.BATCH_COUNT, false, null);
		try {
			Border edge;
			var climate = sampler(world);
			try (var search = HydrologySearch.openStructureLocate(null, null, () -> false)) {
				edge = border(world, true);
				var origin = new BlockPos(edge.x - 32, 64, edge.z);
				var query = new Question(null, origin, Set.of(Biomes.PLAINS), 4);
				var visits = new ArrayList<Boolean>();
				var answer = BiomeAreaLocate.find(query, HEIGHT, (qx, qy, qz, sample) -> {
					if (qx * 4 != edge.x || qz * 4 != edge.z) return forest;
					visits.add(HydrologySearch.glances());
					var vote = sample.depth() instanceof CellSampler direct ? direct.at(edge.x, edge.z)
						: ((CellSampler.CacheChunk) sample.depth()).at(edge.x, edge.z);
					return vote.neighbour() == null ? forest : plains;
				}, climate, world.cache, 32);
				assertNotNull(answer.hit());
				assertEquals(origin.east(32), answer.hit().position());
				assertEquals(List.of(true, false), visits);
				assertFalse(answer.unsettled());
			}
			assertNull(world.cache.provideIfFinished(edge.x >> 6, edge.z >> 6));
			assertEquals(edge.vote, ((CellSampler) climate.depth()).at(edge.x, edge.z));
		} finally {
			world.close();
		}
	}

	@Test
	void landKeepsTheVoteAndOnlyTheUnfilteredColumnTriesAlternatives() {
		var preset = TestContexts.preset().forNewWorld();
		FluvialOverlay dry = new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return false; }
			@Override public boolean suppressesLegacyRivers(Cell cell, float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) { throw new AssertionError(); }
			@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
		};
		var world = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, TestContexts.BATCH_COUNT, false, dry);
		try (var search = HydrologySearch.openStructureLocate(null, dry, () -> false)) {
			var direct = (CellSampler) sampler(world).depth();
			Border edge;
			try (var land = HydrologySearch.readLand()) {
				edge = border(world, false);
				try (var glance = HydrologySearch.glance()) {
					assertEquals(edge.vote, direct.at(edge.x, edge.z));
				}
				assertEquals(edge.vote, direct.at(edge.x, edge.z));
			}
			try (var terrain = HydrologySearch.readUnfiltered(); var glance = HydrologySearch.glance()) {
				assertEquals(BiomeGround.UNCHANGED, direct.at(edge.x, edge.z));
				assertTrue(HydrologySearch.alternatives().advance());
				assertEquals(edge.vote, direct.at(edge.x, edge.z));
			}
		} finally {
			world.close();
		}
	}

	@Test
	void aSearchThatAReloadEndsSaysSoToWhoeverIsStillThere() throws Exception {
		for (Presence asker : Presence.values()) {
			if (asker == Presence.WORLD_REPLACED) continue;
			var lines = new ArrayList<String>();
			var source = new CommandSourceStack(new CommandSource() {
				@Override public void sendSystemMessage(Component message) { lines.add(message.getString()); }
				@Override public boolean acceptsSuccess() { return true; }
				@Override public boolean acceptsFailure() { return true; }
				@Override public boolean shouldInformAdmins() { return false; }
			}, Vec3.ZERO, Vec2.ZERO, null, 2, "player", Component.literal("player"), null, null);
			var sameWorld = new AtomicBoolean(true);
			var here = new AtomicReference<>(Presence.HERE);
			var started = new CountDownLatch(1);
			var service = new LocateSearches();
			try {
				assertNull(service.<String>ask(new LocateSearches.Asker(new Object(), source, BiomeAreaCommand.during(here::get, sameWorld::get)), question(BlockPos.ZERO, 12), stop -> {
					started.countDown();
					while (!stop.getAsBoolean()) Thread.onSpinWait();
					return "stopped";
				}, lines::add));
				assertTrue(TestDeadlines.await(started, 10, TimeUnit.SECONDS));
				service.tick();
				assertEquals(List.of(), lines);
				here.set(asker);
				sameWorld.set(false);
				for (int tick = 0; tick < 3; tick++) service.tick();
				assertEquals(switch (asker) {
					case HERE -> List.of("Biome area search cancelled.");
					case OTHER_DIMENSION -> List.of("reterraforged.command.locate.dimensionChanged");
					default -> List.of();
				}, lines, asker.name());
			} finally {
				service.close();
			}
		}
	}

	@Test
	void expiryAndCancelStayWithTheRightOwnerAndLeaveVanillaAlone() throws Exception {
		var service = new LocateSearches();
		var alice = new LocateSearches.Asker(new Object(), source(2), () -> LocateSearches.Presence.HERE);
		var bob = new LocateSearches.Asker(new Object(), source(2), () -> LocateSearches.Presence.HERE);
		var answers = new ArrayList<String>();
		var started = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		var cancelled = new AtomicBoolean();
		try {
			assertNull(service.<String>ask(alice, question(BlockPos.ZERO, 12), stop -> {
				started.countDown();
				try {
					assertTrue(TestDeadlines.await(resume, 10, TimeUnit.SECONDS));
				} catch (InterruptedException interrupted) {
					throw new AssertionError(interrupted);
				}
				cancelled.set(stop.getAsBoolean());
				return "cancelled";
			}, answers::add));
			assertTrue(TestDeadlines.await(started, 10, TimeUnit.SECONDS));
			service.<String>ask(alice, "vanilla", stop -> "vanilla", answers::add);
			service.<String>ask(alice, question(BlockPos.ZERO, 4), stop -> "also cancelled", answers::add);
			service.<String>ask(bob, question(BlockPos.ZERO, 12), stop -> "bob", answers::add);
			service.ask(bob, question(BlockPos.ZERO, 4), new LocateSearches.Search<String>() {
				@Override public String run(BooleanSupplier stop) { throw new AssertionError("expired job ran"); }
				@Override public String expired() { return "timeout"; }
			}, answers::add);
			service.tick();
			assertEquals(List.of("timeout"), answers);
			assertTrue(service.cancelAreas(alice));
			assertFalse(service.cancelAreas(alice));
			resume.countDown();
			TestDeadlines.await(() -> {
				service.tick();
				return answers.size() >= 3;
			}, 10, TimeUnit.SECONDS, "remaining locates");
			assertTrue(cancelled.get());
			assertEquals(List.of("timeout", "vanilla", "bob"), answers);
		} finally {
			resume.countDown();
			service.close();
		}
	}
}
