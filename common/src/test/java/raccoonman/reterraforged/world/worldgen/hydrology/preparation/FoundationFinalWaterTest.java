package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_KEY;
import static raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.NO_Y;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FoundationAttemptBoundaryTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SparseColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterColumnType;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;

class FoundationFinalWaterTest {
	// Only these frozen columns are owned. Rebuild after each edit, with no
	// chunk cache shared between proposals. Missing neighbours are unowned.
	private static WaterPlan water(BlockFacts facts, int x, int z) {
		var levels = new Levels(256, 63);
		var cell = new Cell();
		return FluvialWaterPlanner.plan(levels, (bx, bz) -> {
			cell.reset();
			var column = facts.column(bx, bz);
			if (column != null) {
				assertTrue(column.overridesPlacement());
				cell.height = levels.scale(column.solidTopY());
				if (column.wet() == WetKind.RIVER) {
					cell.fluvialLandform = FluvialLandform.CHANNEL;
					cell.fluvialWaterLevel = levels.scale(column.waterTopY());
				}
			}
			return cell;
		}, x & ~15, z & ~15);
	}

	private static Column river(int x, int z, int bed, int top, long tree) {
		return new Column(x, z, bed, top, WetKind.RIVER, Material.BASE, 0, NO_KEY, false, tree, null, List.of());
	}

	private static int index(Column c) { return WaterPlan.column(c.x() & 15, c.z() & 15); }

	private static boolean connected(WaterPlan plan, Column a, Column b) {
		int i = index(a), j = index(b);
		return a.geometrySource() == b.geometrySource() && Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z()) == 1
			&& plan.hasWater(i) && plan.hasWater(j)
			&& Math.max(plan.bed(i), plan.bed(j)) < Math.min(plan.waterTop(i), plan.waterTop(j));
	}

	@Test void onlyTheRegisteredBodyCanReplaceTheLostFace() {
		var a = river(7, 7, 90, 92, 1);
		var b = river(9, 7, 90, 92, 1);
		var left = river(7, 8, 90, 92, 1);
		var bend = river(8, 8, 90, 92, 1);
		var right = river(9, 8, 90, 92, 1);
		var plan = water(BlockFacts.of(List.of(a, left, bend, right, b)), 7, 7);
		assertFalse(connected(plan, a, bend));
		assertTrue(connected(plan, a, left) && connected(plan, left, bend)
			&& connected(plan, bend, right) && connected(plan, right, b));
		assertFalse(connected(plan, left, river(8, 8, 90, 92, 2)));
		FoundationAttemptBoundaryTest.requireRegisteredOutlets();
	}

	private static void checkPool(WaterPlan plan, Column pool) {
		int i = index(pool);
		assertEquals(pool.wet() != WetKind.DRY, plan.hasWater(i), "final pool at " + pool.x() + "," + pool.z());
		if (plan.hasWater(i)) {
			assertEquals(pool.solidTopY(), plan.bed(i));
			assertEquals(pool.waterTopY(), plan.surface(i));
		}
	}

	// N1's one-tile layout translated to the frozen lip. The entire three-column
	// witness has explicit placement overrides, including the dry edit.
	private static StoredForm frame(Column lip) {
		var read = new ReadParameters();
		read.c4Hydraulics = true;
		var header = new StoredForm.Header(StoredForm.VERSION, lip.x() - 32, lip.z() - 32, 8, 16, 16, 63, read);
		var flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		java.util.Arrays.fill(flags, (byte) StoredForm.OWNED);
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		var vectors = ChannelVectors.of(new int[]{0}, new float[0], new float[0], new float[0],
			new float[0], new float[0], new int[0], new int[0], new byte[0], new float[0], new int[0],
			header.originX, header.originZ, 5, 5, new int[26], new int[0]);
		return new StoredForm(header, new StoredForm.Tile[]{tile}, vectors);
	}

	private static WaterPlan checkedWater(BlockCompositionAssembly.FinalSurface view, Column lip) {
		try (var reader = FluvialReader.open(view.form(), BlockCompositionAssembly.Lease.none())) {
			for (var expected : view.facts().columns()) {
				assertEquals(expected, view.column(expected.x(), expected.z()));
				assertEquals(expected, reader.exactColumn(expected.x(), expected.z()));
			}
			return water(view.facts(), lip.x(), lip.z());
		}
	}

	@Test void jointLiftMustInvalidateThePreEditFallBeforeTheOnlyDebit() {
		// S6P/R3 42/23. One still source feeds the lip. The old pool has
		// one block of water, the funded lift consumes that last block.
		var source = river(32672, 94, 90, 92, 23);
		var lip = river(32673, 94, 90, 92, 23);
		var pool = river(32674, 94, 89, 90, 23);
		var old = water(BlockFacts.of(List.of(source, lip, pool)), lip.x(), lip.z());
		checkPool(old, pool);
		assertEquals(WaterColumnType.WATERFALL, old.type(index(lip)));
		assertTrue(connected(old, lip, pool));

		var bed = FoundationAttemptBoundaryTest.lift(pool.x(), pool.z(), pool.solidTopY(), pool.waterTopY());
		var raised = new Column(pool.x(), pool.z(), bed.top(), NO_Y, WetKind.DRY, Material.ALLUVIAL_PLAIN,
			1, bed.node(), false, NO_KEY, null, List.of());
		var facts = BlockFacts.of(List.of(source, lip, raised));
		var state = new ErosionState(new Lattice(3, 3, 1), new float[9], new byte[9], new float[9], new float[9], 0);
		state.supply = new SparseColumn(9, 0f);
		state.supply.set(bed.node(), bed.debit().originalThickness());
		var frame = frame(lip);
		var dryProposal = new BlockCompositionAssembly.Result(facts, List.of(bed.debit()), null, 0, 0, 0, 0, 0, 0, 0);
		var cancel = new CancellationException("abort disconnected witness before debit");
		var rejected = new Settlement();
		rejected.inspect = view -> {
			assertSame(dryProposal.reservations(), view.reservations());
			var column = view.column(pool.x(), pool.z());
			// Mutation: offer the old water plan at the revocable boundary.
			var failure = assertThrows(AssertionError.class, () -> checkPool(old, column));
			assertTrue(failure.getMessage().contains("final pool at 32674,94"));
			var revised = checkedWater(view, lip);
			checkPool(revised, column);
			assertFalse(connected(revised, lip, column));
			assertEquals(WaterColumnType.STILL, revised.type(index(lip)));
			throw cancel;
		};
		assertSame(cancel, assertThrows(CancellationException.class,
			() -> NativeAdaptivePreparation.settle(frame, facts, dryProposal, state, rejected)));
		assertEquals(0, rejected.finishes);
		// No settlement of the disconnected edit. The one-block proposal
		// from the lower substrate keeps the pool and can settle exactly once.
		assertEquals(4f, state.supply.get(bed.node()));
		var kept = FoundationAttemptBoundaryTest.lift(pool.x(), pool.z(), 88, 89);
		var wet = new Column(pool.x(), pool.z(), kept.top(), 90, WetKind.RIVER, Material.BED_GRAVEL,
			1, kept.node(), false, 23, null, List.of());
		var accepted = BlockFacts.of(List.of(source, lip, wet));
		var early = BlockFacts.of(List.of(source, lip, pool));
		var proposal = new BlockCompositionAssembly.Result(early, List.of(kept.debit()), null, 0, 0, 0, 0, 0, 0, 0);
		var active = new Settlement();
		active.inspect = view -> {
			assertSame(accepted, view.facts());
			assertEquals(wet, view.column(wet.x(), wet.z()));
			assertEquals(4f, state.supply.get(kept.node()));
			var planned = checkedWater(view, lip);
			checkPool(planned, wet);
			assertTrue(connected(planned, lip, wet));
		};
		NativeAdaptivePreparation.settle(frame, accepted, proposal, state, active);
		assertEquals(1, active.finishes);
		assertEquals(3f, state.supply.get(kept.node()));
		assertEquals(wet, accepted.column(pool.x(), pool.z()));
		System.out.println("N3 42/23 x=32674 z=94 bed=89->90 WATERFALL->STILL dry=true staleRejected=true");
	}

	// Installed by the retry fixture at the real S3 settle barrier. Retain
	// neither a page nor a reader. Matching columns use the final material view.
	static final class Settlement implements PublicationMemory, NativeAdaptivePreparation.SettlementWitness {
		private final List<BlockCompositionAssembly.Reservation> pending = new ArrayList<>();
		private boolean open;
		private Column sample;
		private Consumer<BlockCompositionAssembly.FinalSurface> inspect;
		int starts, finishes, discards;
		long requested, q4, atDiscard;

		@Override public void q4Bytes(long bytes) { q4 = bytes; }

		@Override public boolean reserve(long bytes) {
			requested = Math.addExact(requested, bytes);
			return true;
		}

		@Override public void beforeSettlement(BlockCompositionAssembly.FinalSurface view, ErosionState state) {
			var checked = view.form();
			var facts = view.facts();
			assertFalse(open);
			open = true;
			starts++;
			if (!facts.isEmpty()) assertSame(facts, checked.blockFacts());
			assertTrue(pending.isEmpty());
			if (inspect != null) inspect.accept(view);
			for (var debit : view.reservations()) {
				assertEquals(Float.floatToRawIntBits(debit.originalThickness()), Float.floatToRawIntBits(state.supply.get(debit.node())));
				pending.add(debit);
			}
			if (!facts.columns().isEmpty()) {
				var first = facts.columns().getFirst();
				assertEquals(first, view.column(first.x(), first.z()));
				sample = new Column(first.x(), first.z(), first.solidTopY(), first.waterTopY(), first.wet(),
					first.material(), first.materialDepth(), first.materialSource(), first.bareBedrock(), first.geometrySource(),
					first.section(), List.copyOf(first.faces()), List.copyOf(first.layers()), first.sectionOnly(), first.materialOnly());
			}
		}

		@Override public void afterSettlement(ErosionState state, double rounding) {
			assertTrue(open);
			double residual = 0;
			for (var debit : pending) {
				float left = state.supply.get(debit.node());
				double area = state.lattice.cellArea();
				double target = (debit.originalThickness() * area - debit.spent()) / area;
				assertTrue(left <= target && Math.nextUp(left) > target);
				residual += ((double) debit.originalThickness() - left) * area - debit.spent();
			}
			assertEquals(residual, rounding);
			System.out.println("N3 settle attempt=" + starts + " parcels=" + pending.size() + " rounding=" + rounding);
			pending.clear();
			open = false;
			finishes++;
		}

		void verify(BlockFacts facts) {
			assertFalse(open);
			assertEquals(starts, finishes);
			if (sample != null) assertEquals(sample, facts.column(sample.x(), sample.z()));
		}

		@Override public void discardAttempt() {
			assertFalse(open);
			sample = null;
			atDiscard = q4;
			discards++;
		}
	}
}
