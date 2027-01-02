package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4LakePlacement;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Q4PlacementGate;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterPlan;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.WaterSurfaceResolver;

/** Verifies paid inland lake transitions with the same solid and water quantizers as native placement. */
final class NativeQ4Placement implements Q4PlacementGate, Round6Contracts.Quantizer, Q4LakePlacement.WorkspaceGrant {
	private static final int CHUNK = FluvialWaterPlanner.CHUNK_SIZE;
	private static final int NO_WATER = WaterSurfaceResolver.NO_WATER;
	private static final int SAME = 0, WET = 4, TRANSITION = 8;
	/** The plan of a column's chunk reads the settled halo of the chunk and one block more. A step to lower water can read further. */
	private static final int PLAN_REACH_BLOCKS = CHUNK + FluvialWaterPlanner.SETTLE_RADIUS;
	private final Levels levels;
	private final boolean retainFrame;
	private final LongConsumer grant;
	private long readerBytes, proposalBytes, receiptBytes;
	private Q4LakePlacement.Pricing pricing;

	NativeQ4Placement(Levels levels) {
		this(levels, false);
	}

	NativeQ4Placement(Levels levels, boolean retainFrame) {
		this(levels, retainFrame, ignored -> {});
	}

	NativeQ4Placement(Levels levels, boolean retainFrame, LongConsumer grant) {
		this.levels = levels;
		this.retainFrame = retainFrame;
		this.grant = grant;
	}

	void pricing(Consumer<String> event) {
		this.pricing = event == null ? null : new Q4LakePlacement.Pricing(event);
	}

	@Override public Q4LakePlacement.Pricing pricing() { return this.pricing; }

	@Override public void readers(long bytes) {
		this.grant.accept(Math.addExact(bytes, Math.addExact(this.proposalBytes, this.receiptBytes)));
		this.readerBytes = bytes;
	}

	@Override public void proposal(long bytes) {
		this.grant.accept(Math.addExact(bytes, Math.addExact(this.readerBytes, this.receiptBytes)));
		this.proposalBytes = bytes;
	}

	@Override public void receipts(long bytes) {
		// The complete candidate becomes part of the pending total in one window change.
		this.grant.accept(Math.addExact(bytes, this.readerBytes));
		this.proposalBytes = 0;
		this.receiptBytes = bytes;
	}

	@Override public void resize(long bytes) {
		long held = Math.addExact(this.receiptBytes, Math.addExact(this.readerBytes, this.proposalBytes));
		this.grant.accept(Math.addExact(held, bytes));
	}

	@Override public boolean retainFrame() { return this.retainFrame; }

	@Override public Round6Contracts.Quantizer quantizer() { return this; }

	@Override public int solidTopY(double ground) { return this.levels.scale(this.normalized(ground)); }

	@Override public int waterTopY(double water) { return WaterSurfaceResolver.storedTop(water, this.levels, true); }

	@Override public float dryHeadGround(double water) {
		int target = Math.addExact(this.waterTopY(water), 1);
		float ground = target;
		if (this.solidTopY(ground) < target) ground = Math.nextUp(ground);
		return this.solidTopY(ground) == target ? ground : Float.NaN;
	}

	private float normalized(double blocks) { return (float) (blocks / this.levels.worldHeight); }

	/** @param trial whether the reader holds the bare lattice of a trial, whose lakes need no height
	 * @param rows the workers that a scan may use between two reads of the coordinator */
	static FilteredBase view(Heightmap terrain, NativeAdaptivePlacementBase base, FluvialReader reader,
	                         RealisticFluvialOverlay overlay, boolean trial, RowParallel rows) {
		var h = reader.header();
		var craters = RegionalCraterReserve.nearby(terrain, h.originX, h.originZ, h.width, h.height, h.spacing, 0);
		return new FilteredBase() {
			private final Cell cell = new Cell();
			private final Object scratch = overlay.newScratch();
			private final int units = terrain.levels().worldHeight;

			@Override public double height(int x, int z) { return base.height(x, z); }

			@Override public int lakeAt(int x, int z, BlockSample out) {
				return trial ? reader.latticeLakeAt(x, z) : FilteredBase.super.lakeAt(x, z, out);
			}

			@Override public boolean covers(int minX, int minZ, int maxX, int maxZ) { return base.covers(minX, minZ, maxX, maxZ); }

			@Override public void scan(int minX, int minZ, int maxX, int maxZ) { base.scan(minX, minZ, maxX, maxZ, rows); }

			@Override public void scan(Set<Column> columns, int reach) { base.scan(columns, reach, rows); }

			@Override public boolean sample(int x, int z, BlockSample out) {
				double raw = height(x, z);
				if (!Double.isFinite(raw)) return false;
				reader.sample(x, z, raw, out);
				if (craters != null && Double.isFinite(out.water) && craters.reserved(x, z, 0)) return false;
				if (!out.owned || !Double.isFinite(out.height) || out.landform == BlockSample.SEA) return false;
				this.cell.reset();
				this.cell.height = (float) (raw / this.units);
				this.cell.beachNoise = terrain.beachNoise().compute(x, z, 0);
				overlay.compose(this.cell, x, z, this.scratch);
				// Coastal changes and failed exact-column encoding cannot certify an inland transition.
				if (!Float.isFinite(this.cell.height) || this.cell.fluvialLandform != RealisticFluvialOverlay.landform(out)
					|| this.cell.fluvialBlock != out.exactColumn) return false;
				out.height = (double) this.cell.height * this.units;
				// Trial readers predate the producer stamp. Pass their block level straight to the new-land quantizer.
				if (!FluvialLandform.holdsWater(this.cell.fluvialLandform)) out.water = Double.NaN;
				return true;
			}

			@Override public void close() { base.close(); }
		};
	}

	@Override public Result verify(TerraceDrainage.BlockBase postFilterBase, Trial trial, SolveControl control) {
		throw new UnsupportedOperationException("Native Q4 requires independently filtered trial views");
	}

	@Override public Result verifyNative(FilteredBase previous, FilteredBase proposed, Trial trial, SolveControl control) {
		int lakeTop = this.waterTopY(trial.lakeWater());
		int dryTop = lakeTop + 1;
		var before = this.sampler(previous);
		var after = this.sampler(proposed);
		var plans = new Plans(before, after, lakeTop, control);
		try {
			var chunks = new HashSet<Column>();
			long origins = 0;
			for (var point : trial.paidColumns()) {
				control.check();
				var prior = this.at(before, point);
				var next = this.at(after, point);
				require(prior.mark == FluvialLandform.LAKE && prior.water == lakeTop
					&& next.mark == FluvialLandform.FLOODPLAIN && next.solid == dryTop && next.water == NO_WATER,
					"paid column is not a dry lake-head transition", point);
				require(plans.matches(point, TRANSITION), "native plan did not dry a paid column", point);
				if (origins == 0) {
					origins = Q4LakePlacement.originBytes(trial.paidColumns().size());
					plans.adjust(origins);
				}
				for (int z = chunk(point.z() - 1); z <= chunk(point.z() + 1); z += CHUNK) {
					for (int x = chunk(point.x() - 1); x <= chunk(point.x() + 1); x += CHUNK) {
						chunks.add(new Column(x, z));
					}
				}
			}
			plans.clearVisits();
			int shared = 0;
			for (var origin : chunks) {
				control.check();
				for (int dz = -1; dz <= CHUNK; dz++) {
					for (int dx = -1; dx <= CHUNK; dx++) {
						var point = new Column(origin.x() + dx, origin.z() + dz);
						if (!plans.first(point)) {
							shared++;
							continue;
						}
						if (!trial.paidColumns().contains(point)) {
							require(this.at(before, point).sameBlocks(this.at(after, point))
								&& plans.matches(point, SAME), "unpaid halo column changed", point);
						}
					}
				}
			}
			plans.adjust(-origins);
			previous.scan(trial.protectedColumns(), PLAN_REACH_BLOCKS);
			proposed.scan(trial.protectedColumns(), PLAN_REACH_BLOCKS);
			for (var point : trial.protectedColumns()) {
				control.check();
				require(this.at(before, point).equals(this.at(after, point))
					&& plans.matches(point, SAME),
					"protected sill or escape changed", point);
			}
			previous.scan(trial.retainedWet(), PLAN_REACH_BLOCKS);
			proposed.scan(trial.retainedWet(), PLAN_REACH_BLOCKS);
			for (var point : trial.retainedWet()) {
				require(plans.matches(point, WET), "lost lake level", point);
			}
			int wet = plans.connected(trial.retainedWet(), trial.wetAnchor());
			require(wet == trial.retainedWet().size(), "retained lake disconnected", trial.wetAnchor());
			return new Result(lakeTop, dryTop, shared, wet, null);
		} catch (Uncertified invalid) {
			return new Result(lakeTop, dryTop, 0, 0, invalid.getMessage());
		} finally {
			resize(0);
		}
	}

	@Override public void verifyFinalNative(FilteredBase placed, Admission admission, SolveControl control) {
		int lakeTop = this.waterTopY(admission.lakeWater());
		int dryTop = lakeTop + 1;
		var sampler = this.sampler(placed);
		var plans = new Plans(sampler, null, lakeTop, control);
		var sample = new BlockSample();
		try {
			for (var point : admission.paidBlocks()) {
				control.check();
				var column = this.at(sampler, point);
				require(column.solid == dryTop && column.water == NO_WATER && column.mark == FluvialLandform.FLOODPLAIN
					&& plans.placed(point).dry(point, dryTop), "packed form changed the paid surface", point);
			}
			var anchor = admission.wetAnchor();
			require(placed.sample(anchor.x(), anchor.z(), sample) && sample.lake >= 0, "packed form lost the lake anchor", anchor);
			int lake = sample.lake;
			long retainedDepth = 0;
			placed.scan(admission.retainedWet(), PLAN_REACH_BLOCKS);
			for (var point : admission.retainedWet()) {
				control.check();
				var plan = plans.placed(point);
				int local = index(point.x(), point.z());
				require(placed.sample(point.x(), point.z(), sample) && sample.lake == lake
					&& plan.has(4, local), "packed form changed the retained lake", point);
				retainedDepth += (long) lakeTop - plan.heights[local];
			}
			require(retainedDepth >= admission.minimumMeanDepth() * admission.retainedWet().size(),
				"packed form lost the retained lake depth", anchor);
			placed.scan(admission.protectedBlocks().keySet(), PLAN_REACH_BLOCKS);
			for (var entry : admission.protectedBlocks().entrySet()) {
				control.check();
				var point = entry.getKey();
				require(placed.sample(point.x(), point.z(), sample)
					&& entry.getValue().equals(new ProtectedColumn(sample.height, sample.water, sample.landform)),
					"packed form changed a protected lake column", point);
				if (Double.isNaN(sample.water)) {
					require(plans.placed(point).dry(point, this.solidTopY(sample.height)),
						"packed form blocked a protected dry escape", point);
				}
			}
		} catch (Uncertified invalid) {
			throw new PackedRefusal("Uncertified packed Q4: " + invalid.getMessage());
		} finally {
			resize(0);
		}
	}

	private FluvialWaterPlanner.ColumnSampler sampler(FilteredBase view) {
		var sample = new BlockSample();
		var cell = new Cell();
		return (x, z) -> {
			if (!view.sample(x, z, sample)) throw new Uncertified("missing exact column at (" + x + ", " + z + ")");
			cell.height = this.normalized(sample.height);
			cell.fluvialLandform = RealisticFluvialOverlay.landform(sample);
			if (FluvialLandform.holdsWater(cell.fluvialLandform)) {
				WaterSurfaceResolver.publishWater(cell, sample.water, this.levels.worldHeight, true, this.levels.water * this.levels.worldHeight);
			} else {
				cell.fluvialWaterLevel = 0.0F;
			}
			cell.fluvialBlock = sample.exactColumn;
			return cell;
		};
	}

	private Placed at(FluvialWaterPlanner.ColumnSampler sampler, Column point) {
		var cell = sampler.sample(point.x(), point.z());
		return new Placed(WaterSurfaceResolver.floorY(cell, this.levels), WaterSurfaceResolver.surfaceY(cell, this.levels),
			cell.fluvialLandform, cell.height, cell.fluvialWaterLevel);
	}

	/**
	 * One transient plan pair. A page stores the answers needed after eviction, so a
	 * second touch never repeats sampling, cancellation or water settlement.
	 */
	private final class Plans {
		final FluvialWaterPlanner.ColumnSampler before, after;
		final SolveControl control;
		final int level;
		long[] keys;
		Answers[] pages;
		int count;
		long payload;

		Plans(FluvialWaterPlanner.ColumnSampler before, FluvialWaterPlanner.ColumnSampler after, int level, SolveControl control) {
			this.before = before;
			this.after = after;
			this.level = level;
			this.control = control;
		}

		long bytes() {
			return 80 + payload + (keys == null ? 0 : 2 * arrayBytes(8L * keys.length));
		}

		void adjust(long delta) {
			if (delta == 0) return;
			resize(Math.addExact(bytes(), delta));
			payload = Math.addExact(payload, delta);
		}

		private int slot(long key) {
			long mixed = (key ^ (key >>> 29)) * 0x9e3779b97f4a7c15L;
			int at = (int) (mixed >>> Long.numberOfLeadingZeros(keys.length - 1L));
			while (pages[at] != null && keys[at] != key) at = (at + 1) & (keys.length - 1);
			return at;
		}

		private void grow() {
			int capacity = keys == null ? 16 : Math.multiplyExact(keys.length, 2);
			resize(bytes() + 2 * arrayBytes(8L * capacity));
			var oldKeys = keys;
			var oldPages = pages;
			keys = new long[capacity];
			pages = new Answers[capacity];
			if (oldPages != null) {
				for (int i = 0; i < oldPages.length; i++) {
					if (oldPages[i] == null) continue;
					int at = slot(oldKeys[i]);
					keys[at] = oldKeys[i];
					pages[at] = oldPages[i];
				}
				resize(bytes());
			}
		}

		private Answers page(int x, int z, boolean create) {
			long key = (long) chunk(x) << 32 | Integer.toUnsignedLong(chunk(z));
			if (keys == null) {
				if (!create) return null;
				grow();
			}
			int at = slot(key);
			if (pages[at] != null || !create) return pages[at];
			if (count * 2 == keys.length) {
				grow();
				at = slot(key);
			}
			resize(bytes() + Answers.bytes(after == null));
			keys[at] = key;
			count++;
			var result = new Answers(after == null);
			payload += result.bytes();
			return pages[at] = result;
		}

		// Only the paid pass needs the transition answers. Reuse that plane for
		// visited halo sites, then for the remaining wet sites in the flood.
		void clearVisits() {
			for (Answers row : pages) if (row != null) Arrays.fill(row.bits, TRANSITION, 12, 0L);
		}

		boolean first(Column p) {
			Answers row = page(p.x(), p.z(), false);
			// A first touch of an unpaid chunk is recorded by matches after both direct samples.
			return row == null || row.mark(TRANSITION, index(p.x(), p.z()));
		}

		private void fluid(long workspace) {
			resize(Math.addExact(bytes(), workspace));
		}

		/** For paid sites the predicate is lake -> dry. For an unpaid halo or protected
		 * site it is exact plan equality. A wet site may also be a protected site. */
		boolean matches(Column p, int field) {
			Answers row = page(p.x(), p.z(), false);
			int index = index(p.x(), p.z());
			if (row == null) {
				int x = chunk(p.x()), z = chunk(p.z());
				control.check();
				row = page(p.x(), p.z(), true);
				WaterPlan left = FluvialWaterPlanner.planTrial(levels, before, x, z, this::fluid);
				// The original wet predicate short-circuits before requesting the after plan.
				if (field == WET && !lake(left, index, level)) return false;
				control.check();
				WaterPlan right = FluvialWaterPlanner.planTrial(levels, after, x, z, this::fluid);
				for (int i = 0; i < WaterPlan.COLUMNS; i++) {
					boolean lake = lake(left, i, level);
					if (lake && lake(right, i, level)) row.mark(WET, i);
					if (field != WET && samePlan(left, right, i)) row.mark(SAME, i);
					if (field == TRANSITION && lake && dry(right, i, level + 1)) row.mark(TRANSITION, i);
				}
				if (field == SAME) row.mark(TRANSITION, index);
				resize(bytes());
			}
			return row.has(field, index);
		}

		Answers placed(Column p) {
			Answers row = page(p.x(), p.z(), false);
			if (row == null) {
				control.check();
				row = page(p.x(), p.z(), true);
				// The packed reader can contain channels. Its dense profiles are not
				// covered by the lake-only trial bound and still need on-demand admission.
				WaterPlan plan = FluvialWaterPlanner.plan(levels, before, chunk(p.x()), chunk(p.z()));
				for (int i = 0; i < WaterPlan.COLUMNS; i++) {
					if (plan.hasWater(i)) {
						if (lake(plan, i, level)) row.mark(4, i);
						row.heights[i] = plan.bed(i);
					} else {
						row.mark(0, i);
						row.heights[i] = plan.hasSeal(i) ? plan.sealTop(i) : Integer.MIN_VALUE;
					}
				}
			}
			return row;
		}

		int connected(Set<Column> wet, Column anchor) {
			// Reuse the visited halo bitmap after all comparisons. Every wet page is now present.
			clearVisits();
			for (Column p : wet) page(p.x(), p.z(), false).mark(8, index(p.x(), p.z()));
			var queue = new Q4LakePlacement.FloodQueue(wet.size(), held -> resize(bytes() + held));
			visit(queue, anchor.x(), anchor.z());
			int found = 0;
			while (!queue.isEmpty()) {
				if ((found++ & 255) == 0) control.check();
				long key = queue.remove();
				int x = (int) (key >> 32), z = (int) key;
				visit(queue, x - 1, z);
				visit(queue, x + 1, z);
				visit(queue, x, z - 1);
				visit(queue, x, z + 1);
			}
			return found;
		}

		private void visit(Q4LakePlacement.FloodQueue queue, int x, int z) {
			Answers row = page(x, z, false);
			if (row != null && row.clear(8, index(x, z))) queue.add(x, z);
		}
	}

	private static int index(int x, int z) { return WaterPlan.column(x & (CHUNK - 1), z & (CHUNK - 1)); }

	private static final class Answers {
		final long[] bits;
		final int[] heights;

		Answers(boolean placed) {
			bits = new long[placed ? 8 : 12];
			heights = placed ? new int[WaterPlan.COLUMNS] : null;
		}

		static long bytes(boolean placed) {
			return 48 + (placed ? arrayBytes(64) + arrayBytes(4L * WaterPlan.COLUMNS) : arrayBytes(96));
		}
		long bytes() { return bytes(heights != null); }
		boolean has(int field, int i) { return (bits[field + (i >>> 6)] & (1L << i)) != 0; }
		boolean mark(int field, int i) {
			boolean fresh = !has(field, i);
			bits[field + (i >>> 6)] |= 1L << i;
			return fresh;
		}
		boolean clear(int field, int i) {
			boolean present = has(field, i);
			bits[field + (i >>> 6)] &= ~(1L << i);
			return present;
		}
		boolean dry(Column point, int top) {
			int i = index(point.x(), point.z());
			return has(0, i) && heights[i] <= top;
		}
	}

	private static boolean lake(WaterPlan plan, int i, int level) {
		return plan.hasWater(i) && plan.landform(i) == FluvialLandform.LAKE
			&& plan.surface(i) == level && plan.waterTop(i) == level;
	}

	private static boolean dry(WaterPlan plan, int i, int solid) {
		return !plan.hasWater(i) && (!plan.hasSeal(i) || plan.sealTop(i) <= solid);
	}

	private static boolean samePlan(WaterPlan before, WaterPlan after, int i) {
		return before.type(i) == after.type(i) && before.landform(i) == after.landform(i)
			&& before.sealBottom(i) == after.sealBottom(i) && before.sealTop(i) == after.sealTop(i)
			&& (!before.hasWater(i) || before.bed(i) == after.bed(i) && before.surface(i) == after.surface(i)
				&& before.sameProfile(i, after));
	}

	private static int chunk(int block) { return Math.floorDiv(block, CHUNK) * CHUNK; }

	private static void require(boolean accepted, String detail, Column point) {
		if (!accepted) throw new Uncertified(detail + " at " + point);
	}

	private record Placed(int solid, int water, byte mark, float ground, float waterLevel) {
		boolean sameBlocks(Placed other) { return solid == other.solid && water == other.water && mark == other.mark; }
	}

	private static final class Uncertified extends RuntimeException {
		Uncertified(String detail) { super(detail); }
	}
}
