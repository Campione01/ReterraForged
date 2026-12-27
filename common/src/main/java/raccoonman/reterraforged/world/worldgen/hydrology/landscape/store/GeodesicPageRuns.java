package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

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
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipStore.Page;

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

	private final Page page;
	/** The first point of the page, 16-GRID coordinates. */
	private final int minX, minZ;

	GeodesicPageRuns(long pageKey, Page page) {
		this.page = page;
		this.minX = HydrologyDomainDescriptor.unpackX(pageKey) * SIDE;
		this.minZ = HydrologyDomainDescriptor.unpackZ(pageKey) * SIDE;
	}

	/** How many bytes {@link #write} writes. */
	int bytes(int[] regionNumbers, int[] ownerNumbers) throws IOException {
		var count = new DataOutputStream(OutputStream.nullOutputStream());
		this.write(count, regionNumbers, ownerNumbers);
		return count.size();
	}

	/**
	 * @param regionNumbers the number in the file for each region of the page
	 * @param ownerNumbers likewise for the owners
	 */
	void write(DataOutputStream out, int[] regionNumbers, int[] ownerNumbers) throws IOException {
		Page page = this.page;
		if (page.region == null) return;
		for (int i = 0, written = 0; i < POINTS;) {
			int start = i, region = page.region[i], owner = page.owner[i];
			if (region < 0) {
				i++;
				continue;
			}
			boolean sourced = page.distance[i] >= 0;
			int detour = this.detour(i), stepX = this.stepX(i), stepZ = this.stepZ(i);
			do i++;
			while (i < POINTS && page.region[i] == region && page.owner[i] == owner && page.distance[i] >= 0 == sourced
				&& (!sourced || this.detour(i) == detour && this.stepX(i) == stepX && this.stepZ(i) == stepZ));
			writeVarInt(out, start - written); writeVarInt(out, i - start);
			writeVarInt(out, regionNumbers[region]); writeVarInt(out, owner < 0 ? 0 : ownerNumbers[owner] + 1);
			writeVarInt(out, sourced ? foldSign(detour) + 1 : 0);
			if (sourced) {
				writeVarInt(out, foldSign(stepX)); writeVarInt(out, foldSign(stepZ));
			}
			written = i;
		}
	}

	/**
	 * Reads up to the end of the input, which lies in memory, into the arrays of the page, which are allocated and empty.
	 *
	 * @param regions how many regions the page has
	 * @param owners how many owners the page has
	 * @throws IllegalArgumentException when these are not the runs of a page
	 */
	void read(DataInputStream input, int regions, int owners) throws IOException {
		Page page = this.page;
		for (int end = 0; input.available() > 0;) {
			int gap = readVarInt(input), points = readVarInt(input), region = readVarInt(input), owner = readVarInt(input) - 1, detour = readVarInt(input) - 1;
			int room = POINTS - end;
			if (gap < 0 || gap >= room || points < 1 || points > room - gap || region < 0 || region >= regions || owner < -1 || owner >= owners
				|| owner < 0 && detour != -1) {
				throw new IllegalArgumentException("Invalid run of an index page");
			}
			int start = end + gap;
			end = start + points;
			page.pointCount += points;
			Arrays.fill(page.region, start, end, region);
			Arrays.fill(page.owner, start, end, owner);
			if (detour != -1) this.readSources(start, end, unfoldSign(detour), unfoldSign(readVarInt(input)), unfoldSign(readVarInt(input)));
		}
	}

	private void readSources(int start, int end, int detour, int stepX, int stepZ) {
		for (int i = start; i < end; i++) {
			int x = this.x(i), z = this.z(i), sourceX = expected(x) + stepX, sourceZ = expected(z) + stepZ;
			int distance = steps(x, z, sourceX, sourceZ) + detour;
			if (!inWorld(sourceX) || !inWorld(sourceZ) || distance < 0 || distance >= MAX_DISTANCE) {
				throw new IllegalArgumentException("Invalid source or distance in an index page");
			}
			this.page.source[i] = HydrologyDomainDescriptor.pack(sourceX, sourceZ);
			this.page.distance[i] = distance;
		}
	}

	private int x(int point) { return this.minX + point % SIDE; }
	private int z(int point) { return this.minZ + point / SIDE; }
	private int sourceX(int point) { return HydrologyDomainDescriptor.unpackX(this.page.source[point]); }
	private int sourceZ(int point) { return HydrologyDomainDescriptor.unpackZ(this.page.source[point]); }
	private int stepX(int point) { return this.sourceX(point) - expected(this.x(point)); }
	private int stepZ(int point) { return this.sourceZ(point) - expected(this.z(point)); }
	/** How much farther it is to the source over LAND than along both axes. */
	private int detour(int point) { return this.page.distance[point] - steps(this.x(point), this.z(point), this.sourceX(point), this.sourceZ(point)); }

	/** The node of the 256-grid nearest to a coordinate of the 16-grid, the lower one of two. */
	private static int expected(int fine) { return Math.floorDiv(fine + RATIO / 2 - 1, RATIO); }
	private static int steps(int x, int z, int sourceX, int sourceZ) { return Math.abs(x - sourceX * RATIO) + Math.abs(z - sourceZ * RATIO); }
	/** Whether a coordinate of the 256-grid is an int in blocks. */
	private static boolean inWorld(int coarse) {
		return coarse >= Integer.MIN_VALUE / CoarseLandObservations.SPACING && coarse <= Integer.MAX_VALUE / CoarseLandObservations.SPACING;
	}
}
