package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;

import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Column;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Role;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Survey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelStarts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CreekLine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;

/** The lattice chooses the hollows. Only a branch and its immediate banks ask for finished ground. */
public final class CreekBranches {
	static final int MIN = 40, MAX = 180, GULLY = 60;
	/** Farthest surveyed column from the head, including a second wet column and its bank. */
	public static final int REACH = MAX + GULLY + 2;
	private static final int[] DX = {1, 0, -1, 0}, DZ = {0, 1, 0, -1};
	enum Refusal { SHORT, FOREIGN, OCCUPIED, BANK, GRADE, BUDGET, NO_CONTACT, SURVEY }

	static final class Counts {
		final EnumMap<Refusal, Integer> refused = new EnumMap<>(Refusal.class);
		int heads, addedHeads, branches, gullies, springs, meadows, snow, columns, surveyed, cut, deepest;
		int bestX, bestZ, bestBranches, bestLength;
		double drawn, compass;
		int snowX, snowZ, snowLength, dryX, dryZ, dryLength;
		float dryRain = Float.POSITIVE_INFINITY;

		void refuse(Refusal reason) { this.refused.merge(reason, 1, Integer::sum); }

		void report(HydrologyInput input, ChannelNetwork net, RillPlanner.Metrics metrics, int land, int mountains,
			int ordinary, int total) {
			double km = 0, mountain = 0;
			int order = 0, sources = 0;
			for (var s : net.streams) {
				if (s.nodes.length > 0 && net.reaches.get(s.reaches[0]).fromLake < 0) sources++;
				order = Math.max(order, s.order);
				for (int i = 1; i <= s.mouthVertex; i++) {
					double length = Math.hypot(s.x[i] - s.x[i - 1], s.z[i] - s.z[i - 1]) * 0.001;
					km += length;
					int x = (int) Math.round((0.5 * (s.x[i] + s.x[i - 1]) - input.originX) / input.spacing);
					int z = (int) Math.round((0.5 * (s.z[i] + s.z[i - 1]) - input.originZ) / input.spacing);
					if (x >= 0 && x < input.width && z >= 0 && z < input.height && input.erodibility[z * input.width + x] == Drivers.MOUNTAIN) mountain += length;
				}
			}
			double cell = input.spacing * input.spacing / 1e6;
			System.err.printf(Locale.ROOT, "RTF_HEADS land=%.6f rivers=%.3f order=%d mountainLand=%.6f mountainKm=%.3f mountainDensity=%.4f"
				+ " eligible=%d ordinary=%d heads=%d creeks=%d branches=%d gullies=%d springs=%d meadows=%d snow=%d"
				+ " ordinaryColumns=%d branchColumns=%d allColumns=%d perKm2=%.3f surveyed=%d outlets=%d/%d refused=%s head=%d,%d arms=%d length=%d"
				+ " branchBlocks=%.3f compassBlocks=%.3f dryHead=%d,%d dryRain=%.5f snowHead=%d,%d%n",
				land * cell, km, order, mountains * cell, mountain, mountains == 0 ? 0 : mountain / (mountains * cell),
				metrics.eligibleSources(), metrics.fittedSources(), sources, metrics.fittedSources() + this.addedHeads, this.branches,
				this.gullies, this.springs, this.meadows, this.snow, ordinary, this.columns, total, land == 0 ? 0 : (ordinary + this.columns) / (land * cell),
				this.surveyed, metrics.fittedOutlets(), metrics.requiredOutlets(), this.refused, this.bestX, this.bestZ, this.bestBranches, this.bestLength,
				this.drawn, this.compass, this.dryX, this.dryZ, this.dryRain, this.snowX, this.snowZ);
		}
	}

	private final HydrologyInput input;
	private final ErosionState state;
	private final FlowRouting routing;
	private final ChannelNetwork network;
	private Survey survey;
	private final RillPlan.Builder columns;
	private final ChannelStarts terrain;
	private final int existing, surveys;
	private final Long2ObjectOpenHashMap<Site> sites = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<Column> own = new Long2ObjectOpenHashMap<>();
	private final int[] x = new int[REACH + 1], z = new int[REACH + 1];
	private final int[] low = new int[REACH + 1], high = new int[REACH + 1], bed = new int[REACH + 1];
	private final int[] spine = new int[REACH + 1], station = new int[REACH + 1];
	private final int[] path = new int[REACH + 1], mainX = new int[REACH + 1], mainZ = new int[REACH + 1];
	private final CreekSprings springs;
	private int headIndex;
	private final double[] distance = new double[REACH + 1], compass = new double[REACH + 1];
	private int pinned, placed;
	private double px, pz, length, aligned;
	private final Counts counts;
	private int stream, budget, n, spineSize, fork, alternative;
	private int joined, end, reads;
	private boolean hasCreek;
	private Refusal failure;

	CreekBranches(HydrologyInput input, ErosionState state, FlowRouting routing, ChannelNetwork network,
		Survey survey, RillPlan.Builder columns, int surveys) {
		this.input = input;
		this.state = state;
		this.routing = routing;
		this.network = network;
		this.survey = survey;
		this.columns = columns;
		this.existing = columns.size();
		this.surveys = surveys;
		this.terrain = ChannelStarts.forCreeks(input, state);
		this.springs = new CreekSprings();
		this.counts = new Counts();
	}

	/** Only the coordinator uses the shared climate, spring slots and counters, or writes columns. */
	CreekBranches(CreekBranches owner) {
		this.input = owner.input;
		this.state = owner.state;
		this.routing = owner.routing;
		this.network = owner.network;
		this.survey = owner.survey;
		this.columns = owner.columns;
		this.existing = owner.existing;
		this.surveys = owner.surveys;
		this.terrain = owner.terrain;
		this.springs = owner.springs;
		this.counts = owner.counts;
	}

	static int limit(int land, double spacing) {
		return (int) Math.min(RillPlan.MAXIMUM_PLANNED_COLUMNS, Math.floor(land * spacing * spacing / 5000));
	}

	Counts run(int land, int ordinary, int[] order, long[] fitted) {
		return this.run(land, ordinary, order, fitted, null, () -> 0);
	}

	Counts run(int land, int ordinary, int[] order, long[] fitted, RillLanes lanes, LongSupplier granted) {
		List<ChannelNetwork.Stream> rivers = this.network.streams;
		for (int k = 0; k < rivers.size(); k++) {
			var river = rivers.get(k);
			if (river.nodes.length == 0 || this.network.reaches.get(river.reaches[0]).fromLake >= 0) continue;
			order[this.counts.heads++] = k;
		}
		IntArrays.quickSort(order, 0, this.counts.heads, (a, b) -> Integer.compare(rivers.get(a).nodes[0], rivers.get(b).nodes[0]));
		int available = Math.min(limit(land, this.input.spacing) - ordinary, RillPlan.MAXIMUM_PLANNED_COLUMNS - this.existing);
		var group = CreekSurveys.create(this, lanes, this.counts.heads, granted);
		int first = 0, after = 0;
		for (int k = 0; k < this.counts.heads; k++) {
			this.input.control.check();
			var river = rivers.get(order[k]);
			boolean hasCreek = fitted(fitted, river.nodes[0]);
			int budget = (available - this.counts.columns) / (this.counts.heads - k);
			if (budget < MIN) {
				this.counts.refuse(Refusal.BUDGET);
				continue;
			}
			if (group != null && k >= after && budget >= 2 * MIN) {
				first = k;
				after = group.prepare(this.input.control, rivers, order, fitted, k, this.counts.heads, budget);
			}
			CreekBranches branch = group != null && k < after ? group.take(k - first) : null;
			if (branch == null) {
				branch = this;
				branch.begin(k, order[k], hasCreek);
			}
			branch.budget = budget;
			branch.head(river, branch != this && group.surveyed(k - first));
			this.counts.surveyed += branch.sites.size();
			if (branch != this) {
				branch.sites.clear();
				branch.own.clear();
			}
		}
		return this.counts;
	}

	static boolean fitted(long[] fitted, int head) {
		return (fitted[head >>> 6] & (1L << head)) != 0;
	}

	void begin(int index, int stream, boolean hasCreek) {
		this.sites.clear();
		this.own.clear();
		this.reads = 0;
		this.stream = stream;
		this.headIndex = index;
		var river = this.network.streams.get(stream);
		int head = river.nodes[0];
		this.hasCreek = hasCreek;
		this.x[0] = (int) Math.round(river.x[0]);
		this.z[0] = (int) Math.round(river.z[0]);
		this.spine[0] = head;
		this.station[0] = 0;
		this.spineSize = this.extend(this.spine, 1);
		this.draw(river, this.spine, this.spineSize, 0);
		System.arraycopy(this.x, 0, this.mainX, 0, this.n + 1);
		System.arraycopy(this.z, 0, this.mainZ, 0, this.n + 1);
	}

	/** Include the bank beside the spine. Each cardinal step can close the gap by at most one block. */
	boolean spineClearOf(int x, int z) {
		int i = 0;
		for (;;) {
			// Subtract in wrapping block coordinates before widening for abs.
			long dx = this.x[i] - x, dz = this.z[i] - z;
			long gap = Math.abs(dx) + Math.abs(dz) - REACH - 1;
			if (gap <= 0) return false;
			if (gap > this.n - i) return true;
			i += (int) gap;
		}
	}

	void surveySpine(Survey reader, int share) {
		var river = this.network.streams.get(this.stream);
		int donors = this.routing.area[river.nodes[0]] > river.sourceArea * 1.25 ? 3 : 2;
		Survey coordinator = this.survey;
		this.survey = reader;
		try {
			// The share can grow across the threshold for three attempts. Each still has at least MIN.
			this.surveyBranch(0, Math.max(MIN, share / donors));
		} finally {
			this.survey = coordinator;
		}
	}

	private void head(ChannelNetwork.Stream river, boolean surveyed) {
		int head = river.nodes[0], before = this.counts.branches, length = 0;
		int target = this.budget >= 3 * MIN && this.routing.area[head] > river.sourceArea * 1.25 ? 3 : 2;
		int usedFork = -1;
		for (int attempt = 0; attempt < target; attempt++) {
			if (attempt > 0) {
				this.otherDonor(usedFork);
				if (this.alternative < 0) {
					this.counts.refuse(Refusal.SHORT);
					break;
				}
				usedFork = this.alternative;
				int join = this.station[this.fork];
				System.arraycopy(this.mainX, 0, this.x, 0, join + 1);
				System.arraycopy(this.mainZ, 0, this.z, 0, join + 1);
				this.path[0] = this.spine[this.fork];
				this.path[1] = this.alternative;
				this.draw(river, this.path, this.extend(this.path, 2), join);
			}
			int allowance = this.budget / (target - attempt);
			int start = attempt == 0 ? 0 : this.station[this.fork];
			if (surveyed && attempt == 0) {
				// Preparation's private readers omit the coordinator's check before each new site.
				for (int i = this.reads; i > 0; i--) this.input.control.check();
				if (this.failure == null) this.climb(allowance);
			} else this.surveyBranch(start, allowance);
			int added = this.branch(head, start, allowance);
			if (added > 0) {
				length += added;
				this.counts.branches++;
			} else this.counts.refuse(this.sites.size() >= this.surveys ? Refusal.SURVEY : this.failure);
		}
		int accepted = this.counts.branches - before;
		if (accepted > 0 && !this.hasCreek) this.counts.addedHeads++;
		if (accepted > 0 && this.input.erodibility[head] == Drivers.MOUNTAIN
				&& (accepted > this.counts.bestBranches || accepted == this.counts.bestBranches && length > this.counts.bestLength)) {
			this.counts.bestX = this.x[0];
			this.counts.bestZ = this.z[0];
			this.counts.bestBranches = accepted;
			this.counts.bestLength = length;
		}
	}

	private boolean donor(int i, int receiver) {
		return this.routing.receiver[i] == receiver && this.state.active(i) && this.input.owned[i] != 0
			&& this.state.lakeId.get(i) < 0 && this.network.nodeOrder[i] == 0 && this.routing.area[i] > 0;
	}

	private boolean larger(int i, int best) {
		return best < 0 || this.routing.area[i] > this.routing.area[best] || this.routing.area[i] == this.routing.area[best] && i < best;
	}

	private int extend(int[] way, int size) {
		int node = way[size - 1];
		double length = 0;
		while (length < MAX + GULLY && size < way.length) {
			int largest = -1;
			for (int d : this.state.lattice.offset) {
				int i = node + d;
				if (this.donor(i, node) && this.larger(i, largest)) largest = i;
			}
			if (largest < 0) break;
			length += this.input.spacing * (largest % this.input.width == node % this.input.width
				|| largest / this.input.width == node / this.input.width ? 1 : Math.sqrt(2));
			way[size++] = node = largest;
		}
		return size;
	}

	private void draw(ChannelNetwork.Stream river, int[] way, int size, int start) {
		this.n = this.pinned = start;
		this.px = this.x[start];
		this.pz = this.z[start];
		this.distance[start] = this.compass[start] = this.length = this.aligned = 0;
		boolean main = way == this.spine;
		this.placed = main ? 0 : -1;
		int back = Math.max(0, start - 6);
		double dx = this.x[start] - this.x[back], dz = this.z[start] - this.z[back];
		if (!main && start == 0 && river.x.length > 1) {
			dx = river.x[0] - river.x[1];
			dz = river.z[0] - river.z[1];
		}
		CreekLine.draw(this.input, way, size, this.x[start], this.z[start], dx, dz, !main, this::point);
		if (main) while (this.placed + 1 < size) this.station[++this.placed] = this.n;
	}

	private void otherDonor(int used) {
		this.alternative = -1;
		for (int k = 0; k + 1 < this.spineSize && this.station[k] <= MAX - MIN; k++) {
			int receiver = this.spine[k];
			for (int d : this.state.lattice.offset) {
				int i = receiver + d;
				if (i == this.spine[k + 1] || i == used || !this.donor(i, receiver)) continue;
				if (this.larger(i, this.alternative)) {
					this.alternative = i;
					this.fork = k;
				}
			}
		}
	}

	/** Measure the drawn line, then connect rounded samples by cardinal steps so water cannot separate at a corner. */
	private void point(double x, double z, int station) {
		if (this.n >= MAX + GULLY) return;
		double vx = x - this.px, vz = z - this.pz, step = Math.hypot(vx, vz);
		this.px = x;
		this.pz = z;
		this.length += step;
		double ax = Math.abs(vx), az = Math.abs(vz);
		boolean nearAxis = Math.min(ax, az) <= Math.max(ax, az) * AXIS || Math.abs(ax - az) <= (ax + az) * AXIS;
		if (nearAxis) this.aligned += step;
		int tx = (int) Math.round(x), tz = (int) Math.round(z);
		int dx = tx - this.x[this.n], dz = tz - this.z[this.n];
		int a = Math.abs(dx), b = Math.abs(dz);
		for (int u = 0, v = 0; (u < a || v < b) && this.n < MAX + GULLY;) {
			if (u < a && (v == b || (2 * u + 1) * b <= (2 * v + 1) * a)) u++;
			else v++;
			int nx = tx - Integer.signum(dx) * (a - u);
			int nz = tz - Integer.signum(dz) * (b - v);
			// A rounded point can cross a pixel boundary twice on the inside of a turn.
			if (this.n > this.pinned && this.same(this.n - 1, nx, nz)) {
				this.n--;
				continue;
			}
			// At a tight bend the three sides of one square describe a single wet face.
			if (this.n >= this.pinned + 2 && Math.abs(this.x[this.n - 2] - nx) + Math.abs(this.z[this.n - 2] - nz) == 1) {
				this.n -= 2;
			}
			this.n++;
			this.x[this.n] = nx;
			this.z[this.n] = nz;
			double rest = 1 - (double) (u + v) / (a + b);
			this.distance[this.n] = this.length - rest * step;
			this.compass[this.n] = this.aligned - (nearAxis ? rest * step : 0);
		}
		if (this.placed >= 0) {
			while (this.placed > 0 && this.station[this.placed] > this.n) this.placed--;
			while (this.placed < station) this.station[++this.placed] = this.n;
		}
	}

	/** Same five-degree half angle as the river shape measurements. */
	private static final double AXIS = StrictMath.tan(Math.toRadians(5));

	private static long key(int x, int z) { return (long) x << 32 | Integer.toUnsignedLong(z); }

	private Site sample(int x, int z) {
		long key = key(x, z);
		Site site = this.sites.get(key);
		if (site == null && this.sites.size() < this.surveys) {
			this.reads++;
			site = this.survey.at(x, z);
			this.sites.put(key, site);
		}
		return site;
	}

	private boolean foreign(Site s) {
		return s == null || !s.eligible() || s.lake() >= 0 || s.stream() >= 0 && s.stream() != this.stream;
	}

	private int refuse(Refusal why) {
		this.failure = why;
		return 0;
	}

	private void surveyBranch(int start, int allowance) {
		this.joined = -1;
		this.failure = null;
		if (allowance < MIN || this.n - start < MIN) {
			this.failure = allowance < MIN ? Refusal.BUDGET : Refusal.SHORT;
			return;
		}
		int joined = -1, level = Site.NO_WATER;
		for (int i = 0; i <= this.n - MIN; i++) {
			long key = key(this.x[i], this.z[i]);
			Column fixed = this.own.get(key);
			if (fixed == null && this.hasCreek) fixed = this.columns.before(key, this.existing);
			if (fixed != null && fixed.isWet() && fixed.role() != Role.PLUNGE) {
				joined = i;
				level = fixed.waterY();
			} else if (i <= start + this.input.spacing && !this.columns.containsKey(key)) {
				Site site = this.sample(this.x[i], this.z[i]);
				if (this.foreign(site)) break;
				if (site.wet() && site.stream() == this.stream) {
					joined = i;
					level = site.waterY();
				}
			}
		}
		if (joined < 0) {
			this.failure = Refusal.NO_CONTACT;
			return;
		}
		this.joined = this.end = joined;
		this.low[joined] = this.high[joined] = level;
		this.climb(allowance);
	}

	/** A larger allowance only extends the interval already surveyed. A stopped climb stays stopped. */
	private void climb(int allowance) {
		int joined = this.joined, level = this.low[joined];
		int last = Math.min(this.n, joined + Math.min(MAX, allowance));
		for (int i = this.end + 1; i <= last; i++) {
			int x = this.x[i], z = this.z[i];
			if (this.columns.containsKey(key(x, z))) { this.failure = Refusal.OCCUPIED; break; }
			Site site = this.sample(x, z);
			if (this.foreign(site) || site.wet()) { this.failure = Refusal.FOREIGN; break; }
			int cap = site.groundY();
			for (int d = 0; d < 4; d++) {
				int bx = x + DX[d], bz = z + DZ[d];
				if (this.same(i - 1, bx, bz) || i < this.n && this.same(i + 1, bx, bz)) continue;
				Site bank = this.sample(bx, bz);
				if (this.foreign(bank)) { cap = Site.NO_WATER; break; }
				if (this.columns.containsKey(key(bx, bz)) || bank.wet()) {
					// A rounded confluence can share several faces. They must feed the very same water plane.
					Column other = this.own.get(key(bx, bz));
					boolean contact = other != null ? other.isWet() && other.waterY() == level
						: bank.wet() && bank.stream() == this.stream && bank.waterY() == level;
					if (!contact) { cap = Site.NO_WATER; break; }
					cap = Math.min(cap, level);
				} else cap = Math.min(cap, bank.groundY());
			}
			if (cap == Site.NO_WATER) { this.failure = Refusal.BANK; break; }
			this.bed[i] = site.groundY();
			this.low[i] = Math.max(this.low[i - 1], site.groundY() - 3);
			this.high[i] = Math.min(cap, this.high[i - 1] + (i == joined + 1 ? 0 : 2));
			if (this.low[i] > this.high[i]) { this.failure = Refusal.GRADE; break; }
			this.end = i;
		}
	}

	private int branch(int head, int start, int allowance) {
		int joined = this.joined, end = this.end;
		if (joined < 0) return 0;
		if (end - joined < MIN || end <= start) return this.refuse(this.failure == null ? Refusal.SHORT : this.failure);
		int level = this.low[joined];
		int type = this.terrain.terrain(this.state, head);
		double grade = ChannelStarts.slope(this.state, head);
		int col = Math.clamp(Math.round((this.x[end] - this.input.originX) / this.input.spacing), 0, this.input.width - 1);
		int row = Math.clamp(Math.round((this.z[end] - this.input.originZ) / this.input.spacing), 0, this.input.height - 1);
		int source = row * this.input.width + col;
		boolean snow = this.terrain.snow(this.state, source);
		boolean spring = !snow && this.springs.available(this.headIndex, this.counts.heads)
			&& CreekSprings.site(this.terrain, this.state, source, this.routing.receiver[source]);
		boolean meadow = !snow && !spring && grade < 0.04 && this.input.rain[source] >= 1.1;
		int reserve = snow || meadow || spring ? 0 : Math.min(GULLY, Math.max(30, (end - joined) / 3));
		int wet = Math.min(end, joined + Math.max(MIN, Math.min(allowance, this.n - joined) - reserve));
		if (wet - joined < MIN || wet <= start) return this.refuse(Refusal.SHORT);
		if (wet < this.n) {
			var rim = this.sample(this.x[wet + 1], this.z[wet + 1]);
			if (this.foreign(rim) || rim.wet() || this.columns.containsKey(key(this.x[wet + 1], this.z[wet + 1]))) return this.refuse(Refusal.BANK);
			this.high[wet] = Math.min(this.high[wet], rim.groundY() - (reserve > 0 ? 1 : 0));
			if (this.high[wet] < this.low[wet]) return this.refuse(Refusal.GRADE);
		}
		// Spread the fall over the entire wet reach, within the bed and bank intervals propagated from the join.
		int rise = this.high[wet] - level;
		double span = this.distance[wet] - this.distance[joined];
		for (int i = wet - 1; i > joined; i--) {
			double t = span > 0 && joined >= start ? (this.distance[i] - this.distance[joined]) / span : (double) (i - joined) / (wet - joined);
			int target = level + (int) Math.round(t * rise);
			this.high[i] = Math.clamp(target, Math.max(this.low[i], this.high[i + 1] - 2), Math.min(this.high[i], this.high[i + 1]));
		}
		int first = Math.max(start, joined);
		this.counts.drawn += this.distance[wet] - this.distance[first];
		this.counts.compass += this.compass[wet] - this.compass[first];
		int count = wet - joined;
		for (int i = joined + 1; i <= wet; i++) {
			Role role = snow ? Role.TARN_CREEK : spring && i == wet ? Role.SPRING
				: meadow && i > wet - 20 && this.high[i] == this.high[wet] ? Role.WET_MEADOW : Role.CREEK;
			int floor = this.high[i - 1] - 1;
			this.put(this.x[i], this.z[i], this.bed[i], floor, this.high[i], role);
		}
		if (spring) {
			this.springs.placed(this.headIndex);
			this.counts.springs++;
		} else if (snow) this.counts.snow++;
		else if (meadow) this.counts.meadows++;
		int stop = Math.min(this.n, wet + Math.min(reserve, allowance - count));
		int dry = this.gully(wet, stop, type == 9 || type == 36 || grade >= 0.08);
		if (dry > 0) this.counts.gullies++;
		this.picture(head, count, snow, dry);
		if (!snow) this.widen(joined, wet, allowance - count - dry);
		return count;
	}

	private void picture(int head, int count, boolean snow, int dry) {
		Counts c = this.counts;
		if (snow && count > c.snowLength) {
			c.snowLength = count;
			c.snowX = this.x[0];
			c.snowZ = this.z[0];
		}
		if (!snow && dry > 0) {
			float rain = this.input.climateRunoff == null ? this.input.rain[head] : this.input.climateRunoff.weightAt(this.x[0], this.z[0]);
			if (rain < c.dryRain || rain == c.dryRain && count > c.dryLength) {
				c.dryRain = rain;
				c.dryLength = count;
				c.dryX = this.x[0];
				c.dryZ = this.z[0];
			}
		}
	}

	private boolean same(int i, int x, int z) { return this.x[i] == x && this.z[i] == z; }

	private void put(int x, int z, int ground, int bed, int top, Role role) {
		var column = new Column(x, z, bed, top, role);
		this.columns.put(key(x, z), column);
		this.own.put(key(x, z), column);
		this.counts.cut += ground - bed;
		this.counts.deepest = Math.max(this.counts.deepest, ground - bed);
		this.counts.columns++;
		this.budget--;
	}

	private int gully(int from, int end, boolean deep) {
		int floor = this.high[from], added = 0;
		for (int i = from + 1; i <= end; i++) {
			int x = this.x[i], z = this.z[i];
			if (this.columns.containsKey(key(x, z))) break;
			Site site = this.sample(x, z);
			if (this.foreign(site) || site.wet()) break;
			int depth = deep && i - from > 2 && end - i > 3 ? 2 : 1;
			int bed = Math.max(floor, site.groundY() - depth);
			if (bed >= site.groundY()) break;
			boolean clear = true;
			for (int d = 0; d < 4; d++) {
				int bx = x + DX[d], bz = z + DZ[d];
				if (this.same(i - 1, bx, bz)) continue;
				Site bank = this.sample(bx, bz);
				if (this.foreign(bank) || bank.wet() || this.columns.containsKey(key(bx, bz))) clear = false;
			}
			if (!clear) break;
			this.put(x, z, site.groundY(), bed, bed, Role.DRY_GULLY);
			floor = bed;
			added++;
		}
		return added;
	}

	private void widen(int from, int end, int remaining) {
		for (int i = from + 2; i < end && remaining > 0; i++) {
			if (this.high[i] != this.high[i - 1] || this.high[i] != this.high[i + 1]) continue;
			int x = this.x[i] + this.z[i] - this.z[i - 1], z = this.z[i] - this.x[i] + this.x[i - 1];
			if (this.columns.containsKey(key(x, z))) continue;
			Site site = this.sample(x, z);
			int top = this.high[i];
			if (this.foreign(site) || site.wet() || site.groundY() < top || site.groundY() > top + 1) continue;
			boolean clear = true;
			for (int d = 0; d < 4; d++) {
				int bx = x + DX[d], bz = z + DZ[d];
				Column other = this.own.get(key(bx, bz));
				if (other != null && other.isWet() && other.waterY() == top) continue;
				Site bank = this.sample(bx, bz);
				if (this.foreign(bank) || bank.wet() || bank.groundY() < top || this.columns.containsKey(key(bx, bz))) clear = false;
			}
			if (clear) {
				this.put(x, z, site.groundY(), top - 1, top, Role.CREEK);
				remaining--;
			}
		}
	}
}
