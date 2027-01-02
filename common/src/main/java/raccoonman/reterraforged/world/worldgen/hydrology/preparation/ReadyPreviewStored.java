package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.List;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay.Island;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ShoreCurve;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverSection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** Provisional geometry directly from the already published rasters, vectors and block facts. */
final class ReadyPreviewStored {
	private final Island island;
	private final StoredForm.Header header;
	private final ChannelVectors vectors;
	private final double inverseSpacing;
	private final List<WetColumn> shore;

	ReadyPreviewStored(Island island) {
		this.island = island;
		this.header = island.reader().header();
		this.vectors = island.reader().vectors();
		this.inverseSpacing = 1.0 / this.header.spacing;
		var refined = island.reader().adaptiveFacts().lakeShore();
		this.shore = refined == null ? List.of() : refined.columns();
	}

	static final class Sample {
		private final BlockSample classification = new BlockSample();
		double height, correction, water, channelWidth;
		short columnClass;
		long glacier;
		WetKind wet;
		BlockFacts.Column column;
	}

	boolean gradedFills() { return this.header.read.gradedFills; }

	boolean readsColumn(int x, int z) {
		return this.vectors.table != null || this.header.read.lakeEnds || this.island.tiles() == null
			|| this.island.reader().unattachedAt(x, z);
	}

	// The caller has already selected this island. An exact run can extend beyond its raster.
	boolean sample(int x, int z, Sample out, double base, FilterMark.Divides divides) {
		var tiles = this.island.tiles();
		if (this.readsColumn(x, z)) return this.sampleInMemory(x, z, out, base, divides);

		double u = (x - this.header.originX) * this.inverseSpacing;
		double v = (z - this.header.originZ) * this.inverseSpacing;
		int iu = (int) Math.floor(u), iv = (int) Math.floor(v);
		if (iu < 0 || iv < 0 || iu >= this.header.width || iv >= this.header.height) return false;
		int tx = iu / StoredForm.TILE, tz = iv / StoredForm.TILE;
		var tile = tiles.tile(tx, tz);
		if (tile == null) return false;
		int ox = tx * StoredForm.TILE - StoredForm.APRON_LO;
		int oz = tz * StoredForm.TILE - StoredForm.APRON_LO;
		int nx = (int) Math.floor(u + 0.5), nz = (int) Math.floor(v + 0.5);
		int nearest = (nz - oz) * StoredForm.EDGE + nx - ox;
		int flags = tile.flags[nearest];
		if ((flags & StoredForm.OWNED) == 0) return false;

		int local = (iv - oz) * StoredForm.EDGE + iu - ox;
		int east = iu + 1 < this.header.width ? 1 : 0;
		int south = iv + 1 < this.header.height ? StoredForm.EDGE : 0;
		double fu = u - iu, fv = v - iv;
		out.height = tile.zFinal == null ? Double.NaN
			: bilinear(tile.zFinal, local, east, south, fu, fv) * StoredForm.Z_QUANTUM;
		double dz = bilinear(tile.dz, local, east, south, fu, fv);
		if (tile.beltCorrection != null) dz += bilinear(tile.beltCorrection, local, east, south, fu, fv);
		out.correction = dz * StoredForm.DZ_QUANTUM;
		if (this.header.read.confinedTerrainWrites) out.correction *= support(tile, nearest, u - nx, v - nz);

		out.water = out.channelWidth = Double.NaN;
		out.wet = WetKind.DRY;
		var wetShore = this.shoreAt(x, z);
		double lake = this.lakeLevel(tile, local, east, south, fu, fv);
		if (wetShore != null) {
			out.height = wetShore.bed();
			out.water = wetShore.level();
			out.wet = WetKind.LAKE;
		} else if (Double.isFinite(lake)) {
			out.water = lake;
			out.wet = WetKind.LAKE;
		} else if (!this.channelAt(x, z, out) && (flags & StoredForm.OCEAN) != 0) {
			out.water = this.header.seaLevel;
			out.wet = WetKind.SEA;
		}
		return this.applyColumn(x, z, out);
	}

	private boolean sampleInMemory(int x, int z, Sample out, double base, FilterMark.Divides divides) {
		var point = out.classification;
		var reader = this.island.reader();
		// Geometry already has the incoming height. Only a joined tip without it needs a terrain lookup.
		boolean geometry = Double.isFinite(base);
		reader.sampleForPlacement(x, z, geometry ? base : PreviewProjection.flowBase(reader, x, z), point,
			false, this.island.rills(), geometry ? FilterMark.Divide.NONE : divides);
		if (!point.owned) return false;
		out.water = point.water;
		out.height = Double.NaN;
		out.correction = point.absolute ? 0.0 : point.correction;
		out.channelWidth = point.channelWidth;
		out.wet = Double.isFinite(point.water) ? switch (point.landform) {
			case BlockSample.CHANNEL -> WetKind.RIVER;
			case BlockSample.DELTA_ARM -> WetKind.RIVER;
			case BlockSample.LAKE -> WetKind.LAKE;
			case BlockSample.SEA -> WetKind.SEA;
			case BlockSample.OPEN_BRANCH -> WetKind.OPEN_BRANCH;
			case BlockSample.OXBOW -> WetKind.OXBOW;
			case BlockSample.WETLAND -> WetKind.WETLAND;
			default -> WetKind.DRY;
		} : WetKind.DRY;
		out.column = point.exactColumn != null && point.exactColumn.overridesPlacement() ? point.exactColumn : null;
		out.columnClass = point.columnClass;
		if (point.absolute || out.column != null || geometry) out.height = point.height;
		else if (out.wet != WetKind.SEA) out.height = point.bed;
		out.glacier = this.island.reader().previewIce(x, z, point);
		if (out.glacier != 0) {
			out.height = GlacierIce.roof(out.glacier);
			out.correction = 0;
		}
		return true;
	}

	RillPlan.Column placedRill(int x, int z, Sample out) {
		var plan = this.island.rills();
		if (this.readsColumn(x, z)) return out.classification.placedRill(plan, x, z);
		// The legacy raster path has no BlockSample. As in placedRill, inland water wins over the plan.
		return plan.isRiverColumnPlan() && (out.wet == WetKind.DRY || out.wet == WetKind.SEA) ? plan.at(x, z) : null;
	}

	private boolean applyColumn(int x, int z, Sample out) {
		var column = this.island.reader().adaptiveFacts().blockFacts().column(x, z);
		out.column = column != null && column.overridesPlacement() ? column : null;
		if (out.column != null) {
			out.height = column.solidTopY();
			out.water = column.waterTopY() == Round6Contracts.NO_Y ? Double.NaN : column.waterTopY();
			out.wet = column.wet();
		}
		return true;
	}

	/**
	 * Lays the river deltas over a sampled column by the rule of the reader.
	 *
	 * @param height ground in blocks, NaN when unknown; below unknown ground only water is known to be sea
	 * @param water  water surface in blocks, NaN when dry
	 * @return whether a delta changed the column; only then height, water, width and wet kind of {@code out} are set
	 */
	boolean applyDelta(int x, int z, double height, double water, Sample out) {
		if (this.vectors.deltas == null || this.readsColumn(x, z)) return false;
		if (!Double.isFinite(height)) {
			if (!Double.isFinite(water)) return false;
			// Compare a wet legacy delta with a lower bound. Only the delta's own height can leave this method.
			height = -1.0e6;
		}
		var point = out.classification;
		point.owned = true;
		point.landform = BlockSample.NONE;
		point.height = height;
		point.water = water;
		this.vectors.deltas.apply(x, z, height, this.header.seaLevel, point);
		if (point.landform == BlockSample.NONE && point.height == height) return false;
		out.height = point.height;
		out.water = point.water;
		out.channelWidth = point.landform == BlockSample.DELTA_ARM ? point.channelWidth : Double.NaN;
		out.wet = point.landform == BlockSample.DELTA_ARM ? WetKind.RIVER : Double.isFinite(point.water) ? WetKind.SEA : WetKind.DRY;
		return true;
	}

	private WetColumn shoreAt(int x, int z) {
		int low = 0, high = this.shore.size() - 1;
		while (low <= high) {
			int mid = (low + high) >>> 1;
			var column = this.shore.get(mid);
			if (column.x() == x && column.z() == z) return column;
			if (column.x() < x || column.x() == x && column.z() < z) low = mid + 1;
			else high = mid - 1;
		}
		return null;
	}

	private boolean channelAt(int x, int z, Sample out) {
		var v = this.vectors;
		int cx = (int) Math.floor((x - v.indexOriginX) / ChannelVectors.INDEX_CELL);
		int cz = (int) Math.floor((z - v.indexOriginZ) / ChannelVectors.INDEX_CELL);
		if (cx < 0 || cz < 0 || cx >= v.cellsX || cz >= v.cellsZ) return false;
		int cell = cz * v.cellsX + cx;
		double nearest = 1.0;
		for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
			int segment = v.cellSegment[k];
			int stream = v.kind == null ? -1 : v.streamOf(segment);
			byte kind = stream < 0 ? ChannelVectors.KIND_ACTIVE : v.kind[stream];
			if (stream >= 0 && v.isDry(stream)) continue;
			double dx = v.x[segment] - x, dz = v.z[segment] - z;
			double ex = v.x[segment + 1] - v.x[segment], ez = v.z[segment + 1] - v.z[segment];
			double length = ex * ex + ez * ez;
			double t = length == 0 ? 0 : Math.clamp(-(dx * ex + dz * ez) / length, 0.0, 1.0);
			double px = dx + t * ex, pz = dz + t * ez;
			double width = RiverSection.width(v, segment, t);
			double half = RiverSection.halfWidth(width, this.header.read.minHalfWidth);
			double distance = (px * px + pz * pz) / (half * half);
			if (!(distance < nearest)) continue;
			nearest = distance;
			out.water = v.water[segment] + t * (v.water[segment + 1] - v.water[segment]);
			out.channelWidth = width;
			out.wet = switch (kind) {
				case ChannelVectors.KIND_OXBOW -> WetKind.OXBOW;
				case ChannelVectors.KIND_WETLAND -> WetKind.WETLAND;
				case ChannelVectors.KIND_OPEN_BRANCH -> WetKind.OPEN_BRANCH;
				default -> WetKind.RIVER;
			};
		}
		return nearest < 1.0;
	}

	private double lakeLevel(StoredForm.Tile tile, int index, int east, int south, double u, double v) {
		if (tile.lake == null) return Double.NaN;
		int lake = 0;
		double best = Double.POSITIVE_INFINITY;
		for (int i = 0; i < 4; i++) {
			int corner = index + (i & 1) * east + (i >> 1) * south;
			if ((tile.flags[corner] & StoredForm.LAKE) == 0 || tile.lake[corner] == 0) continue;
			double du = (i & 1) - u, dv = (i >> 1) - v;
			double distance = du * du + dv * dv;
			if (distance < best) {
				lake = tile.lake[corner];
				best = distance;
			}
		}
		if (lake == 0) return Double.NaN;
		double level = this.vectors.lakeLevel[lake - 1];
		double north = lakeDepth(tile, index, lake, level) * (1.0 - u) + lakeDepth(tile, index + east, lake, level) * u;
		double below = lakeDepth(tile, index + south, lake, level) * (1.0 - u) + lakeDepth(tile, index + south + east, lake, level) * u;
		return north * (1.0 - v) + below * v < 0.0 ? level : Double.NaN;
	}

	private double lakeDepth(StoredForm.Tile tile, int index, int lake, double level) {
		return ShoreCurve.corner(tile, index, lake - 1, level, this.header.read.floorShore);
	}

	private static double bilinear(short[] raster, int index, int east, int south, double u, double v) {
		double north = raster[index] + u * (raster[index + east] - raster[index]);
		int row = index + south;
		double below = raster[row] + u * (raster[row + east] - raster[row]);
		return north + v * (below - north);
	}

	private static boolean writable(StoredForm.Tile tile, int index) {
		return (tile.flags[index] & StoredForm.OCEAN) != 0
			|| tile.flags2 != null && (tile.flags2[index] & StoredForm.WRITE_SUPPORT) != 0;
	}

	private static double support(StoredForm.Tile tile, int nearest, double dx, double dz) {
		if (!writable(tile, nearest)) return 0.0;
		int acrossX = dx < 0.0 ? -1 : 1;
		int acrossZ = dz < 0.0 ? -StoredForm.EDGE : StoredForm.EDGE;
		double x = 2.0 * Math.abs(dx), z = 2.0 * Math.abs(dz);
		double weight = writable(tile, nearest + acrossX) ? 1.0 : 1.0 - x;
		if (!writable(tile, nearest + acrossZ)) weight = Math.min(weight, 1.0 - z);
		if (!writable(tile, nearest + acrossX + acrossZ)) weight = Math.min(weight, 1.0 - x * z);
		return weight;
	}
}
