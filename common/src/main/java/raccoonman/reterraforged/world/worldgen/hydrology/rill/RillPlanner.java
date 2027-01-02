package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import static java.lang.Math.addExact;
import static java.lang.Math.multiplyExact;

import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.RandomAccess;
import java.util.concurrent.CancellationException;
import java.util.function.IntUnaryOperator;
import java.util.function.LongConsumer;
import java.util.function.ObjIntConsumer;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.ints.IntArrays;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.OverflowReport.Outcome;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelStarts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LeveeGaps;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionState;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NodeFlags;

/** Fits small tributaries and lake outlets to the finished terrain without changing the solve. */
public final class RillPlanner {
	private static final int MIN_SOURCE_LENGTH = 12;
	/** With natural courses a spring lies at least this many widths of its river's head above it. A shorter thread looks like a flaw. */
	private static final int MIN_SOURCE_WIDTHS = 4;
	private static final int MAX_SOURCE_LENGTH = 112;
	private static final int MIN_SOURCE_RELIEF = 4;
	private static final int MAX_LAKE_LENGTH = 256;
	private static final int MIN_LAKE_FREEBOARD = 16;
	private static final int SPILL_REACH = 2;
	private static final int LAKE_LINK_SPILL_REACH = 4;
	private static final int LAKE_RETRY_SPILL_REACH = 7;
	private static final int MAX_CUT = 3;
	private static final int MAX_RIM_CUT = 4;
	private static final int MAX_DROP = 4;
	private static final int MAX_STRAIGHT = 14;
	private static final int CORNER_RUN = 5;
	private static final int MAX_ROUTE_SURVEYS = 5_000;
	private static final int MAX_NARROW_STATES = 6_000;
	private static final int MAX_ROUTE_STATES = 16_000;
	// Keep the per-route working set fixed while allowing more heads to reach their own search budget.
	private static final int MAX_DOMAIN_SURVEYS = RillPlan.MAXIMUM_PLANNED_COLUMNS;
	private static final int MAX_DOMAIN_STATES = 4_800_000;
	private static final int SPRING_LOOKAHEAD = 40;
	private static final int[] DX = { 1, 0, -1, 0 };
	private static final int[] DZ = { 0, 1, 0, -1 };
	private static final Site UNAVAILABLE = new Site(Integer.MIN_VALUE, Site.NO_WATER, -1, -1, false);

	private RillPlanner() {
	}

	/** Reads a column from the baseline block terrain and water plan. The snapshot must be stable throughout planning. */
	@FunctionalInterface
	public interface Survey {
		Site at(int x, int z);

		/** A negative answer rules out a wet river contact. The column may still be a path or a bank. */
		default boolean mayHaveRiver(int x, int z) { return true; }

		/** The same exclusions and water contacts, with the filtered terrain as the dry base. */
		default Survey onGround(HydrologyInput.WornGround.Lane ground) {
			return (x, z) -> {
				Site site = this.at(x, z);
				if (!site.eligible || site.wet()) return site;
				return new Site((int) Math.floor(ground.height(x, z)), Site.NO_WATER, site.lake, site.stream, true);
			};
		}
	}

	/** Solid top and baseline water top in blocks. Negative lake and stream indexes denote absence. */
	public record Site(int groundY, int waterY, int lake, int stream, boolean eligible) {
		public static final int NO_WATER = Integer.MIN_VALUE;

		boolean wet() {
			return this.waterY != NO_WATER && this.waterY > this.groundY;
		}
	}

	public record Result(RillPlan plan, Metrics metrics, Witnesses witnesses, List<LakeConnection> lakeConnections) {
		public Result(RillPlan plan, Metrics metrics, Witnesses witnesses) {
			this(plan, metrics, witnesses, List.of());
		}
	}

	/** The exact wet endpoints and cardinal surface distance of a lake spill, including its two end contacts. */
	public record LakeConnection(Witness witness, double routedBlocks, int horizontalEdges, boolean alreadyWet, Geometry geometry) {
		public LakeConnection(Witness witness, double routedBlocks, int horizontalEdges, boolean alreadyWet) {
			this(witness, routedBlocks, horizontalEdges, alreadyWet, null);
		}
	}

	public record WetContact(int x, int z, int bedY, int waterY, int lake, int stream) {}

	/** Unchanged surveyed water and an adjacent same-body source at each end of the authored channel. */
	public record Geometry(WetContact donorPool, WetContact donorSupport, WetContact receiverPool, WetContact receiverSupport,
		int lipX, int lipZ, double lipOffset, List<RillPlan.Column> channel, List<RillPlan.Column> poolSides,
		int longestFlat, int longestDeepCut, boolean wetNotch) {}

	/** First accepted route of each kind. Null means no route of that kind was fitted. */
	public record Witnesses(Witness source, Witness outlet, Witness chain) {
	}

	public record Witness(int startX, int startZ, int startWaterY, int endX, int endZ, int endBedY, int endWaterY,
		int fromLake, int toLake, int toStream, int maximumDrop) {
	}

	/** Active area is geographic owned area in square blocks. A deferred river probe still counts as one survey. */
	public record Metrics(int eligibleSources, int fittedSources, int requiredOutlets, int fittedOutlets,
		int candidateChains, int fittedChains, int visibleOutlets, int visibleChains, double activeSampleArea,
		int surveyedColumns, int searchStates, int cutBlocks, int maximumCut, boolean budgetExhausted) {
	}

	public static Result plan(HydrologyInput input, HydrologySolver.Detailed solved, Survey survey) {
		return plan(input, solved, survey, bytes -> {});
	}

	public static Result plan(HydrologyInput input, HydrologySolver.Detailed solved, Survey survey, LongConsumer grant) {
		return plan(input, solved.state, solved.solve == null ? null : solved.solve.routing, solved.network, survey, grant);
	}

	/** Uses the final terrain, routing and network from the solve that produced the surveyed surface. */
	public static Result plan(HydrologyInput input, ErosionState state, FlowRouting routing, ChannelNetwork network, Survey survey) {
		return plan(input, state, routing, network, survey, bytes -> {});
	}

	/** Grants report absolute planner capacity, including the current search and both sides of resizes. */
	public static Result plan(HydrologyInput input, ErosionState state, FlowRouting routing, ChannelNetwork network,
		Survey survey, LongConsumer grant) {
		return plan(input, state, routing, network, survey, grant, true, null);
	}

	/** Preparation consumes only the plan, metrics and first witnesses. No detailed pages are retained. */
	public static Result planForPreparation(HydrologyInput input, ErosionState state, FlowRouting routing, ChannelNetwork network,
		Survey survey, LongConsumer grant) {
		return planForPreparation(input, state, routing, network, survey, grant, null);
	}

	/** The same plan with routes fitted ahead on the caller's lanes. Null lanes keep every route on the calling thread. */
	public static Result planForPreparation(HydrologyInput input, ErosionState state, FlowRouting routing, ChannelNetwork network,
		Survey survey, LongConsumer grant, @Nullable RillLanes lanes) {
		return plan(input, state, routing, network, survey, grant, false, lanes);
	}

	private static Result plan(HydrologyInput input, ErosionState state, FlowRouting routing, ChannelNetwork network,
		Survey survey, LongConsumer grant, boolean detailed, @Nullable RillLanes lanes) {
		int nodes = routing != null && network != null ? state.flags.length : 0;
		long coarse = coarseBytes(nodes, input.spacing);
		long details = detailed ? connectionBytes(0, 0, 0) : 0;
		try {
			grant.accept(Math.addExact(coarse, details));
			return new Planner(input, state, routing, network, survey, grant, nodes, coarse, details, lanes).plan();
		} catch (RuntimeException | Error failure) {
			try {
				grant.accept(0);
			} catch (RuntimeException | Error release) {
				if (failure != release) failure.addSuppressed(release);
			}
			throw failure;
		}
	}

	// Planner and callbacks, the current route, endpoints, contacts, witnesses and returned record shells.
	// Their number is fixed. Head order, retries and tarn order never retain a route per lake.
	private static final long FIXED_BYTES = 256L + 8 * 48L + 3 * 64L + 8 * 64L + 4 * 80L + 3 * 96L;

	/**
	 * Planner-owned peak, including result construction. Use detailed=true for plan(), false only for
	 * planForPreparation(). Borrowed solve data, survey/reader workspace and the Q4 index are separate.
	 * Each recorded lake needs a distinct donor node even when historical lake IDs have holes.
	 */
	public static long aprioriPlanningBytes(int nodes, double spacing, boolean detailed) {
		return actualPlanningBytes(nodes, spacing, nodes, nodes, detailed);
	}

	/**
	 * At composition use the final network.streams.size() and state.lakeCount, or keep the prior bound
	 * until both are known. No survey, queue or accepted-column counts are available at this point.
	 */
	public static long actualPlanningBytes(int nodes, double spacing, int streams, int lakeCount, boolean detailed) {
		if (nodes < 0 || nodes > Integer.MAX_VALUE - 8 || !Double.isFinite(spacing) || spacing <= 0
			|| streams < 0 || streams > nodes || lakeCount < 0 || lakeCount > Integer.MAX_VALUE - 8) {
			throw new IllegalArgumentException("Invalid rill lattice or network counts");
		}
		long base = coarseBytes(nodes, spacing);
		int lakes = Math.min(nodes, lakeCount);
		if (detailed) {
			int records = Math.min(lakes, MAX_DOMAIN_SURVEYS);
			int columns = Math.toIntExact(Math.min(MAX_DOMAIN_SURVEYS, multiplyExact((long) records, TarnSpillway.MAX_PATH_COLUMNS)));
			base = addExact(base, connectionBytes(records, records, columns));
		}
		if (lakes == 0 && streams == 0) return base;
		// Each route returns before the next starts. Tarns borrow the head order and the second bitmap.
		long search = ordinarySearchBytes(lakes != 0);
		if (lakes != 0) search = Math.max(search, TarnSpillway.searchBytes(spacing));
		return addExact(base, addExact(search, RillPlan.aprioriBuilderBytes()));
	}

	// JDK 21 ArrayList and ArrayDeque. A growth copies at most a full old buffer, including
	// the small deque's 2 * capacity + 2 growth and the spare slot. Charge both capacities.
	static long routeBufferBytes(long entries) {
		long capacity = Math.max(36L, multiplyExact(3L, entries));
		return addExact(64L, multiplyExact(2L, arrayBytes(multiplyExact(8L, capacity))));
	}

	// Default JDK 21 HashMap (also the LinkedHashSet backing map). Early collisions can grow
	// to 64 slots. Include the old directory and both node forms during treeification or a split.
	static long routeMapBytes(long entries) {
		long slots = Math.max(64L, multiplyExact(4L, entries));
		long directories = multiplyExact(2L, arrayBytes(multiplyExact(8L, slots)));
		return addExact(128L, addExact(directories, multiplyExact(2 * 128L, entries)));
	}

	static long ordinarySearchBytes(boolean lake) {
		// A marked wet sample is popped once per survey, with one face per direction.
		return searchBytes(lake, multiplyExact(4L, MAX_ROUTE_SURVEYS), MAX_ROUTE_SURVEYS, Frontier.peakBytes());
	}

	private static long searchBytes(boolean lake, long faces, long steps, long frontier) {
		int capacity = 64;
		while (capacity < MAX_ROUTE_SURVEYS) capacity = multiplyExact(capacity, 2);
		long samples = addExact(Samples.bytes(capacity, lake), Samples.bytes(capacity / 2, lake));
		// Site, Cell, Projection and an optional RimLip per sampled location.
		samples = addExact(samples, multiplyExact((long) MAX_ROUTE_SURVEYS, 64L + 64 + 64 + (lake ? 48 : 0)));
		long spill = 0;
		if (lake) {
			// The original and wider face lists can overlap.
			long list = addExact(routeBufferBytes(faces), multiplyExact(64L, faces));
			spill = addExact(routeBufferBytes(MAX_ROUTE_SURVEYS), multiplyExact(2L, list));
		}
		// touchesEarlier forbids repeated centers. Widened sides are distinct surveyed non-centers.
		// Allow a Step, StateKey, boxed position and Column per site, plus the two maps and path.
		long path = addExact(routeBufferBytes(steps), multiplyExact(2L, routeMapBytes(steps)));
		path = addExact(path, multiplyExact(steps, 80L + 80 + 48 + 64));
		// Fit, Samples, Frontier, callbacks, current and best step views, iterators and local probes.
		long local = addExact(3 * 128L + 4 * 80L + 16 * 64L, arrayBytes(2L * Integer.BYTES));
		return addExact(addExact(samples, frontier), addExact(local, addExact(spill, path)));
	}

	static long coarseBytes(int nodes, double spacing) {
		if (nodes == 0) return FIXED_BYTES;
		long pair = addExact(arrayBytes(multiplyExact(4L, nodes)), arrayBytes(multiplyExact(8L, words(nodes))));
		long arrays = addExact(multiplyExact(2L, pair), arrayBytes(8L * Integer.BYTES));
		if (Boolean.getBoolean("rtf.fluvial.memoryMetrics")) arrays = addExact(arrays, OverflowReport.bytes());
		return addExact(addExact(FIXED_BYTES, arrays), Guide.bytes(nodes, spacing));
	}

	private static int words(int nodes) {
		return Math.toIntExact(Math.ceilDiv((long) nodes, 64L));
	}

	// Every recorded connection and every authored geometry column needs a successful survey.
	// For detailed results both row counts and column count are therefore bounded by MAX_DOMAIN_SURVEYS.
	static long connectionBytes(int records, int geometries, int columns) {
		long rows = addExact(ConnectionRows.bytes(records, Connections.RECORD), ConnectionRows.bytes(geometries, Connections.GEOMETRY));
		return addExact(addExact(64L, rows), ConnectionRows.bytes(columns, Connections.COLUMN));
	}

	/** Fixed directories grow by whole branches and pages. No entry retains a search, guide or planner. */
	private static final class ConnectionRows {
		private static final int PAGE_SHIFT = 7;
		private static final int PAGE = 1 << PAGE_SHIFT;
		private static final int BRANCH_SHIFT = 8;
		private static final int BRANCH = 1 << BRANCH_SHIFT;
		private static final int ROOTS = Math.ceilDiv(MAX_DOMAIN_SURVEYS, PAGE * BRANCH);
		private final int[][][] rows = new int[ROOTS][][];
		private final int width;
		private int count;

		ConnectionRows(int width) {
			this.width = width;
		}

		static long bytes(int rows, int width) {
			long pages = Math.ceilDiv((long) rows, PAGE);
			long root = addExact(48L, arrayBytes(8L * ROOTS));
			long branches = multiplyExact(Math.ceilDiv(pages, BRANCH), arrayBytes(8L * BRANCH));
			return addExact(addExact(root, branches), multiplyExact(pages, arrayBytes(multiplyExact(4L * PAGE, width))));
		}

		int append(LongConsumer grow) {
			int row = this.count;
			if (row >= MAX_DOMAIN_SURVEYS) throw new IllegalStateException("More lake detail rows than surveys");
			if ((row & (PAGE - 1)) == 0) {
				int page = row >>> PAGE_SHIFT;
				int root = page >>> BRANCH_SHIFT;
				if (this.rows[root] == null) {
					grow.accept(arrayBytes(8L * BRANCH));
					this.rows[root] = new int[BRANCH][];
				}
				grow.accept(arrayBytes(4L * PAGE * this.width));
				this.rows[root][page & (BRANCH - 1)] = new int[PAGE * this.width];
			}
			this.count++;
			return row;
		}

		int[] page(int row) {
			int page = row >>> PAGE_SHIFT;
			return this.rows[page >>> BRANCH_SHIFT][page & (BRANCH - 1)];
		}

		int offset(int row) {
			return (row & (PAGE - 1)) * this.width;
		}
	}

	static final class Connections extends AbstractList<LakeConnection> implements RandomAccess {
		private static final int RECORD = 15;
		private static final int GEOMETRY = 32;
		private static final int COLUMN = 3;
		private final ConnectionRows records = new ConnectionRows(RECORD);
		private final ConnectionRows geometries = new ConnectionRows(GEOMETRY);
		private final ConnectionRows columns = new ConnectionRows(COLUMN);

		long bytes() {
			return connectionBytes(this.records.count, this.geometries.count, this.columns.count);
		}

		void append(LakeConnection entry, LongConsumer grow) {
			int index = this.records.append(grow);
			int[] page = this.records.page(index);
			int at = this.records.offset(index);
			Witness w = entry.witness;
			page[at] = w.startX;
			page[at + 1] = w.startZ;
			page[at + 2] = w.startWaterY;
			page[at + 3] = w.endX;
			page[at + 4] = w.endZ;
			page[at + 5] = w.endBedY;
			page[at + 6] = w.endWaterY;
			page[at + 7] = w.fromLake;
			page[at + 8] = w.toLake;
			page[at + 9] = w.toStream;
			page[at + 10] = w.maximumDrop;
			writeDouble(page, at + 11, entry.routedBlocks);
			page[at + 13] = entry.alreadyWet ? ~entry.horizontalEdges : entry.horizontalEdges;
			page[at + 14] = entry.geometry == null ? -1 : this.geometry(entry.geometry, grow);
		}

		private int geometry(Geometry g, LongConsumer grow) {
			int index = this.geometries.append(grow);
			int[] page = this.geometries.page(index);
			int at = this.geometries.offset(index);
			writeContact(page, at, g.donorPool);
			writeContact(page, at + 6, g.donorSupport);
			writeContact(page, at + 12, g.receiverPool);
			writeContact(page, at + 18, g.receiverSupport);
			page[at + 24] = g.lipX;
			page[at + 25] = g.lipZ;
			writeDouble(page, at + 26, g.lipOffset);
			page[at + 28] = g.wetNotch ? ~g.longestFlat : g.longestFlat;
			page[at + 29] = g.longestDeepCut;
			page[at + 30] = this.columns.count;
			this.appendColumns(g.channel, grow);
			this.appendColumns(g.poolSides, grow);
			page[at + 31] = this.columns.count;
			return index;
		}

		private void appendColumns(List<RillPlan.Column> source, LongConsumer grow) {
			for (RillPlan.Column column : source) {
				int index = this.columns.append(grow);
				int[] page = this.columns.page(index);
				int at = this.columns.offset(index);
				page[at] = column.x();
				page[at + 1] = column.z();
				page[at + 2] = RillPlan.pack(column);
			}
		}

		@Override
		public int size() {
			return this.records.count;
		}

		@Override
		public LakeConnection get(int index) {
			java.util.Objects.checkIndex(index, this.size());
			int[] page = this.records.page(index);
			int at = this.records.offset(index);
			Witness witness = new Witness(page[at], page[at + 1], page[at + 2], page[at + 3], page[at + 4],
				page[at + 5], page[at + 6], page[at + 7], page[at + 8], page[at + 9], page[at + 10]);
			int edges = page[at + 13], geometry = page[at + 14];
			boolean wet = edges < 0;
			if (wet) edges = ~edges;
			return new LakeConnection(witness, readDouble(page, at + 11), edges, wet,
				geometry < 0 ? null : this.geometry(geometry, edges - 1));
		}

		private Geometry geometry(int index, int centers) {
			int[] page = this.geometries.page(index);
			int at = this.geometries.offset(index);
			int flat = page[at + 28], start = page[at + 30], split = start + centers;
			return new Geometry(readContact(page, at), readContact(page, at + 6), readContact(page, at + 12),
				readContact(page, at + 18), page[at + 24], page[at + 25], readDouble(page, at + 26),
				new GeometryColumns(this.columns, start, split), new GeometryColumns(this.columns, split, page[at + 31]),
				flat < 0 ? ~flat : flat, page[at + 29], flat < 0);
		}

		private static void writeDouble(int[] page, int offset, double value) {
			long bits = Double.doubleToRawLongBits(value);
			page[offset] = (int) (bits >>> 32);
			page[offset + 1] = (int) bits;
		}

		private static double readDouble(int[] page, int offset) {
			return Double.longBitsToDouble((long) page[offset] << 32 | Integer.toUnsignedLong(page[offset + 1]));
		}

		private static void writeContact(int[] page, int offset, WetContact c) {
			page[offset] = c.x;
			page[offset + 1] = c.z;
			page[offset + 2] = c.bedY;
			page[offset + 3] = c.waterY;
			page[offset + 4] = c.lake;
			page[offset + 5] = c.stream;
		}

		private static WetContact readContact(int[] p, int i) {
			return new WetContact(p[i], p[i + 1], p[i + 2], p[i + 3], p[i + 4], p[i + 5]);
		}
	}

	private static final class GeometryColumns extends AbstractList<RillPlan.Column> implements RandomAccess {
		private final ConnectionRows columns;
		private final int from, to;

		GeometryColumns(ConnectionRows columns, int from, int to) {
			this.columns = columns;
			this.from = from;
			this.to = to;
		}

		@Override
		public int size() {
			return this.to - this.from;
		}

		@Override
		public RillPlan.Column get(int index) {
			int row = this.from + java.util.Objects.checkIndex(index, this.size());
			int[] page = this.columns.page(row);
			int at = this.columns.offset(row);
			return RillPlan.unpack(key(page[at], page[at + 1]), page[at + 2]);
		}
	}

	private static final class Planner {
		private static final int COMPLETE = -1;
		private static final int LAST_RETRY = -2;
		private static final int UNROUTED = -3;
		private static final long SOURCE_SEARCH = ordinarySearchBytes(false);
		private static final long LAKE_SEARCH = ordinarySearchBytes(true);
		final HydrologyInput input;
		final ErosionState state;
		final FlowRouting routing;
		final ChannelNetwork network;
		Survey survey;
		final LongConsumer grant;
		final long coarseBytes;
		final RillPlan.Builder columns;
		final int[] streamOf, work;
		int[] donors;
		final long[] counted, tarn;
		Guide guide;
		final ConnectionLog lakeConnections;
		final RillLanes lanes;
		/** Null on the coordinator. An attempt on a lane keeps its columns here and its counters and witnesses in its own fields. */
		final RillLanes.Attempt attempt;
		private Lane lane;
		private Planner[] ahead;
		private int windowStart;
		/** Of the last lake route: COMPLETE, LAST_RETRY while it still lacks an outlet, or UNROUTED. */
		private int outcome;
		final boolean overflow;
		final OverflowReport overflowReport;
		final boolean levelBanks;
		private Outcome spillResult;
		long columnBytes, detailBytes, searchBytes;
		double donorArea;
		int eligibleSources, fittedSources, requiredOutlets, fittedOutlets, candidateChains, fittedChains;
		int visibleOutlets, visibleChains, surveyedColumns, searchStates, cutBlocks, maximumCut;
		boolean budgetExhausted;
		Witness sourceWitness, outletWitness, chainWitness;

		Planner(HydrologyInput input, ErosionState state, FlowRouting routing, ChannelNetwork network, Survey survey,
			LongConsumer grant, int nodes, long coarse, long details, RillLanes lanes) {
			this.input = input;
			this.state = state;
			this.routing = routing;
			this.network = network;
			this.survey = survey;
			this.grant = grant;
			this.coarseBytes = coarse;
			this.detailBytes = details;
			this.streamOf = nodes == 0 ? null : new int[nodes];
			this.work = nodes == 0 ? null : new int[nodes];
			this.donors = nodes == 0 ? null : new int[8];
			this.counted = nodes == 0 ? null : new long[words(nodes)];
			this.tarn = nodes == 0 ? null : new long[words(nodes)];
			this.guide = nodes == 0 ? null : new Guide(nodes, input.spacing);
			this.lakeConnections = new ConnectionLog(details != 0 ? new Connections() : null);
			this.columns = new RillPlan.Builder(bytes -> {
				this.columnBytes = bytes;
				this.resize();
			});
			this.lanes = lanes;
			this.attempt = null;
			this.overflow = OverflowCourse.enabled();
			this.levelBanks = RiverPieces.CREEKS.on();
			this.overflowReport = nodes > 0 && Boolean.getBoolean("rtf.fluvial.memoryMetrics") ? new OverflowReport() : null;
		}

		/** One route on a worker lane. It reads the owner's tables and planned columns, which stand still meanwhile. */
		private Planner(Planner owner, Lane lane) {
			this.input = owner.input;
			this.state = owner.state;
			this.routing = owner.routing;
			this.network = owner.network;
			this.survey = lane.survey;
			this.grant = null;
			this.coarseBytes = 0;
			this.streamOf = owner.streamOf;
			this.work = owner.work;
			this.donors = lane.donors;
			this.counted = owner.counted;
			this.tarn = owner.tarn;
			this.guide = lane.guide;
			this.lakeConnections = new ConnectionLog(null);
			this.columns = owner.columns;
			this.lanes = null;
			this.attempt = new RillLanes.Attempt();
			this.lane = lane;
			this.overflow = owner.overflow;
			this.levelBanks = owner.levelBanks;
			this.overflowReport = null;
		}

		/** Fits a window of routes ahead. Without lanes, or without room for two, the caller's loop fits each route itself. */
		private void ahead(int count, IntUnaryOperator routes, ObjIntConsumer<Planner> fit) {
			if (this.ahead != null) {
				this.ahead = null;
				this.resize();
			}
			if (this.lanes == null || this.spent()) return;
			long laneBytes = Lane.bytes(this.state.flags.length, this.input.spacing);
			int used = this.lanes.fitting(Math.addExact(this.coarseBytes, Math.addExact(this.detailBytes, this.columnBytes)), laneBytes, count);
			if (used == 0) return;
			this.searchGrant(Math.addExact(used * laneBytes, RillLanes.WINDOW_BYTES));
			var fitted = new Planner[count];
			this.lanes.run(this.input.control, used, count, () -> {
				var lane = new Lane(this);
				return route -> fitted[route] = new Planner(this, lane).attempt(fit, routes.applyAsInt(route));
			});
			this.windowStart = this.columns.size();
			this.ahead = fitted;
			this.searchBytes = 0;
			this.resize();
		}

		private Planner attempt(ObjIntConsumer<Planner> fit, int route) {
			try {
				fit.accept(this, route);
			} catch (CancellationException stopped) {
				throw stopped;
			} catch (RuntimeException | Error failure) {
				// The coordinator fits a refused route again and meets a real failure at its place in the order.
				this.attempt.refused = true;
				if (failure instanceof OutOfMemoryError exhausted) this.lane.lanes.ranOut(exhausted);
			}
			this.lane = null;
			this.survey = null;
			this.guide = null;
			this.donors = null;
			return this;
		}

		/** Takes the attempt over as if this thread had fitted the route now. False when it has to do that itself. */
		private boolean taken(int route) {
			if (this.ahead == null) return false;
			Planner other = this.ahead[route];
			var found = other.attempt;
			if (found.refused || this.surveyedColumns + other.surveyedColumns >= MAX_DOMAIN_SURVEYS
				|| this.searchStates + other.searchStates >= MAX_DOMAIN_STATES
				|| this.columns.plannedSince(this.windowStart, found.minX, found.maxX, found.minZ, found.maxZ)) return false;
			for (int i = 0; i < found.count; i++) this.columns.put(found.key(i), found.column(i));
			this.eligibleSources += other.eligibleSources;
			this.fittedSources += other.fittedSources;
			this.requiredOutlets += other.requiredOutlets;
			this.fittedOutlets += other.fittedOutlets;
			this.candidateChains += other.candidateChains;
			this.fittedChains += other.fittedChains;
			this.visibleOutlets += other.visibleOutlets;
			this.visibleChains += other.visibleChains;
			this.surveyedColumns += other.surveyedColumns;
			this.searchStates += other.searchStates;
			this.cutBlocks += other.cutBlocks;
			this.maximumCut = Math.max(this.maximumCut, other.maximumCut);
			this.budgetExhausted |= other.budgetExhausted;
			if (this.sourceWitness == null) this.sourceWitness = other.sourceWitness;
			if (this.outletWitness == null) this.outletWitness = other.outletWitness;
			if (this.chainWitness == null) this.chainWitness = other.chainWitness;
			this.outcome = other.outcome;
			this.spillResult = other.spillResult;
			this.lanes.took();
			return true;
		}

		private int window() {
			return this.lanes == null ? 1 : RillLanes.WINDOW;
		}

		private boolean spent() {
			return this.surveyedColumns >= MAX_DOMAIN_SURVEYS || this.searchStates >= MAX_DOMAIN_STATES;
		}

		/** Ordinary controls are polled by the coordinator only. It interrupts the lanes when it stops. */
		private void poll() {
			if (this.attempt == null) this.input.control.check();
			else if (Thread.currentThread().isInterrupted()) throw new CancellationException("Rill planning was interrupted");
		}

		private boolean occupied(long key) {
			if (this.attempt != null) this.attempt.probe((int) (key >> 32), (int) key);
			return this.columns.containsKey(key);
		}

		private void put(long key, RillPlan.Column column) {
			if (this.attempt == null) this.columns.put(key, column);
			else this.attempt.put(key, column);
		}

		private void share(long amount, long share) {
			if (this.attempt != null) RillLanes.require(amount, share);
		}

		private Frontier frontier(java.util.function.IntFunction<Cell> cells, boolean ramped) {
			if (this.attempt == null) return new Frontier(cells, ramped);
			return this.lane.frontier = new Frontier(cells, ramped, this.lane.frontier);
		}

		// A search never outlives its route. Reserve its object graph, collections and growing
		// tables together, once per kind, before the first fit or survey can allocate them.
		private Fit fit(Route route, boolean retry) {
			if (this.attempt == null) this.searchGrant(route.source() ? SOURCE_SEARCH : LAKE_SEARCH);
			return new Fit(this, route, retry);
		}

		private void searchGrant(long bytes) {
			if (this.searchBytes == bytes) return;
			this.searchBytes = bytes;
			this.resize();
		}

		/** The pass is over. Its search and the attempts of its last window are gone. */
		private void endSearch() {
			boolean kept = this.ahead != null;
			this.ahead = null;
			if (!kept && this.searchBytes == 0) return;
			this.searchBytes = 0;
			this.resize();
		}

		private void resize() {
			long bytes = Math.addExact(Math.addExact(this.coarseBytes, this.detailBytes),
				Math.addExact(this.columnBytes, this.searchBytes));
			if (this.ahead != null) {
				// Attempts are only kept in room the caller holds anyway.
				long kept = Math.addExact(bytes, RillLanes.WINDOW_BYTES);
				if (this.lanes.holds(kept)) bytes = kept;
				else this.ahead = null;
			}
			this.grant.accept(bytes);
		}

		private final class ConnectionLog {
			final Connections entries;

			ConnectionLog(Connections entries) {
				this.entries = entries;
			}

			void add(LakeConnection entry) {
				if (this.entries != null) this.entries.append(entry, this::grow);
			}

			private void grow(long extra) {
				Planner.this.detailBytes = Math.addExact(Planner.this.detailBytes, extra);
				Planner.this.resize();
			}

			List<LakeConnection> result() {
				return this.entries == null ? List.of() : Collections.unmodifiableList(this.entries);
			}
		}

		Result plan() {
			int active = 0, land = 0, mountains = 0, ordinary = 0;
			boolean creeks = RiverPieces.CREEKS.on(), metrics = Boolean.getBoolean("rtf.fluvial.memoryMetrics");
			var branches = new CreekBranches.Counts();
			if (this.state != null) {
				for (int node = 0; node < this.state.flags.length; node++) {
					if ((node & 0xffff) == 0) this.input.control.check();
					if (this.active(node)) active++;
					if ((creeks || metrics) && this.input.owned[node] != 0 && this.input.nodeKind[node] == HydrologyInput.LAND) {
						land++;
						if (this.input.erodibility[node] == Drivers.MOUNTAIN) mountains++;
					}
				}
			}
			if (this.routing != null && this.network != null) {
				int missing = this.lakes();
				// A required spill has first claim on both the shore and the shared survey budget.
				if (this.overflow) this.completeLakes(missing);
				int before = this.columns.size();
				int heads = this.sources();
				ordinary = this.columns.size() - before;
				if (this.overflow) this.endSearch();
				else this.completeLakes(missing);
				int branchStart = this.columns.size();
				// A lake-only network or land too small for even one branch needs no branch search.
				if (creeks && heads > 0 && CreekBranches.limit(land, this.input.spacing) >= CreekBranches.MIN) {
					this.searchGrant(SOURCE_SEARCH);
					branches = new CreekBranches(this.input, this.state, this.routing, this.network, this.survey, this.columns,
						MAX_ROUTE_SURVEYS).run(land, ordinary, this.work, this.counted, this.lanes,
							() -> this.coarseBytes + this.detailBytes + this.columnBytes + this.searchBytes);
					this.surveyedColumns += branches.surveyed;
					this.cutBlocks += branches.cut;
					this.maximumCut = Math.max(this.maximumCut, branches.deepest);
					this.budgetExhausted |= branches.refused.containsKey(CreekBranches.Refusal.BUDGET)
						|| branches.refused.containsKey(CreekBranches.Refusal.SURVEY);
					this.endSearch();
				}
				// The complete widths and all confluences are known. The two lake passes
				// (before sources and, on older courses, before branches) own their levels.
				var ground = this.input.wornGround;
				if (creeks && ground != null && (ordinary != 0 || this.columns.size() > branchStart)) {
					long scratch = BrookGrade.bytes(this.columns.size());
					long fixed = this.coarseBytes + this.detailBytes + this.columnBytes + scratch;
					long lane = addExact(ground.laneBytes(), RillLanes.POINT_BYTES);
					int workers = BrookGrade.workers(this.lanes, fixed, lane);
					this.searchGrant(addExact(scratch, multiplyExact(workers, lane)));
					BrookGrade.fit(this.columns, before, before + ordinary, branchStart, this.survey, this.input.control,
						this.input.blockBase, ground, this.lanes, workers);
					this.endSearch();
				}
			}
			var result = new Result(this.columns.finish(), new Metrics(this.eligibleSources, this.fittedSources,
				this.requiredOutlets, this.fittedOutlets, this.candidateChains, this.fittedChains, this.visibleOutlets,
				this.visibleChains, active * this.input.spacing * this.input.spacing, this.surveyedColumns,
				this.searchStates, this.cutBlocks, this.maximumCut, this.budgetExhausted),
				new Witnesses(this.sourceWitness, this.outletWitness, this.chainWitness), this.lakeConnections.result());
			if (this.overflowReport != null) this.overflowReport.report(result.metrics());
			if (metrics && this.network != null) LeveeGaps.report(this.input, this.network, result.plan());
			if (metrics && this.network != null) branches.report(this.input, this.network, result.metrics(), land, mountains,
				ordinary, result.plan().columns().size());
			return result;
		}

		private boolean active(int node) {
			return node >= 0 && this.input.owned[node] != 0 && (this.state.flags[node] & (NodeFlags.BASE | NodeFlags.WALL)) == 0;
		}

		private int sources() {
			int heads = 0;
			for (int stream = 0; stream < this.network.streams.size(); stream++) {
				ChannelNetwork.Stream channel = this.network.streams.get(stream);
				if (channel.nodes.length > 0 && channel.x.length > 0 && this.network.reaches.get(channel.reaches[0]).fromLake < 0) {
					this.work[heads++] = stream;
				}
			}
			IntArrays.quickSort(this.work, 0, heads, (a, b) -> {
				int order = Integer.compare(this.network.streams.get(a).nodes[0], this.network.streams.get(b).nodes[0]);
				return order != 0 ? order : Integer.compare(a, b);
			});
			for (int from = 0, count; from < heads; from += count) {
				int first = from;
				count = Math.min(this.window(), heads - first);
				this.ahead(count, i -> this.work[first + i], Planner::fitSource);
				for (int i = 0; i < count; i++) {
					this.input.control.check();
					int stream = this.work[first + i];
					this.work[first + i] = 0; // Leave zeroed lake counters for the dense tarn pass.
					int before = this.fittedSources;
					if (!this.taken(i)) this.fitSource(stream);
					if (this.fittedSources > before) {
						int node = this.network.streams.get(stream).nodes[0];
						this.counted[node >>> 6] |= 1L << node;
					}
				}
			}
			return heads;
		}

		private void fitSource(int stream) {
			ChannelNetwork.Stream channel = this.network.streams.get(stream);
			int head = channel.nodes[0];
			this.donorArea = ChannelStarts.donorArea(this.network, channel);
			if (!this.active(head)) return;
			Waypoint headPoint = new Waypoint(channel.x[0], channel.z[0], this.routing.area[head]);
			Endpoint end = new Endpoint(-1, stream, headPoint, this.joinRadius());
			int count = this.sourceDonors(head);
			int least = !this.network.params.naturalCourses ? MIN_SOURCE_LENGTH
				: Math.max(MIN_SOURCE_LENGTH, (int) Math.ceil(MIN_SOURCE_WIDTHS * channel.width[0]));
			boolean eligible = false;
			for (int j = 0; j < count; j++) {
				Route route = this.sourceRoute(head, this.donors[j], headPoint, channel.water[0], end, least);
				if (route == null) continue;
				if (!eligible) this.eligibleSources++;
				eligible = true;
				if (this.fit(route, false).run()) {
					this.fittedSources++;
					break;
				}
			}
		}

		private Route sourceRoute(int head, int donor, Waypoint headPoint, double headWater, Endpoint end, int least) {
			this.guide.begin(headPoint, true);
			int node = head;
			double length = 0;
			double firstRelief = 0;
			while (donor >= 0) {
				length += this.distance(node, donor);
				if (length > MAX_SOURCE_LENGTH) break;
				this.guide.add(this.point(donor));
				if (firstRelief == 0 && length >= least && this.state.z[donor] - headWater >= MIN_SOURCE_RELIEF) {
					firstRelief = length;
				}
				if (firstRelief > 0 && length >= firstRelief + 24) break;
				node = donor;
				donor = -1;
				for (int offset : this.state.lattice.offset) {
					int next = node + offset;
					if (this.donates(next, node) && (donor < 0 || this.precedes(next, donor))) donor = next;
				}
			}
			if (firstRelief == 0) return null;
			this.guide.finish(this.network.params.seed ^ head);
			return new Route(this.guide, null, end, firstRelief, least);
		}

		private int sourceDonors(int receiver) {
			int count = 0;
			for (int offset : this.state.lattice.offset) {
				int node = receiver + offset;
				if (!this.donates(node, receiver)) continue;
				int i = count++;
				while (i > 0 && this.precedes(node, this.donors[i - 1])) {
					this.donors[i] = this.donors[i - 1];
					i--;
				}
				this.donors[i] = node;
			}
			return count;
		}

		private boolean donates(int node, int receiver) {
			return this.active(node) && this.routing.receiver[node] == receiver && this.state.lakeId.get(node) < 0
				&& this.network.nodeOrder[node] == 0 && this.routing.area[node] >= this.donorArea;
		}

		private boolean precedes(int a, int b) {
			int order = Double.compare(-this.routing.area[a], -this.routing.area[b]);
			return order < 0 || (order == 0 && a < b);
		}

		private void completeLakes(int missing) {
			this.retryLakes(missing);
			this.endSearch();
			this.tarnSpills();
			this.endSearch();
		}

		private int lakes() {
			// A lake always wins over a stream at the same node. After the last stream write,
			// donor slots are free for the retry chain, completion marks and then distance keys.
			for (int stream = 0; stream < this.network.streams.size(); stream++) {
				for (int node : this.network.streams.get(stream).nodes) this.streamOf[node] = stream + 1;
			}
			int first = -1, previous = -1;
			int[] routes = new int[this.window()];
			for (int lake = 0; lake < this.state.lakeCount;) {
				int count = 0;
				for (; lake < this.state.lakeCount && count < routes.length; lake++) {
					this.input.control.check();
					float level = this.state.lakeLevel[lake];
					int outlet = this.state.lakeOutlet[lake];
					if (!this.active(outlet) || this.state.lakeId.get(outlet) == lake) continue;
					if (this.overflowReport != null) this.overflowReport.indexed++;
					if (!(level >= this.input.seaLevel + MIN_LAKE_FREEBOARD)) {
						if (this.overflowReport != null) this.overflowReport.belowFreeboard++;
						continue;
					}
					int donor = this.lakeDonor(lake, outlet);
					if (donor >= 0) routes[count++] = donor;
					else if (this.overflowReport != null) this.overflowReport.missingNode++;
				}
				this.ahead(count, i -> routes[i], Planner::fitLake);
				for (int i = 0; i < count; i++) {
					int donor = routes[i];
					if (!this.taken(i)) this.fitLake(donor);
					if (this.overflowReport != null) this.overflowReport.first(this.spillResult,
						this.streamOf[this.state.lakeOutlet[this.state.lakeId.get(donor)]] > 0);
					if (this.outcome == UNROUTED) continue;
					this.counted[donor >>> 6] |= 1L << donor;
					if (this.outcome == LAST_RETRY) {
						if (previous < 0) first = donor;
						else this.streamOf[previous] = donor;
						previous = donor;
					}
					this.streamOf[donor] = this.outcome;
				}
			}
			return first;
		}

		private void fitLake(int donor) {
			this.outcome = UNROUTED;
			this.spillResult = Outcome.UNROUTED;
			Route route = this.lakeRoute(donor, false);
			if (route == null) return;
			this.outcome = COMPLETE;
			Fit fit = this.fit(route, false);
			boolean chain = route.end.lake >= 0;
			this.spillResult = chain ? null : Outcome.WET;
			if (fit.visibleOutlet()) {
				if (chain) this.visibleChains++;
				else this.visibleOutlets++;
				return;
			}
			if (chain) this.candidateChains++;
			else this.requiredOutlets++;
			if (!fit.run()) {
				this.outcome = LAST_RETRY;
				if (!chain) this.spillResult = fit.refusal();
				return;
			}
			if (chain) this.fittedChains++;
			else {
				this.fittedOutlets++;
				this.spillResult = Outcome.FITTED;
			}
		}

		private void retryLakes(int donor) {
			int[] routes = new int[this.window()];
			while (donor >= 0) {
				int count = 0;
				for (; donor >= 0 && count < routes.length; donor = this.streamOf[donor]) routes[count++] = donor;
				this.ahead(count, i -> routes[i], Planner::refitLake);
				for (int i = 0; i < count; i++) {
					this.input.control.check();
					if (this.spent()) return;
					if (!this.taken(i)) this.refitLake(routes[i]);
					if (this.overflowReport != null && this.spillResult != null) this.overflowReport.retry[this.spillResult.ordinal()]++;
					if (this.outcome == COMPLETE) this.streamOf[routes[i]] = COMPLETE;
				}
			}
		}

		private void refitLake(int donor) {
			// Replay the same lattice path in original lake order. Neither tracing nor guide construction surveys terrain.
			Route rejected = this.lakeRoute(donor, false);
			Endpoint end = rejected.end;
			var receiving = new Endpoint(end.lake, end.stream, end.anchor, Math.min(16, end.radius + 4), end.network, end.source);
			var route = new Route(rejected.guide, rejected.start, receiving, rejected.distanceToRelief, 0);
			this.outcome = LAST_RETRY;
			Fit fit = this.fit(route, true);
			boolean found = fit.retryLake();
			this.spillResult = end.lake >= 0 ? null : !found ? fit.refusal() : fit.alreadyWet ? Outcome.WET : Outcome.FITTED;
			if (!found) return;
			this.outcome = COMPLETE;
			if (fit.alreadyWet) {
				this.visibleOutlets++;
				this.requiredOutlets--;
			} else if (end.lake >= 0) this.fittedChains++;
			else this.fittedOutlets++;
		}

		private boolean isTarn(int node) {
			int bit = this.state.lakeCount <= this.work.length ? this.state.lakeId.get(node) : node;
			return (this.tarn[bit >>> 6] & (1L << bit)) != 0;
		}

		private void tarnSpills() {
			if (this.state.lakeCount == 0) return;
			TarnTerrain.classify(this.input, this.state, this.work, this.tarn);
			int count = 0;
			for (int lake = 0; lake < this.state.lakeCount; lake++) {
				this.input.control.check();
				int outlet = this.state.lakeOutlet[lake];
				if (!this.active(outlet) || this.state.lakeId.get(outlet) == lake) continue;
				int donor = this.lakeDonor(lake, outlet);
				if (donor < 0 || !this.isTarn(donor) || this.streamOf[donor] == COMPLETE) continue;
				Trace trace = this.trace(donor, true, null);
				if (trace == null) continue;
				// Budget exhaustion can prevent a fit, never erase a routed outlet from the count.
				if (this.overflow && (this.counted[donor >>> 6] & (1L << donor)) == 0) {
					if (this.state.lakeId.get(trace.node) >= 0) this.candidateChains++;
					else this.requiredOutlets++;
					this.counted[donor >>> 6] |= 1L << donor;
				}
				this.work[count++] = donor;
				this.streamOf[donor] = (int) (Double.doubleToRawLongBits(trace.length) >>> 32);
			}
			this.sortTarns(count);
			for (int from = 0, routes; from < count; from += routes) {
				int first = from;
				routes = Math.min(this.window(), count - first);
				// Distance order is shortest first. Start the longer searches first on workers,
				// then take the same window back in the original order for budgets and ownership.
				int last = first + routes - 1;
				this.ahead(routes, i -> this.work[last - i], Planner::fitTarn);
				for (int i = 0; i < routes; i++) {
					this.input.control.check();
					if (this.spent()) {
						if (this.overflowReport != null) this.overflowReport.untried = count - first - i;
						return;
					}
					if (!this.taken(routes - 1 - i)) {
						this.searchGrant(TarnSpillway.searchBytes(this.input.spacing));
						this.fitTarn(this.work[first + i]);
					}
					if (this.overflowReport != null && this.spillResult != null) this.overflowReport.tarn[this.spillResult.ordinal()]++;
				}
			}
		}

		private void fitTarn(int donor) {
			this.fitTarn(this.lakeRoute(donor, true), (this.counted[donor >>> 6] & (1L << donor)) != 0);
		}

		// Positive finite doubles sort by unsigned high then low word. Only equal high words need a second
		// lattice walk. The final tie is the original lake ID, independent of donor index and sort stability.
		private void sortTarns(int count) {
			IntArrays.quickSort(this.work, 0, count, this::compareTarns);
			for (int from = 0, end; from < count; from = end) {
				int high = this.streamOf[this.work[from]];
				end = from + 1;
				while (end < count && this.streamOf[this.work[end]] == high) end++;
				if (end == from + 1) continue;
				boolean sorted = true;
				for (int i = from; i < end; i++) {
					int donor = this.work[i];
					this.streamOf[donor] = (int) Double.doubleToRawLongBits(this.trace(donor, true, null).length);
					if (i > from && this.compareTarns(this.work[i - 1], donor) > 0) sorted = false;
				}
				if (!sorted) IntArrays.quickSort(this.work, from, end, this::compareTarns);
			}
		}

		private int compareTarns(int a, int b) {
			int word = Integer.compareUnsigned(this.streamOf[a], this.streamOf[b]);
			return word != 0 ? word : Integer.compare(this.state.lakeId.get(a), this.state.lakeId.get(b));
		}

		private void fitTarn(Route route, boolean counted) {
			boolean lakeReceiver = route.end.lake >= 0;
			int radius = TarnSpillway.radius(this.input.spacing);
			double drop = lakeReceiver ? this.state.lakeLevel[route.start.lake] - this.state.lakeLevel[route.end.lake] : 0;
			var course = new TarnSpillway.Course(route.start.lake, route.end.lake, route.end.stream, drop,
				block(route.start.donor), block(route.start.outlet), block(route.end.anchor), radius,
				(x, z) -> route.guide.project(x, z).distance <= square(radius), route.start.donorDrainsToOutlet,
				Math.min(radius / 2, (int) Math.floor(this.input.spacing / 2)), route.end.network);
			int statesStart = this.searchStates;
			var fitter = new TarnSpillway(course, this::tarnSite, this::occupied,
				() -> this.searchStates - statesStart < MAX_ROUTE_STATES * 2 && this.tarnState(),
				MAX_DOMAIN_SURVEYS - this.surveyedColumns, bytes -> this.share(bytes, Lane.queueBytes(this.input.spacing)));
			TarnSpillway.Path path = fitter.fit();
			this.spillResult = lakeReceiver ? null : path == null ? fitter.refusal() : path.columns().isEmpty() ? Outcome.WET : Outcome.FITTED;
			if (fitter.domainExhausted()) this.budgetExhausted = true;
			if (path != null && path.columns().isEmpty()) {
				// A nominal level or single-step wet face can be ice capped. Leave both native columns alone.
				this.recordTarn(route, fitter, path, true);
				if (lakeReceiver) {
					this.visibleChains++;
					if (counted) this.candidateChains--;
				} else {
					this.visibleOutlets++;
					if (counted) this.requiredOutlets--;
				}
				return;
			}
			if (!counted) {
				if (lakeReceiver) this.candidateChains++;
				else this.requiredOutlets++;
			}
			if (path == null) return;
			for (RillPlan.Column column : path.columns()) this.put(key(column.x(), column.z()), column);
			this.maximumCut = Math.max(this.maximumCut, path.maximumCut());
			this.cutBlocks += path.cuts();
			Witness witness = this.recordTarn(route, fitter, path, false);
			if (lakeReceiver) {
				this.fittedChains++;
				if (this.chainWitness == null) this.chainWitness = witness;
			} else {
				this.fittedOutlets++;
				if (this.outletWitness == null) this.outletWitness = witness;
			}
		}

		private Witness recordTarn(Route route, TarnSpillway fitter, TarnSpillway.Path path, boolean existingFace) {
			var start = path.source();
			var end = path.receiver();
			Site upper = fitter.at(start), lower = fitter.at(end);
			Witness witness = new Witness(start.x(), start.z(), upper.waterY, end.x(), end.z(), lower.groundY, lower.waterY,
				route.start.lake, route.end.lake, route.end.streamAt(lower), path.maximumDrop());
			Geometry geometry = null;
			if (!existingFace) {
				int centerCount = path.horizontalEdges() - 1;
				geometry = new Geometry(contact(start, upper), contact(path.sourceSupport(), fitter.at(path.sourceSupport())),
					contact(end, lower), contact(path.receiverSupport(), fitter.at(path.receiverSupport())), path.lip().x(), path.lip().z(),
					Math.hypot(path.lip().x() - route.start.outlet.x, path.lip().z() - route.start.outlet.z),
					path.columns().subList(0, centerCount), path.columns().subList(centerCount, path.columns().size()),
					path.longestFlat(), path.deepestRun(), false);
			}
			this.lakeConnections.add(new LakeConnection(witness, route.distanceToRelief, path.horizontalEdges(), existingFace, geometry));
			return witness;
		}

		private static WetContact contact(TarnSpillway.Point point, Site site) {
			return new WetContact(point.x(), point.z(), site.groundY, site.waterY, site.lake, site.stream);
		}

		private static TarnSpillway.Point block(Waypoint point) {
			return new TarnSpillway.Point((int) Math.round(point.x), (int) Math.round(point.z));
		}

		private Site tarnSite(int x, int z) {
			if ((this.surveyedColumns & 255) == 0) this.poll();
			this.surveyedColumns++;
			return this.survey.at(x, z);
		}

		private boolean tarnState() {
			if (this.searchStates >= MAX_DOMAIN_STATES) {
				this.budgetExhausted = true;
				return false;
			}
			if ((this.searchStates & 255) == 0) this.poll();
			this.searchStates++;
			return true;
		}


		private int lakeDonor(int lake, int outlet) {
			int best = -1;
			for (int offset : this.state.lattice.offset) {
				int node = outlet + offset;
				if (!this.active(node) || this.state.lakeId.get(node) != lake) continue;
				boolean drainsHere = this.routing.receiver[node] == outlet;
				boolean bestDrainsHere = best >= 0 && this.routing.receiver[best] == outlet;
				if (best < 0 || (drainsHere && !bestDrainsHere) || (drainsHere == bestDrainsHere
					&& (this.routing.area[node] > this.routing.area[best] || (this.routing.area[node] == this.routing.area[best] && node < best)))) {
					best = node;
				}
			}
			return best;
		}

		private record Trace(int node, double length) {}

		private Route lakeRoute(int donor, boolean tarnRoute) {
			Trace trace = this.trace(donor, tarnRoute, this.guide);
			if (trace == null) return null;
			int lake = this.state.lakeId.get(donor), outlet = this.state.lakeOutlet[lake];
			int lower = this.state.lakeId.get(trace.node);
			Spill start = new Spill(lake, this.point(donor), this.point(outlet),
				!tarnRoute || this.routing.receiver[donor] == outlet);
			int stream = lower >= 0 ? -1 : this.streamOf[trace.node] - 1;
			int source = this.overflow && stream >= 0 ? lake : -1;
			if (stream >= 0) OverflowCourse.aim(this.network, source, stream, start.outlet, this.guide);
			Endpoint end = new Endpoint(lower, stream, this.guide.last, this.joinRadius(), this.network, source);
			this.guide.finish(this.network.params.seed ^ outlet);
			return new Route(this.guide, start, end, trace.length, 0);
		}

		/** Includes the actual donor edge and every D8 edge to the first lake or stream, in that order. */
		private Trace trace(int donor, boolean tarnRoute, Guide path) {
			int lake = this.state.lakeId.get(donor), node = this.state.lakeOutlet[lake];
			if (path != null) path.begin(this.point(donor), false);
			double length = this.distance(donor, node);
			int limit = tarnRoute ? TarnTerrain.MAX_SPILL_LENGTH : MAX_LAKE_LENGTH;
			while (this.active(node) && length <= limit) {
				if (path != null) path.add(this.point(node));
				int lower = this.state.lakeId.get(node);
				if (lower >= 0) {
					double drop = this.state.lakeLevel[lake] - this.state.lakeLevel[lower];
					if (tarnRoute ? !this.isTarn(node) || !TarnTerrain.shortPair(length, drop) : !(drop >= 1.0)) return null;
					return new Trace(node, length);
				}
				if (this.streamOf[node] != 0) return new Trace(node, length);
				int next = this.routing.receiver[node];
				if (next < 0 || next == node) break;
				length += this.distance(node, next);
				node = next;
			}
			return null;
		}

		private int joinRadius() {
			return Math.clamp((int) Math.ceil(this.input.spacing * 0.75) + 2, 4, 12);
		}

		private Waypoint point(int node) {
			return new Waypoint(this.input.originX + (node % this.input.width) * this.input.spacing,
				this.input.originZ + (node / this.input.width) * this.input.spacing, this.routing.area[node]);
		}

		private double distance(int a, int b) {
			return this.input.spacing * Math.hypot(a % this.input.width - b % this.input.width,
				a / this.input.width - b / this.input.width);
		}
	}

	/** Working state of one worker lane, reused by its attempts one after another. */
	private static final class Lane {
		private static final int FACES = 1024, STEPS = 512;
		/** What the lane's share leaves for the frontier of a route, in pages. */
		private static final int FRONTIER_PAGES = frontierPages();
		final RillLanes lanes;
		final Survey survey;
		final Guide guide;
		final int[] donors = new int[8];
		Frontier frontier;

		Lane(Planner owner) {
			this.lanes = owner.lanes;
			this.survey = this.lanes.survey();
			this.guide = new Guide(owner.state.flags.length, owner.input.spacing);
		}

		static long bytes(int nodes, double spacing) {
			return addExact(RillLanes.LANE_BYTES + RillLanes.POINT_BYTES, Guide.bytes(nodes, spacing));
		}

		private static int frontierPages() {
			int pages = 1;
			while (searchBytes(true, FACES, STEPS, Frontier.bytes(pages + 1, multiplyExact(pages + 1L, Frontier.PAGE))) <= RillLanes.LANE_BYTES) pages++;
			return pages;
		}

		static long queueBytes(double spacing) {
			return RillLanes.LANE_BYTES - (TarnSpillway.searchBytes(spacing) - TarnSpillway.queueBytes(spacing));
		}
	}

	record Waypoint(double x, double z, double area) {
		Waypoint between(Waypoint next, double t) {
			return new Waypoint(this.x + t * (next.x - this.x), this.z + t * (next.z - this.z), this.area + t * (next.area - this.area));
		}
	}

	private record Endpoint(int lake, int stream, Waypoint anchor, int radius, ChannelNetwork network, int source) {
		Endpoint(int lake, int stream, Waypoint anchor, int radius) {
			this(lake, stream, anchor, radius, null, -1);
		}

		boolean matches(Site site) {
			return OverflowCourse.matches(this.network, this.source, this.lake, this.stream, site);
		}

		int streamAt(Site site) {
			return this.lake >= 0 ? -1 : site.stream;
		}

		boolean near(int x, int z) {
			return square(x - this.anchor.x) + square(z - this.anchor.z) <= square(this.radius);
		}
	}

	private record Spill(int lake, Waypoint donor, Waypoint outlet, boolean donorDrainsToOutlet) {
		Spill(int lake, Waypoint donor, Waypoint outlet) {
			this(lake, donor, outlet, true);
		}
		boolean matches(Site site) {
			return site.eligible && site.lake == this.lake && site.wet();
		}
	}

	/** @param least blocks from its spring to its river, for a source */
	private record Route(Guide guide, Spill start, Endpoint end, double distanceToRelief, int least) {
		boolean source() {
			return this.start == null;
		}
	}

	private record Projection(double station, double distance, double sinuosity, double area) {
	}

	/** One interleaved (x, z, area, arc) guide is reused for every fit. */
	static final class Guide {
		final double[] points;
		int size;
		boolean reverse;
		Waypoint last;
		double length, phase, wavelength;

		Guide(int nodes, double spacing) {
			this.points = new double[capacity(nodes, spacing)];
		}

		private static int capacity(int nodes, double spacing) {
			int limit = Math.max(MAX_SOURCE_LENGTH, Math.max(MAX_LAKE_LENGTH, TarnTerrain.MAX_SPILL_LENGTH));
			// Every edge advances at least floor(spacing) blocks. For sub-block grids use the next
			// lower power of two, whose first n multiples are exact, and the acyclic routing bound.
			long edges = spacing >= 1 ? limit / (int) spacing
				: Math.min(nodes, (long) (limit / Math.scalb(1.0, Math.getExponent(spacing))));
			return Math.toIntExact(multiplyExact(8L, addExact(edges, 1L)));
		}

		static long bytes(int nodes, double spacing) {
			int length = capacity(nodes, spacing);
			if (length > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("Rill guide too large");
			return addExact(96L, arrayBytes(multiplyExact(8L, length)));
		}

		void begin(Waypoint point, boolean reverse) {
			this.size = 0;
			this.reverse = reverse;
			this.last = point;
			this.put(point);
		}

		private void put(Waypoint point) {
			this.points[this.size] = point.x;
			this.points[this.size + 1] = point.z;
			this.points[this.size + 2] = point.area;
			this.size += 4;
		}

		void add(Waypoint point) {
			// Evaluate interpolation in final flow order even when following donors upstream.
			if (this.reverse) {
				this.put(point.between(this.last, 0.75));
				this.put(point.between(this.last, 0.25));
			} else {
				this.put(this.last.between(point, 0.25));
				this.put(this.last.between(point, 0.75));
			}
			this.last = point;
		}

		void finish(int seed) {
			this.put(this.last);
			double[] p = this.points;
			if (this.reverse) {
				for (int a = 0, b = this.size - 4; a < b; a += 4, b -= 4) {
					for (int field = 0; field < 3; field++) {
						double value = p[a + field];
						p[a + field] = p[b + field];
						p[b + field] = value;
					}
				}
			}
			p[3] = 0;
			for (int i = 4; i < this.size; i += 4) {
				p[i + 3] = p[i - 1] + Math.hypot(p[i] - p[i - 4], p[i + 1] - p[i - 3]);
			}
			this.length = p[this.size - 1];
			int hash = (seed ^ (seed >>> 16)) * 0x7feb352d;
			this.phase = (hash & 255) * (2 * Math.PI / 256);
			this.wavelength = 19 + ((hash >>> 8) & 7);
		}

		Projection project(int x, int z) {
			double distance = Double.POSITIVE_INFINITY, station = 0, lateral = 0, area = 0;
			double[] p = this.points;
			for (int i = 4; i < this.size; i += 4) {
				double sx = p[i] - p[i - 4], sz = p[i + 1] - p[i - 3];
				double length = p[i + 3] - p[i - 1];
				if (length == 0) continue;
				double dx = x - p[i - 4], dz = z - p[i - 3];
				double t = Math.clamp((dx * sx + dz * sz) / square(length), 0, 1);
				double error = square(dx - t * sx) + square(dz - t * sz);
				if (error >= distance) continue;
				distance = error;
				station = p[i - 1] + t * length;
				lateral = (dz * sx - dx * sz) / length;
				area = p[i - 2] + t * (p[i + 2] - p[i - 2]);
			}
			double taper = Math.min(1, Math.min(station, this.length - station) / 6);
			double offset = 1.8 * taper * StrictMath.sin(this.phase + station * (2 * Math.PI / this.wavelength));
			return new Projection(station, distance, distance - square(lateral) + square(lateral - offset), area);
		}
	}

	static long arrayBytes(long payload) {
		return Math.addExact(32L, Math.addExact(payload, 15L) & ~15L);
	}

	record Cell(int x, int z, Site site, Projection projection, int id) {
	}

	private record SpillFace(Cell water, int x, int z, Site neighbor, double distance) {
	}

	private record RimLip(Cell water, int exitDirection) {
	}

	record StateKey(long position, int top, int bed, int receivingY, int ramp, int direction, int run, boolean afterLongTurn) {
	}

	/** Only a popped row or the winning path needs an object view. */
	record Step(Cell cell, int top, int downstream, StateKey key, int steps, double cost, int row) {
		boolean baseline() { return downstream < 0; }
	}

	/** Stable ordinals survive rehashing and both search passes. Only surveyed sites get ordinals. */
	private static final class Samples {
		private long[] positions;
		private Site[] sites;
		private Cell[] cells;
		private int[] index;
		private int count;
		private long[] water;
		private Cell[] lips;
		private RimLip[] rims;
		private boolean hasLip;
		private final boolean lake;

		Samples(boolean lake) { this.lake = lake; }

		private static long bytes(int capacity, boolean lake) {
			// Positions, site and cell references, and a half-loaded int directory.
			long arrays = multiplyExact(lake ? 6L : 4L, arrayBytes(multiplyExact(8L, capacity)));
			return lake ? addExact(arrays, arrayBytes(multiplyExact(8L, words(capacity)))) : arrays;
		}

		boolean mark(long position) {
			int i = id(position);
			if ((water[i >>> 6] & (1L << i)) != 0) return false;
			water[i >>> 6] |= 1L << i;
			return true;
		}

		boolean wet(long position) {
			int i = id(position);
			return i >= 0 && (water[i >>> 6] & (1L << i)) != 0;
		}

		void lip(long position, Cell water, RimLip rim) {
			int i = id(position);
			if (lips[i] == null) lips[i] = water;
			if (rims[i] == null) rims[i] = rim;
			hasLip = true;
		}

		int id(long key) {
			if (count == 0) return -1;
			return index[slot(key)] - 1;
		}

		private int slot(long key) {
			long mixed = (key ^ (key >>> 29)) * 0x9e3779b97f4a7c15L;
			int at = (int) (mixed >>> Long.numberOfLeadingZeros(index.length - 1L));
			while (index[at] != 0 && positions[index[at] - 1] != key) at = (at + 1) & (index.length - 1);
			return at;
		}

		void put(long key, Site value) {
			if (sites == null || count == sites.length) {
				int capacity = count == 0 ? 64 : 2 * count;
				positions = positions == null ? new long[capacity] : java.util.Arrays.copyOf(positions, capacity);
				sites = sites == null ? new Site[capacity] : java.util.Arrays.copyOf(sites, capacity);
				cells = cells == null ? new Cell[capacity] : java.util.Arrays.copyOf(cells, capacity);
				index = new int[2 * capacity];
				if (lake) {
					int words = Math.ceilDiv(capacity, 64);
					water = water == null ? new long[words] : java.util.Arrays.copyOf(water, words);
					lips = lips == null ? new Cell[capacity] : java.util.Arrays.copyOf(lips, capacity);
					rims = rims == null ? new RimLip[capacity] : java.util.Arrays.copyOf(rims, capacity);
				}
				for (int i = 0; i < count; i++) index[slot(positions[i])] = i + 1;
			}
			int at = slot(key);
			positions[count] = key;
			sites[count] = value;
			index[at] = ++count;
		}
	}

	/** Each 32-byte row keeps both doubles and both full signed heights. The low
	 * 13 bits identify the sampled cell (5000 max), the next 11 the original
	 * receiving seed (33*33 max). Run, direction+1 and turn occupy the high byte.
	 * Predecessor+1 fits 18 bits (1089+16*16000), path length 14 bits (16000).
	 * The append ordinal is the insertion serial within this pass, even for stale rows.
	 */
	static final class Frontier {
		private static final int SHIFT = 9, PAGE = 1 << SHIFT, MASK = PAGE - 1;
		private static final int PREVIOUS = (1 << 18) - 1;
		private static final int SEEDS = 33 * 33;
		private static final int PAGES = Math.ceilDiv(SEEDS + 16 * MAX_ROUTE_STATES, PAGE);
		private static final class Rows {
			final int[] fields = new int[4 * PAGE];
			final double[] costs = new double[2 * PAGE];
			final int[] heap = new int[PAGE];
			static long bytes() { return 48 + 2 * arrayBytes(16L * PAGE) + arrayBytes(4L * PAGE); }
		}

		static long peakBytes() {
			// Reserve happens before the duplicate check. Count all offers, including stale rows.
			return bytes(PAGES, addExact(SEEDS, multiplyExact(16L, MAX_ROUTE_STATES)));
		}

		static long bytes(int pages, long offers) {
			long table = 2L * PAGE;
			while (multiplyExact(offers, 3L) >= multiplyExact(table, 2L)) table = multiplyExact(table, 2L);
			long rows = addExact(arrayBytes(8L * PAGES), multiplyExact((long) pages, Rows.bytes()));
			return addExact(rows, addExact(arrayBytes(multiplyExact(4L, table)), arrayBytes(multiplyExact(4L, table / 2))));
		}

		private final java.util.function.IntFunction<Cell> cells;
		private final boolean ramped;
		private final int limit;
		Rows[] pages;
		int[] best;
		int filled, size, used;

		Frontier(java.util.function.IntFunction<Cell> cells, boolean ramped) {
			this.cells = cells;
			this.ramped = ramped;
			this.limit = PAGES;
		}

		/** On a worker lane, with the pages of the lane's previous route. */
		private Frontier(java.util.function.IntFunction<Cell> cells, boolean ramped, @Nullable Frontier previous) {
			this.cells = cells;
			this.ramped = ramped;
			this.limit = Lane.FRONTIER_PAGES;
			if (previous == null) return;
			this.pages = previous.pages;
			this.best = previous.best;
			this.filled = previous.filled;
			this.clear();
		}

		private int word(int row, int column) { return pages[row >>> SHIFT].fields[4 * (row & MASK) + column]; }
		private int packed(int row) { return word(row, 0); }
		private int previous(int row) { return (word(row, 1) & PREVIOUS) - 1; }
		private int top(int row) { return word(row, 2); }
		private int bed(int row) { return word(row, 3); }
		private double cost(int row) { return pages[row >>> SHIFT].costs[2 * (row & MASK)]; }
		private double estimate(int row) { return pages[row >>> SHIFT].costs[2 * (row & MASK) + 1]; }
		private Cell cell(int row) { return cells.apply(packed(row) & 8191); }
		private int root(int row) { return (packed(row) >>> 13) & 2047; }
		private int ramp(int row) {
			if (!ramped) return 0;
			Site site = cell(root(row)).site;
			int depth = site.waterY - site.groundY;
			int steps = word(row, 1) >>> 18;
			// Preserve Java's signed first subtraction even for extreme public survey heights.
			return steps == 0 ? depth : Math.max(0, Math.max(0, depth - 1) - (steps - 1));
		}

		Step step(int row) {
			Cell c = cell(row);
			int meta = packed(row);
			var key = new StateKey(key(c.x, c.z), top(row), bed(row), top(root(row)), ramp(row),
				(meta >>> 29) - 1, (meta >>> 25) & 15, (meta & (1 << 24)) != 0);
			return new Step(c, key.top, previous(row), key, word(row, 1) >>> 18, cost(row), row);
		}

		private int find(int meta, int top, int bed, int receivingY, int ramp) {
			int discrete = meta & 0xff001fff;
			int hash = (((discrete * 31 + top) * 31 + bed) * 31 + receivingY) * 31 + ramp;
			hash *= 0x9e3779b9;
			int at = (hash ^ (hash >>> 16)) & (best.length - 1);
			while (best[at] != 0) {
				int old = best[at] - 1;
				if ((packed(old) & 0xff001fff) == discrete && top(old) == top && bed(old) == bed
						&& top(root(old)) == receivingY && ramp(old) == ramp) break;
				at = (at + 1) & (best.length - 1);
			}
			return at;
		}

		private int find(int row) { return find(packed(row), top(row), bed(row), top(root(row)), ramp(row)); }

		private int heap(int at) { return pages[at >>> SHIFT].heap[at & MASK]; }
		private void heap(int at, int value) { pages[at >>> SHIFT].heap[at & MASK] = value; }

		private boolean before(int a, int b) {
			int compare = Double.compare(estimate(a), estimate(b));
			if (compare == 0) compare = Double.compare(cost(a), cost(b));
			if (compare == 0) compare = Integer.compare(cell(a).x, cell(b).x);
			if (compare == 0) compare = Integer.compare(cell(a).z, cell(b).z);
			if (compare == 0) compare = Integer.compare(top(a), top(b));
			// Unsigned high byte orders direction, run and afterLongTurn in that order.
			if (compare == 0) compare = Integer.compare(packed(a) >>> 24, packed(b) >>> 24);
			return compare != 0 ? compare < 0 : a < b;
		}

		void clear() {
			size = used = 0;
			if (best != null) java.util.Arrays.fill(best, 0);
		}

		private void reserve() {
			if (limit != PAGES) RillLanes.require(used + 1L, (long) limit * PAGE);
			if (pages == null) {
				pages = new Rows[PAGES];
				best = new int[2 * PAGE];
			} else if (used * 3 >= best.length * 2) {
				int[] previous = best;
				best = new int[previous.length * 2];
				for (int entry : previous) if (entry != 0) best[find(entry - 1)] = entry;
			}
			if (used == filled * PAGE) {
				pages[filled++] = new Rows();
			}
		}

		void offer(Cell cell, Step downstream, StateKey key, int steps, double cost, double estimate) {
			int seed = downstream == null ? used : root(downstream.row);
			int meta = cell.id | seed << 13 | (key.afterLongTurn ? 1 << 24 : 0) | key.run << 25 | (key.direction + 1) << 29;
			reserve();
			int at = find(meta, key.top, key.bed, key.receivingY, key.ramp);
			if (best[at] != 0 && cost(best[at] - 1) <= cost) return;
			int row = used++;
			Rows page = pages[row >>> SHIFT];
			int q = row & MASK;
			page.fields[4 * q] = meta;
			page.fields[4 * q + 1] = (steps << 18) | (downstream == null ? 0 : downstream.row + 1);
			page.fields[4 * q + 2] = key.top;
			page.fields[4 * q + 3] = key.bed;
			page.costs[2 * q] = cost;
			page.costs[2 * q + 1] = estimate;
			best[at] = row + 1;
			int i = size++;
			while (i > 0) {
				int parent = (i - 1) >>> 1;
				if (!before(row, heap(parent))) break;
				heap(i, heap(parent));
				i = parent;
			}
			heap(i, row);
		}

		Step remove() {
			int row = heap(0), last = heap(--size), at = 0;
			while (2 * at + 1 < size) {
				int child = 2 * at + 1;
				if (child + 1 < size && before(heap(child + 1), heap(child))) child++;
				if (!before(heap(child), last)) break;
				heap(at, heap(child));
				at = child;
			}
			heap(at, last);
			return best[find(row)] == row + 1 ? step(row) : null;
		}

		/** The directions, as bits, in which the cell's neighbour meets or touches the path that ends in the row before the cell. */
		int touched(Cell cell, int row) {
			int directions = 0;
			for (int skip = 0; row >= 0 && directions != 15; row = previous(row)) {
				if (skip > 0) {
					skip--;
					continue;
				}
				Cell earlier = cell(row);
				int dx = earlier.x - cell.x, dz = earlier.z - cell.z;
				int distance = Math.abs(dx) + Math.abs(dz);
				if (distance > 2) {
					// Cells next to each other on the path are cardinal neighbours, so the path needs that many links to come back.
					skip = distance - 3;
					continue;
				}
				for (int k = 0; k < 4; k++) {
					if (Math.abs(dx - DX[k]) + Math.abs(dz - DZ[k]) <= 1) directions |= 1 << k;
				}
			}
			return directions;
		}
	}

	/** Searches upstream from surveyed water, retaining alternatives at each discrete water level. */
	private static final class Fit {
		final Planner planner;
		final Route route;
		final boolean lakeRetry;
		final Samples samples;
		final Frontier open;
		int spillPlane = Integer.MAX_VALUE;
		int effort;
		boolean stopped;
		boolean donorFound, receiverFound, alreadyWet;
		/** Of the state being extended. Negative until its first direction asks. */
		private int touched;

		Fit(Planner planner, Route route, boolean lakeRetry) {
			this.planner = planner;
			this.route = route;
			this.lakeRetry = lakeRetry;
			this.samples = new Samples(!route.source());
			this.open = planner.frontier(i -> this.samples.cells[i], !lakeRetry && route.end.stream >= 0);
		}

		boolean visibleOutlet() {
			List<SpillFace> faces = this.surveySpill(SPILL_REACH);
			double nearest = faces.stream().mapToDouble(SpillFace::distance).min().orElse(Double.POSITIVE_INFINITY);
			for (SpillFace face : faces) {
				// Include adjoining faces of the same mouth when the block edge steps across the spill line.
				if (face.distance > nearest + 1) continue;
				if (this.wetFace(face)) return this.recordFace(face);
			}
			double nearestCut = faces.stream().filter(Fit::cuttableLip).mapToDouble(SpillFace::distance).min().orElse(Double.POSITIVE_INFINITY);
			for (SpillFace face : faces) {
				if (face.distance <= nearestCut + 1 && cuttableLip(face)) {
					this.samples.lip(key(face.x, face.z), face.water, null);
				}
			}
			if (this.route.end.lake >= 0) this.addAlternateSpillLips(nearestCut);
			return false;
		}

		private boolean wetFace(SpillFace face) {
			Site upper = face.water.site;
			return this.route.end.matches(face.neighbor) && upper.waterY >= face.neighbor.waterY && face.neighbor.waterY > upper.groundY;
		}

		private boolean recordFace(SpillFace face) {
			Site upper = face.water.site, neighbor = face.neighbor;
			Witness contact = new Witness(face.water.x, face.water.z, upper.waterY, face.x, face.z, neighbor.groundY,
				neighbor.waterY, this.route.start.lake, this.route.end.lake, this.route.end.streamAt(neighbor), upper.waterY - neighbor.waterY);
			this.planner.lakeConnections.add(new LakeConnection(contact, this.route.distanceToRelief, 1, true));
			this.alreadyWet = true;
			return true;
		}

		Outcome refusal() {
			if (this.stopped) return Outcome.BUDGET;
			if (!this.donorFound) return Outcome.NO_DONOR;
			if (!this.samples.hasLip) return Outcome.NO_LIP;
			return this.receiverFound ? Outcome.NO_PATH : Outcome.NO_RECEIVER;
		}

		private void addAlternateSpillLips(double nearestCut) {
			// Survey adjoining faces of the same connected lake without moving either endpoint's water plane.
			if (this.samples.water != null) java.util.Arrays.fill(this.samples.water, 0L);
			List<SpillFace> wider = this.surveySpill(LAKE_LINK_SPILL_REACH);
			double nearestWider = wider.stream().filter(Fit::cuttableLip)
				.mapToDouble(SpillFace::distance).min().orElse(Double.POSITIVE_INFINITY);
			double limit = Math.min(nearestCut, nearestWider) + 3;
			for (SpillFace face : wider) {
				if (face.distance <= limit && cuttableLip(face)) {
					this.samples.lip(key(face.x, face.z), face.water, null);
				}
			}
		}

		private static boolean cuttableLip(SpillFace face) {
			Site neighbor = face.neighbor;
			int plane = face.water.site.waterY;
			return neighbor.eligible && !neighbor.wet() && neighbor.groundY >= plane && neighbor.groundY - plane < MAX_CUT;
		}

		boolean retryLake() {
			List<SpillFace> faces = this.surveySpill(LAKE_RETRY_SPILL_REACH);
			double nearest = faces.stream().mapToDouble(SpillFace::distance).min().orElse(Double.POSITIVE_INFINITY);
			for (SpillFace face : faces) {
				if ((this.route.end.source >= 0 || face.distance <= nearest + 3) && this.wetFace(face)) {
					return this.route.end.source >= 0 && this.recordFace(face);
				}
			}
			for (SpillFace face : faces) {
				if (face.distance > nearest + 5) continue;
				RimLip rim = this.narrowRim(face);
				if (!cuttableLip(face) && rim == null) continue;
				long position = key(face.x, face.z);
				this.samples.lip(position, face.water, rim);
				this.spillPlane = face.water.site.waterY;
			}
			return this.samples.hasLip && this.search(Math.clamp(this.planner.input.spacing * 1.1, 7.0, 15.0), MAX_ROUTE_STATES);
		}

		private RimLip narrowRim(SpillFace face) {
			int plane = face.water.site.waterY;
			int crest = face.neighbor.groundY;
			if (!face.neighbor.eligible || face.neighbor.wet() || crest - plane != MAX_RIM_CUT - 1) return null;
			int dx = face.x - face.water.x, dz = face.z - face.water.z;
			Site exit = this.sample(face.x + dx, face.z + dz);
			if (!exit.eligible || exit.wet() || exit.groundY > plane + 1 || exit.groundY < plane - MAX_DROP) return null;
			Site left = this.sample(face.x - dz, face.z + dx);
			Site right = this.sample(face.x + dz, face.z - dx);
			if (left.wet() || right.wet() || left.groundY <= crest || right.groundY <= crest) return null;
			int direction = dx == 1 ? 0 : dz == 1 ? 1 : dx == -1 ? 2 : 3;
			return new RimLip(face.water, direction);
		}

		/** Follows the donor's wet component through a narrow block corridor toward the indexed outlet. */
		private List<SpillFace> surveySpill(int reach) {
			Spill spill = this.route.start;
			int x0 = (int) Math.round(spill.donor.x), z0 = (int) Math.round(spill.donor.z);
			Site seed = this.sample(x0, z0);
			Endpoint end = this.route.end;
			boolean reversed = end.source >= 0 && end.matches(seed);
			TarnSpillway.Point handoff = null;
			if (!spill.matches(seed) && !reversed) {
				if (!this.lakeRetry || end.source < 0 || !seed.eligible || seed.wet() || seed.lake >= 0 && seed.lake != spill.lake
					|| seed.stream >= 0 && !OverflowCourse.owns(end.network, end.source, end.stream, seed.stream)) return List.of();
				handoff = Planner.block(spill.outlet);
				int half = Math.min(reach, (int) Math.floor(this.planner.input.spacing / 2));
				var donor = OverflowCourse.supportedDonor(spill.lake, Planner.block(spill.donor), handoff, half, p -> this.sample(p.x(), p.z()));
				if (donor == null || this.stopped) return List.of();
				x0 = donor.x();
				z0 = donor.z();
				seed = this.sample(x0, z0);
			}
			this.donorFound = !reversed;
			double dx = spill.outlet.x - spill.donor.x, dz = spill.outlet.z - spill.donor.z;
			double length = Math.hypot(dx, dz);
			dx /= length;
			dz /= length;
			List<SpillFace> faces = new ArrayList<>();
			ArrayDeque<Cell> pending = new ArrayDeque<>();
			pending.add(this.cell(x0, z0));
			this.samples.mark(key(x0, z0));
			while (!pending.isEmpty() && !this.stopped) {
				Cell water = pending.removeFirst();
				for (int k = 0; k < 4; k++) {
					int x = water.x + DX[k], z = water.z + DZ[k];
					double fromX = x - spill.donor.x, fromZ = z - spill.donor.z;
					double along = fromX * dx + fromZ * dz;
					if (along < -reach || along > length + reach || Math.abs(fromZ * dx - fromX * dz) > reach) continue;
					Site neighbor = this.sample(x, z);
					// The drawn outlet can cover the donor node. Walk back through its connected water
					// to witness the original lake face. This path never nominates a dry cutting site.
					if ((reversed ? end.matches(neighbor) : spill.matches(neighbor)) && neighbor.waterY == seed.waterY) {
						if (this.samples.mark(key(x, z))) pending.addLast(this.cell(x, z));
						continue;
					}
					double direction = DX[k] * dx + DZ[k] * dz;
					if (reversed) {
						if (!spill.matches(neighbor)) continue;
						this.donorFound = true;
					} else if (!(along >= 0 && direction > 0 || end.source >= 0 && end.matches(neighbor))) continue;
					if (handoff != null && !OverflowCourse.handoff(new TarnSpillway.Point(water.x, water.z),
							new TarnSpillway.Point(x, z), handoff)) continue;
					double distance = Math.hypot(x - DX[k] * 0.5 - spill.outlet.x, z - DZ[k] * 0.5 - spill.outlet.z);
					faces.add(reversed ? new SpillFace(this.cell(x, z), water.x, water.z, water.site, distance)
						: new SpillFace(water, x, z, neighbor, distance));
					this.planner.share(faces.size(), Lane.FACES);
				}
			}
			return this.stopped ? List.of() : faces;
		}

		boolean run() {
			if (!this.route.source() && !this.samples.hasLip) return false;
			double spacing = this.planner.input.spacing;
			if (this.search(Math.clamp(spacing * 0.55, 4.0, 7.0), MAX_NARROW_STATES)) return true;
			if (this.stopped) return false;
			this.open.clear();
			return this.search(Math.clamp(spacing * 0.8, 6.5, 11.0), MAX_ROUTE_STATES);
		}

		private boolean search(double radius, int limit) {
			Endpoint end = this.route.end;
			int x0 = (int) Math.floor(end.anchor.x), z0 = (int) Math.floor(end.anchor.z);
			for (int x = x0 - end.radius; x <= x0 + end.radius && !this.stopped; x++) {
				for (int z = z0 - end.radius; z <= z0 + end.radius; z++) {
					if (!end.near(x, z) || !end.matches(this.sample(x, z, end.lake < 0))) continue;
					this.receiverFound = true;
					Cell cell = this.cell(x, z);
					if (cell.projection.station < this.route.guide.length - end.radius - 2) continue;
					if (this.lakeRetry && (cell.site.waterY > this.spillPlane || end.lake >= 0 && cell.site.waterY == this.spillPlane)) continue;
					// A shallow approach can meet deeper receiving water across a shared surface block.
					int depth = end.stream < 0 || this.lakeRetry ? 0 : cell.site.waterY - cell.site.groundY;
					if (depth > MAX_CUT) continue;
					double cost = 0.12 * (square(x - end.anchor.x) + square(z - end.anchor.z)) + 2.0 * Math.max(0, depth - 1);
					StateKey key = new StateKey(key(x, z), cell.site.waterY, cell.site.groundY, cell.site.waterY, depth, -1, 0, false);
					this.offer(cell, cell.site.waterY, null, key, 0, cost);
				}
			}
			Step spring = null;
			double springQuality = Double.NEGATIVE_INFINITY;
			double springCost = Double.POSITIVE_INFINITY;
			while (this.open.size != 0 && !this.stopped && this.effort < limit) {
				Step step = this.open.remove();
				if (step == null) continue;
				if (!this.countState()) break;
				Cell start = step.baseline() ? null : this.finished(step);
				if (start != null) {
					if (!this.route.source()) {
						this.publish(step, start);
						return true;
					}
					double quality = this.springPreference(step);
					if (spring == null) {
						limit = Math.min(limit, this.effort + SPRING_LOOKAHEAD);
						springCost = step.cost;
					}
					if (spring == null || (quality > springQuality && step.cost - quality <= springCost)) {
						spring = step;
						springQuality = quality;
					}
				}
				if (step.steps >= this.route.guide.length * 1.65 + 16) continue;
				this.touched = -1;
				for (int k = 0; k < 4; k++) this.extend(step, k, radius);
			}
			if (spring != null) {
				this.publish(spring, spring.cell);
				return true;
			}
			if (this.effort >= MAX_ROUTE_STATES && this.open.size != 0) this.stop();
			return false;
		}

		private boolean countState() {
			if (this.effort >= MAX_ROUTE_STATES || this.planner.searchStates >= MAX_DOMAIN_STATES) {
				this.stop();
				return false;
			}
			if ((this.effort & 255) == 0) this.planner.poll();
			this.effort++;
			this.planner.searchStates++;
			return true;
		}

		private void extend(Step current, int direction, double radius) {
			if (this.stopped) return;
			int x = current.cell.x + DX[direction], z = current.cell.z + DZ[direction];
			Cell next = this.cell(x, z);
			double tolerance = this.lakeRetry ? 1.75 : 1.01;
			if (next.projection.distance > square(radius) || next.projection.station > current.cell.projection.station + tolerance
				|| !this.dry(next)) return;
			boolean straight = direction == current.key.direction;
			int run = straight ? current.key.run + 1 : 1;
			boolean afterLongTurn = straight ? current.key.afterLongTurn : current.key.run >= CORNER_RUN;
			if (run > MAX_STRAIGHT || (afterLongTurn && run >= CORNER_RUN) || this.touchesEarlier(current, direction)) return;
			RimLip rim = this.lakeRetry ? this.samples.rims[next.id] : null;
			boolean exitsRim = rim != null && rim.exitDirection == ((direction + 2) & 3);
			int lowest = Math.max(current.top, next.site.groundY - (exitsRim ? MAX_RIM_CUT - 1 : MAX_CUT - 1));
			// Meet the surveyed receiving water level before joining it, keeping its existing plane intact.
			int highest = Math.min(this.spillPlane, Math.min(current.top + (current.baseline() ? 0 : MAX_DROP), next.site.groundY));
			for (int top = highest; top >= lowest; top--) {
				int bed = top - 1;
				if (current.key.ramp > 0) bed = Math.min(bed, current.key.bed + (current.baseline() ? 0 : 1));
				int cut = next.site.groundY - bed;
				if (cut > MAX_CUT && (!exitsRim || cut > MAX_RIM_CUT || top != rim.water.site.waterY)) continue;
				if (!current.baseline() && !this.contained(current, next, top)) continue;
				double cost = current.cost + 1 + 0.58 * (cut - 1) + 0.10 * next.projection.sinuosity
					+ 0.18 * Math.max(0, run - 4) + 0.13 * square(Math.max(0, top - current.top - 1));
				StateKey key = new StateKey(key(x, z), top, bed, current.key.receivingY, Math.max(0, current.key.ramp - 1),
					direction, run, afterLongTurn);
				this.offer(next, top, current, key, current.steps + 1, cost);
			}
		}

		private boolean touchesEarlier(Step current, int direction) {
			if (this.touched < 0) this.touched = this.open.touched(current.cell, current.downstream);
			return (this.touched & 1 << direction) != 0;
		}

		private void offer(Cell cell, int top, Step downstream, StateKey key, int steps, double cost) {
			double target = this.route.source() ? Math.max(0, this.route.guide.length - this.route.distanceToRelief) : 0;
			double estimate = cost + 1.55 * Math.max(0, cell.projection.station - target);
			this.open.offer(cell, downstream, key, steps, cost, estimate);
		}

		private Cell finished(Step step) {
			if (this.route.source()) {
				if (step.steps < this.route.least || this.route.guide.length - step.cell.projection.station < this.route.least - 2
					|| this.open.top(step.downstream) != step.top) return null;
				return step.top - step.key.receivingY >= MIN_SOURCE_RELIEF && this.contained(step, null, step.top) ? step.cell : null;
			}
			Cell join = this.samples.lips[step.cell.id];
			if (join == null || step.top != join.site.waterY) return null;
			if (this.route.end.lake >= 0 && join.site.waterY <= step.key.receivingY) return null;
			return this.contained(step, join, join.site.waterY) ? join : null;
		}

		private boolean contained(Step current, Cell upstream, int upperTop) {
			int cut = current.cell.site.groundY - current.key.bed;
			if (cut > MAX_CUT) {
				RimLip rim = this.samples.rims[current.cell.id];
				if (cut > MAX_RIM_CUT || rim == null || rim.water != upstream || current.top != rim.water.site.waterY) return false;
			}
			for (int k = 0; k < 4; k++) {
				int x = current.cell.x + DX[k], z = current.cell.z + DZ[k];
				if (same(this.open.cell(current.downstream), x, z) || (upstream != null && same(upstream, x, z))) continue;
				Site bank = this.sample(x, z);
				if (bank.wet()) {
					// More than one shore column can touch the mouth. Each contact must be part of the same join.
					Endpoint lower = this.route.end;
					boolean lowerJoin = this.open.previous(current.downstream) < 0 && lower.near(x, z) && lower.matches(bank)
						&& bank.waterY == current.top && upperTop == current.top;
					boolean upperJoin = upstream != null && upstream.site.wet() && this.samples.wet(key(x, z)) && bank.waterY == upperTop;
					if (!lowerJoin && !upperJoin) return false;
				} else if (bank.groundY < upperTop || bank.groundY == upperTop
						&& !(this.planner.levelBanks && this.route.end.source >= 0 && bank.eligible)) {
					return false;
				}
			}
			// The lower-lake mouth is seeded at its surveyed plane. A fall may land in the rill immediately before it.
			return this.open.previous(current.downstream) >= 0 || this.route.end.lake >= 0 || upperTop == current.top;
		}

		/** Prefer a shallow saddle, ridge shoulder or cliff foot when the grade admits several springs. */
		private double springPreference(Step source) {
			int direction = source.key.direction;
			Site uphill = this.springBank(source.cell, direction);
			Site left = this.springBank(source.cell, (direction + 1) & 3);
			Site right = this.springBank(source.cell, (direction + 3) & 3);
			int ground = source.cell.site.groundY;
			int highest = Math.max(uphill.groundY, Math.max(left.groundY, right.groundY));
			double cliffFoot = Math.clamp((highest - ground - 1) * 0.40, 0, 1.6);
			boolean saddle = Math.min(left.groundY, right.groundY) > ground && uphill.groundY <= ground + 1;
			boolean ridgeShoulder = Math.max(left.groundY, right.groundY) >= ground + 2 && Math.min(left.groundY, right.groundY) < ground;
			return Math.max(cliffFoot, saddle || ridgeShoulder ? 0.85 : 0);
		}

		private Site springBank(Cell source, int direction) {
			int x = source.x + DX[direction], z = source.z + DZ[direction];
			int id = this.samples.id(key(x, z));
			Site bank = id < 0 ? null : this.site(id, x, z);
			return bank != null && bank.eligible && !bank.wet() ? bank : source.site;
		}

		private boolean dry(Cell cell) {
			if (!cell.site.eligible || cell.site.wet()) return false;
			Endpoint end = this.route.end;
			if (end.source >= 0 && cell.site.stream >= 0 && !OverflowCourse.owns(end.network, end.source, end.stream, cell.site.stream)) return false;
			if (this.planner.occupied(key(cell.x, cell.z))) return false;
			for (int k = 0; k < 4; k++) {
				if (this.planner.occupied(key(cell.x + DX[k], cell.z + DZ[k]))) return false;
			}
			return true;
		}

		private Cell cell(int x, int z) {
			long position = key(x, z);
			int id = samples.id(position);
			if (id < 0) {
				Site site = sample(x, z);
				if (stopped) return new Cell(x, z, site, route.guide.project(x, z), -1);
				id = samples.count - 1;
			}
			Cell cell = samples.cells[id];
			if (cell == null) samples.cells[id] = cell = new Cell(x, z, this.site(id, x, z), route.guide.project(x, z), id);
			return cell;
		}

		private Site sample(int x, int z) {
			return this.sample(x, z, false);
		}

		private Site sample(int x, int z, boolean riverOnly) {
			long key = key(x, z);
			int old = samples.id(key);
			if (old >= 0) return riverOnly && samples.sites[old] == null ? UNAVAILABLE : this.site(old, x, z);
			if (this.stopped || this.samples.count >= MAX_ROUTE_SURVEYS || this.planner.surveyedColumns >= MAX_DOMAIN_SURVEYS) {
				this.stop();
				return UNAVAILABLE;
			}
			this.planner.surveyedColumns++;
			// Keep the original ordinal and both budgets. Only the receiver search can reject a dry
			// position sight unseen. A later route, bank or spring question needs its real ground.
			int id = this.samples.count;
			this.samples.put(key, null);
			if (riverOnly && !this.planner.survey.mayHaveRiver(x, z)) return UNAVAILABLE;
			return this.site(id, x, z);
		}

		private Site site(int id, int x, int z) {
			if (this.samples.sites[id] != null) return this.samples.sites[id];
			Site site = this.planner.survey.at(x, z);
			return this.samples.sites[id] = site == null ? UNAVAILABLE : site;
		}

		private void stop() {
			this.stopped = true;
			this.planner.budgetExhausted = true;
		}

		private void publish(Step start, Cell upstream) {
			List<Step> path = new ArrayList<>();
			Map<Long, Step> centers = new HashMap<>();
			int upperTop = this.route.source() ? start.top : upstream.site.waterY;
			int maxDrop = upperTop - start.top;
			Step end = start;
			while (!end.baseline()) {
				path.add(end);
				this.planner.share(path.size(), Lane.STEPS);
				centers.put(end.key.position, end);
				maxDrop = Math.max(maxDrop, end.top - this.open.top(end.downstream));
				end = this.open.step(end.downstream);
			}
			Map<Long, RillPlan.Column> sides = this.widen(path, centers);
			for (Step step : path) this.add(step.cell, step.key.bed, step.top);
			for (RillPlan.Column side : sides.values()) this.add(this.cell(side.x(), side.z()), side.bedY(), side.waterY());
			int fromLake = this.route.source() ? -1 : this.route.start.lake;
			Witness witness = new Witness(upstream.x, upstream.z, upperTop, end.cell.x, end.cell.z, end.key.bed, end.top,
				fromLake, this.route.end.lake, this.route.end.streamAt(end.cell.site), maxDrop);
			if (!this.route.source()) {
				this.planner.lakeConnections.add(new LakeConnection(witness, this.route.distanceToRelief, path.size() + 1, false));
			}
			if (this.route.source()) {
				if (this.planner.sourceWitness == null) this.planner.sourceWitness = witness;
			} else if (this.route.end.lake >= 0) {
				if (this.planner.chainWitness == null) this.planner.chainWitness = witness;
			} else if (this.planner.outletWitness == null) {
				this.planner.outletWitness = witness;
			}
		}

		private Map<Long, RillPlan.Column> widen(List<Step> path, Map<Long, Step> centers) {
			Map<Long, RillPlan.Column> sides = new HashMap<>();
			double threshold = this.planner.network.params.areaChannel / 2;
			for (int i = 3; i + 2 < path.size() && !this.stopped; i++) {
				Step center = path.get(i), before = path.get(i - 1);
				if (center.cell.projection.area < threshold || before.top != center.top || this.open.top(center.downstream) != center.top
					|| before.key.direction != center.key.direction) continue;
				for (int turn : new int[] { 1, 3 }) {
					int side = (center.key.direction + turn) & 3;
					int x = center.cell.x + DX[side], z = center.cell.z + DZ[side];
					Cell extra = this.cell(x, z);
					if (this.fitsSide(extra, center, centers, sides)) {
						sides.put(key(x, z), new RillPlan.Column(x, z, center.top - 1, center.top));
						break;
					}
				}
			}
			return sides;
		}

		private boolean fitsSide(Cell extra, Step center, Map<Long, Step> centers, Map<Long, RillPlan.Column> sides) {
			long position = key(extra.x, extra.z);
			if (centers.containsKey(position) || sides.containsKey(position) || !this.dry(extra)
				|| extra.site.groundY < center.top || extra.site.groundY > center.top + 1) return false;
			for (int k = 0; k < 4; k++) {
				int x = extra.x + DX[k], z = extra.z + DZ[k];
				if (same(center.cell, x, z)) continue;
				long neighbor = key(x, z);
				if (centers.containsKey(neighbor)) return false;
				RillPlan.Column other = sides.get(neighbor);
				if (other != null) {
					if (other.waterY() != center.top) return false;
					continue;
				}
				Site bank = this.sample(x, z);
				if (bank.wet() || bank.groundY <= center.top) return false;
			}
			return true;
		}

		private void add(Cell cell, int bed, int top) {
			int cut = cell.site.groundY - bed;
			this.planner.put(key(cell.x, cell.z), new RillPlan.Column(cell.x, cell.z, bed, top));
			this.planner.cutBlocks += cut;
			this.planner.maximumCut = Math.max(this.planner.maximumCut, cut);
		}
	}

	private static boolean same(Cell cell, int x, int z) {
		return cell.x == x && cell.z == z;
	}

	private static double square(double number) {
		return number * number;
	}

	private static long key(int x, int z) {
		return ((long) x << 32) | (z & 0xffffffffL);
	}
}
