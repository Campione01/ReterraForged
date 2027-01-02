package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FilterMark;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TileSource;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.WaterFootprint;

/**
 * How strongly one preview pixel shows REALISTIC water, from 0 (not at all) to 1 (the water colour), the way a map generalises
 * its rivers. Close in, where a pixel spans at most one lattice spacing, a pixel is water when any of its blocks holds water.
 * Further out a channel shows by its wetted width against the pixel: from a third of a pixel ({@link #GAIN}) it shows fully,
 * narrower ones fade and those under a fifteenth of a pixel ({@link #HIDDEN} / GAIN) are left out, so the trunks stand out over
 * their tributaries as they do in the world; a stronger one is drawn wider, by the square root of its strength in pixels, until its
 * own width is wider still. A channel shows at the widest it has been from its source and at least as wide as the tributaries
 * that joined it ({@link #shownWidths}), so a river that narrows through a gorge or a confined reach keeps its strength instead
 * of fading out and back in along its course. Lakes show by the share of the pixel's lattice nodes they cover, without the reach
 * the read layer's footprint adds around them.
 */
final class PreviewWaterShade implements FluvialResult.PreviewWater {
	/** A channel shows fully once its width is this share of the pixel's inverse: width * GAIN >= pixel. */
	static final double GAIN = 3.0;
	/** Strength (GAIN * width / pixel) under which a channel is left out at this zoom. */
	static final double HIDDEN = 0.2;
	/** The share of a pixel's lattice nodes a lake must cover to show fully; less fades. */
	static final double LAKE_FULL = 0.5;

	private final List<RealisticFluvialOverlay.Island> islands;
	private final RealisticFluvialOverlay.IslandOwners owners;
	// Each island's raster tiles for its lake nodes; null where only the read layer's footprint answers.
	private final List<TileSource> tiles;
	private final Runnable checkCurrent;
	private final LongConsumer spend;
	private final FilterMark.Divides divides;
	private final WaterFootprint footprint = new WaterFootprint();
	private final BlockSample sample = new BlockSample();
	// Per island: its dry segments, and the channels drawn wider than one pixel at the step of the last call.
	private final List<IslandCache> caches = new ArrayList<>();

	PreviewWaterShade(List<RealisticFluvialOverlay.Island> islands, Runnable checkCurrent, LongConsumer spend) {
		this(islands, checkCurrent, spend, FilterMark.Divide.NONE);
	}

	PreviewWaterShade(List<RealisticFluvialOverlay.Island> islands, Runnable checkCurrent, LongConsumer spend, FilterMark.Divides divides) {
		this(islands, islands.stream().map(island -> (TileSource) island.tiles()).toList(), checkCurrent, spend, divides);
	}

	PreviewWaterShade(List<RealisticFluvialOverlay.Island> islands, List<TileSource> tiles, Runnable checkCurrent, LongConsumer spend) {
		this(islands, tiles, checkCurrent, spend, FilterMark.Divide.NONE);
	}

	private PreviewWaterShade(List<RealisticFluvialOverlay.Island> islands, List<TileSource> tiles, Runnable checkCurrent, LongConsumer spend,
			FilterMark.Divides divides) {
		this.divides = divides;
		if (tiles.size() != islands.size()) throw new IllegalArgumentException("One tile source per island");
		this.islands = islands;
		this.owners = new RealisticFluvialOverlay.IslandOwners(islands);
		this.tiles = tiles;
		this.checkCurrent = checkCurrent;
		this.spend = spend;
	}

	@Override
	public boolean water(float step, int minX, int minZ, int maxX, int maxZ) {
		return this.shade(step, minX, minZ, maxX, maxZ) > 0.0F;
	}

	@Override
	public float shade(float step, int minX, int minZ, int maxX, int maxZ) {
		float shade = 0.0F;
		for (int i = 0; i < this.islands.size(); i++) {
			this.checkCurrent.run();
			var island = this.islands.get(i);
			FluvialReader reader = island.reader();
			if (step <= reader.header().spacing) {
				if (!overlaps(island, minX, minZ, maxX, maxZ)) continue;
				if (this.exact(i, reader, Math.max(minX, island.minX()), Math.max(minZ, island.minZ()),
					Math.min(maxX, island.maxX()), Math.min(maxZ, island.maxZ()))) return 1.0F;
			} else {
				shade = Math.max(shade, this.coarse(i, island, step, minX, minZ, maxX, maxZ));
				if (shade >= 1.0F) return 1.0F;
			}
		}
		return shade;
	}

	/** Strength of a channel of this wetted width at this pixel size: 1 shows fully, under {@link #HIDDEN} not at all. */
	static double strength(double width, double step) {
		return GAIN * width / step;
	}

	/** How much of the water colour a channel of this strength gets. */
	static float channelShade(double strength) {
		if (!(strength >= HIDDEN)) return 0.0F;
		return (float) Math.min(1.0, (strength - HIDDEN) / (1.0 - HIDDEN));
	}

	/** The width a channel is drawn at, in blocks: at least one pixel, the square root of its strength in pixels, or its own width. */
	static double drawnWidth(double width, double step) {
		return Math.max(width, step * Math.max(1.0, Math.sqrt(strength(width, step))));
	}

	/** How much of the water colour a lake covering this share of the pixel's nodes gets. */
	static float lakeShade(double share) {
		return (float) Math.max(0.0, Math.min(1.0, share / LAKE_FULL));
	}

	private float coarse(int islandIndex, RealisticFluvialOverlay.Island island, float step, int minX, int minZ, int maxX, int maxZ) {
		FluvialReader reader = island.reader();
		float shade = 0.0F;
		if (overlaps(island, minX, minZ, maxX, maxZ)) {
			shade = this.lakes(island, this.tiles.get(islandIndex), minX, minZ, maxX, maxZ);
			if (shade >= 1.0F) return shade;
			shade = Math.max(shade, this.crossing(reader, this.cache(islandIndex, island), step, minX, minZ, maxX, maxZ));
		}
		return Math.max(shade, this.cache(islandIndex, island).wide(step, this).shade(this, 0.5 * (minX + maxX + 1), 0.5 * (minZ + maxZ + 1)));
	}

	// The lake nodes among the lattice nodes inside the pixel; without the raster tiles, the footprint's conservative answer.
	private float lakes(RealisticFluvialOverlay.Island island, TileSource tiles, int minX, int minZ, int maxX, int maxZ) {
		FluvialReader reader = island.reader();
		if (tiles == null) {
			var h = reader.header();
			long columns = Math.min(h.width, (long) Math.ceil(((long) maxX - minX) / h.spacing) + 4);
			long rows = Math.min(h.height, (long) Math.ceil(((long) maxZ - minZ) / h.spacing) + 4);
			this.spend.accept(2 * columns * rows); // ownership lattice and the lake search including its halo
			this.checkCurrent.run();
			reader.footprint(minX, minZ, maxX, maxZ, this.footprint);
			return this.footprint.lake ? 1.0F : 0.0F;
		}
		var h = reader.header();
		ChannelVectors v = reader.vectors();
		int i0 = Math.max(0, (int) Math.ceil((minX - h.originX) / h.spacing));
		int i1 = Math.min(h.width - 1, (int) Math.floor((maxX + 1 - h.originX) / h.spacing - 1e-9));
		int j0 = Math.max(0, (int) Math.ceil((minZ - h.originZ) / h.spacing));
		int j1 = Math.min(h.height - 1, (int) Math.floor((maxZ + 1 - h.originZ) / h.spacing - 1e-9));
		if (i0 > i1 || j0 > j1) {
			// A pixel between nodes takes the node nearest its centre.
			int i = (int) Math.round((0.5 * (minX + maxX + 1) - h.originX) / h.spacing);
			int j = (int) Math.round((0.5 * (minZ + maxZ + 1) - h.originZ) / h.spacing);
			if (i < 0 || i >= h.width || j < 0 || j >= h.height) return 0.0F;
			i0 = i1 = i;
			j0 = j1 = j;
		}
		long nodes = (long) (i1 - i0 + 1) * (j1 - j0 + 1);
		this.spend.accept(nodes);
		int lake = 0;
		for (int j = j0; j <= j1; j++) {
			this.checkCurrent.run();
			for (int i = i0; i <= i1; i++) {
				StoredForm.Tile t = tiles.tile(i / StoredForm.TILE, j / StoredForm.TILE);
				if (t == null || t.lake == null) continue;
				int e = (j - (t.tz * StoredForm.TILE - StoredForm.APRON_LO)) * StoredForm.EDGE + (i - (t.tx * StoredForm.TILE - StoredForm.APRON_LO));
				if ((t.flags[e] & StoredForm.LAKE) != 0 && t.lake[e] != 0 && !Float.isNaN(v.lakeLevel[t.lake[e] - 1])) lake++;
			}
		}
		return lakeShade(lake / (double) nodes);
	}

	// Channels whose centre line passes through the pixel, each at the shade its shown width earns at this step.
	private float crossing(FluvialReader reader, IslandCache cache, float step, int minX, int minZ, int maxX, int maxZ) {
		ChannelVectors v = reader.vectors();
		boolean[] dry = cache.dry;
		float[] shown = cache.shown;
		int x0 = Math.max(0, indexCell(minX, v.indexOriginX)), x1 = Math.min(v.cellsX - 1, indexCell(maxX, v.indexOriginX));
		int z0 = Math.max(0, indexCell(minZ, v.indexOriginZ)), z1 = Math.min(v.cellsZ - 1, indexCell(maxZ, v.indexOriginZ));
		float shade = 0.0F;
		for (int z = z0; z <= z1; z++) {
			this.checkCurrent.run();
			for (int x = x0; x <= x1; x++) {
				int cell = z * v.cellsX + x;
				this.spend.accept(1L + v.cellStart[cell + 1] - v.cellStart[cell]);
				for (int k = v.cellStart[cell]; k < v.cellStart[cell + 1]; k++) {
					int q = v.cellSegment[k];
					if (dry != null && dry[q]) continue;
					float s = channelShade(strength(Math.max(shown[q], shown[q + 1]), step));
					if (s <= shade) continue;
					if (segmentToBox(v.x[q], v.z[q], v.x[q + 1], v.z[q + 1], minX, minZ, maxX + 1, maxZ + 1) == 0.0) {
						shade = s;
						if (shade >= 1.0F) return shade;
					}
				}
			}
		}
		return shade;
	}

	private boolean exact(int islandIndex, FluvialReader reader, int minX, int minZ, int maxX, int maxZ) {
		var plan = this.islands.get(islandIndex).rills();
		for (long z = minZ; z <= maxZ; z++) {
			for (long x = minX; x <= maxX; x++) {
				this.checkCurrent.run();
				int bx = (int) x, bz = (int) z;
				this.spend.accept(1L + indexedSegments(reader.vectors(), bx, bz));
				reader.sampleForPlacement(bx, bz, PreviewProjection.flowBase(reader, bx, bz), this.sample, false, plan, this.divides);
				var rill = this.sample.placedRill(plan, bx, bz);
				boolean wet = rill != null ? rill.isWet() : FluvialLandform.holdsWater(RealisticFluvialOverlay.landform(this.sample));
				if (wet && !this.otherOwner(islandIndex, bx, bz)) return true;
			}
		}
		return false;
	}

	private boolean otherOwner(int islandIndex, int x, int z) {
		int exact = this.owners.unattachedIndexAt(x, z);
		if (exact >= 0) return exact != islandIndex;
		for (int i = 0; i < islandIndex; i++) {
			var earlier = this.islands.get(i);
			if (x >= earlier.minX() && x <= earlier.maxX() && z >= earlier.minZ() && z <= earlier.maxZ()) {
				this.checkCurrent.run();
				this.spend.accept(1);
				if (earlier.reader().owned(x, z)) return true;
			}
		}
		return false;
	}

	private IslandCache cache(int islandIndex, RealisticFluvialOverlay.Island island) {
		while (this.caches.size() <= islandIndex) {
			this.caches.add(null);
		}
		IslandCache cache = this.caches.get(islandIndex);
		if (cache == null) {
			ChannelVectors vectors = island.reader().vectors();
			this.spend.accept(1L + vectors.streamCount + vectors.x.length);
			boolean[] dry = dry(vectors, this.checkCurrent);
			cache = new IslandCache(vectors, dry, shownWidths(vectors, dry, this.checkCurrent));
			this.caches.set(islandIndex, cache);
		}
		return cache;
	}

	private static final class IslandCache {
		private final ChannelVectors vectors;
		private final boolean[] dry;
		private final float[] shown;
		private float wideStep = Float.NaN;
		private WideIndex wide;

		private IslandCache(ChannelVectors vectors, boolean[] dry, float[] shown) {
			this.vectors = vectors;
			this.dry = dry;
			this.shown = shown;
		}

		WideIndex wide(float step, PreviewWaterShade owner) {
			if (step != this.wideStep || this.wide == null) {
				this.wide = WideIndex.of(this.vectors, this.dry, this.shown, step, owner.checkCurrent, owner.spend);
				this.wideStep = step;
			}
			return this.wide;
		}
	}

	// The segments drawn wider than one pixel at one step, bucketed in a grid of WIDE_CELLS pixels grown by their drawn half width.
	private static final class WideIndex {
		private static final int WIDE_CELLS = 8;
		private static final WideIndex NONE = new WideIndex(null, new int[0], new float[0], new float[0], 0, 0, 0, 0, 1.0, new int[1], new int[0]);

		private final ChannelVectors vectors;
		private final int[] segment;
		private final float[] half;
		private final float[] shade;
		private final double originX;
		private final double originZ;
		private final int cellsX;
		private final int cellsZ;
		private final double cell;
		private final int[] cellStart;
		private final int[] cellEntry;

		private WideIndex(ChannelVectors vectors, int[] segment, float[] half, float[] shade, double originX, double originZ, int cellsX, int cellsZ,
			double cell, int[] cellStart, int[] cellEntry) {
			this.vectors = vectors;
			this.segment = segment;
			this.half = half;
			this.shade = shade;
			this.originX = originX;
			this.originZ = originZ;
			this.cellsX = cellsX;
			this.cellsZ = cellsZ;
			this.cell = cell;
			this.cellStart = cellStart;
			this.cellEntry = cellEntry;
		}

		static WideIndex of(ChannelVectors v, boolean[] dry, float[] shown, float step, Runnable checkCurrent, LongConsumer spend) {
			List<Integer> segments = new ArrayList<>();
			List<Float> halves = new ArrayList<>();
			List<Float> shades = new ArrayList<>();
			double minX = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
			for (int s = 0; s < v.streamCount; s++) {
				checkCurrent.run();
				spend.accept(1L + v.start[s + 1] - v.start[s]);
				for (int q = v.start[s]; q + 1 < v.start[s + 1]; q++) {
					if (dry != null && dry[q]) continue;
					double width = Math.max(shown[q], shown[q + 1]);
					double drawn = drawnWidth(width, step);
					if (drawn <= step) continue;
					segments.add(q);
					halves.add((float) (0.5 * drawn));
					shades.add(channelShade(strength(width, step)));
					minX = Math.min(minX, Math.min(v.x[q], v.x[q + 1]) - 0.5 * drawn);
					minZ = Math.min(minZ, Math.min(v.z[q], v.z[q + 1]) - 0.5 * drawn);
					maxX = Math.max(maxX, Math.max(v.x[q], v.x[q + 1]) + 0.5 * drawn);
					maxZ = Math.max(maxZ, Math.max(v.z[q], v.z[q + 1]) + 0.5 * drawn);
				}
			}
			if (segments.isEmpty()) return NONE;
			double cell = WIDE_CELLS * (double) step;
			int cellsX = Math.max(1, (int) Math.ceil((maxX - minX) / cell));
			int cellsZ = Math.max(1, (int) Math.ceil((maxZ - minZ) / cell));
			int[] counts = new int[cellsX * cellsZ + 1];
			List<int[]> spans = new ArrayList<>(segments.size());
			for (int n = 0; n < segments.size(); n++) {
				int q = segments.get(n);
				double h = halves.get(n);
				int a = clamp((int) Math.floor((Math.min(v.x[q], v.x[q + 1]) - h - minX) / cell), cellsX);
				int b = clamp((int) Math.floor((Math.max(v.x[q], v.x[q + 1]) + h - minX) / cell), cellsX);
				int c = clamp((int) Math.floor((Math.min(v.z[q], v.z[q + 1]) - h - minZ) / cell), cellsZ);
				int d = clamp((int) Math.floor((Math.max(v.z[q], v.z[q + 1]) + h - minZ) / cell), cellsZ);
				spans.add(new int[] { a, b, c, d });
				for (int z = c; z <= d; z++) {
					for (int x = a; x <= b; x++) counts[z * cellsX + x + 1]++;
				}
			}
			for (int i = 1; i < counts.length; i++) counts[i] += counts[i - 1];
			int[] fill = counts.clone();
			int[] entries = new int[counts[counts.length - 1]];
			for (int n = 0; n < spans.size(); n++) {
				int[] span = spans.get(n);
				for (int z = span[2]; z <= span[3]; z++) {
					for (int x = span[0]; x <= span[1]; x++) entries[fill[z * cellsX + x]++] = n;
				}
			}
			spend.accept(entries.length);
			int[] segment = segments.stream().mapToInt(Integer::intValue).toArray();
			float[] half = new float[halves.size()];
			float[] shade = new float[shades.size()];
			for (int n = 0; n < half.length; n++) {
				half[n] = halves.get(n);
				shade[n] = shades.get(n);
			}
			return new WideIndex(v, segment, half, shade, minX, minZ, cellsX, cellsZ, cell, counts, entries);
		}

		private static int clamp(int value, int cells) {
			return Math.max(0, Math.min(cells - 1, value));
		}

		// The strongest wide channel whose drawn band covers the pixel centre.
		float shade(PreviewWaterShade owner, double x, double z) {
			if (this.segment.length == 0) return 0.0F;
			int cx = (int) Math.floor((x - this.originX) / this.cell), cz = (int) Math.floor((z - this.originZ) / this.cell);
			if (cx < 0 || cx >= this.cellsX || cz < 0 || cz >= this.cellsZ) return 0.0F;
			int c = cz * this.cellsX + cx;
			owner.spend.accept(1L + this.cellStart[c + 1] - this.cellStart[c]);
			float best = 0.0F;
			for (int k = this.cellStart[c]; k < this.cellStart[c + 1]; k++) {
				int n = this.cellEntry[k];
				if (this.shade[n] <= best) continue;
				int q = this.segment[n];
				ChannelVectors v = this.vectors;
				if (pointToSegment(x, z, v.x[q], v.z[q], v.x[q + 1], v.z[q + 1]) < this.half[n]) best = this.shade[n];
			}
			return best;
		}
	}

	static boolean[] dry(ChannelVectors v) {
		return dry(v, () -> {});
	}

	static boolean[] dry(ChannelVectors v, Runnable checkCurrent) {
		if (v.kind == null) return null;
		boolean[] dry = null;
		for (int s = 0; s < v.streamCount; s++) {
			if ((s & 255) == 0) checkCurrent.run();
			if (v.isDry(s)) {
				if (dry == null) dry = new boolean[v.x.length];
				for (int q = v.start[s]; q < v.start[s + 1]; q++) {
					if ((q & 255) == 0) checkCurrent.run();
					dry[q] = true;
				}
			}
		}
		return dry;
	}

	/**
	 * The width each vertex shows at: the widest its stream has been from the source down to it, and no narrower than an active
	 * tributary that ended on the stream at or above it. Streams run upstream to downstream, so the shown width never falls
	 * downstream along a stream or across a join; a stream whose receiver could not be ordered first keeps its own running maximum.
	 */
	static float[] shownWidths(ChannelVectors v, boolean[] dry) {
		return shownWidths(v, dry, () -> {});
	}

	static float[] shownWidths(ChannelVectors v, boolean[] dry, Runnable checkCurrent) {
		float[] shown = v.width.clone();
		int[] joinVertex = new int[v.streamCount];
		int[] pending = new int[v.streamCount];
		for (int s = 0; s < v.streamCount; s++) {
			if ((s & 255) == 0) checkCurrent.run();
			joinVertex[s] = feeds(v, dry, s) ? joinVertex(v, s, checkCurrent) : -1;
			if (joinVertex[s] >= 0) pending[v.receiving[s]]++;
		}
		// What the tributaries ending on a vertex bring to it, filled as they finish.
		float[] inflow = new float[v.x.length];
		boolean[] done = new boolean[v.streamCount];
		int[] queue = new int[v.streamCount];
		int head = 0, tail = 0;
		for (int s = 0; s < v.streamCount; s++) {
			if ((s & 255) == 0) checkCurrent.run();
			if (pending[s] == 0) queue[tail++] = s;
		}
		while (head < tail) {
			if ((head & 255) == 0) checkCurrent.run();
			int s = queue[head++];
			runningMaximum(v, shown, inflow, s, checkCurrent);
			done[s] = true;
			if (joinVertex[s] >= 0) {
				int q = joinVertex[s];
				inflow[q] = Math.max(inflow[q], shown[v.start[s + 1] - 1]);
				if (--pending[v.receiving[s]] == 0) queue[tail++] = v.receiving[s];
			}
		}
		for (int s = 0; s < v.streamCount; s++) {
			if ((s & 255) == 0) checkCurrent.run();
			if (!done[s]) runningMaximum(v, shown, inflow, s, checkCurrent);
		}
		return shown;
	}

	private static void runningMaximum(ChannelVectors v, float[] shown, float[] inflow, int s, Runnable checkCurrent) {
		float widest = 0.0F;
		for (int q = v.start[s]; q < v.start[s + 1]; q++) {
			if ((q & 255) == 0) checkCurrent.run();
			widest = Math.max(widest, Math.max(shown[q], inflow[q]));
			shown[q] = widest;
		}
	}

	// An active channel that carries water into another stream; relict reaches, dry ones and mouths into a lake or the sea do not.
	private static boolean feeds(ChannelVectors v, boolean[] dry, int s) {
		int r = v.receiving[s];
		if (r < 0 || r >= v.streamCount || r == s || v.end[s] != ChannelVectors.END_JOIN || v.start[s + 1] <= v.start[s]) return false;
		if (v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) return false;
		return dry == null || !dry[v.start[s]];
	}

	// The receiver's vertex a tributary ends on: the stored form keeps it, so its last vertex is a copy of it; the nearest otherwise.
	private static int joinVertex(ChannelVectors v, int s, Runnable checkCurrent) {
		int r = v.receiving[s];
		int last = v.start[s + 1] - 1;
		int nearest = -1;
		double best = Double.POSITIVE_INFINITY;
		for (int q = v.start[r]; q < v.start[r + 1]; q++) {
			if ((q & 255) == 0) checkCurrent.run();
			double dx = v.x[q] - v.x[last], dz = v.z[q] - v.z[last];
			double d = dx * dx + dz * dz;
			if (d < best) {
				best = d;
				nearest = q;
				if (d == 0.0) break;
			}
		}
		return nearest;
	}

	private static boolean overlaps(RealisticFluvialOverlay.Island island, int minX, int minZ, int maxX, int maxZ) {
		return maxX >= island.minX() && minX <= island.maxX() && maxZ >= island.minZ() && minZ <= island.maxZ();
	}

	private static int indexedSegments(ChannelVectors vectors, int x, int z) {
		int i = indexCell(x, vectors.indexOriginX), j = indexCell(z, vectors.indexOriginZ);
		if (i < 0 || i >= vectors.cellsX || j < 0 || j >= vectors.cellsZ) return 0;
		int cell = j * vectors.cellsX + i;
		return vectors.cellStart[cell + 1] - vectors.cellStart[cell];
	}

	private static int indexCell(int block, double origin) {
		return (int) Math.floor((block - origin) / ChannelVectors.INDEX_CELL);
	}

	/** Distance from segment (x0, z0)-(x1, z1) to the box [minX, maxX] x [minZ, maxZ]; 0 when they meet. */
	static double segmentToBox(double x0, double z0, double x1, double z1, double minX, double minZ, double maxX, double maxZ) {
		if (inside(x0, z0, minX, minZ, maxX, maxZ) || inside(x1, z1, minX, minZ, maxX, maxZ)) return 0.0;
		if (crosses(x0, z0, x1, z1, minX, minZ, minX, maxZ) || crosses(x0, z0, x1, z1, maxX, minZ, maxX, maxZ)
			|| crosses(x0, z0, x1, z1, minX, minZ, maxX, minZ) || crosses(x0, z0, x1, z1, minX, maxZ, maxX, maxZ)) {
			return 0.0;
		}
		return 1.0;
	}

	private static boolean inside(double x, double z, double minX, double minZ, double maxX, double maxZ) {
		return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
	}

	private static boolean crosses(double ax, double az, double bx, double bz, double cx, double cz, double dx, double dz) {
		double d1 = orient(cx, cz, dx, dz, ax, az);
		double d2 = orient(cx, cz, dx, dz, bx, bz);
		double d3 = orient(ax, az, bx, bz, cx, cz);
		double d4 = orient(ax, az, bx, bz, dx, dz);
		return ((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0));
	}

	private static double orient(double ax, double az, double bx, double bz, double cx, double cz) {
		return (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
	}

	static double pointToSegment(double px, double pz, double x0, double z0, double x1, double z1) {
		double ex = x1 - x0;
		double ez = z1 - z0;
		double len2 = ex * ex + ez * ez;
		double t = len2 > 0.0 ? ((px - x0) * ex + (pz - z0) * ez) / len2 : 0.0;
		t = Math.max(0.0, Math.min(1.0, t));
		double dx = x0 + t * ex - px;
		double dz = z0 + t * ez - pz;
		return Math.sqrt(dx * dx + dz * dz);
	}
}
