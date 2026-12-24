package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.Objects;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FineCorridor;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Terminal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Exact parent-area partition and a conservative full-width native corridor check. */
final class NativeAdaptiveCorridorSupport implements FineCorridor.Field {

	/** Available columns meet the producer's floor, wet-contact and protected-dry requirements. */
	record Column(long basin, boolean available) { }

	@FunctionalInterface
	interface ExactColumns {
		/** An authoritative current column, or null without complete basin and placement facts. */
		Column at(int x, int z);
	}

	@FunctionalInterface
	interface Ground {
		/** Exact adopted thalweg ground, or NaN outside certified support. */
		double at(double x, double z);
	}

	static FineCorridor.Field create(AdaptiveDrainage.Source domain, AdaptiveDrainage.Snapshot flow, int from,
		ExactColumns columns, Ground ground, SolveControl control) {
		return create(domain, flow, from, columns, ground, control, false);
	}

	static FineCorridor.Field create(AdaptiveDrainage.Source domain, AdaptiveDrainage.Snapshot flow, int from,
		ExactColumns columns, Ground ground, SolveControl control, boolean surveyedBanks) {
		int to = flow.receiver(from);
		if (!flow.owned(from) || to < 0 || !flow.owned(to) || flow.basinKey(from) < 0 || flow.basinKey(from) != flow.basinKey(to)) {
			return null;
		}
		// These columns contribute hillslope runoff but cannot start a fine channel.
		if (domain instanceof NativeAdaptiveDrainage nativeSource
			&& nativeSource.censusMetrics().exactOwnership.unattachedAt((int) flow.x(from), (int) flow.z(from))) {
			return null;
		}
		return new NativeAdaptiveCorridorSupport(domain, flow, from, to, columns, ground, control, surveyedBanks);
	}

	private final AdaptiveDrainage.Source terrain;
	private final ExactColumns columns;
	private final Ground ground;
	private final SolveControl control;
	private final Bounds parent;
	private final Bounds receiver;
	private final Bounds bounds;
	private final boolean surveyedBanks;
	private final boolean fullParent, fullReceiver;
	private final long basin;
	private final int from;
	private final int parentArea;
	private final double ax, az, bx, bz;
	private double[] areaStations;

	private NativeAdaptiveCorridorSupport(AdaptiveDrainage.Source terrain, AdaptiveDrainage.Snapshot flow, int from, int to,
		ExactColumns columns, Ground ground, SolveControl control, boolean surveyedBanks) {
		this.terrain = Objects.requireNonNull(terrain);
		this.columns = Objects.requireNonNull(columns);
		this.ground = Objects.requireNonNull(ground);
		this.control = Objects.requireNonNull(control);
		this.parent = flow.leaf(from).bounds();
		this.receiver = flow.leaf(to).bounds();
		this.bounds = flow.bounds();
		this.surveyedBanks = surveyedBanks;
		this.basin = flow.basinKey(from);
		this.from = from;
		this.parentArea = Math.toIntExact(flow.leaf(from).coverage().owned());
		this.fullParent = terrain instanceof NativeAdaptiveDrainage && this.parentArea == this.parent.area();
		this.fullReceiver = terrain instanceof NativeAdaptiveDrainage && flow.leaf(to).coverage().owned() == this.receiver.area();
		this.ax = flow.x(from);
		this.az = flow.z(from);
		this.bx = flow.x(to);
		this.bz = flow.z(to);
	}

	private void assignArea(double ax, double az, double bx, double bz) {
		double dx = bx - ax, dz = bz - az, length2 = dx * dx + dz * dz;
		int count = 0;
		for (int z = this.parent.z0(); z < this.parent.z1(); z++) {
			this.control.check();
			for (int x = this.parent.x0(); x < this.parent.x1(); x++) {
				var site = this.terrain.exactSample(x, z);
				if (site == null) throw coverageRefusal();
				if (site.kind() != Kind.OWNED) continue;
				if (count == this.areaStations.length) throw coverageRefusal();
				this.areaStations[count++] = Math.clamp(((x - ax) * dx + (z - az) * dz) / length2, 0.0, 1.0);
			}
		}
		if (count != this.areaStations.length) throw coverageRefusal();
		Arrays.sort(this.areaStations);
	}

	private Refusal coverageRefusal() {
		return new Refusal(Reason.UNCERTIFIED_COVERAGE, "native corridor area disagrees with its parent support " + this.parent);
	}

	@Override
	public double ground(double x, double z) { return this.ground.at(x, z); }

	@Override
	public boolean legal(long basin, double ax, double az, double aw, double bx, double bz, double bw) {
		if (basin != this.basin || !Double.isFinite(aw) || !Double.isFinite(bw) || aw <= 0 || bw <= 0) return false;
		double dx = bx - ax, dz = bz - az, length2 = dx * dx + dz * dz;
		if (!(length2 > 0.0) || !Double.isFinite(length2)) return false;
		// Full width plus centre-to-corner distance encloses every touched native block column.
		double radius = 0.5 * Math.max(aw, bw) + Math.sqrt(0.5);
		double x0 = Math.ceil(Math.min(ax, bx) - radius), x1 = Math.floor(Math.max(ax, bx) + radius);
		double z0 = Math.ceil(Math.min(az, bz) - radius), z1 = Math.floor(Math.max(az, bz) + radius);
		if (this.surveyedBanks) {
			if (x0 < this.bounds.x0() || x1 >= this.bounds.x1() || z0 < this.bounds.z0() || z1 >= this.bounds.z1()
				|| !this.centerInSupports(ax, az, bx, bz)) return false;
		} else if (x0 < Math.min(this.parent.x0(), this.receiver.x0()) || x1 >= Math.max(this.parent.x1(), this.receiver.x1())
			|| z0 < Math.min(this.parent.z0(), this.receiver.z0()) || z1 >= Math.max(this.parent.z1(), this.receiver.z1())) return false;
		double radius2 = radius * radius;
		for (int z = (int) z0; z <= (int) z1; z++) {
			this.control.check();
			for (int x = (int) x0; x <= (int) x1; x++) {
				double t = Math.clamp(((x - ax) * dx + (z - az) * dz) / length2, 0.0, 1.0);
				double sx = x - (ax + t * dx), sz = z - (az + t * dz);
				if (sx * sx + sz * sz > radius2) continue;
				if (!this.available(x, z)) return false;
			}
		}
		return true;
	}

	private boolean available(int x, int z) {
		boolean inParent = this.parent.contains(x, z), inReceiver = this.receiver.contains(x, z);
		if (!this.surveyedBanks && !inParent && !inReceiver) return false;
		// The native census and leaf proof already certified every column here. All registered
		// terminals have SEA, FOREIGN or GUARD kind, and the current material checks still apply.
		if (!(inParent && this.fullParent || inReceiver && this.fullReceiver)) {
			var site = this.terrain.exactSample(x, z);
			if (site == null || site.kind() != Kind.OWNED || site.terminal() != Terminal.NONE) return false;
		}
		var column = this.columns.at(x, z);
		return column != null && column.basin() == this.basin && column.available();
	}

	private boolean centerInSupports(double ax, double az, double bx, double bz) {
		double forward = Math.max(exit(this.parent, ax, az, bx, bz), exit(this.receiver, ax, az, bx, bz));
		double backward = Math.max(exit(this.parent, bx, bz, ax, az), exit(this.receiver, bx, bz, ax, az));
		return forward >= 0 && backward >= 0 && forward + backward >= 1.0 - 8 * Math.ulp(1.0);
	}

	/** Supports contain integer native columns; their continuous boundaries lie at the column faces. */
	private static double exit(Bounds support, double ax, double az, double bx, double bz) {
		double x0 = support.x0() - 0.5, x1 = support.x1() - 0.5;
		double z0 = support.z0() - 0.5, z1 = support.z1() - 0.5;
		if (ax < x0 || ax > x1 || az < z0 || az > z1) return -1;
		return Math.min(exit(ax, bx, x0, x1), exit(az, bz, z0, z1));
	}

	private static double exit(double from, double to, double min, double max) {
		if (to < min) return (min - from) / (to - from);
		if (to > max) return (max - from) / (to - from);
		return 1;
	}

	@Override
	public double ownedArea(int from, double first, double last) {
		if (from != this.from || !(first >= 0 && first < last && last <= 1)) return Double.NaN;
		if (this.fullParent) {
			this.control.check();
			int start = first == 0.0 ? 0 : countBefore(this.parent, this.ax, this.az, this.bx, this.bz, first, this.control);
			int end = last == 1.0 ? this.parentArea : countBefore(this.parent, this.ax, this.az, this.bx, this.bz, last, this.control);
			return end - start;
		}
		if (this.areaStations == null) {
			this.areaStations = new double[this.parentArea];
			this.assignArea(this.ax, this.az, this.bx, this.bz);
		}
		// Half-open intervals share an exact endpoint. The final interval also receives all blocks at station one.
		int end = last == 1.0 ? this.areaStations.length : this.lowerBound(last);
		int owned = end - this.lowerBound(first);
		if (last == 1.0) this.areaStations = null;
		return owned;
	}

	/** Count a fully owned rectangle's columns strictly before an interior projected station. */
	static int countBefore(Bounds parent, double ax, double az, double bx, double bz, double station, SolveControl control) {
		double dx = bx - ax, dz = bz - az, length2 = dx * dx + dz * dz;
		int width = parent.x1() - parent.x0(), depth = parent.z1() - parent.z0();
		int startX = dx < 0.0 ? parent.x1() - 1 : parent.x0(), stepX = dx < 0.0 ? -1 : 1;
		int startZ = dz < 0.0 ? parent.z0() : parent.z1() - 1, stepZ = dz < 0.0 ? 1 : -1;
		int count = 0, prefix = 0;
		// Projection increases along each row. Rows advance towards smaller projections, so
		// the qualifying prefix only grows. Use the original projection at every comparison.
		for (int row = 0; row < depth; row++) {
			control.check();
			int z = startZ + row * stepZ;
			double rowDot = (z - az) * dz;
			while (prefix < width) {
				int x = startX + prefix * stepX;
				if (((x - ax) * dx + rowDot) / length2 >= station) break;
				prefix++;
			}
			count += prefix;
		}
		return count;
	}

	private int lowerBound(double along) {
		int low = 0, high = this.areaStations.length;
		while (low < high) {
			int middle = low + (high - low) / 2;
			if (this.areaStations[middle] < along) low = middle + 1;
			else high = middle;
		}
		return low;
	}
}
