package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.terraformersmc.biolith.impl.biome.BiomeCoordinator;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.WorldOptions;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PreviewBiomesProbe.Settings;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PreviewBiomesProbe.World;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialComputation;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialDraft;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.test.WovenGame;
import raccoonman.reterraforged.world.worldgen.BiomeAreaProbe;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.biome.territory.ManagedClimate;
import raccoonman.reterraforged.world.worldgen.biome.territory.SurfaceBiomes;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/** The reference chunks are generated in memory by the game's biome stage, without a running world. */
public class AuditTerrainTest {
	private static final long SEED = 0x31E0_00A0_0000_002AL;

	@Test
	void locatedCaveAndAuditedColumnsAgreeWithGeneratedQuartsAcrossASteepTileSeam(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, AuditTerrainTest.class, List.of("terrablender", "biolith"), "reterraforged-common.mixins.json", "terrablender.mixins.json");
	}

	public static void main(String[] args) throws Exception {
		RegistryAccess game = PreviewBiomesProbe.game();
		var loader = new BiomeOverviewLoader(BiomeOverview::read, Runnable::run, Runnable::run);
		PreviewBiomes known = loader.biomes(game).join();
		distantIsland(game, known);
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.CURRENT);
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var shape = preset.climate().biomeShape;
		shape.undergroundBiomeSize = 50;
		shape.undergroundBiomeVerticalSize = 16;
		shape.undergroundBiomeCoverage = 1;
		shape.undergroundBiomeClimateInfluence = 0;
		shape.undergroundBiomeBanding = true;
		for (boolean managed : List.of(true, false)) {
			preset.biomes().enabled = managed;
			checkSeam(game, known, new Settings(preset, preset.buildPatch(game)));
		}
		// Before the first solve even a known biome source cannot give a confirmed place.
		try (var coordinator = new FluvialPreviewCoordinator(Runnable::run, System::currentTimeMillis)) {
			var run = new PresetAudit.Run(game, SEED, coordinator.readyFacts(), System.nanoTime());
			run.read(preset, coordinator, loader.overview(game).join(), known, () -> { throw new AssertionError("no tile to read"); });
			var result = run.snapshot(System.nanoTime());
			assertEquals(PresetAudit.Phase.FINISHED, result.phase());
			assertTrue(result.needsResult());
			assertFalse(result.timedOut());
			assertEquals(0, result.columns());
			assertEquals(0, result.radius());
			var candidates = result.rows().stream().filter(row -> row.entry().kind() == BiomeAuditCatalogue.Kind.CANDIDATE).toList();
			assertFalse(candidates.isEmpty());
			assertTrue(candidates.stream().allMatch(row -> row.status() == PresetAudit.Status.UNSEEN && row.hit() == null));
		}
		var noises = TestContexts.noise(preset);
		var cancelled = new AtomicBoolean();
		try (var terrain = AuditTerrain.open(preset, noises, game, SEED, known, new Unfinished(), cancelled::get)) {
			assertFalse(terrain.waterKnown(0, 0));
			assertFalse(terrain.authoritative(0, 0));
			cancelled.set(true);
			assertThrows(CancellationException.class, () -> terrain.biome(0, 0, 0));
		}
		var stopped = new ArrayList<Stopped>();
		for (Exit exit : Exit.values()) stopped.add(cancelInsideTile(game, exit));
		// Keep the stopped audits and their completion stages alive, including their last snapshots.
		System.gc();
		for (var old : stopped) {
			assertTrue(old.land.refersTo(null), old.exit + " retained the land");
			assertTrue(old.registries.refersTo(null), old.exit + " retained the registry access");
			assertTrue(old.screen.refersTo(null), old.exit + " retained the editor");
			assertTrue(old.page.refersTo(null), old.exit + " retained the page");
		}
		Reference.reachabilityFence(stopped);
		preset.rivers().hydrologyMode = HydrologyMode.FLAT;
		BiomeCoordinator.OVERWORLD.addReplacement(Biomes.BEACH, Biomes.MUSHROOM_FIELDS, 0.5);
		try (var terrain = AuditTerrain.open(preset, noises, game, SEED, PreviewBiomesProbe.read(game), null, () -> false)) {
			assertTrue(terrain.waterKnown(0, 0));
			assertFalse(terrain.sourceKnown());
			assertFalse(terrain.authoritative(0, 0));
		}
	}

	private enum Exit { STOP, PAGE, EDITOR, WORLD, EDIT, RECOMPUTE, RESTART, FAILURE }

	private record Stopped(Exit exit, PresetAudit audit, WeakReference<Land> land, WeakReference<RegistryAccess> registries,
			WeakReference<PresetConfigScreen> screen, WeakReference<BiomeAuditScreen> page) {}

	private static Stopped cancelInsideTile(RegistryAccess game, Exit exit) throws Exception {
		var layers = RegistryLayer.createRegistryAccess();
		var dynamic = new ArrayList<Registry<?>>();
		game.registries().filter(e -> layers.compositeAccess().registry(e.key()).isEmpty()).forEach(e -> dynamic.add(e.value()));
		var context = new WorldCreationContext(new WorldOptions(SEED, true, false), null, null,
			layers.replaceFrom(RegistryLayer.WORLDGEN, new RegistryAccess.ImmutableRegistryAccess(dynamic).freeze()), null, WorldDataConfiguration.DEFAULT);
		var preset = TestContexts.preset().forNewWorld();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		var coordinator = new FluvialPreviewCoordinator(Runnable::run, System::currentTimeMillis);
		var displayed = new AtomicReference<Screen>();
		var editor = new PresetConfigScreen(coordinator, Runnable::run, Runnable::run, null) {
			@Override public WorldCreationContext getSettings() { return context; }
			@Override Preset editedPreset() { return preset; }
			@Override String presetKey() { return "edited"; }
			@Override void show(Screen screen) { displayed.set(screen); }
		};
		editor.takeSeed(SEED);
		var audit = new PresetAudit(editor, Runnable::run, displayed::get);
		var page = new BiomeAuditScreen(editor, audit, new BiomeAuditView(id -> id.location().getPath()));
		editor.show(page);
		var land = new Land(exit == Exit.STOP);
		try (var world = new PresetEditorSession(coordinator, () -> { throw new AssertionError(); })) {
			coordinator.updateDraft(true, new FluvialDraft(SEED, "input", "settings", 0, 0));
			land.publish(coordinator);
			var first = audit.start();
			var next = exit == Exit.RECOMPUTE ? new Land(false) : land;
			CompletableFuture<Void> restart = null;
			try {
				land.batch.await(audit, exit);
				switch (exit) {
					case STOP -> audit.stop();
					case PAGE -> editor.reshow();
					case WORLD -> world.close();
					case EDITOR -> editor.onClose();
					case EDIT -> {
						preset.rivers().hydrologyMode = HydrologyMode.FLAT;
						editor.presetEdited();
						editor.computationEdited();
					}
					case RECOMPUTE -> next.publish(coordinator);
					case RESTART -> restart = audit.restart();
					case FAILURE -> land.fail.set(true);
				}
			} finally {
				var old = land.batch;
				if (exit == Exit.RESTART) land.batch = new Batch();
				old.resume.complete(null);
			}
			first.get(10, TimeUnit.SECONDS);
			if (exit == Exit.RECOMPUTE || exit == Exit.RESTART) {
				if (exit == Exit.RECOMPUTE) {
					assertEquals(PresetAudit.Phase.IDLE, audit.snapshot().phase());
					restart = audit.start();
				}
				try {
					next.batch.await(audit, exit);
				} finally {
					audit.stop();
					next.batch.resume.complete(null);
				}
				restart.get(10, TimeUnit.SECONDS);
				assertEquals(0, next.readers.get());
			}
			assertEquals(switch (exit) {
				case EDIT, EDITOR, WORLD -> PresetAudit.Phase.IDLE;
				case FAILURE -> PresetAudit.Phase.FAILED;
				default -> PresetAudit.Phase.STOPPED;
			}, audit.snapshot().phase(), exit.name());
			assertEquals(0, land.readers.get(), exit.name());
			assertFalse(audit.snapshot().timedOut());
			if (exit != Exit.EDITOR) editor.onClose();
		}
		assertEquals(1, land.released.get(), exit.name());
		return new Stopped(exit, audit, new WeakReference<>(land), new WeakReference<>(context.worldgenLoadContext()),
			new WeakReference<>(editor), new WeakReference<>(page));
	}

	/** Every lane has pinned a tile. No lane can leave it until the client has taken the action. */
	private static final class Batch {
		final CountDownLatch entered = new CountDownLatch(AuditSweep.workers());
		final CompletableFuture<Void> resume = new CompletableFuture<>();

		void await(PresetAudit audit, Exit exit) throws InterruptedException {
			assertTrue(this.entered.await(12, TimeUnit.SECONDS), () -> exit + " " + audit.snapshot().phase());
			assertEquals(PresetAudit.Phase.SEARCHING, audit.snapshot().phase());
		}
	}

	private static final class Land implements FluvialResult, FluvialOverlay {
		final boolean stopInFill;
		final AtomicInteger readers = new AtomicInteger(), released = new AtomicInteger();
		final AtomicBoolean fail = new AtomicBoolean();
		volatile Batch batch = new Batch();

		Land(boolean stopInFill) {
			this.stopInFill = stopInFill;
		}

		void publish(FluvialPreviewCoordinator coordinator) {
			assertTrue(coordinator.start((draft, progress) -> new FluvialComputation.Job() {
				@Override public CompletableFuture<FluvialResult> completion() { return CompletableFuture.completedFuture(Land.this); }
				@Override public void cancel() { throw new AssertionError(); }
			}));
			coordinator.frameShown(false, "same-content");
			coordinator.frameShown(true, "same-content");
			assertTrue(coordinator.readyFacts().result() == this);
		}

		@Override public FluvialResultIdentity identity() { return new FluvialResultIdentity("manifest", "same-content", SEED, "input", "settings"); }
		@Override public boolean ownsAnchor(int x, int z) { return true; }
		@Override public FluvialOverlay overlay() { return this; }
		@Override public FluvialBundle bundle() { return List::of; }
		@Override public void release() {
			assertEquals(0, this.readers.get());
			this.released.incrementAndGet();
		}
		@Override public ReadLease retainRange(int x, int z, int endX, int endZ) {
			this.readers.incrementAndGet();
			return this.readers::decrementAndGet;
		}
		@Override public RangeStatus classifyRange(int x, int z, int endX, int endZ) {
			if (!this.stopInFill) this.pause();
			if (this.fail.compareAndSet(true, false)) throw new IllegalStateException("one bad tile");
			return RangeStatus.DECISIONS_READY;
		}
		private void pause() {
			assertEquals(ThreadPools.RTF_GROUP, Thread.currentThread().getThreadGroup());
			var current = this.batch;
			current.entered.countDown();
			current.resume.join();
		}
		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell cell, float x, float z) {
			if (this.stopInFill && !this.batch.resume.isDone()) this.pause();
		}
		@Override public boolean compose(Cell cell, float x, float z) { return false; }
	}

	private static void distantIsland(RegistryAccess game, PreviewBiomes known) {
		var preset = TestContexts.preset().forNewWorld();
		preset.world().properties.spawnType = SpawnType.WORLD_ORIGIN;
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().worldPolicy = FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		var tiles = new AtomicInteger();
		var island = new FluvialOverlay() {
			@Override public RangeStatus classifyRange(int x, int z, int endX, int endZ) {
				tiles.incrementAndGet();
				return RangeStatus.DECISIONS_READY;
			}
			@Override public boolean owns(float x, float z) { return x >= 1600 && x < 2560 && Math.abs(z) < 512; }
			@Override public void mark(Cell cell, float x, float z) {}
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
		};
		var noises = TestContexts.noise(preset);
		int x = QuartPos.fromBlock(2048 + 16), z = QuartPos.fromBlock(16);
		ResourceKey<Biome> target;
		try (var reference = AuditTerrain.open(preset, noises, game, SEED, known, island, () -> false)) {
			assertFalse(reference.authoritative(QuartPos.fromBlock(1632), z), "only half of this tile belongs to the island");
			target = reference.biome(x, QuartPos.fromBlock(reference.surfaceY(x, z)), z);
		}
		tiles.set(0);
		var last = new AtomicReference<PresetAudit.Snapshot>();
		var sweep = new AuditSweep(0, () -> tiles.get() > 9 ? AuditSweep.LIMIT : 0, () -> false, last::set);
		var entry = new BiomeAuditCatalogue.Entry(target, "minecraft", "Minecraft", BiomeAuditCatalogue.Kind.CANDIDATE,
			"source", false, List.of(), List.of(), List.of());
		sweep.begin(new BiomeAuditCatalogue(List.of(entry)));
		try (var terrain = AuditTerrain.open(preset, noises, game, SEED, known, island, () -> false)) {
			sweep.scan(terrain, preset.world().properties);
		}
		sweep.finish();
		var row = last.get().rows().getFirst();
		assertEquals(PresetAudit.Status.FOUND, row.status(), "the only authoritative tile is two kilometres east");
		assertEquals(2064, row.hit().getX());
		assertEquals(16, row.hit().getZ());
	}

	private static void checkSeam(RegistryAccess game, PreviewBiomes known, Settings settings) throws Exception {
		var preset = settings.preset();
		var noises = settings.world().lookupOrThrow(RTFRegistries.NOISE);
		var properties = preset.world().properties;
		int first = QuartPos.fromBlock(-properties.worldDepth), end = QuartPos.fromBlock(WorldHeight.get(properties));
		try (var terrain = AuditTerrain.open(preset, noises, game, SEED, known, new Cliff(), () -> false);
				var world = new World(game, settings, SEED, new Cliff())) {
			long expected = world.state.getOrCreateRandomFactory(RTFCommon.location("cave_biomes")).at(0, 0, 0).nextLong();
			assertEquals(expected, ManagedClimate.caveSeed(SEED));
			assertNotEquals(expected, ManagedClimate.caveSeed((int) SEED));
			assertEquals(Cliff.WATER, terrain.surfaceY(-1, 0));
			assertEquals(Cliff.HIGH, terrain.surfaceY(0, 0));
			// Locate from the top of the cliff before generating the chunk. Neither search has a chunk to copy from.
			BiomeAreaProbe located = null;
			if (preset.managesBiomes()) {
				var layout = SurfaceBiomes.of(world.state).snapshot().caves();
				assertEquals(properties.worldDepth, layout.worldDepth());
				assertTrue(layout.worldDepth() >= 0 && layout.layered(), "curved cave cells and tilted beds");
				var height = LevelHeightAccessor.create(-properties.worldDepth, WorldHeight.get(properties) + properties.worldDepth);
				located = BiomeAreaProbe.cave(world.state, height, new BlockPos(0, Cliff.HIGH, 0));
				assertTrue(located.position().getY() < Cliff.HIGH);
				assertTrue(terrain.authoritative(0, 0));
				assertEquals(located.id(), terrain.biome(0, QuartPos.fromBlock(located.position().getY()), 0));
			}
			var ground = new Cell();
			Set<ResourceKey<Biome>> caves = new HashSet<>();
			int checked = 0;
			for (int cz = -1; cz <= 0; cz++) {
				for (int cx = -1; cx <= 0; cx++) {
					var chunk = world.chunkWithBiomes(new ChunkPos(cx, cz));
					if (located != null && cx == 0 && cz == 0) {
						var at = located.position();
						assertEquals(new ChunkPos(at), chunk.getPos());
						var found = chunk.getNoiseBiome(QuartPos.fromBlock(at.getX()), QuartPos.fromBlock(at.getY()), QuartPos.fromBlock(at.getZ()));
						assertEquals(located.id(), found.unwrapKey().orElseThrow(), "located cave at " + at);
					}
					for (int z = cz * 2; z < cz * 2 + 2; z++) {
						for (int x = cx * 2; x < cx * 2 + 2; x++) {
							assertTrue(terrain.authoritative(x, z));
							world.context().generatorContext().lookup.applyCell(ground.reset(), QuartPos.toBlock(x), QuartPos.toBlock(z), true, true);
							assertEquals(world.surfaceY(ground), terrain.surfaceY(x, z));
							for (int y = first; y < end; y++) {
								var made = chunk.getNoiseBiome(x, y, z).unwrapKey().orElseThrow();
								assertEquals(made, terrain.biome(x, y, z), "quart " + x + ", " + y + ", " + z + ", management " + preset.managesBiomes());
								if (made == Biomes.DRIPSTONE_CAVES || made == Biomes.LUSH_CAVES || made == Biomes.DEEP_DARK) caves.add(made);
								checked++;
							}
						}
					}
				}
			}
			assertEquals(16 * (end - first), checked);
			if (preset.managesBiomes()) assertTrue(caves.size() >= 2, "expected distinct cave layers, saw " + caves);
		}
	}

	/** A narrow wet bed next to a high face. Both cross the tile corner, with untouched ground one quart farther out. */
	private static final class Cliff implements FluvialOverlay {
		static final int WATER = 83, HIGH = 168;
		@Override public boolean owns(float x, float z) { return true; }
		@Override public void mark(Cell cell, float x, float z) {
			if (x >= -4 && x < 0) FluvialMarks.channel(cell, 4);
			if (x >= 0 && x < 4) {
				FluvialMarks.wall(cell);
				cell.erosionMask = true;
			}
		}
		@Override public boolean compose(Cell cell, float x, float z) {
			if (x < -4 || x >= 4) return false;
			cell.height = ((x < 0 ? WATER - 12 : HIGH) + 0.5F) / 256;
			if (x < 0) cell.fluvialWaterLevel = (WATER + 0.5F) / 256;
			return true;
		}
	}

	private static final class Unfinished implements FluvialOverlay, FluvialOverlay.Lazy {
		@Override public boolean ready(int x, int z, int maxX, int maxZ) { return false; }
		@Override public void request(int x, int z, int maxX, int maxZ, Priority priority) { throw new AssertionError(); }
		@Override public boolean owns(float x, float z) { throw new AssertionError(); }
		@Override public void mark(Cell cell, float x, float z) { throw new AssertionError(); }
		@Override public boolean compose(Cell cell, float x, float z) { throw new AssertionError(); }
	}
}
