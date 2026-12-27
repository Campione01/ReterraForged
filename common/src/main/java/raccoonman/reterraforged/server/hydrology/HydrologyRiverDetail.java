package raccoonman.reterraforged.server.hydrology;

import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.RiverKind;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile.Segment;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;

/** The best visible native segments of one resident or passively decoded landmass. */
final class HydrologyRiverDetail {
	private static final int BLOCKS = HydrologyLimits.TILE_BLOCKS;
	private static final int MAX_INDEX_ENTRIES = 32_768;
	static final Comparator<Ranked> BEST_FIRST = Comparator.comparingInt(Ranked::order).reversed()
		.thenComparing(Comparator.comparingDouble(Ranked::lengthSquared).reversed())
		.thenComparing(Ranked::owner).thenComparingInt(Ranked::vertex);
	private static final Comparator<Ranked> TRUNK_FIRST = Comparator.comparing((Ranked ranked) -> ranked.segment().kind() != RiverKind.ACTIVE)
		.thenComparing(BEST_FIRST);

	record Ranked(String owner, int vertex, int order, double lengthSquared, Segment segment) {
	}

	record Contribution(List<Ranked> segments, @Nullable Ranked trunk) {
	}

	private final int originX, originZ;
	private final String owner;
	private final PriorityQueue<Ranked> best = newRanking();
	private @Nullable Ranked trunk;

	private HydrologyRiverDetail(HydrologyMapTile.Key key, String owner) {
		this.originX = key.originX();
		this.originZ = key.originZ();
		this.owner = owner;
	}

	static Contribution project(HydrologyMapTile.Key key, String owner, ChannelVectors vectors) {
		var detail = new HydrologyRiverDetail(key, owner);
		if (!detail.scanIndex(vectors)) {
			// In a dense tile the same native segment can fill many cells. Traverse each native segment
			// once to finish the query with bounded scratch memory, including segments near the end.
			detail = new HydrologyRiverDetail(key, owner);
			detail.scanVectors(vectors);
		}
		return new Contribution(List.copyOf(detail.best), detail.trunk);
	}

	static PriorityQueue<Ranked> newRanking() {
		return new PriorityQueue<>(BEST_FIRST.reversed());
	}

	static void offer(PriorityQueue<Ranked> best, Ranked segment) {
		if (best.size() == HydrologyLimits.MAX_RIVER_SEGMENTS) {
			if (BEST_FIRST.compare(segment, best.element()) >= 0) return;
			best.remove();
		}
		best.add(segment);
	}

	private boolean scanIndex(ChannelVectors vectors) {
		int minX = Math.max(0, cell(this.originX, vectors.indexOriginX));
		int maxX = Math.min(vectors.cellsX - 1, cell(this.originX + BLOCKS, vectors.indexOriginX));
		int minZ = Math.max(0, cell(this.originZ, vectors.indexOriginZ));
		int maxZ = Math.min(vectors.cellsZ - 1, cell(this.originZ + BLOCKS, vectors.indexOriginZ));
		if (minX > maxX || minZ > maxZ) return true;
		var seen = new IntOpenHashSet();
		int indexEntries = 0;
		for (int z = minZ; z <= maxZ; z++) {
			int row = z * vectors.cellsX;
			// Adjacent cells form one list range. An empty span needs only two offset reads.
			int start = vectors.cellStart[row + minX], end = vectors.cellStart[row + maxX + 1];
			if (end - start > MAX_INDEX_ENTRIES - indexEntries) return false;
			indexEntries += end - start;
			for (int at = start; at < end; at++) {
				int segment = vectors.cellSegment[at];
				if (seen.add(segment)) this.consider(vectors, segment, vectors.streamOf(segment));
			}
		}
		return true;
	}

	private void scanVectors(ChannelVectors vectors) {
		for (int stream = 0; stream < vectors.streamCount; stream++) {
			for (int vertex = vectors.start[stream]; vertex + 1 < vectors.start[stream + 1]; vertex++) {
				this.consider(vectors, vertex, stream);
			}
		}
	}

	private void consider(ChannelVectors vectors, int vertex, int stream) {
		Ranked clipped = this.clip(vectors, vertex, stream);
		if (clipped == null) return;
		offer(this.best, clipped);
		if (this.trunk == null || TRUNK_FIRST.compare(clipped, this.trunk) < 0) this.trunk = clipped;
	}

	private static int cell(int block, double origin) {
		return (int) Math.floor((block - origin) / ChannelVectors.INDEX_CELL);
	}

	private @Nullable Ranked clip(ChannelVectors vectors, int segment, int stream) {
		double x0 = (double) vectors.x[segment] - this.originX, z0 = (double) vectors.z[segment] - this.originZ;
		double x1 = (double) vectors.x[segment + 1] - this.originX, z1 = (double) vectors.z[segment + 1] - this.originZ;
		if (!(Double.isFinite(x0) && Double.isFinite(z0) && Double.isFinite(x1) && Double.isFinite(z1))) return null;
		double dx = x1 - x0, dz = z1 - z0;
		double from = 0, to = 1;
		if (dx == 0) {
			if (x0 < 0 || x0 > BLOCKS) return null;
		} else {
			double first = -x0 / dx, last = (BLOCKS - x0) / dx;
			from = Math.max(from, Math.min(first, last));
			to = Math.min(to, Math.max(first, last));
		}
		if (dz == 0) {
			if (z0 < 0 || z0 > BLOCKS) return null;
		} else {
			double first = -z0 / dz, last = (BLOCKS - z0) / dz;
			from = Math.max(from, Math.min(first, last));
			to = Math.min(to, Math.max(first, last));
		}
		if (from > to) return null;
		int startX = local(x0 + from * dx), startZ = local(z0 + from * dz);
		int endX = local(x0 + to * dx), endZ = local(z0 + to * dz);
		if (startX == endX && startZ == endZ) return null;
		int order = vectors.order[stream];
		RiverKind kind = vectors.kind == null ? RiverKind.ACTIVE : switch (vectors.kind[stream]) {
			case ChannelVectors.KIND_OPEN_BRANCH -> RiverKind.OPEN_BRANCH;
			case ChannelVectors.KIND_OXBOW -> RiverKind.OXBOW;
			case ChannelVectors.KIND_WETLAND -> RiverKind.WETLAND;
			// The network has no kind of its own for a dry river. Both are a bed without water.
			case ChannelVectors.KIND_PALEOCHANNEL, ChannelVectors.KIND_DRY_RIVER -> RiverKind.PALEOCHANNEL;
			default -> RiverKind.ACTIVE;
		};
		double fraction = to - from;
		return new Ranked(this.owner, segment, order, fraction * fraction * (dx * dx + dz * dz),
			new Segment(startX, startZ, endX, endZ, Math.clamp(order, 0, 255), kind));
	}

	private static int local(double block) {
		return (int) Math.clamp(Math.round(block), 0L, (long) BLOCKS);
	}
}
