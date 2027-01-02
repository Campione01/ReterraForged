package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.Arrays;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner.Column;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner.Columns;

/**
 * The infinite-source flood of a broad river, the same for every chunk that asks.
 * <p>
 * Between two sources the game makes a third, so whether a column is one can hang on a step far away. A chunk that counts only what
 * its own square shows draws another line than its neighbour, whose square ends elsewhere, however large both are. Two rules take
 * the square out of the answer.
 * <ol>
 * <li>The flood runs in steps of one block, {@link #STEPS} at most. A column then depends on the columns within that many blocks of
 * it and on nothing else. A flood that would go on is stopped at the same column by every chunk, and what lies behind stays as
 * planned.</li>
 * <li>A chunk looks less far than that only with a proof that the rest cannot matter. {@link BroadSteps} finds every step whose
 * flood can come in. What those steps do is then worked out twice in a square around the chunk, for the columns whose sources are
 * asked for and for those in and beside the box of a step: once as if nothing stood anywhere else, once as if everything else were as
 * full as these steps allow. The truth lies between the two. If they agree around the chunk, nothing else can change it. If not, the
 * square grows, or all of it is worked out.</li>
 * </ol>
 * A source at one height never depends on what happens higher up, so each level can be judged with the steps of that level.
 * <p>
 * Frost can open one more block below a column that is one block deep, under still water that feeds a lip and under a lip that runs dry
 * beside ice ({@link FluvialWaterPlanner}). The first run takes the bed as planned, the second one takes it open. In an open lip the block
 * is a source where two others meet, and then it can make the next, along a whole row of them. Where the runs differ by such a block the
 * climate is asked, and then the planned columns tell how deep the still water lies. Whether a lip runs dry hangs on running water, and
 * that only the settle knows. A chunk whose water hangs on such a lip has to settle the whole flood ({@link #reach}).
 */
final class BroadFlood {
	/**
	 * The most steps a flood runs, one block each. Water 300 blocks wide on the slant is a box of 212 by 212 blocks, and a flood along two
	 * of its sides takes 424 steps. The other 12 are for the lip, which fills first. The widest bed is 96 blocks, 173 where it opens at a
	 * mouth, and that takes 244. Only a flood that needs the reach is followed so far.
	 */
	static final int STEPS = 436;
	/** Blocks beyond a chunk that can matter to it: the flood's run, then the water its sources feed. */
	static final int REACH = STEPS + FluvialWaterPlanner.FLOOD_MARGIN;
	/** The source top of a column without a source. */
	static final int NONE = Integer.MIN_VALUE;
	private static final int GROWTH = 16;

	private final int originX, originZ, sizeX, sizeZ;
	private final int[] sides, top, bed, source;
	/** The wet columns that are worked out, and the still ones among them. Those beside them are read for their planned tops alone. */
	private final boolean[] inside, still;
	/** The columns one block deep whose bed frost could still lay a block deeper, as far as is known. */
	private final boolean[] shallow;
	private final int[] open, risen, lookedAt;
	private int[] reach;
	private boolean cut;

	/**
	 * @param reach blocks beyond the chunk (west, north, east, south) to begin with
	 * @param settled the same for the square that is to be settled, no further out than the reach
	 */
	static BroadFlood around(Columns columns, FluvialWaterPlanner.Freezer freezer, int minBlockX, int minBlockZ, int[] reach, int[] settled) {
		int[] square = reach.clone();
		for (boolean whole = false;;) {
			BroadFlood flood = new BroadFlood(columns, minBlockX, minBlockZ, square, settled, whole);
			int[] most = flood.most(square, columns.steps);
			if (flood.settles(most, minBlockX, minBlockZ)) return flood;
			if (flood.widen(most, square)) continue;
			// The climate comes from the tiles, and far from the chunk a question makes one. So it is asked no sooner than here.
			if (flood.freeze(columns, freezer, most) && flood.settles(flood.most(square, columns.steps), minBlockX, minBlockZ)) return flood;
			// No edge lets in water that matters, so a column that was left out does. With none left out it is a lip beside ice.
			if (whole) {
				flood.reach = square;
				return flood;
			}
			whole = true;
		}
	}

	/** @param whole to work out the whole square, else only the columns to be settled and those in and beside the box of a step */
	private BroadFlood(Columns columns, int minBlockX, int minBlockZ, int[] square, int[] settled, boolean whole) {
		this.reach = settled;
		this.originX = minBlockX - square[0] - 1;
		this.originZ = minBlockZ - square[1] - 1;
		this.sizeX = WaterPlan.CHUNK_SIZE + square[0] + square[2] + 2;
		this.sizeZ = WaterPlan.CHUNK_SIZE + square[1] + square[3] + 2;
		this.sides = new int[] { -1, -this.sizeX, 1, this.sizeX };
		int area = this.sizeX * this.sizeZ;
		this.top = new int[area];
		this.bed = new int[area];
		this.source = new int[area];
		this.inside = new boolean[area];
		this.still = new boolean[area];
		this.shallow = new boolean[area];
		this.open = new int[area];
		this.risen = new int[area];
		this.lookedAt = new int[area];
		boolean[] read = new boolean[area];
		int[] asked = whole ? square : settled;
		this.mark(new int[] { minBlockX - asked[0] - 1, minBlockZ - asked[1] - 1, minBlockX + WaterPlan.CHUNK_SIZE + asked[2],
			minBlockZ + WaterPlan.CHUNK_SIZE + asked[3] }, 0, read);
		if (!whole) {
			// A flood stays in its box, but the water beside the box feeds it.
			for (List<int[]> level : columns.steps.boxes.values()) {
				for (int[] box : level) this.mark(box, 1, read);
			}
		}
		boolean rills = false;
		for (int i = 0; i < area; i++) {
			if (!read[i]) {
				this.top[i] = WaterSurfaceResolver.NO_WATER;
				continue;
			}
			Column column = columns.at(this.originX + i % this.sizeX, this.originZ + i / this.sizeX);
			boolean rill = FluvialLandform.isRill(column.landform());
			this.top[i] = column.top();
			this.bed[i] = column.bed();
			this.shallow[i] = !rill && column.bed() == column.top() - 1;
			this.inside[i] &= column.top() != WaterSurfaceResolver.NO_WATER;
			rills |= rill;
		}
		for (int i = 0; i < area; i++) {
			if (!this.inside[i]) continue;
			boolean still = true;
			for (int side : this.sides) {
				int beside = this.top[i + side];
				still &= beside == WaterSurfaceResolver.NO_WATER || beside >= this.top[i] || beside == this.bed[i + side];
			}
			this.still[i] = still || rills && columns.lakeFeedsRill(this.originX + i % this.sizeX, this.originZ + i / this.sizeX);
		}
		this.least();
	}

	/** Marks a box with so many blocks around it, as far as the square goes: to be worked out, and with one block more to be read. */
	private void mark(int[] box, int around, boolean[] read) {
		for (int more = 0; more < 2; more++) {
			boolean[] marked = more == 0 ? this.inside : read;
			// The outermost ring of the square is never worked out.
			int edge = 1 - more, by = around + more;
			int from = Math.max(edge, box[0] - by - this.originX), to = Math.min(this.sizeX - edge, box[2] + by + 1 - this.originX);
			int last = Math.min(this.sizeZ - edge, box[3] + by + 1 - this.originZ);
			for (int z = Math.max(edge, box[1] - by - this.originZ); z < last && from < to; z++) {
				Arrays.fill(marked, z * this.sizeX + from, z * this.sizeX + to, true);
			}
		}
	}

	/**
	 * Runs the flood. {@code level} brings the water beside the columns that are worked out and takes the highest source of each of
	 * them, its bed for none. False when steps were left to do.
	 *
	 * @param known null, or the steps that say where a flood is possible at all. Then every shallow bed is open, and a lip there has its own
	 *     one block deeper
	 */
	private boolean run(int[] level, @Nullable BroadSteps known) {
		int count = 0;
		for (int i = 0; i < level.length; i++) {
			if (!this.inside[i]) continue;
			level[i] = this.still[i] ? this.top[i] : known != null && this.shallow[i] ? this.bed[i] - 1 : this.bed[i];
			this.open[count++] = i;
		}
		Arrays.fill(this.lookedAt, -1);
		for (int step = 0;; step++) {
			// All of a step's columns are judged before one of them rises, so no source runs further than a block.
			int rising = 0;
			for (int k = 0; k < count; k++) {
				int i = this.open[k], y = level[i] + 1;
				// If the bed stays as planned after all, the block above it needs no source in it.
				if (this.floods(level, i, y, known) || y == this.bed[i] && this.floods(level, i, y + 1, known)) this.risen[rising++] = i;
			}
			if (rising == 0) return true;
			if (step == STEPS) return false;
			for (int k = 0; k < rising; k++) level[this.risen[k]]++;
			count = 0;
			for (int k = 0; k < rising; k++) {
				int i = this.risen[k];
				count = this.look(i, step, count);
				for (int side : this.sides) count = this.look(i + side, step, count);
			}
		}
	}

	/** Whether two sources at height y stand beside a column, and a flood is possible there. */
	private boolean floods(int[] level, int i, int y, @Nullable BroadSteps known) {
		int beside = 0;
		for (int side : this.sides) {
			int bed = this.bed[i + side];
			if (level[i + side] >= y && (bed < y || bed == y && known != null && this.shallow[i + side])) beside++;
		}
		return beside >= 2 && (known == null || this.possible(i, y, known));
	}

	/** What is certain is possible. Else no water rises above its planned top without a step that can flood it. */
	private boolean possible(int i, int y, BroadSteps known) {
		return y <= this.source[i]
			|| y <= known.highest && (y <= this.top[i] || known.mayFlood(this.originX + i % this.sizeX, this.originZ + i / this.sizeX, y));
	}

	private int look(int i, int step, int count) {
		if (!this.inside[i] || this.lookedAt[i] == step) return count;
		this.lookedAt[i] = step;
		this.open[count] = i;
		return count + 1;
	}

	/**
	 * The flood if every column that is not worked out were empty and every bed as planned. A shallow lip without a source is then told apart
	 * like in the other run: at its bed if the block in it would be one as soon as frost opens it, else one deeper.
	 */
	private void least() {
		Arrays.fill(this.source, NONE);
		this.cut = !this.run(this.source, null);
		for (int i = 0; i < this.source.length; i++) {
			if (this.shallow[i] && this.source[i] == this.bed[i] && !this.floods(this.source, i, this.bed[i], null)) this.source[i]--;
		}
	}

	/** The flood if every column that is not worked out were as full as the steps allow. */
	private int[] most(int[] square, BroadSteps known) {
		int[] most = new int[this.top.length];
		Arrays.fill(most, NONE);
		for (int i = 0; i < most.length; i++) {
			if (this.inside[i] || this.top[i] == WaterSurfaceResolver.NO_WATER) continue;
			int x = i % this.sizeX, z = i / this.sizeX;
			// What stands beyond the farthest edge needs more steps than a flood has.
			if (x == 0 && square[0] == REACH || z == 0 && square[1] == REACH || x == this.sizeX - 1 && square[2] == REACH
				|| z == this.sizeZ - 1 && square[3] == REACH) continue;
			int y = known.highest;
			while (y > this.top[i] && !this.possible(i, y, known)) y--;
			most[i] = y;
		}
		this.run(most, known);
		return most;
	}

	/**
	 * Asks the climate about every shallow bed whose block could have made a difference, there or in a column beside it. False when none has
	 * become certain. A lip with ice beside it stays uncertain, and so does a column that is not worked out if ice can stand there or beside it.
	 */
	private boolean freeze(Columns columns, FluvialWaterPlanner.Freezer freezer, int[] most) {
		boolean certain = false;
		for (int raised = 0; raised < most.length; raised++) {
			if (!this.inside[raised] || most[raised] <= this.source[raised]) continue;
			for (int k = 0; k <= this.sides.length; k++) {
				int i = k < this.sides.length ? raised + this.sides[k] : raised, y = this.bed[i];
				if (!this.shallow[i] || y <= this.source[raised] || y > most[raised]) continue;
				int x = this.originX + i % this.sizeX, z = this.originZ + i / this.sizeX;
				if (this.still[i]) {
					if (FluvialWaterPlanner.keepsLiquidUnderIce(columns, x, z, freezer)) this.bed[i]--;
				} else if (freezesAt(columns, freezer, x, y + 1, z)) {
					continue;
				}
				this.shallow[i] = false;
				certain = true;
			}
		}
		if (certain) this.least();
		return certain;
	}

	private static boolean freezesAt(Columns columns, FluvialWaterPlanner.Freezer freezer, int x, int y, int z) {
		for (int k = 0; k < 5; k++) {
			int nx = x + (k == 1 ? -1 : k == 2 ? 1 : 0), nz = z + (k == 3 ? -1 : k == 4 ? 1 : 0);
			if (columns.top(nx, nz) != WaterSurfaceResolver.NO_WATER && freezer.freezes(nx, y, nz)) return true;
		}
		return false;
	}

	/** Whether no column that is not worked out, and no bed that is uncertain, can change one around the chunk. */
	private boolean settles(int[] most, int minBlockX, int minBlockZ) {
		int around = FluvialWaterPlanner.FLOOD_MARGIN, last = WaterPlan.CHUNK_SIZE - 1 + around;
		for (int z = minBlockZ - around; z <= minBlockZ + last; z++) {
			int row = (z - this.originZ) * this.sizeX - this.originX, from = row + minBlockX - around, to = row + minBlockX + last + 1;
			if (!Arrays.equals(most, from, to, this.source, from, to)) return false;
		}
		return true;
	}

	/** Moves out the edges from beyond which water could still come. False when there is none. */
	private boolean widen(int[] most, int[] square) {
		boolean moved = false;
		for (int side = 0; side < 4; side++) {
			boolean fuller = false;
			for (int k = this.edgeLength(side); k > 0; k--) {
				int i = this.edge(side, k);
				fuller |= this.inside[i] && most[i] > this.source[i];
			}
			if (!fuller || square[side] == REACH) continue;
			square[side] = Math.min(REACH, square[side] + GROWTH);
			moved = true;
		}
		return moved;
	}

	private int edgeLength(int side) {
		return (side % 2 == 0 ? this.sizeZ : this.sizeX) - 2;
	}

	// The k-th column along the west, north, east or south edge inside the ring, counted from 1.
	private int edge(int side, int k) {
		return switch (side) {
			case 0 -> 1 + k * this.sizeX;
			case 1 -> k + this.sizeX;
			case 2 -> this.sizeX - 2 + k * this.sizeX;
			default -> k + (this.sizeZ - 2) * this.sizeX;
		};
	}

	/**
	 * Blocks beyond the chunk (west, north, east, south) that have to be settled: those asked for, or all that was worked out where the flood
	 * hangs on a lip that may run dry beside ice.
	 */
	int[] reach() {
		return this.reach;
	}

	/** Whether the flood was stopped before its end, so that the settle must not carry it on. */
	boolean cut() {
		return this.cut;
	}

	/** The highest source block of each column of a square within this one, {@link #NONE} without a source and on the outermost ring. */
	int[] sources(int x0, int z0, int width, int depth) {
		int[] sources = new int[width * depth];
		for (int i = 0; i < sources.length; i++) {
			int at = x0 + i % width - this.originX + (z0 + i / width - this.originZ) * this.sizeX;
			sources[i] = this.source[at] > this.bed[at] ? this.source[at] : NONE;
		}
		return sources;
	}
}
