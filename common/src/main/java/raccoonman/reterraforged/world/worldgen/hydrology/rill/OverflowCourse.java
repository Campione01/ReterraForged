package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.util.function.Function;

import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Guide;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlanner.Waypoint;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.TarnSpillway.Point;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork.Stream;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;

/** The lattice chooses the river. Its drawn banks guide the search for an actual wet contact. */
final class OverflowCourse {
	private OverflowCourse() {}

	static boolean enabled() {
		return RiverPieces.STARTS.on() || RiverPieces.CREEKS.on();
	}

	static boolean matches(ChannelNetwork network, int source, int lake, int stream, Site site) {
		if (!site.eligible() || !site.wet()) return false;
		if (lake >= 0) return site.lake() == lake;
		if (site.lake() >= 0) return false;
		return owns(network, source, stream, site.stream());
	}

	static boolean owns(ChannelNetwork network, int source, int stream, int owner) {
		if (stream < 0) return false;
		if (owner == stream) return true;
		if (network == null || owner <= stream || owner >= network.streams.size()) return false;
		Stream arm = network.streams.get(owner);
		Stream parent = network.streams.get(stream);
		if (fork(arm, stream, parent)) return true;
		// Quick inserts a node-free join where the lake spills into the middle of an existing reach.
		return source >= 0 && arm.nodes.length == 0 && arm.receivingStream == stream && arm.forkStation < 0
			&& arm.joinStation >= 0 && arm.joinStation < parent.x.length && arm.reaches != null && arm.reaches.length > 0
			&& network.reaches.get(arm.reaches[0]).fromLake == source;
	}

	private static boolean fork(Stream arm, int stream, Stream parent) {
		return arm.nodes.length == 0 && arm.receivingStream == stream
			&& arm.forkStation >= 0 && arm.forkStation < parent.x.length;
	}

	/** A rounded donor can lie on the bank. Stay in its cell and require two neighbouring lake columns. */
	static Point supportedDonor(int lake, Point anchor, Point spill, int radius, Function<Point, Site> sample) {
		Point best = null;
		long distance = Long.MAX_VALUE;
		for (int dz = -radius; dz <= radius; dz++) {
			for (int dx = -radius; dx <= radius; dx++) {
				Point p = new Point(anchor.x() + dx, anchor.z() + dz);
				long squared = p.distanceSquared(anchor);
				if (squared > distance) continue;
				Site site = sample.apply(p);
				if (!site.eligible() || !site.wet() || site.lake() != lake) continue;
				for (int dir = 0; dir < 4; dir++) {
					Site neighbor = sample.apply(p.neighbor(dir));
					if (!neighbor.eligible() || !neighbor.wet() || neighbor.lake() != lake || neighbor.waterY() != site.waterY()) continue;
					if (best == null || squared < distance || p.distanceSquared(spill) < best.distanceSquared(spill)) {
						distance = squared;
						best = p;
					}
					break;
				}
			}
		}
		return best;
	}

	static boolean atSpill(Point p, Point spill) {
		return Math.abs((long) p.x() - spill.x()) <= 1 && Math.abs((long) p.z() - spill.z()) <= 1;
	}

	static boolean handoff(Point water, Point lip, Point spill) {
		return atSpill(water, spill) && atSpill(lip, spill)
			&& (water.equals(spill) || lip.distanceSquared(spill) < water.distanceSquared(spill));
	}

	static void aim(ChannelNetwork network, int source, int stream, Waypoint spill, Guide guide) {
		Stream parent = network.streams.get(stream);
		Waypoint bank = null;
		// Side channels and lake joins follow all node-bearing streams.
		for (int i = network.streams.size() - 1; i > stream; i--) {
			Stream arm = network.streams.get(i);
			if (arm.nodes.length != 0) break;
			if (owns(network, source, stream, i)) bank = nearer(arm, spill, guide.last.area(), bank);
		}
		if (bank == null && source < 0 && !RiverPieces.BENDS.on()) return;
		bank = nearer(parent, spill, guide.last.area(), bank);
		if (bank == null) return;

		// A bend towards the lake can cross several approach edges. Stop there instead of
		// following the old course through the water and doubling back to the new bank.
		double[] points = guide.points;
		int keep = 0;
		double best = Double.POSITIVE_INFINITY;
		for (int i = 0; i < guide.size; i += 4) {
			double dx = bank.x() - points[i], dz = bank.z() - points[i + 1];
			double distance = dx * dx + dz * dz;
			if (distance < best) {
				best = distance;
				keep = i + 4;
			}
		}
		if (keep > 4) {
			int i = keep - 4;
			double dx = points[i] - points[i - 4], dz = points[i + 1] - points[i - 3];
			if ((bank.x() - points[i]) * dx + (bank.z() - points[i + 1]) * dz <= 0) keep -= 4;
		}
		guide.size = keep;
		guide.last = bank;
	}

	private static Waypoint nearer(Stream river, Waypoint spill, double area, Waypoint bank) {
		double best = bank == null ? Double.POSITIVE_INFINITY : Math.hypot(bank.x() - spill.x(), bank.z() - spill.z());
		double bx = 0, bz = 0;
		boolean found = false;
		for (int i = 1; i < river.x.length; i++) {
			double dx = river.x[i] - river.x[i - 1], dz = river.z[i] - river.z[i - 1];
			double x = river.x[i - 1] - spill.x(), z = river.z[i - 1] - spill.z();
			double length2 = dx * dx + dz * dz;
			double t = length2 == 0 ? 0 : Math.clamp(-(x * dx + z * dz) / length2, 0, 1);
			x += t * dx;
			z += t * dz;
			double distance = Math.hypot(x, z);
			double width = river.width[i - 1] + t * (river.width[i] - river.width[i - 1]);
			// Aim one block inside the near bank even if the center lies beyond the join radius.
			double reach = Math.max(0, distance - Math.max(0, width * 0.5 - 1));
			if (reach >= best) continue;
			double scale = distance == 0 ? 0 : reach / distance;
			bx = spill.x() + scale * x;
			bz = spill.z() + scale * z;
			best = reach;
			found = true;
		}
		return found ? new Waypoint(bx, bz, area) : bank;
	}
}
