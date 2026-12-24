package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.Comparator;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalCoast;

/** Bounding tree of represented coast segments. Box distances are lower bounds only. */
final class ShorelineIndex {
	private static final int HALF = CanonicalCoast.HALF;
	private final Node root;

	ShorelineIndex(long[] faces) {
		var segments = new Segment[faces.length];
		for (int i = 0; i < segments.length; i++) segments[i] = Segment.of(faces[i]);
		this.root = build(segments, 0, segments.length, 0);
	}

	long distanceSquared(long[] faces, long upperBound) {
		if (this.root == null) return upperBound;
		long least = upperBound;
		for (long face : faces) {
			least = this.root.nearest(Segment.of(face), least);
			if (least == 0) break;
		}
		return least;
	}

	private static Node build(Segment[] faces, int first, int end, int depth) {
		if (first == end) return null;
		Arrays.sort(faces, first, end, depth % 2 == 0 ? Comparator.comparingLong(Segment::minX) : Comparator.comparingLong(Segment::minZ));
		int mid = (first + end) >>> 1;
		Segment face = faces[mid];
		Node left = build(faces, first, mid, depth + 1), right = build(faces, mid + 1, end, depth + 1);
		Segment bounds = face;
		if (left != null) bounds = bounds.union(left.bounds);
		if (right != null) bounds = bounds.union(right.bounds);
		return new Node(face, bounds, left, right);
	}

	private record Node(Segment face, Segment bounds, Node left, Node right) {
		long nearest(Segment query, long best) {
			if (bounds.distance(query) >= best) return best;
			best = Math.min(best, face.distance(query));
			Node first = left, second = right;
			if (first == null || second != null && second.bounds.distance(query) < first.bounds.distance(query)) {
				first = right;
				second = left;
			}
			if (first != null) best = first.nearest(query, best);
			return second == null ? best : second.nearest(query, best);
		}
	}

	private record Segment(long minX, long minZ, long maxX, long maxZ) {
		static Segment of(long face) {
			long x = CanonicalCoast.x(face), z = CanonicalCoast.z(face);
			return CanonicalCoast.vertical(face) ? new Segment(x, z - HALF, x, z + HALF) : new Segment(x - HALF, z, x + HALF, z);
		}

		Segment union(Segment other) {
			return new Segment(Math.min(minX, other.minX), Math.min(minZ, other.minZ),
				Math.max(maxX, other.maxX), Math.max(maxZ, other.maxZ));
		}

		long distance(Segment other) {
			long dx = Math.max(0, Math.max(minX - other.maxX, other.minX - maxX));
			long dz = Math.max(0, Math.max(minZ - other.maxZ, other.minZ - maxZ));
			if (dx > 3_037_000_499L || dz > 3_037_000_499L) return Long.MAX_VALUE;
			long first = dx * dx, second = dz * dz;
			return first > Long.MAX_VALUE - second ? Long.MAX_VALUE : first + second;
		}
	}
}