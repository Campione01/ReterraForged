package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.concurrent.CancellationException;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Survey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.WornGround;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeRims.TiledGround;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage.BlockBase;

/** Fit newly drawn headwaters to the banks left by the world's height filters. */
final class BrookGrade {
	static final int WITHDRAW = Integer.MIN_VALUE;
	// Opposite banks are two slots apart. Flow and contact still use the first four faces.
	private static final int[] DX = {1, 0, -1, 0, 1, 1, -1, -1}, DZ = {0, 1, 0, -1, 1, -1, -1, 1};
	private static final int LANES = 8;
	private static final int BANK_REACH = 6;
	private static final byte NEAR = 4, CHECKED = 8, OPEN = 16;
	private static final int OUTSIDE = Integer.MAX_VALUE;
	private static final byte NEW = 1, VISITED = 2, CONNECTED = 3, LOWERED = 4;

	private final RillPlan.Builder plan;
	private final Survey banks;
	private final int tileSide;
	private final int[] water, limit, group, starts, queue;
	// Depth bands 1 and 2 are the first and second raw blocks above the water.
	private final byte[] low, depthBand;
	private int groups;
	private final byte[] state;

	static int workers(RillLanes lanes, long fixed, long lane) {
		return lanes == null ? 1 : Math.max(1, lanes.fitting(fixed, lane, LANES));
	}

	static long bytes(int count) {
		return 2048L + 5 * RillPlanner.arrayBytes((long) (count + 1) * Integer.BYTES) + 3 * RillPlanner.arrayBytes(count);
	}

	private BrookGrade(RillPlan.Builder plan, Survey banks, int tileSide) {
		this.plan = plan;
		this.banks = banks;
		this.tileSide = tileSide;
		this.water = new int[plan.size()];
		this.group = new int[plan.size()];
		this.state = new byte[plan.size()];
		this.starts = new int[plan.size() + 1];
		this.queue = new int[plan.size()];
		this.limit = new int[plan.size()];
		this.depthBand = new byte[plan.size()];
		this.low = new byte[plan.size()];
	}

	static void fit(RillPlan.Builder plan, int first, int after, int branches, Survey banks, SolveControl control,
			BlockBase terrain, WornGround ground, RillLanes lanes, int workers) {
		var grade = new BrookGrade(plan, banks, ground instanceof TiledGround tiles ? tiles.tileSide() : 0);
		if (workers > 1 && ground instanceof TiledGround tiles) {
			// Spend only the grant the planner already made, including the point sampler of every lane.
			long granted = workers * (ground.laneBytes() + RillLanes.POINT_BYTES);
			workers = lanes.creekWorkers((int) (granted / (tiles.workingBytes() + RillLanes.POINT_BYTES)));
		}
		for (int i = first; i < plan.size(); i++) {
			if ((i & 255) == 0) control.check();
			if (i >= after && i < branches) continue;
			var c = plan.column(i);
			if (c.isWet()) {
				grade.state[i] = NEW;
				grade.water[i] = c.waterY();
				if (terrain != null) {
					float depth = terrain.source().height(c.x(), c.z()) - c.waterY();
					if (depth >= 0 && depth < 2) grade.depthBand[i] = (byte) (depth < 1 ? 1 : 2);
				}
			}
		}
		for (int i = first; i < plan.size(); i++) {
			if (grade.state[i] != NEW) continue;
			control.check();
			grade.collect(i);
		}
		// A task owns a whole connected brook, including both sides of each step.
		// Only the coordinator ever changes the plan, after all surveys have returned.
		if (workers == 1) {
			var survey = banks.onGround(ground.lane(control::check));
			for (int k = 0; k < grade.groups; k++) {
				control.check();
				grade.scan(k, banks, survey, terrain != null);
			}
		} else {
			java.util.function.Function<Runnable, WornGround.Lane> factory =
				ground instanceof TiledGround tiles ? tiles.lanes(workers) : ground::lane;
			lanes.run(control, workers, grade.groups, () -> {
				var raw = lanes.survey();
				var survey = raw.onGround(factory.apply(BrookGrade::interrupted));
				return k -> grade.scan(k, raw, survey, terrain != null);
			});
		}
		for (int k = 0; k < grade.groups; k++) {
			control.check();
			grade.fitComponent(grade.starts[k], grade.starts[k + 1]);
		}
		grade.dryEnds(branches);
		plan.trim(grade.water);
	}

	private static void interrupted() {
		if (Thread.currentThread().isInterrupted()) throw new CancellationException("Brook survey interrupted");
	}

	private int neighbour(Column c, int d) {
		return this.plan.index(c.x() + DX[d], c.z() + DZ[d]);
	}

	private int neighbour(int i, int d) {
		int x = this.plan.x(i), z = this.plan.z(i);
		// A diagonal can cross the inside of a bend, but two courses that
		// touch only at a corner belong to different surveys.
		if (d >= 4 && !this.wet(this.plan.index(x + DX[d], z))
				&& !this.wet(this.plan.index(x, z + DZ[d]))) return -1;
		return this.plan.index(x + DX[d], z + DZ[d]);
	}

	private boolean wet(int i) {
		return i >= 0 && this.state[i] != 0;
	}

	// A tributary can join a previously widened course. Work from the complete footprint
	// so that both faces of a wide step and all the arms of a fork agree.
	private void collect(int first) {
		int from = this.starts[this.groups], size = from;
		this.group[size++] = first;
		this.state[first] = VISITED;
		for (int k = from; k < size; k++) {
			int i = this.group[k];
			var c = this.plan.column(i);
			for (int d = 0; d < 4; d++) {
				int j = this.neighbour(c, d);
				if (j >= 0 && this.state[j] == NEW) {
					this.group[size++] = j;
					this.state[j] = VISITED;
				}
			}
		}
		this.starts[++this.groups] = size;
	}

	private void scan(int component, Survey raw, Survey survey, boolean screen) {
		int from = this.starts[component], size = this.starts[component + 1];
		int floor = OUTSIDE;
		for (int k = from; k < size; k++) floor = Math.min(floor, this.water[this.group[k]]);
		for (int pair = 0; pair <= 4; pair += 4) {
			for (int k = from; k < size; k++) {
				int i = this.group[k];
				this.limit[i] = this.water[i];
			}
			for (int d = pair; d < pair + 2; d++) {
				int count = from;
				for (int k = from; k < size; k++) {
					int i = this.group[k];
					if (this.wet(this.neighbour(i, d + 2))) continue;
					int end = this.edge(i, d);
					int mid = this.middle(i, end);
					if (!screen) this.section(i, end, mid, d, floor, survey);
					else if (this.depthBand[mid] != 0) this.queue[count++] = mid;
				}
				if (screen) this.probe(from, count, size, d, floor, raw, survey);
			}
			if (screen) this.stretches(from, size, pair);
			boolean changed = false;
			for (int k = from; k < size; k++) {
				int i = this.group[k];
				changed |= this.limit[i] != this.water[i];
				this.water[i] = this.limit[i];
			}
			// Carry the first fit across the whole tread before asking whether a
			// diagonal still has two low sides. No worker edits the drawing.
			if (pair == 0 && changed) this.descend(from, size);
		}
	}

	private int middle(int a, int b) {
		if (a == b) return a;
		int x = this.plan.x(a), z = this.plan.z(a);
		return this.plan.index(x + (this.plan.x(b) - x) / 2, z + (this.plan.z(b) - z) / 2);
	}

	private int edge(int mid, int d) {
		int i = mid;
		for (int j = this.neighbour(i, d); this.wet(j); j = this.neighbour(i, d)) i = j;
		return i;
	}

	private boolean shallow(Survey raw, int mid, int d) {
		if ((this.low[mid] & CHECKED) == 0) {
			this.low[mid] |= CHECKED;
			int top = this.plan.water(mid);
			if (this.shallow(raw, this.edge(mid, d + 2), d + 2, top) && this.shallow(raw, this.edge(mid, d), d, top)) {
				this.low[mid] |= OPEN;
			}
		}
		return (this.low[mid] & OPEN) != 0;
	}

	private boolean shallow(Survey raw, int edge, int d, int top) {
		for (int n = 2; n <= BANK_REACH; n++) {
			int x = this.plan.x(edge) + n * DX[d], z = this.plan.z(edge) + n * DZ[d];
			if (this.plan.index(x, z) >= 0) continue;
			var site = raw.at(x, z);
			if (site.eligible() && !site.wet() && site.groundY() < top + 2) return true;
		}
		return false;
	}

	// Project onto the course so the probe spacing and the length of a run
	// are in blocks even when successive cross sections are diagonals.
	private int row(int i, int d) {
		if (d < 4) return d == 0 ? this.plan.z(i) : this.plan.x(i);
		return (int) Math.floor((d == 4 ? this.plan.x(i) - this.plan.z(i) : this.plan.x(i) + this.plan.z(i)) * Math.sqrt(0.5));
	}

	// A failed screen on the centre heights alone also fails after removing
	// sections with high banks. Ask the raw survey only for the surviving windows.
	private boolean exposed(int from, int count, int mid, int d, Survey raw) {
		int x = this.plan.x(mid), z = this.plan.z(mid), row = this.row(mid, d);
		int high = Integer.MIN_VALUE, low = OUTSIDE, close = 0;
		long rows = 0;
		for (int n = from; n < count; n++) {
			int j = this.queue[n];
			if (Math.abs(this.plan.x(j) - x) > 16 || Math.abs(this.plan.z(j) - z) > 16) continue;
			int offset = this.row(j, d) - row;
			if (Math.abs(offset) > 16 || raw != null && !this.shallow(raw, j, d)) continue;
			rows |= 1L << (offset + 16);
			if (Math.abs(offset) <= 4) close |= 1 << (offset + 4);
			int level = this.plan.water(j);
			low = Math.min(low, level);
			high = Math.max(high, level);
		}
		if (Integer.bitCount(close) < 8 || Long.bitCount(rows) < 12) return false;
		// A long shallow tread can lose both banks with only one step on
		// each side. Sample its middle every eight blocks.
		int top = this.plan.water(mid);
		return high - low >= 3 || (row & 7) == 0 && Long.bitCount(rows) >= 32
			&& low < top && top < high && this.depthBand[mid] == 1;
	}

	private void probe(int from, int count, int size, int d, int floor, Survey raw, Survey survey) {
		if (count - from < 12) return;
		boolean hit = false;
		for (int k = from; k < count; k++) {
			int mid = this.queue[k];
			if ((this.row(mid, d) & 3) != 0 || this.water[mid] == WITHDRAW || !this.exposed(from, count, mid, d, null)
					|| !this.shallow(raw, mid, d) || !this.exposed(from, count, mid, d, raw)) continue;
			if (!this.sectionAt(mid, d, floor, survey)) continue;
			hit = true;
			for (int n = from; n < size; n++) {
				int j = this.group[n];
				if (Math.abs(this.plan.x(j) - this.plan.x(mid)) <= 8 && Math.abs(this.plan.z(j) - this.plan.z(mid)) <= 8) {
					this.low[j] |= NEAR;
				}
			}
		}
		for (int k = from; k < count; k++) this.low[this.queue[k]] &= ~(CHECKED | OPEN);
		if (!hit) return;
		for (int n = from; n < size; n++) {
			int i = this.group[n];
			if ((this.low[i] & NEAR) == 0) continue;
			this.low[i] &= ~NEAR;
			if ((this.low[i] & (1 << (d & 1))) == 0) this.sectionAt(i, d, floor, survey);
		}
	}

	private boolean sectionAt(int mid, int d, int floor, Survey survey) {
		int start = this.edge(mid, d + 2), end = this.edge(mid, d);
		return this.middle(start, end) == mid && this.section(start, end, mid, d, floor, survey);
	}

	// Retain continuous low banks, not isolated notches across a bend.
	private void stretches(int from, int size, int pair) {
		for (int k = from; k < size; k++) {
			int first = this.group[k];
			if (this.low[first] == 0) continue;
			int start = from, end = from;
			this.queue[end++] = first;
			this.low[first] |= NEAR;
			int minX = OUTSIDE, maxX = Integer.MIN_VALUE, minZ = OUTSIDE, maxZ = Integer.MIN_VALUE;
			while (start < end) {
				int i = this.queue[start++];
				int x = this.plan.x(i), z = this.plan.z(i);
				if ((this.low[i] & 2) != 0) {
					int along = this.row(i, pair + 1);
					minX = Math.min(minX, along);
					maxX = Math.max(maxX, along);
				}
				if ((this.low[i] & 1) != 0) {
					int along = this.row(i, pair);
					minZ = Math.min(minZ, along);
					maxZ = Math.max(maxZ, along);
				}
				this.low[i] = 0;
				for (int d = 0; d < 4; d++) {
					int j = this.plan.index(x + DX[d], z + DZ[d]);
					if (!this.wet(j) || this.low[j] == 0 || (this.low[j] & NEAR) != 0) continue;
					this.low[j] |= NEAR;
					this.queue[end++] = j;
				}
			}
			// At least one full probe interval must be low on the finished banks.
			if ((long) maxX - minX >= 3 || (long) maxZ - minZ >= 3) continue;
			for (int i = from; i < end; i++) {
				int j = this.queue[i];
				this.limit[j] = this.water[j];
			}
		}
	}

	private void fitComponent(int from, int size) {
		boolean changed = false, shortened = false;
		int floor = OUTSIDE;
		for (int k = from; k < size; k++) {
			int i = this.group[k], old = this.plan.column(i).waterY();
			floor = Math.min(floor, old);
			changed |= this.water[i] < old;
			shortened |= this.water[i] == WITHDRAW;
		}
		if (!changed) return;
		if (shortened) this.keepJoined(from, size, floor);
		this.descend(from, size);
		for (int k = from; k < size; k++) {
			int i = this.group[k];
			if (this.water[i] != WITHDRAW && this.water[i] < this.plan.column(i).waterY()) this.state[i] = LOWERED;
		}
		for (int k = from; k < size; k++) this.bed(this.group[k]);
	}

	private void descend(int from, int size) {
		// Only lower a level. A flat stays a single pool. A lower step cannot be
		// higher than its feeder and a new drop cannot exceed two blocks.
		boolean again;
		do {
			again = false;
			for (int k = from; k < size; k++) {
				again |= this.follow(this.group[k]);
				again |= this.follow(this.group[size - 1 - (k - from)]);
			}
		} while (again);
	}

	// Look beyond the one-block retaining lip. A single low side is a hillside.
	private boolean section(int start, int end, int mid, int d, int floor, Survey survey) {
		int dx = DX[d], dz = DZ[d];
		int x = this.plan.x(start), z = this.plan.z(start);
		int level = this.water[mid];
		if (level == WITHDRAW) return false;
		// A high bank rules out the section. Ask the side inside the current
		// tile first so a rejected section need not open a neighbouring tile.
		int u = this.plan.x(end), v = this.plan.z(end);
		boolean reverse = this.tileSide > 0 && !this.sameTile(mid, x - BANK_REACH * dx, z - BANK_REACH * dz)
			&& this.sameTile(mid, u + BANK_REACH * dx, v + BANK_REACH * dz);
		int left = reverse ? this.bank(survey, u, v, dx, dz) : this.bank(survey, x, z, -dx, -dz);
		if (left > level - 2) return false;
		int right = reverse ? this.bank(survey, x, z, -dx, -dz) : this.bank(survey, u, v, dx, dz);
		if (right > level - 2) return false;
		int higher = Math.max(left, right);
		int limit = higher < floor ? WITHDRAW : Math.max(floor, Math.min(left, right));
		// A section through a bend can run along a stair. The lower treads
		// have to stand above both sides in their own right.
		for (int i = start; this.wet(i); i = this.neighbour(i, d)) {
			if (this.water[i] >= higher + 2) {
				this.limit[i] = Math.min(this.limit[i], limit);
				this.low[i] |= (byte) (1 << (d & 1));
			}
		}
		return true;
	}

	private boolean sameTile(int mid, int x, int z) {
		return Math.floorDiv(this.plan.x(mid), this.tileSide) == Math.floorDiv(x, this.tileSide)
			&& Math.floorDiv(this.plan.z(mid), this.tileSide) == Math.floorDiv(z, this.tileSide);
	}

	private int bank(Survey survey, int x, int z, int dx, int dz) {
		int lowest = OUTSIDE;
		for (int n = 2; n <= BANK_REACH; n++) {
			int a = x + n * dx, b = z + n * dz;
			if (this.plan.index(a, b) >= 0) continue;
			var site = survey.at(a, b);
			if (site.eligible() && !site.wet()) lowest = Math.min(lowest, site.groundY());
		}
		return lowest;
	}

	// Below the receiving water there is no descending grade. Start the brook
	// farther down, retaining only the contiguous reach from its real contacts.
	private void keepJoined(int from, int size, int floor) {
		for (int k = from; k < size; k++) {
			int i = this.group[k];
			var c = this.plan.column(i);
			if (c.waterY() != floor) continue;
			for (int d = 0; d < 4; d++) {
				int j = this.neighbour(c, d);
				if (this.wet(j)) continue;
				int contact = j >= 0 ? this.plan.column(j).waterY() : this.banks.at(c.x() + DX[d], c.z() + DZ[d]).waterY();
				if (contact == floor) {
					this.water[i] = floor;
					this.state[i] = CONNECTED;
					break;
				}
			}
		}
		boolean changed;
		do {
			changed = false;
			for (int k = from; k < size; k++) {
				int i = this.group[k];
				if (this.water[i] == WITHDRAW || this.state[i] == CONNECTED) continue;
				var c = this.plan.column(i);
				for (int d = 0; d < 4; d++) {
					int j = this.neighbour(c, d);
					if (j >= 0 && this.state[j] == CONNECTED && this.plan.column(j).waterY() <= c.waterY()) {
						this.state[i] = CONNECTED;
						changed = true;
						break;
					}
				}
			}
		} while (changed);
		for (int k = from; k < size; k++) {
			int i = this.group[k];
			if (this.state[i] != CONNECTED) this.water[i] = WITHDRAW;
		}
	}

	private boolean follow(int i) {
		if (this.water[i] == WITHDRAW) return false;
		var c = this.plan.column(i);
		int top = this.water[i];
		for (int d = 0; d < 4; d++) {
			int j = this.neighbour(c, d);
			if (!this.wet(j) || this.water[j] == WITHDRAW) continue;
			int old = this.plan.column(j).waterY();
			if (old < c.waterY() && this.water[j] == old && top == c.waterY()) continue;
			int rise = old < c.waterY() ? 2 : 0;
			top = Math.min(top, this.water[j] + rise);
		}
		if (top == this.water[i]) return false;
		this.water[i] = top;
		return true;
	}

	private void bed(int i) {
		int top = this.water[i];
		if (top == WITHDRAW) return;
		var c = this.plan.column(i);
		int bed = Math.min(c.bedY(), top - 1);
		for (int d = 0; d < 4; d++) {
			int j = this.neighbour(c, d);
			if (this.wet(j) && this.water[j] != WITHDRAW && (this.state[i] == LOWERED || this.state[j] == LOWERED)) {
				bed = Math.min(bed, this.water[j] - 1);
			}
		}
		if (top != c.waterY() || bed != c.bedY()) {
			long key = (long) c.x() << 32 | Integer.toUnsignedLong(c.z());
			this.plan.put(key, new Column(c.x(), c.z(), bed, top, c.role()));
		}
	}

	// Branches draw each dry continuation in order starting immediately behind the spring.
	// End the cut where the pre-filter survey shows open ground on both sides.
	private void dryEnds(int start) {
		for (int i = start; i < this.plan.size(); i++) {
			var c = this.plan.column(i);
			if (c.isWet()) continue;
			int first = i;
			boolean cut = false;
			for (int d = 0; d < 4; d++) {
				int j = this.neighbour(c, d);
				if (this.wet(j) && this.water[j] == WITHDRAW) cut = true;
			}
			while (i < this.plan.size() && !(c = this.plan.column(i)).isWet()) {
				if (!cut && i - first >= 4) {
					var prev = this.plan.column(i - 1);
					int dx = c.z() - prev.z(), dz = prev.x() - c.x();
					int height = this.banks.at(c.x(), c.z()).groundY();
					int left = this.bank(this.banks, c.x(), c.z(), dx, dz), right = this.bank(this.banks, c.x(), c.z(), -dx, -dz);
					cut = Math.max(left, right) <= height;
				}
				if (cut) this.water[i] = WITHDRAW;
				i++;
			}
			i--;
		}
	}
}
