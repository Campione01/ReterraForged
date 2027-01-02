package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Phase;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Row;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Snapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Status;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Entry;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Kind;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Route;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;

class PresetAuditTest {
	private final AtomicLong now = new AtomicLong();
	private final List<Snapshot> reports = new ArrayList<>();
	private final AuditSweep sweep = new AuditSweep(0L, this.now::get, () -> false, this.reports::add);

	@Test
	void overlappingIslandsAndTheFarSideOfAWideLandAreVisitedOnceInSpiralOrder() {
		var near = new HydrologyBounds(-2176, -2048, 2047, 2175);
		var far = new HydrologyBounds(40832, 0, 41087, 127);
		var path = new ArrayList<BlockPos>();
		AuditSweep.walk(new BlockPos(-1, 0, 0), 128, List.of(far, near, near), (x, z) -> path.add(new BlockPos(x, 0, z)));
		assertEquals(List.of(new BlockPos(-1, 0, 0), new BlockPos(15, 0, 0), new BlockPos(15, 0, 16),
			new BlockPos(-1, 0, 16), new BlockPos(-17, 0, 16), new BlockPos(-17, 0, 0), new BlockPos(-17, 0, -16),
			new BlockPos(-1, 0, -16), new BlockPos(15, 0, -16), new BlockPos(319, 0, 0)), path.subList(0, 10));
		assertEquals(33 * 33 + 2, path.size());
		assertEquals(path.size(), new HashSet<>(path).size());
		assertTrue(path.contains(new BlockPos(320, 0, 0)));
	}

	@Test
	void withoutWaterTheFirstSixteenKilometresAreFilledBeforeContinuingOutside() {
		var seen = new HashSet<BlockPos>();
		AuditSweep.walk(BlockPos.ZERO, 128, List.of(), (x, z) -> {
			if (Math.max(Math.abs(x), Math.abs(z)) > 125) return false;
			assertTrue(seen.add(new BlockPos(x, 0, z)));
			return true;
		});
		assertEquals(251 * 251, seen.size());
	}

	@Test
	void theWholeColumnIsReadAndAnUnsettledLeadCannotBecomeAJumpOrAnExclusion() {
		this.sweep.begin(new BiomeAuditCatalogue(List.of(entry(Biomes.LUSH_CAVES, Kind.UNKNOWN), entry(Biomes.PLAINS, Kind.CANDIDATE),
			entry(Biomes.BEACH, Kind.CANDIDATE), entry(Biomes.NETHER_WASTES, Kind.OTHER_DIMENSION), entry(Biomes.END_BARRENS, Kind.EXCLUDED),
			entry(Biomes.DRIPSTONE_CAVES, Kind.UNKNOWN))));
		this.sweep.column(100, 100, 0, -1, 1, false, y -> { throw new AssertionError("unsettled column"); });
		this.now.set(TimeUnit.SECONDS.toNanos(1));
		List<Integer> order = new ArrayList<>();
		this.sweep.column(-3, 4, 0, -2, 1, true, y -> {
			order.add(y);
			return y == -2 ? Biomes.LUSH_CAVES : null;
		});
		assertEquals(List.of(0, -1, 1, -2), order);
		var progress = this.reports.getLast();
		assertEquals(1, progress.columns());
		assertEquals(16, progress.radius());
		assertEquals(new BlockPos(-12, -8, 16), progress.rows().getFirst().hit());
		assertEquals(20, progress.rows().getFirst().distance());
		assertEquals(List.of(Status.FOUND, Status.UNSEEN, Status.UNSEEN, Status.OTHER_DIMENSION, Status.EXCLUDED, Status.UNKNOWN),
			progress.rows().stream().map(Row::status).toList());
		assertNull(progress.rows().get(2).hit());
		this.now.set(TimeUnit.SECONDS.toNanos(120));
		assertTrue(this.sweep.done());
		this.sweep.finish();
		var last = this.reports.getLast();
		assertTrue(last.timedOut());
		assertFalse(last.needsResult());
		assertEquals(Status.TIMED_OUT, last.rows().get(1).status());
		assertEquals(Status.TIMED_OUT, last.rows().get(2).status());
		assertEquals(Status.UNKNOWN, last.rows().getLast().status());
		assertEquals(Status.UNSEEN, progress.rows().get(1).status());
		assertTrue(PresetAudit.text(last).contains("FOUND\t-12\t-8\t16\t20"));
	}

	@Test
	void aSampleCannotGiveAJumpToARowOutsideTheSource() {
		var route = new Route("outside_source", "mod", "reterraforged", null, 0, 1, null, List.of());
		var outside = new Entry(Biomes.FOREST, "mod", "Mod", Kind.UNKNOWN, "external_mod", false, List.of(), List.of(), List.of(route));
		this.sweep.begin(new BiomeAuditCatalogue(List.of(entry(Biomes.END_BARRENS, Kind.EXCLUDED),
			entry(Biomes.NETHER_WASTES, Kind.OTHER_DIMENSION), outside, entry(Biomes.PLAINS, Kind.CANDIDATE))));
		var samples = List.of(Biomes.END_BARRENS, Biomes.NETHER_WASTES, Biomes.FOREST, Biomes.PLAINS);
		this.sweep.column(0, 0, 0, 0, 3, true, samples::get);
		assertFalse(this.sweep.searchable());
		this.sweep.finish();
		var rows = this.reports.getLast().rows();
		assertEquals(List.of(Status.EXCLUDED, Status.OTHER_DIMENSION, Status.UNKNOWN, Status.FOUND), rows.stream().map(Row::status).toList());
		for (int i = 0; i < 3; i++) assertNull(rows.get(i).hit());
		assertEquals(new BlockPos(0, 12, 0), rows.getLast().hit());
	}

	@Test
	void stopRetainsHitsAndAnOldWorkerCannotPublishOverTheNextSearch() {
		var old = new PresetAudit.Run(RegistryAccess.EMPTY, 42, null, 0);
		var next = new PresetAudit.Run(RegistryAccess.EMPTY, 43, null, 0);
		this.sweep.begin(new BiomeAuditCatalogue(List.of(entry(Biomes.PLAINS, Kind.CANDIDATE))));
		this.now.set(TimeUnit.SECONDS.toNanos(1));
		this.sweep.column(0, 0, 0, 0, 0, true, y -> Biomes.PLAINS);
		old.publish(this.reports.getLast());
		old.stop();
		old.publish(Snapshot.IDLE);
		assertEquals(Phase.STOPPED, old.snapshot(AuditSweep.LIMIT).phase());
		assertEquals(BlockPos.ZERO, old.snapshot(AuditSweep.LIMIT).rows().getFirst().hit());
		assertEquals(Phase.READING, next.snapshot(this.now.get()).phase());
		assertTrue(next.snapshot(this.now.get()).rows().isEmpty());
	}

	@Test
	void theDeadlineIncludesWaitingAndAnUnchangedEditorKeepsTheLastResult() {
		var run = new PresetAudit.Run(RegistryAccess.EMPTY, 42, null, 0);
		assertTrue(run.matches(RegistryAccess.EMPTY, 42, null));
		assertFalse(run.matches(RegistryAccess.EMPTY, 43, null));
		var otherPacks = new RegistryAccess.ImmutableRegistryAccess(List.of()).freeze();
		assertFalse(run.matches(otherPacks, 42, null));
		this.now.set(AuditSweep.LIMIT - 1);
		this.sweep.begin(new BiomeAuditCatalogue(List.of(entry(Biomes.PLAINS, Kind.CANDIDATE), entry(Biomes.BEACH, Kind.CANDIDATE))));
		this.sweep.column(0, 0, 0, 0, 0, true, y -> Biomes.PLAINS);
		run.publish(this.reports.getLast());
		assertEquals(Phase.SEARCHING, run.snapshot(this.now.get()).phase());
		var ended = run.snapshot(AuditSweep.LIMIT);
		assertTrue(ended.timedOut());
		assertEquals(120_000L, ended.elapsedMillis());
		assertEquals(Phase.FINISHED, ended.phase());
		assertEquals(List.of(Status.FOUND, Status.TIMED_OUT), ended.rows().stream().map(Row::status).toList());
		run.publish(Snapshot.IDLE);
		assertSame(ended, run.snapshot(AuditSweep.LIMIT + 1));
		var queued = new PresetAudit.Run(RegistryAccess.EMPTY, 42, null, 0);
		assertEquals(Phase.FINISHED, queued.snapshot(AuditSweep.LIMIT).phase());
	}

	private static Entry entry(ResourceKey<Biome> key, Kind kind) {
		return new Entry(key, "mod", "Mod", kind, "source", false, List.of(), List.of(), List.of());
	}
}
