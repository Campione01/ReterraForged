package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import static java.lang.Math.addExact;
import static java.lang.Math.multiplyExact;
import static raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.routeBufferBytes;
import static raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.routeMapBytes;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.OverflowReport.Outcome;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Survey;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;

/** Follows the finished block terrain from a connected tarn shore towards its routed receiving water. */
final class TarnSpillway {
	private static final int[] DX = { 1, 0, -1, 0 };
	private static final int[] DZ = { 0, 1, 0, -1 };
	private static final int MAX_FALL = 12;
	private static final int MAX_FLAT = 36;
	// Three-block excavations may cross a local ledge. Following one through a broad bank makes a trench.
	private static final int MAX_DEEP_RUN = 5;
	private static final Site MISSING = new Site(Integer.MIN_VALUE, Site.NO_WATER, -1, -1, false);
	// The production radius is at most 32. Include a seed outside its anchor's square.
	private static final int MAX_SHORE = 65 * 65 + 1;
	private static final int MAX_SAMPLES = 15_000;
	private static final int MAX_EXPANSIONS = 32_000;
	private static final int MAX_REVERSE = 4 * MAX_SHORE + 4 * 6 * MAX_EXPANSIONS;
	private static final int MAX_FORWARD = 4 * MAX_SHORE + 3 * 5 * 2 * MAX_EXPANSIONS;
	private static final int MAX_CENTERS = TarnTerrain.MAX_SPILL_LENGTH - 1;
	// Each step's section is confined to its 3x3 neighborhood, including the center.
	static final int MAX_PATH_COLUMNS = 9 * MAX_CENTERS;

	record Point(int x, int z) {
		Point neighbor(int d) { return new Point(this.x + DX[d], this.z + DZ[d]); }
		long key() { return ((long) this.x << 32) | (this.z & 0xffffffffL); }
		int distance(Point other) { return Math.abs(this.x - other.x) + Math.abs(this.z - other.z); }
		long distanceSquared(Point other) {
			long dx = this.x - (long) other.x, dz = this.z - (long) other.z;
			return dx * dx + dz * dz;
		}
	}

	@FunctionalInterface
	interface Corridor {
		boolean includes(int x, int z);
	}

	record Course(int lake, int receivingLake, int receivingStream, double lakeDrop, Point donor, Point spill, Point receiver,
		int radius, Corridor corridor, boolean donorDrainsToOutlet, int donorHalfCell, ChannelNetwork network) {
		Course(int lake, int receivingLake, int receivingStream, double lakeDrop, Point donor, Point spill, Point receiver,
			int radius, Corridor corridor, boolean donorDrainsToOutlet, int donorHalfCell) {
			this(lake, receivingLake, receivingStream, lakeDrop, donor, spill, receiver, radius, corridor, donorDrainsToOutlet, donorHalfCell, null);
		}

		Course(int lake, int receivingLake, int receivingStream, double lakeDrop, Point donor, Point spill, Point receiver,
			int radius, Corridor corridor) {
			this(lake, receivingLake, receivingStream, lakeDrop, donor, spill, receiver, radius, corridor, true, 0);
		}
		boolean facesSpill(Point water, int direction) {
			long dx = (long) this.spill.x - this.donor.x, dz = (long) this.spill.z - this.donor.z;
			return dx * (water.x - (long) this.donor.x) + dz * (water.z - (long) this.donor.z) >= 0
				&& dx * DX[direction] + dz * DZ[direction] >= 0;
		}
	}

	/** The horizontalEdges - 1 centerline columns come first, followed by any cells on a catch basin's shelf. */
	record Path(Point source, Point sourceSupport, Point receiver, Point receiverSupport, Point lip, List<RillPlan.Column> columns,
		int horizontalEdges, int maximumDrop, int cuts, int maximumCut, int longestFlat, int deepestRun, boolean wetNotch) {}

	// Decoded only for the current expansion or published column. No object chain is retained.
	private record Step(int id, int previous, int source, Point point, int direction, int top, int incoming,
		boolean plunge, boolean falling, int descent, int deepRun, int flat, int straight, int count, double cost) {}

	private final Course course;
	private final Survey survey;
	private final LongPredicate occupied;
	private final BooleanSupplier nextState;
	private final LongConsumer capacity;
	private final int remainingSurveys;
	private final int sourceLake;
	private final boolean levelBanks;
	private Outcome refusal = Outcome.NO_DONOR;
	private boolean domainExhausted;
	private final Samples samples = new Samples();
	private final Shore sourceWater = new Shore(Samples.SOURCE);
	private final Shore receivingWater = new Shore(Samples.RECEIVER);
	private final Grades remaining = new Grades();
	private final Search open = new Search();
	private final Best best = new Best();
	private int plane;
	private int low = Integer.MAX_VALUE;
	private int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;

	TarnSpillway(Course course, Survey survey, LongPredicate occupied, BooleanSupplier nextState) {
		this(course, survey, occupied, nextState, MAX_SAMPLES);
	}

	TarnSpillway(Course course, Survey survey, LongPredicate occupied, BooleanSupplier nextState, int remainingSurveys) {
		this(course, survey, occupied, nextState, remainingSurveys, ignored -> {});
	}

	TarnSpillway(Course course, Survey survey, LongPredicate occupied, BooleanSupplier nextState, LongConsumer capacity) {
		this(course, survey, occupied, nextState, MAX_SAMPLES, capacity);
	}

	TarnSpillway(Course course, Survey survey, LongPredicate occupied, BooleanSupplier nextState, int remainingSurveys,
		LongConsumer capacity) {
		this.course = course;
		this.sourceLake = course.receivingLake < 0 && OverflowCourse.enabled() ? course.lake : -1;
		this.levelBanks = this.sourceLake >= 0 && RiverPieces.CREEKS.on();
		this.survey = survey;
		this.occupied = occupied;
		this.nextState = nextState;
		this.remainingSurveys = remainingSurveys;
		this.capacity = capacity;
		this.capacity.accept(this.bytes());
	}

	boolean domainExhausted() { return this.domainExhausted; }

	Outcome refusal() {
		return this.domainExhausted || this.samples.size == MAX_SAMPLES ? Outcome.BUDGET : this.refusal;
	}

	private boolean matches(Site site) {
		return OverflowCourse.matches(this.course.network, this.sourceLake, this.course.receivingLake, this.course.receivingStream, site);
	}

	private boolean bank(Site site) {
		return this.sourceLake >= 0 && OverflowCourse.owns(this.course.network, this.sourceLake, this.course.receivingStream, site.stream());
	}

	Path fit() {
		Point donor = this.donorSeed();
		if (donor == null) return null;
		boolean needSpillProof = !donor.equals(this.course.donor) || !this.course.donorDrainsToOutlet;
		this.plane = this.at(donor).waterY();
		this.refusal = Outcome.NO_RECEIVER;
		Point receiver = this.receiverSeed();
		if (receiver == null) return null;
		this.refusal = Outcome.NO_LIP;
		this.flood(receiver, false);
		this.flood(donor, true);
		if (needSpillProof && !this.hasSpillHandoff()) return null;
		Path direct = this.naturalFace();
		if (direct != null) {
			if (needSpillProof && (this.support(direct.source, this.sourceWater) == null
				|| this.support(direct.receiver, this.receivingWater) == null)) return null;
			return direct;
		}
		boolean hasLip = false;
		for (int i = 0; i < this.sourceWater.size; i++) {
			int source = this.sourceWater.order[i];
			Point water = this.samples.point(source);
			for (int d = 0; d < 4; d++) {
				Point lip = water.neighbor(d);
				if (needSpillProof && !OverflowCourse.handoff(water, lip, this.course.spill)) continue;
				if (!this.course.facesSpill(water, d) || !this.dry(lip) || !this.fedShore(water, d)) continue;
				int rise = this.at(lip).groundY() - this.plane;
				if (rise < -2 || rise > 3 || (rise == 3 && !this.narrowNotch(lip, d))) continue;
				if (this.support(water, this.sourceWater) == null) continue;
				this.samples.mark(source, Samples.LIP << d);
				hasLip = true;
			}
		}
		if (!hasLip) return null;
		this.refusal = Outcome.NO_PATH;
		this.remainingGrades();
		this.open.startForward();
		for (int i = 0; i < this.sourceWater.size; i++) {
			int source = this.sourceWater.order[i];
			for (int d = 0; d < 4; d++) {
				if (this.samples.has(source, Samples.LIP << d)) {
					this.offer(this.samples.point(source).neighbor(d), d, this.plane, this.plane, false, source, null);
				}
			}
		}
		while (this.open.size > 0) {
			int id = this.open.remove();
			if (!this.best.current(id)) continue;
			if (!this.nextState.getAsBoolean()) {
				this.refusal = Outcome.BUDGET;
				break;
			}
			Step step = this.open.step(id);
			for (int d = 0; d < 4; d++) {
				if (d == ((step.direction + 2) & 3)) continue;
				Point next = step.point.neighbor(d);
				if (step.previous < 0 && this.at(step.point).groundY() == this.plane + 3 && d != step.direction) continue;
				boolean receiving = this.receivingWater.contains(next);
				List<RillPlan.Column> pool = this.section(step, d, receiving);
				if (pool == null) continue;
				if (receiving) {
					int water = this.at(next).waterY();
					if ((!step.falling || step.plunge) && water == step.top && (this.course.receivingLake < 0 || TarnTerrain.shortPair(step.count + 1, this.course.lakeDrop))) {
						Path path = this.publish(step, next, pool);
						if (path != null) return path;
					}
				} else if (step.count + 2 <= TarnTerrain.MAX_SPILL_LENGTH && this.dry(next) && !this.touchesEarlier(next, step.previous)) {
					this.descend(step, d, next);
				}
			}
		}
		return null;
	}

	Site at(Point p) {
		int sample = this.samples.find(p);
		if (sample >= 0) return this.samples.site(sample);
		// A route-local stop takes priority when both caps coincide. A refused lookup
		// has no sample id, whereas a real survey returning null is cached as missing.
		if (this.samples.size == MAX_SAMPLES) return MISSING;
		if (this.samples.size >= this.remainingSurveys) {
			this.domainExhausted = true;
			return MISSING;
		}
		Site site = this.survey.at(p.x, p.z);
		if (site == null) site = MISSING;
		this.samples.add(p, site);
		return site;
	}

	private Point donorSeed() {
		Point anchor = this.course.donor;
		Site rounded = this.at(anchor);
		if (rounded.eligible() && rounded.wet() && rounded.lake() == this.course.lake) return anchor;
		if (!rounded.eligible() || (rounded.wet() || rounded.stream() >= 0) && !this.bank(rounded)
			|| rounded.lake() >= 0 && rounded.lake() != this.course.lake) return null;
		return OverflowCourse.supportedDonor(this.course.lake, anchor, this.course.spill, this.course.donorHalfCell, this::at);
	}

	/** A fallback component must physically feed the indexed outlet or a cardinal opening in its immediate 3x3. */
	private boolean hasSpillHandoff() {
		for (int i = 0; i < this.sourceWater.size; i++) {
			Point p = this.samples.point(this.sourceWater.order[i]);
			if (!OverflowCourse.atSpill(p, this.course.spill) || this.support(p, this.sourceWater) == null) continue;
			if (p.equals(this.course.spill)) return true;
			for (int d = 0; d < 4; d++) {
				Point q = p.neighbor(d);
				if (!OverflowCourse.handoff(p, q, this.course.spill) || !this.course.facesSpill(p, d)) continue;
				Site s = this.at(q);
				if (this.receivingWater.contains(q) && s.waterY() <= this.plane && this.plane - s.waterY() <= 1) return true;
				if (this.dry(q) && s.groundY() >= this.plane - 2 && s.groundY() <= this.plane + 3) return true;
			}
		}
		return false;
	}

	/** The water contact and its support stay in the original body. No wet lake or river cell is excavated. */
	private Point support(Point p, Shore body) {
		if (this.occupied.test(p.key())) return null;
		Point best = null;
		for (int d = 0; d < 4; d++) {
			Point neighbor = p.neighbor(d);
			if (!body.contains(neighbor) || this.occupied.test(neighbor.key())) continue;
			Site s = this.at(neighbor);
			if (s.waterY() != this.at(p).waterY()) continue;
			if (best == null || s.groundY() < this.at(best).groundY()) best = neighbor;
		}
		return best;
	}

	private Path naturalFace() {
		Path best = null;
		long nearest = Long.MAX_VALUE;
		for (int i = 0; i < this.sourceWater.size; i++) {
			Point p = this.samples.point(this.sourceWater.order[i]);
			long distance = p.distanceSquared(this.course.spill);
			if (distance >= nearest) continue;
			for (int d = 0; d < 4; d++) {
				Point q = p.neighbor(d);
				if (!this.course.facesSpill(p, d) || !this.receivingWater.contains(q)) continue;
				int drop = this.plane - this.at(q).waterY();
				if (drop < 0 || drop > 1) continue;
				best = new Path(p, null, q, null, p, List.of(), 1, drop, 0, 0, 0, 0, false);
				nearest = distance;
				break;
			}
		}
		return best;
	}

	/** Lower bound from actual receiving shores, allowing the final search to spend its work only on reachable grades. */
	private void remainingGrades() {
		for (int i = 0; i < this.receivingWater.size; i++) {
			int shore = this.receivingWater.order[i];
			Point water = this.samples.point(shore);
			int top = this.samples.water(shore);
			if (top > this.plane) continue;
			for (int d = 0; d < 4; d++) {
				int dry = this.drySample(water.neighbor(d));
				if (dry < 0) continue;
				int rise = this.samples.ground(dry) - top;
				if (rise < -2 || rise > 2 && !(rise == 3 && top == this.plane)) continue;
				if (this.support(water, this.receivingWater) == null) continue;
				this.remaining.offer(dry, top, 0);
			}
		}
		while (this.open.size > 0) {
			int id = this.open.remove();
			int sample = this.open.sample(id), water = this.open.top(id);
			double before = this.open.cost(id);
			if (this.remaining.get(sample, water) != before) continue;
			if (!this.nextState.getAsBoolean()) {
				this.refusal = Outcome.BUDGET;
				return;
			}
			Point lower = this.samples.point(sample);
			int ground = this.samples.ground(sample);
			int extra = Math.max(0, ground - water);
			double cost = before + 1 + 0.8 * extra * extra;
			for (int d = 0; d < 4; d++) {
				int up = this.drySample(lower.neighbor(d));
				if (up < 0) continue;
				int crest = this.samples.ground(up);
				int min = Math.max(water, crest - (crest == this.plane + 3 ? 3 : 2));
				int max = Math.min(this.plane, Math.min(water + MAX_FALL, crest + 2));
				for (int y = min; y <= max; y++) {
					int drop = y - water;
					if (drop >= 2 && crest - ground < drop - 1) continue;
					this.remaining.offer(up, y, cost);
				}
			}
		}
	}

	/** Seed the indexed body at its closest exact wet block, even when its coarse anchor falls on the bank. */
	private Point receiverSeed() {
		Point anchor = this.course.receiver;
		if (this.matches(this.at(anchor))) return anchor;
		Point best = null;
		long nearest = Long.MAX_VALUE;
		int r = this.course.radius / 2;
		for (int dz = -r; dz <= r; dz++) {
			for (int dx = -r; dx <= r; dx++) {
				long ds = dx * (long) dx + dz * (long) dz;
				if (ds >= nearest || ds > r * (long) r) continue;
				Point p = new Point(anchor.x + dx, anchor.z + dz);
				if (this.matches(this.at(p))) {
					best = p;
					nearest = ds;
				}
			}
		}
		return best;
	}

	private void flood(Point seed, boolean upper) {
		Shore seen = upper ? this.sourceWater : this.receivingWater;
		Point anchor = upper ? this.course.spill : this.course.receiver;
		int radius = this.course.radius;
		seen.add(seed);
		for (int cursor = 0; cursor < seen.size; cursor++) {
			Point p = this.samples.point(seen.order[cursor]);
			if (!upper) {
				this.low = Math.min(this.low, this.at(p).waterY());
				this.minX = Math.min(this.minX, p.x);
				this.maxX = Math.max(this.maxX, p.x);
				this.minZ = Math.min(this.minZ, p.z);
				this.maxZ = Math.max(this.maxZ, p.z);
			}
			for (int d = 0; d < 4; d++) {
				Point q = p.neighbor(d);
				if (q.distanceSquared(anchor) > radius * (long) radius || seen.contains(q)) continue;
				Site site = this.at(q);
				boolean connected = upper ? site.eligible() && site.wet() && site.lake() == this.course.lake && site.waterY() == this.plane
					: this.matches(site);
				Site here = this.at(p);
				if (connected && Math.max(here.groundY(), site.groundY()) < Math.min(here.waterY(), site.waterY())) {
					seen.add(q);
				}
			}
		}
	}

	private boolean dry(Point p) {
		return this.drySample(p) >= 0;
	}

	/** Keep the stable row for all the grades of this neighbour, even across table growth. */
	private int drySample(Point p) {
		int sample = this.samples.find(p);
		if (sample >= 0 && this.samples.has(sample, Samples.CHECKED)) return this.samples.has(sample, Samples.DRY) ? sample : -1;
		if (sample < 0 && (this.domainExhausted || this.samples.size == MAX_SAMPLES)) return -1;
		if (this.samples.outside(p)) return -1;
		if (!this.course.corridor.includes(p.x, p.z)) {
			if (sample >= 0) this.samples.mark(sample, Samples.CHECKED);
			else if (this.samples.size < this.remainingSurveys) this.samples.markOutside(p);
			return -1;
		}
		Site site = this.at(p);
		if (sample < 0) sample = this.samples.find(p);
		if (sample < 0) return -1;
		boolean dry = site.eligible() && !site.wet() && site.lake() < 0
			&& (site.stream() < 0 || this.bank(site)) && !this.occupied.test(p.key());
		for (int d = 0; dry && d < 4; d++) dry = !this.occupied.test(p.neighbor(d).key());
		this.samples.mark(sample, Samples.CHECKED | (dry ? Samples.DRY : 0));
		return dry ? sample : -1;
	}

	/** The surveyed wet shoreline is fed by the connected donor, with one dry opening at its water plane. */
	private boolean fedShore(Point water, int outlet) {
		boolean supplied = false;
		for (int d = 0; d < 4; d++) {
			if (d == outlet) continue;
			Point p = water.neighbor(d);
			if (this.sourceWater.contains(p)) {
				supplied = true;
			} else {
				Site s = this.at(p);
				if (this.receivingWater.contains(p) && s.waterY() == this.plane) continue;
				if (s.wet() || s.groundY() <= this.plane) return false;
			}
		}
		return supplied;
	}

	private boolean narrowNotch(Point lip, int direction) {
		int crest = this.at(lip).groundY();
		Site left = this.at(lip.neighbor((direction + 1) & 3)), right = this.at(lip.neighbor((direction + 3) & 3));
		Site exit = this.at(lip.neighbor(direction));
		return !left.wet() && !right.wet() && Math.min(left.groundY(), right.groundY()) > crest
			&& exit.eligible() && !exit.wet() && exit.groundY() >= this.plane - MAX_FALL && exit.groundY() <= this.plane + 1;
	}

	private List<RillPlan.Column> section(Step s, int leaving, boolean receiving) {
		// A low floor holds water only behind a natural sill or the named receiving water at this level.
		if (this.at(s.point).groundY() < s.top) {
			Site outlet = this.at(s.point.neighbor(leaving));
			if (receiving ? outlet.waterY() != s.top : outlet.groundY() < s.top) return null;
		}
		int bank = s.plunge ? s.top : s.incoming;
		List<Point> lowSides = null;
		for (int side = 0; side < 4; side++) {
			if (side == leaving || side == ((s.direction + 2) & 3)) continue;
			Point q = s.point.neighbor(side);
			Site site = this.at(q);
			if (!site.wet()) {
				if (site.groundY() > bank || this.levelBanks && !s.plunge && site.eligible() && site.groundY() == bank) continue;
				// The actual source lip retains its crest. A short enclosed shelf can hold a pool at a step or bend.
				if (s.previous < 0 || s.incoming - s.top >= 2 && !s.plunge || site.groundY() > s.top || !this.dry(q)) return null;
				if (lowSides == null) lowSides = new ArrayList<>(2);
				lowSides.add(q);
			} else if (!(this.plane == s.top && s.incoming == s.top && this.sourceWater.contains(q))
				&& !(receiving && site.waterY() == s.top && this.receivingWater.contains(q))) {
				return null;
			}
		}
		if (lowSides == null) return List.of();
		Point inlet = s.point.neighbor((s.direction + 2) & 3), outlet = s.point.neighbor(leaving);
		var pending = new ArrayDeque<>(lowSides);
		var basin = new LinkedHashSet<Point>();
		var columns = new ArrayList<RillPlan.Column>();
		while (!pending.isEmpty()) {
			Point p = pending.remove();
			if (!basin.add(p)) continue;
			if (Math.abs(p.x - s.point.x) > 1 || Math.abs(p.z - s.point.z) > 1 || !this.dry(p)) return null;
			int ground = this.at(p).groundY();
			if (ground < s.top - 2) return null;
			columns.add(new RillPlan.Column(p.x, p.z, Math.min(ground, s.top - 1), s.top,
				RillPlan.Role.TARN_CREEK));
			for (int d = 0; d < 4; d++) {
				Point q = p.neighbor(d);
				if (q.equals(s.point) || q.equals(inlet) || q.equals(outlet)) continue;
				Site rim = this.at(q);
				if (rim.wet()) {
					if (receiving && this.receivingWater.contains(q) && rim.waterY() == s.top) continue;
					return null;
				}
				if (rim.groundY() <= s.top && !basin.contains(q)) pending.add(q);
			}
		}
		return columns;
	}

	private void descend(Step s, int direction, Point next) {
		int ground = this.at(next).groundY();
		int minimum = Math.max(this.low, Math.max(ground - 2, s.top - MAX_FALL));
		for (int top = Math.min(s.top, ground + 2); top >= minimum; top--) {
			int drop = s.top - top;
			// A plunge has a naturally lower bed, room for two blocks of pool depth, and a level wetted exit.
			if (s.plunge && drop != 0) continue;
			if (s.falling && !s.plunge && drop == 0) continue;
			if (drop >= 2 && this.at(s.point).groundY() - ground < drop - 1) continue;
			// A natural rock stair already stands above the incoming crest on both flanks.
			// Only the open-air alternative gets a two-deep catch basin and lower lateral banks.
			this.offer(next, direction, top, s.top, false, s.source, s);
			if ((drop >= 2 || s.falling && drop > 0) && ground <= top + 1) this.offer(next, direction, top, s.top, true, s.source, s);
		}
	}

	private void offer(Point p, int direction, int top, int incoming, boolean plunge, int source, Step previous) {
		int flat = previous != null && previous.top == top ? previous.flat + 1 : 1;
		if (flat > MAX_FLAT) return;
		int straight = previous != null && previous.direction == direction ? previous.straight + 1 : 1;
		int count = previous == null ? 1 : previous.count + 1;
		int remaining = Math.max(0, Math.max(this.minX - p.x, p.x - this.maxX)) + Math.max(0, Math.max(this.minZ - p.z, p.z - this.maxZ));
		if (count + remaining > TarnTerrain.MAX_SPILL_LENGTH) return;
		int sample = this.samples.find(p);
		double downstream = this.remaining.get(sample, top);
		if (downstream == Double.POSITIVE_INFINITY) return;
		int cut = Math.max(0, this.at(p).groundY() - top);
		int descent = incoming == top ? 0 : incoming - top + previous.descent;
		if (descent > MAX_FALL) return;
		int excavation = Math.max(0, this.at(p).groundY() - top + (plunge ? 2 : 1));
		int deepRun = excavation >= 3 ? (previous == null ? 1 : previous.deepRun + 1) : 0;
		if (deepRun > MAX_DEEP_RUN) return;
		double cost = (previous == null ? 0.03 * this.samples.point(source).distanceSquared(this.course.spill) : previous.cost) + 1 + 0.8 * cut * cut
			+ 0.09 * Math.max(0, flat - 7) + 0.20 * Math.max(0, straight - 4);
		if (previous != null && previous.direction != direction) cost += 0.13;
		boolean falling = incoming - top >= 2 || incoming != top && previous != null && previous.falling;
		int runs = direction | (plunge ? 4 : 0) | (falling ? 8 : 0) | descent << 4 | deepRun << 8 | flat << 16 | straight << 24;
		this.best.offer(sample, top, incoming, runs, source, previous == null ? -1 : previous.id, count,
			cost, cost + Math.max(remaining, downstream));
	}

	private boolean touchesEarlier(Point p, int earlier) {
		for (int i = earlier; i >= 0; i = this.open.previous(i)) {
			if (p.distance(this.samples.point(this.open.sample(i))) <= 1) return true;
		}
		return false;
	}

	private Path publish(Step last, Point receiving, List<RillPlan.Column> lastPool) {
		List<RillPlan.Column> columns = new ArrayList<>();
		Map<Point, RillPlan.Column> pools = new HashMap<>();
		Map<Point, Integer> levels = new HashMap<>();
		List<RillPlan.Column> pool = lastPool;
		int maximumDrop = 0, cuts = 0, maximumCut = 0, longestFlat = 0, deepestRun = 0;
		for (Step state = last; ; ) {
			int drop = state.incoming - state.top;
			boolean plunge = state.plunge;
			int bed = Math.min(this.at(state.point).groundY(), state.top - (plunge ? 2 : 1));
			int cut = this.at(state.point).groundY() - bed;
			cuts += cut;
			maximumCut = Math.max(maximumCut, cut);
			maximumDrop = Math.max(maximumDrop, drop);
			longestFlat = Math.max(longestFlat, state.flat);
			deepestRun = Math.max(deepestRun, state.deepRun);
			columns.add(new RillPlan.Column(state.point.x, state.point.z, bed, state.top,
				plunge ? RillPlan.Role.PLUNGE : RillPlan.Role.TARN_CREEK));
			levels.put(state.point, state.top);
			for (RillPlan.Column side : pool) {
				Point point = new Point(side.x(), side.z());
				RillPlan.Column other = pools.putIfAbsent(point, side);
				if (other != null && other.waterY() != side.waterY()) return null;
			}
			if (state.previous < 0) break;
			int leaving = state.direction;
			state = this.open.step(state.previous);
			pool = this.section(state, leaving, false);
		}
		Collections.reverse(columns);
		Point source = this.samples.point(last.source);
		Point fromSupport = this.support(source, this.sourceWater);
		Point toSupport = this.support(receiving, this.receivingWater);
		if (fromSupport == null || toSupport == null) return null;
		int length = last.count + 1;
		if (length > TarnTerrain.MAX_SPILL_LENGTH || this.course.receivingLake >= 0 && !TarnTerrain.shortPair(length, this.course.lakeDrop)) return null;
		for (var entry : pools.entrySet()) {
			Point p = entry.getKey();
			RillPlan.Column side = entry.getValue();
			for (int d = 0; d < 4; d++) {
				Integer center = levels.get(p.neighbor(d));
				RillPlan.Column other = pools.get(p.neighbor(d));
				if (center != null && center != side.waterY() || other != null && other.waterY() != side.waterY()) return null;
			}
			Integer same = levels.get(p);
			if (same != null) {
				if (same != side.waterY()) return null;
				continue;
			}
			columns.add(side);
			int cut = this.at(p).groundY() - side.bedY();
			cuts += cut;
			maximumCut = Math.max(maximumCut, cut);
		}
		return new Path(source, fromSupport, receiving, toSupport, new Point(columns.getFirst().x(), columns.getFirst().z()),
			List.copyOf(columns), length, maximumDrop, cuts, maximumCut, longestFlat, deepestRun, false);
	}

	// Include uncompressed directory references and allow for headers and 16-byte alignment.
	private static long arrayBytes(long payload) {
		return payload == 0 ? 0 : RillPlanner.arrayBytes(payload);
	}

	static int radius(double spacing) {
		return Math.clamp((int) Math.ceil(spacing * 2.5), 8, 32);
	}

	static long searchBytes(double spacing) {
		// publish() retains one Point and one boxed level or Column per entry. Include both
		// temporary reference arrays in List.copyOf, in addition to the growing result list.
		long maps = addExact(routeMapBytes(MAX_CENTERS), routeMapBytes(8L * MAX_CENTERS));
		long objects = multiplyExact((long) MAX_PATH_COLUMNS, 48L + 64L + 48L);
		long copies = multiplyExact(2L, arrayBytes(8L * MAX_PATH_COLUMNS));
		long path = addExact(addExact(maps, objects), addExact(routeBufferBytes(MAX_PATH_COLUMNS), copies));
		// At most two initial side points and four neighbors per accepted cell. A tenth distinct
		// basin point fails immediately. The last pool can remain live while a section is rebuilt.
		long fifo = addExact(routeBufferBytes(2 + 4 * 9), multiplyExact(2L + 4 * 9, 48L));
		long basin = addExact(routeMapBytes(10), addExact(routeBufferBytes(2), fifo));
		long pools = multiplyExact(3L, addExact(routeBufferBytes(9), 9 * 64L));
		// Course, callbacks, path and current step views, iterators, point/site/column probes.
		long local = 4 * 128L + 8 * 80L + 32 * 64L;
		return addExact(addExact(queueBytes(spacing), path), addExact(local, addExact(basin, pools)));
	}

	private static long slots(long entries) {
		long slots = 64;
		while (entries > slots / 2) slots = multiplyExact(slots, 2L);
		return slots;
	}

	private static long sampleArrays(long slots) {
		long samples = Math.min(MAX_SAMPLES, slots / 2);
		return addExact(arrayBytes(multiplyExact(4L * Samples.STRIDE, samples)), arrayBytes(multiplyExact(4L, slots)));
	}

	static long queueBytes(double spacing) {
		long width = addExact(multiplyExact(2L, radius(spacing)), 1L);
		long shore = arrayBytes(multiplyExact(4L, addExact(multiplyExact(width, width), 1L)));
		long sampleSlots = slots(MAX_SAMPLES), bestSlots = slots(MAX_FORWARD);
		// These growths cannot nest. A sample resize copies both row and lookup arrays.
		long previous = Math.max(sampleArrays(sampleSlots / 2), arrayBytes(multiplyExact(4L, bestSlots / 2)));
		long tables = addExact(sampleArrays(sampleSlots), arrayBytes(multiplyExact(4L, bestSlots)));
		long grades = Math.ceilDiv((long) MAX_SAMPLES, Grades.PAGE);
		long remaining = addExact(arrayBytes(multiplyExact(8L, grades)), multiplyExact(grades, arrayBytes(Grades.PAGE_BYTES)));
		// Reverse and forward reuse the same row pages. Each includes its heap and stale rows.
		long pages = Math.ceilDiv((long) Math.max(MAX_REVERSE, MAX_FORWARD), Page.SIZE);
		long search = addExact(arrayBytes(8L * Search.PAGES), multiplyExact(pages, Page.BYTES));
		long shells = 160L + 64 + 2 * 48 + 48 + 64 + 48;
		return addExact(addExact(shells, multiplyExact(2L, shore)), addExact(addExact(tables, previous), addExact(remaining, search)));
	}

	long bytes() {
		return 160 + this.samples.bytes() + this.sourceWater.bytes() + this.receivingWater.bytes()
			+ this.remaining.bytes() + this.open.bytes() + this.best.bytes();
	}

	private static int mix(int key) {
		int value = key * 0x9e3779b9;
		return value ^ (value >>> 16);
	}

	/** A stable sample id fits in 16 bits. The table stores id + 1, including failed surveys. */
	private final class Samples {
		static final int ELIGIBLE = 1, CHECKED = 2, DRY = 4, SOURCE = 8, RECEIVER = 16, LIP = 32;
		private static final int OUTSIDE = LIP << 4;
		private static final int STRIDE = 7;
		private int[] rows, table;
		private int size;
		private long outsideMask;

		long bytes() {
			return 64 + (this.table == null ? 0 : arrayBytes(4L * this.rows.length) + arrayBytes(4L * this.table.length));
		}

		int x(int id) { return this.rows[id * STRIDE]; }
		int z(int id) { return this.rows[id * STRIDE + 1]; }
		int ground(int id) { return this.rows[id * STRIDE + 2]; }
		int water(int id) { return this.rows[id * STRIDE + 3]; }
		Point point(int id) { return new Point(this.x(id), this.z(id)); }
		boolean has(int id, int flags) { return (this.rows[id * STRIDE + 6] & flags) != 0; }
		void mark(int id, int flags) { this.rows[id * STRIDE + 6] |= flags; }

		Site site(int id) {
			int i = id * STRIDE;
			return new Site(this.rows[i + 2], this.rows[i + 3], this.rows[i + 4], this.rows[i + 5], this.has(id, ELIGIBLE));
		}

		private int slot(int x, int z) {
			int mask = this.table.length - 1;
			int slot = mix(mix(x) + z) & mask;
			while (this.table[slot] != 0) {
				int id = this.table[slot] - 1;
				if (this.x(id) == x && this.z(id) == z) return slot;
				slot = (slot + 1) & mask;
			}
			return slot;
		}

		int find(Point p) {
			return this.table == null ? -1 : this.table[this.slot(p.x, p.z)] - 1;
		}

		// Unsurveyed dry probes are cardinal neighbors of a sampled shore or step.
		// Keep the negative corridor result on one such neighbor, without spending a
		// sample slot. The mask only skips impossible hits. The direction bit is exact.
		boolean outside(Point p) {
			if ((this.outsideMask & (1L << mix(mix(p.x) + p.z))) == 0) return false;
			for (int d = 0; d < 4; d++) {
				int id = this.table[this.slot(p.x + DX[d], p.z + DZ[d])] - 1;
				if (id >= 0 && this.has(id, OUTSIDE << d)) return true;
			}
			return false;
		}

		void markOutside(Point p) {
			for (int d = 0; d < 4; d++) {
				int id = this.table[this.slot(p.x + DX[d], p.z + DZ[d])] - 1;
				if (id < 0) continue;
				this.mark(id, OUTSIDE << d);
				this.outsideMask |= 1L << mix(mix(p.x) + p.z);
				return;
			}
		}

		void add(Point p, Site site) {
			if (this.table == null || this.size * 2 == this.table.length) this.grow();
			int i = this.size * STRIDE;
			this.rows[i] = p.x;
			this.rows[i + 1] = p.z;
			this.rows[i + 2] = site.groundY();
			this.rows[i + 3] = site.waterY();
			this.rows[i + 4] = site.lake();
			this.rows[i + 5] = site.stream();
			this.rows[i + 6] = site.eligible() ? ELIGIBLE : 0;
			this.table[this.slot(p.x, p.z)] = ++this.size;
		}

		private void grow() {
			int slots = this.table == null ? 64 : this.table.length * 2;
			int words = STRIDE * Math.min(MAX_SAMPLES, slots / 2);
			capacity.accept(TarnSpillway.this.bytes() + arrayBytes(4L * words) + arrayBytes(4L * slots));
			this.rows = this.rows == null ? new int[words] : Arrays.copyOf(this.rows, words);
			this.table = new int[slots];
			for (int i = 0; i < this.size; i++) this.table[this.slot(this.x(i), this.z(i))] = i + 1;
			if (this.size > 0) capacity.accept(TarnSpillway.this.bytes());
		}
	}

	/** Discovery order doubles as the flood FIFO. Membership and the four lip bits live on each sample. */
	private final class Shore {
		private final int flag;
		private int[] order;
		private int size;

		Shore(int flag) { this.flag = flag; }

		long bytes() { return 48 + (this.order == null ? 0 : arrayBytes(4L * this.order.length)); }

		boolean contains(Point p) {
			int id = samples.find(p);
			return id >= 0 && samples.has(id, this.flag);
		}

		void add(Point p) {
			if (this.order == null) {
				int width = 2 * course.radius + 1;
				int length = width * width + 1;
				capacity.accept(TarnSpillway.this.bytes() + arrayBytes(4L * length));
				this.order = new int[length];
			}
			int id = samples.find(p);
			samples.mark(id, this.flag);
			this.order[this.size++] = id;
		}
	}

	/** Reverse steps admit exactly the six possible ground-minus-water offsets -2 through 3. */
	private final class Grades {
		private static final int SHIFT = 8, PAGE = 1 << SHIFT;
		private static final long PAGE_BYTES = 6L * PAGE * Double.BYTES;
		private final double[][] pages = new double[(MAX_SAMPLES + PAGE - 1) / PAGE][];
		private int allocated;

		long bytes() {
			return 48 + arrayBytes(8L * this.pages.length) + this.allocated * arrayBytes(PAGE_BYTES);
		}

		double get(int sample, int top) {
			int delta = samples.ground(sample) - top + 2;
			double[] page = this.pages[sample >>> SHIFT];
			if (page == null || delta < 0 || delta >= 6) return Double.POSITIVE_INFINITY;
			return page[(sample & (PAGE - 1)) * 6 + delta];
		}

		void offer(int sample, int top, double cost) {
			int index = sample >>> SHIFT;
			double[] page = this.pages[index];
			if (page == null) {
				capacity.accept(TarnSpillway.this.bytes() + arrayBytes(PAGE_BYTES));
				this.pages[index] = page = new double[6 * PAGE];
				Arrays.fill(page, Double.POSITIVE_INFINITY);
				this.allocated++;
			}
			int offset = (sample & (PAGE - 1)) * 6 + (samples.ground(sample) - top + 2);
			if (page[offset] <= cost) return;
			page[offset] = cost;
			open.add(sample, top, 0, 0, -1, 0, cost, 0);
		}
	}

	/**
	 * 32 bytes per append, plus a four-byte heap index. Both directions reuse the same pages.
	 * points stores two 16-bit sample ids. The low 24 trace bits hold previous + 1 (< 2^20);
	 * the high byte holds the dry column count (at most MAX_SPILL_LENGTH - 1 = 255).
	 * runs stores direction, plunge, falling, descent (0..12), then deep, flat and straight bytes.
	 * Incoming water is exactly the parent's top, or this top for a shore seed.
	 */
	private static final class Page {
		static final int SHIFT = 10, SIZE = 1 << SHIFT, MASK = SIZE - 1;
		static final long BYTES = 96 + 2 * arrayBytes(8L * SIZE) + 5 * arrayBytes(4L * SIZE);
		final double[] cost = new double[SIZE], estimate = new double[SIZE];
		final int[] points = new int[SIZE], top = new int[SIZE], trace = new int[SIZE], runs = new int[SIZE];
		final int[] heap = new int[SIZE];
	}

	private final class Search {
		private static final int PAGES = (MAX_FORWARD + Page.SIZE - 1) / Page.SIZE;
		private Page[] pages;
		private int allocated, entries, size;
		private boolean forward;

		long bytes() {
			return 64 + (this.pages == null ? 0 : arrayBytes(8L * PAGES) + this.allocated * Page.BYTES);
		}

		void startForward() {
			this.forward = true;
			this.entries = 0;
			this.size = 0;
		}

		private Page page(int i) { return this.pages[i >>> Page.SHIFT]; }
		private int heap(int i) { return this.page(i).heap[i & Page.MASK]; }
		private void heap(int i, int id) { this.page(i).heap[i & Page.MASK] = id; }
		int sample(int id) { return this.page(id).points[id & Page.MASK] & 0xffff; }
		int previous(int id) { return (this.page(id).trace[id & Page.MASK] & 0xffffff) - 1; }
		int top(int id) { return this.page(id).top[id & Page.MASK]; }
		int runs(int id) { return this.page(id).runs[id & Page.MASK]; }
		double cost(int id) { return this.page(id).cost[id & Page.MASK]; }
		int incoming(int id) {
			int previous = this.previous(id);
			return this.top(previous < 0 ? id : previous);
		}

		Step step(int id) {
			Page page = this.page(id);
			int i = id & Page.MASK, runs = page.runs[i];
			return new Step(id, this.previous(id), page.points[i] >>> 16, samples.point(this.sample(id)),
				runs & 3, page.top[i], this.incoming(id), (runs & 4) != 0, (runs & 8) != 0, (runs >>> 4) & 15,
				(runs >>> 8) & 255, (runs >>> 16) & 255, runs >>> 24, page.trace[i] >>> 24, page.cost[i]);
		}

		private int compare(int a, int b) {
			Page left = this.page(a), right = this.page(b);
			int i = a & Page.MASK, j = b & Page.MASK;
			int cmp = this.forward ? Double.compare(left.estimate[i], right.estimate[j]) : 0;
			if (cmp == 0) cmp = Double.compare(left.cost[i], right.cost[j]);
			if (cmp == 0) cmp = Integer.compare(samples.x(this.sample(a)), samples.x(this.sample(b)));
			if (cmp == 0) cmp = Integer.compare(samples.z(this.sample(a)), samples.z(this.sample(b)));
			if (cmp == 0 && this.forward) cmp = Integer.compare(left.runs[i] & 3, right.runs[j] & 3);
			if (cmp == 0) cmp = Integer.compare(left.top[i], right.top[j]);
			// The append id is the original serial, even when an earlier entry became stale.
			return cmp == 0 && this.forward ? Integer.compare(a, b) : cmp;
		}

		int add(int sample, int top, int runs, int source, int previous, int count, double cost, double estimate) {
			int id = this.entries;
			if (id >= (this.forward ? MAX_FORWARD : MAX_REVERSE)) throw new IllegalStateException("Spillway search budget exceeded");
			if (id == this.allocated * Page.SIZE) {
				long directory = this.pages == null ? arrayBytes(8L * PAGES) : 0;
				capacity.accept(TarnSpillway.this.bytes() + directory + Page.BYTES);
				if (this.pages == null) this.pages = new Page[PAGES];
				this.pages[this.allocated++] = new Page();
			}
			Page page = this.page(id);
			int i = id & Page.MASK;
			page.points[i] = sample | source << 16;
			page.top[i] = top;
			page.trace[i] = (previous + 1) | count << 24;
			page.runs[i] = runs;
			page.cost[i] = cost;
			page.estimate[i] = estimate;
			this.entries++;
			this.siftUp(this.size++, id);
			return id;
		}

		private void siftUp(int at, int id) {
			while (at > 0) {
				int parent = (at - 1) >>> 1, above = this.heap(parent);
				if (this.compare(id, above) >= 0) break;
				this.heap(at, above);
				at = parent;
			}
			this.heap(at, id);
		}

		int remove() {
			int root = this.heap(0), last = this.heap(--this.size);
			// The last row usually belongs near a leaf. Compare siblings on the way down
			// and compare the displaced row only on the short climb back up.
			int at = 0;
			while (at < this.size / 2) {
				int child = 2 * at + 1;
				if (child + 1 < this.size && this.compare(this.heap(child), this.heap(child + 1)) > 0) child++;
				this.heap(at, this.heap(child));
				at = child;
			}
			if (this.size > 0) this.siftUp(at, last);
			return root;
		}
	}

	/** The key retains the old coarse flat and straight bands, while each entry keeps its exact runs. */
	private final class Best {
		private int[] table;
		private int size;

		long bytes() { return 48 + (this.table == null ? 0 : arrayBytes(4L * this.table.length)); }

		private static int bands(int runs) {
			int flat = (runs >>> 16) & 255;
			int flatBand = Math.min(flat, 7) + Math.max(0, flat - 7) / 5;
			return (runs & 0xffff) | flatBand << 16 | Math.min(runs >>> 24, 7) << 24;
		}

		private int slot(int sample, int top, int incoming, int runs) {
			int key = bands(runs);
			int mask = this.table.length - 1;
			int slot = mix(31 * (31 * (31 * sample + top) + incoming) + key) & mask;
			while (this.table[slot] != 0) {
				int id = this.table[slot] - 1;
				if (open.sample(id) == sample && open.top(id) == top && open.incoming(id) == incoming && bands(open.runs(id)) == key) break;
				slot = (slot + 1) & mask;
			}
			return slot;
		}

		private int slot(int id) {
			return this.slot(open.sample(id), open.top(id), open.incoming(id), open.runs(id));
		}

		boolean current(int id) {
			return this.table[this.slot(id)] == id + 1;
		}

		void offer(int sample, int top, int incoming, int runs, int source, int previous, int count, double cost, double estimate) {
			if (this.table == null) this.grow();
			int slot = this.slot(sample, top, incoming, runs);
			int old = this.table[slot] - 1;
			if (old >= 0 && open.cost(old) <= cost) return;
			if (old < 0) {
				if (this.size * 2 == this.table.length) {
					this.grow();
					slot = this.slot(sample, top, incoming, runs);
				}
				this.size++;
			}
			this.table[slot] = open.add(sample, top, runs, source, previous, count, cost, estimate) + 1;
		}

		private void grow() {
			int slots = this.table == null ? 64 : this.table.length * 2;
			capacity.accept(TarnSpillway.this.bytes() + arrayBytes(4L * slots));
			int[] old = this.table;
			this.table = new int[slots];
			if (old != null) {
				for (int value : old) if (value != 0) this.table[this.slot(value - 1)] = value;
				capacity.accept(TarnSpillway.this.bytes());
			}
		}
	}
}
