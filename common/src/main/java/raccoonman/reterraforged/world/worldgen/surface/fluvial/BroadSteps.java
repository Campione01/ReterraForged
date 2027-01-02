package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner.Columns;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner.Rivers;

/**
 * The steps of a broad river around one chunk, among them those that no column of its halo shows and whose flood still reaches it.
 * <p>
 * At one level a flood stays in the box of its step line ({@link FluvialWaterPlanner}). Take the inside of the halo and each of
 * these boxes with the two blocks around it. A column on the side of such a rectangle has one neighbour beyond it, and one source
 * does not flood it. A corner has two. It is closed when two rows of lower water run from it side by side to dry land or into
 * another of the rectangles: every column there has at most one neighbour outside the rows, so none of them can be the first to
 * flood. If higher water stands in both directions, its step line is traced, its box joins the others, and its own corners are
 * looked at in turn. Which direction is read first changes the number of columns read, never the outcome.
 * <p>
 * Once every corner is closed, a column in one of the rectangles is flooded to a level only where a box of that level lies, and
 * there only if that box can flood it ({@link #mayFlood}).
 * <p>
 * Far from the chunk a column is dear, so the stored lines of the rivers ({@link Rivers}) are asked first. Where they have no water as high
 * as the flood in the two rows, the rows close the corner unread, however long they are. A lake cannot stand higher there without the
 * lines telling: it touches no water of another level but the head of its outlet, and that line begins at the level of the lake.
 * <p>
 * A river can end in a lake or in the arms of a delta. Their columns do not name it, and a chunk out there may have none of its own in
 * the halo. The lines tell it whether to look for one ({@link #concern}).
 */
final class BroadSteps {
	/** Blocks around a box in which another step line would join it. */
	private static final int JOIN = 2;
	/** Blocks around a chunk whose sources can change its own plan: what they spill, and the ring its banks are sealed against. */
	private static final int TOUCHED = 2;

	private final Columns columns;
	private final @Nullable Rivers rivers;
	/** The boxes of the step lines (minX, minZ, maxX, maxZ) by level. {@link FluvialWaterPlanner#floodReach} fills and joins them. */
	final Map<Integer, List<int[]>> boxes;
	/** What each finished box can flood, row by row in the codes of {@link FluvialWaterPlanner#flood}. */
	private final Map<int[], byte[]> floods = new IdentityHashMap<>();
	/** The inside of the halo, the columns whose water the chunk needs, and the farthest ones that count. Each as a box. */
	private final int[] halo, needed, farthest;
	/** The level from which on a corner of the halo is closed without any box. */
	private final int[] closedFrom = new int[4];
	/** The highest level with a step line whose box holds a column the chunk needs. */
	int highest = Integer.MIN_VALUE;

	BroadSteps(Columns columns, Map<Integer, List<int[]>> boxes, int minBlockX, int minBlockZ) {
		this.columns = columns;
		this.rivers = columns.sampler.rivers();
		this.boxes = boxes;
		this.halo = inside(columns);
		this.needed = around(minBlockX, minBlockZ, FluvialWaterPlanner.FLOOD_MARGIN);
		this.farthest = around(minBlockX, minBlockZ, BroadFlood.REACH);
	}

	/**
	 * Whether a flood that a broad river has a part in could change the plan of a chunk whose halo shows no such river. It could come in
	 * anywhere along a step of the halo's own, whose flood is the second neighbour then, or at a corner of the halo that no double row
	 * closes, if a corner of the touched columns is open as well. And the river has to stand as high somewhere within the flood's reach.
	 * <p>
	 * A column does not say whose land it is. Where a strait lets the steps of two lands into one halo, only the owner of the lowest is
	 * asked about them. The other could be missed if a wide river's flood stood right behind the strait and came in along its step alone.
	 *
	 * @param above the columns of the halo above lower water: x, z, the lowest level of their step and the highest
	 */
	static boolean concern(Columns columns, List<int[]> above, int minBlockX, int minBlockZ) {
		Rivers rivers = columns.sampler.rivers();
		if (columns.broad || rivers == null) return columns.broad;
		int[] halo = inside(columns), touched = around(minBlockX, minBlockZ, TOUCHED), farthest = around(minBlockX, minBlockZ, BroadFlood.REACH);
		int[] lowest = null;
		for (int[] step : above) {
			if (lowest == null || step[2] < lowest[2]) lowest = step;
		}
		if (lowest != null && rivers.highest(lowest[0], lowest[1], farthest, true) >= lowest[2]) return true;
		boolean open = false;
		for (int corner = 0; corner < 4; corner++) open |= open(columns, touched, corner);
		for (int corner = 0; corner < 4 && open; corner++) {
			if (!open(columns, halo, corner)) continue;
			int x = x(halo, corner, 0), z = z(halo, corner, 0), y = columns.top(x, z) + 1;
			if (!low(rivers, farthest, x, z, corner, y) && rivers.highest(x, z, farthest, true) >= y) return true;
		}
		return false;
	}

	private static boolean open(Columns columns, int[] box, int corner) {
		int x = x(box, corner, 0), z = z(box, corner, 0);
		return columns.top(x, z) != WaterSurfaceResolver.NO_WATER && columns.top(x + dx(corner), z) != WaterSurfaceResolver.NO_WATER
			&& columns.top(x, z + dz(corner)) != WaterSurfaceResolver.NO_WATER;
	}

	private static int[] inside(Columns columns) {
		return new int[] { columns.originX + 1, columns.originZ + 1, columns.originX + columns.size - 2, columns.originZ + columns.size - 2 };
	}

	private static int[] box(int x0, int z0, int x1, int z1) {
		return new int[] { Math.min(x0, x1), Math.min(z0, z1), Math.max(x0, x1), Math.max(z0, z1) };
	}

	private static int[] around(int minBlockX, int minBlockZ, int blocks) {
		int last = WaterPlan.CHUNK_SIZE - 1 + blocks;
		return new int[] { minBlockX - blocks, minBlockZ - blocks, minBlockX + last, minBlockZ + last };
	}

	/** Adds each level, with no step line yet, at which a flood could come in at a corner of the halo. */
	void addOpenLevels() {
		for (int corner = 0; corner < 4; corner++) {
			int x = x(this.halo, corner, 0), z = z(this.halo, corner, 0);
			int top = this.columns.top(x, z);
			if (top == WaterSurfaceResolver.NO_WATER) continue;
			int y = top + 1;
			if (!this.shut(x + dx(corner), z, List.of()) && !this.shut(x, z + dz(corner), List.of())) {
				while (this.stepBeyond(x, z, corner, y, List.of()) != null) {
					this.boxes.computeIfAbsent(y++, level -> new ArrayList<>());
				}
			}
			this.closedFrom[corner] = y;
		}
	}

	/**
	 * One column (x, z) of the step line at level y for each corner that is still open, of the halo and of the boxes of that level.
	 * Every step line within {@link #JOIN} blocks of a box must be in it already.
	 */
	List<int[]> beyond(List<int[]> boxes, int y) {
		List<int[]> steps = new ArrayList<>();
		for (int corner = 0; corner < 4; corner++) {
			if (y < this.closedFrom[corner]) this.look(this.halo, corner, 0, y, boxes, steps);
			for (int[] box : boxes) this.look(box, corner, JOIN, y, boxes, steps);
		}
		return steps;
	}

	/** Takes in the finished box of a step line and returns the box of its flood, as {@link FluvialWaterPlanner#flood} does. */
	int @Nullable [] flood(int y, int[] line) {
		byte[] state = new byte[(line[2] - line[0] + 1) * (line[3] - line[1] + 1)];
		int[] flood = FluvialWaterPlanner.flood(this.columns, y, line, null, state);
		this.floods.put(line, state);
		if (line[0] <= this.needed[2] && line[2] >= this.needed[0] && line[1] <= this.needed[3] && line[3] >= this.needed[1]) {
			this.highest = Math.max(this.highest, y);
		}
		return flood;
	}

	/** Whether a column whose planned top lies below level y could be flooded to it, as far as the steps found tell. */
	boolean mayFlood(int x, int z, int y) {
		boolean ruledOut = within(this.halo, x, z, 0);
		for (int[] box : this.boxes.getOrDefault(y, List.of())) {
			if (within(box, x, z, 0)) return this.floods.get(box)[x - box[0] + (z - box[1]) * (box[2] - box[0] + 1)] == 1;
			ruledOut |= within(box, x, z, JOIN);
		}
		return !ruledOut;
	}

	private void look(int[] box, int corner, int around, int y, List<int[]> boxes, List<int[]> steps) {
		int x = x(box, corner, around), z = z(box, corner, around);
		if (!within(this.farthest, x, z, 0)) return;
		int top = this.columns.top(x, z);
		if (top == WaterSurfaceResolver.NO_WATER || top >= y) return;
		if (this.shut(x + dx(corner), z, boxes) || this.shut(x, z + dz(corner), boxes)) return;
		int[] step = this.stepBeyond(x, z, corner, y, boxes);
		if (step != null) steps.add(step);
	}

	// One dry or closed neighbour leaves the corner a single one to flood it.
	private boolean shut(int x, int z, List<int[]> boxes) {
		return this.closed(x, z, boxes) || this.columns.top(x, z) == WaterSurfaceResolver.NO_WATER;
	}

	private boolean closed(int x, int z, List<int[]> boxes) {
		if (within(this.halo, x, z, 0)) return true;
		for (int[] box : boxes) {
			if (within(box, x, z, JOIN)) return true;
		}
		return false;
	}

	/** Null when a double row closes the corner, else the step column that ends the first of its two. */
	private int @Nullable [] stepBeyond(int x, int z, int corner, int y, List<int[]> boxes) {
		if (this.rivers != null && low(this.rivers, this.farthest, x, z, corner, y)) return null;
		// The bank is nearest straight across the river.
		boolean alongX = this.columns.at(x, z).acrossX();
		int[] step = this.doubleRow(x, z, corner, alongX, y, boxes);
		return step == null || this.doubleRow(x, z, corner, !alongX, y, boxes) == null ? null : step;
	}

	/** Whether the rows of {@link #doubleRow} have no moving water of level y in one of the two directions, as far as a flood runs. */
	private static boolean low(Rivers rivers, int[] farthest, int x, int z, int corner, int y) {
		return rivers.highest(x, z, box(x + dx(corner), z, x(farthest, corner, 0), z - dz(corner)), false) < y
			|| rivers.highest(x, z, box(x, z + dz(corner), x - dx(corner), z(farthest, corner, 0)), false) < y;
	}

	private int @Nullable [] doubleRow(int x, int z, int corner, boolean alongX, int y, List<int[]> boxes) {
		int dx = alongX ? dx(corner) : 0, dz = alongX ? 0 : dz(corner);
		// The second row starts at the corner's neighbour inside the rectangle.
		int sx = alongX ? 0 : -dx(corner), sz = alongX ? -dz(corner) : 0;
		boolean wetBefore = true, secondBefore = this.columns.top(x + sx, z + sz) != WaterSurfaceResolver.NO_WATER;
		for (;;) {
			x += dx;
			z += dz;
			// What stands beyond needs more steps than a flood has.
			if (!within(this.farthest, x, z, 0)) return null;
			int top = this.columns.top(x, z), second = this.columns.top(x + sx, z + sz);
			boolean wet = top != WaterSurfaceResolver.NO_WATER, secondWet = second != WaterSurfaceResolver.NO_WATER;
			if (!(wetBefore && wet) && !(secondBefore && secondWet)) return null;
			if (wetBefore && wet && top >= y) return new int[] { x, z };
			if (secondWet && second >= y) return new int[] { x + sx, z + sz };
			if (wet && top >= y) return new int[] { x, z };
			if ((!wet || this.closed(x, z, boxes)) && (!secondWet || this.closed(x + sx, z + sz, boxes))) return null;
			wetBefore = wet;
			secondBefore = secondWet;
		}
	}

	// Corners in the order north-west, north-east, south-west, south-east.
	private static int dx(int corner) {
		return (corner & 1) == 0 ? -1 : 1;
	}

	private static int dz(int corner) {
		return (corner & 2) == 0 ? -1 : 1;
	}

	private static int x(int[] box, int corner, int around) {
		return dx(corner) < 0 ? box[0] - around : box[2] + around;
	}

	private static int z(int[] box, int corner, int around) {
		return dz(corner) < 0 ? box[1] - around : box[3] + around;
	}

	private static boolean within(int[] box, int x, int z, int around) {
		return x >= box[0] - around && x <= box[2] + around && z >= box[1] - around && z <= box[3] + around;
	}
}
