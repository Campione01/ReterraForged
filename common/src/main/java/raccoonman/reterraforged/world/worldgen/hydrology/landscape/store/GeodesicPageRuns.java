package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles.arrayBytes;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec.foldSign;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec.readVarInt;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec.unfoldSign;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec.writeVarInt;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CoarseLandObservations;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;

/**
 * The points of an index page as runs. If all ground were LAND, the nearest source of a point would be the nearest node of the 256-grid, the lower
 * one of two equally near, and as far as the steps along both axes. Water changes both, over long stretches by the same amount. A run is as many
 * points behind each other, row after row, as share their region, their owner and that change.
 * <p>
 * Of a run are stored: how many points without LAND lie before it, its points, the number of its region, 0 without an owner or else the number of
 * that plus one, and 0 without a source or else the detour plus one and the steps in x and z from the expected source to the real one.
 */
final class GeodesicPageRuns {
	private static final int SIDE = GeodesicOwnershipStore.SIDE, POINTS = GeodesicOwnershipStore.POINTS;
	private static final int RATIO = CoarseLandObservations.SPACING / GeodesicLandRegion.FINE_SPACING;
	private static final int MAX_DISTANCE = CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes();

	// Each run occupies seven consecutive words. END is exclusive. DETOUR is the file code, zero without a source.
	private static final int START = 0, END = 1, REGION = 2, OWNER = 3, DETOUR = 4, STEP_X = 5, STEP_Z = 6, WORDS = 7;
	static final GeodesicPageRuns EMPTY = new GeodesicPageRuns(0, new int[0]);
	private final int minX, minZ;
	private final int[] data;
	private final int[] rows = new int[SIDE + 1];

	private GeodesicPageRuns(long pageKey, int[] data) {
		this.minX = HydrologyDomainDescriptor.unpackX(pageKey) * SIDE;
		this.minZ = HydrologyDomainDescriptor.unpackZ(pageKey) * SIDE;
		this.data = data;
		for (int row = 0, offset = 0; row <= SIDE; row++) {
			while (offset < data.length && data[offset + END] <= row * SIDE) offset += WORDS;
			this.rows[row] = offset;
		}
	}

	static long storage(int runs) {
		return runs == 0 ? 0L : arrayBytes(4L * WORDS * runs) + arrayBytes(4L * (SIDE + 1));
	}

	long storage() { return storage(this.data.length / WORDS); }

	/** An added point can start one run. A repeated point must have the same labels. */
	long mergedStorage(int points) {
		return storage(Math.min(POINTS, this.data.length / WORDS + points));
	}

	/** Five single-byte numbers suffice for a run. The trimmed copy can overlap its input. */
	static long readWorkspace(int remaining) {
		int runs = Math.min(POINTS, remaining / 5);
		return storage(runs) + arrayBytes(4L * WORDS * runs);
	}

	/** Offset of the containing run, or -1. The first run of the next row can straddle the boundary. */
	int find(int point) {
		int row = point / SIDE, low = this.rows[row], high = this.rows[row + 1];
		int[] data = this.data;
		if (low == data.length || data[low + START] > point) return -1;
		if (point < data[low + END]) return low;
		while (low < high) {
			int mid = low + ((high - low) / (2 * WORDS)) * WORDS;
			if (data[mid + END] <= point) low = mid + WORDS;
			else high = mid;
		}
		return low < data.length && data[low + START] <= point ? low : -1;
	}

	int regionAt(int run) { return this.data[run + REGION]; }
	int ownerAt(int run) { return this.data[run + OWNER]; }

	long source(int run, int point) {
		if (this.data[run + DETOUR] == 0) return 0L;
		return HydrologyDomainDescriptor.pack(expected(this.minX + point % SIDE) + this.data[run + STEP_X],
			expected(this.minZ + point / SIDE) + this.data[run + STEP_Z]);
	}

	int distance(int run, int point, long source) {
		int code = this.data[run + DETOUR];
		return code == 0 ? -1 : steps(this.minX + point % SIDE, this.minZ + point / SIDE,
			HydrologyDomainDescriptor.unpackX(source), HydrologyDomainDescriptor.unpackZ(source)) + unfoldSign(code - 1);
	}

	int bytes(int[] regionNumbers, int[] ownerNumbers) throws IOException {
		var count = new DataOutputStream(OutputStream.nullOutputStream());
		this.write(count, regionNumbers, ownerNumbers);
		return count.size();
	}

	void write(DataOutputStream out, int[] regionNumbers, int[] ownerNumbers) throws IOException {
		int[] data = this.data;
		for (int at = 0, written = 0; at < data.length; at += WORDS) {
			int start = data[at + START], owner = data[at + OWNER];
			writeVarInt(out, start - written);
			written = data[at + END];
			writeVarInt(out, written - start);
			writeVarInt(out, regionNumbers[data[at + REGION]]);
			writeVarInt(out, owner < 0 ? 0 : ownerNumbers[owner] + 1);
			writeVarInt(out, data[at + DETOUR]);
			if (data[at + DETOUR] != 0) {
				writeVarInt(out, foldSign(data[at + STEP_X]));
				writeVarInt(out, foldSign(data[at + STEP_Z]));
			}
		}
	}

	static GeodesicPageRuns read(long pageKey, DataInputStream input, int regions, int owners) throws IOException {
		int[] data = new int[WORDS * Math.min(POINTS, input.available() / 5)];
		int used = 0;
		for (int end = 0; input.available() > 0;) {
			int gap = readVarInt(input), points = readVarInt(input), region = readVarInt(input), owner = readVarInt(input) - 1, code = readVarInt(input);
			int room = POINTS - end;
			if (gap < 0 || gap >= room || points < 1 || points > room - gap || region < 0 || region >= regions || owner < -1 || owner >= owners
				|| owner < 0 && code != 0) {
				throw new IllegalArgumentException("Invalid run of an index page");
			}
			int start = end + gap;
			end = start + points;
			int stepX = 0, stepZ = 0;
			if (code != 0) {
				stepX = unfoldSign(readVarInt(input));
				stepZ = unfoldSign(readVarInt(input));
				validateSources(pageKey, start, end, unfoldSign(code - 1), stepX, stepZ);
			}
			used = append(data, used, start, end, region, owner, code, stepX, stepZ);
		}
		return new GeodesicPageRuns(pageKey, used == data.length ? data : Arrays.copyOf(data, used));
	}

	private static void validateSources(long pageKey, int start, int end, int detour, int stepX, int stepZ) {
		int minX = HydrologyDomainDescriptor.unpackX(pageKey) * SIDE, minZ = HydrologyDomainDescriptor.unpackZ(pageKey) * SIDE;
		for (int i = start; i < end; i++) {
			int x = minX + i % SIDE, z = minZ + i / SIDE, sourceX = expected(x) + stepX, sourceZ = expected(z) + stepZ;
			int distance = steps(x, z, sourceX, sourceZ) + detour;
			if (!inWorld(sourceX) || !inWorld(sourceZ) || distance < 0 || distance >= MAX_DISTANCE) {
				throw new IllegalArgumentException("Invalid source or distance in an index page");
			}
		}
	}

	private static int append(int[] data, int at, int start, int end, int region, int owner, int code, int stepX, int stepZ) {
		// Adjacent equivalent runs in an input file become one when the page is written.
		int last = at - WORDS;
		if (last >= 0 && data[last + END] == start && data[last + REGION] == region && data[last + OWNER] == owner
			&& data[last + DETOUR] == code && data[last + STEP_X] == stepX && data[last + STEP_Z] == stepZ) {
			data[last + END] = end;
			return at;
		}
		data[at + START] = start;
		data[at + END] = end;
		data[at + REGION] = region;
		data[at + OWNER] = owner;
		data[at + DETOUR] = code;
		data[at + STEP_X] = stepX;
		data[at + STEP_Z] = stepZ;
		return at + WORDS;
	}

	/** Only a merge or a legacy point table needs writable, expanded labels. */
	static final class Open {
		final int[] region = new int[POINTS], owner = new int[POINTS], distance = new int[POINTS];
		final long[] source = new long[POINTS];

		Open(GeodesicPageRuns runs) {
			Arrays.fill(this.region, -1);
			Arrays.fill(this.owner, -1);
			Arrays.fill(this.distance, -1);
			for (int at = 0; at < runs.data.length; at += WORDS) {
				int start = runs.data[at + START], end = runs.data[at + END];
				Arrays.fill(this.region, start, end, runs.regionAt(at));
				Arrays.fill(this.owner, start, end, runs.ownerAt(at));
				if (runs.data[at + DETOUR] == 0) continue;
				for (int i = start; i < end; i++) {
					this.source[i] = runs.source(at, i);
					this.distance[i] = runs.distance(at, i, this.source[i]);
				}
			}
		}

		GeodesicPageRuns pack(long pageKey) {
			int minX = HydrologyDomainDescriptor.unpackX(pageKey) * SIDE, minZ = HydrologyDomainDescriptor.unpackZ(pageKey) * SIDE;
			// Count before allocating. A full page of points may need only a single run.
			int[] data = new int[this.collect(minX, minZ, null)];
			this.collect(minX, minZ, data);
			return new GeodesicPageRuns(pageKey, data);
		}

		private int collect(int minX, int minZ, int[] data) {
			int used = 0, previous = -2, lastCode = 0, lastX = 0, lastZ = 0;
			for (int i = 0; i < POINTS; i++) {
				if (this.region[i] < 0) continue;
				int code = 0, stepX = 0, stepZ = 0;
				if (this.distance[i] >= 0) {
					int x = minX + i % SIDE, z = minZ + i / SIDE;
					int sx = HydrologyDomainDescriptor.unpackX(this.source[i]), sz = HydrologyDomainDescriptor.unpackZ(this.source[i]);
					code = foldSign(this.distance[i] - steps(x, z, sx, sz)) + 1;
					stepX = sx - expected(x);
					stepZ = sz - expected(z);
				}
				if (previous + 1 != i || this.region[previous] != this.region[i] || this.owner[previous] != this.owner[i]
					|| lastCode != code || lastX != stepX || lastZ != stepZ) {
					if (data != null) append(data, used, i, i + 1, this.region[i], this.owner[i], code, stepX, stepZ);
					used += WORDS;
					lastCode = code;
					lastX = stepX;
					lastZ = stepZ;
				} else if (data != null) data[used - WORDS + END] = i + 1;
				previous = i;
			}
			return used;
		}
	}

	/** The node of the 256-grid nearest to a coordinate of the 16-grid, the lower one of two. */
	private static int expected(int fine) { return Math.floorDiv(fine + RATIO / 2 - 1, RATIO); }
	private static int steps(int x, int z, int sourceX, int sourceZ) { return Math.abs(x - sourceX * RATIO) + Math.abs(z - sourceZ * RATIO); }
	/** Whether a coordinate of the 256-grid is an int in blocks. */
	private static boolean inWorld(int coarse) {
		return coarse >= Integer.MIN_VALUE / CoarseLandObservations.SPACING && coarse <= Integer.MAX_VALUE / CoarseLandObservations.SPACING;
	}
}
