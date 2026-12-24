package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import javax.imageio.ImageIO;

import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.WaterFootprint;

/**
 * Measures how much water the editor preview shows against the world, on one landmass of a world store (read only).
 *
 * <pre>java ... PreviewWaterDensityProbe &lt;store directory&gt; &lt;domain id&gt; &lt;output folder&gt; [steps...]</pre>
 *
 * For each pixel size it prints, over the pixels the landmass owns: the share the footprint marks as water (the preview before
 * step 13), the share PreviewWaterShade marks and its mean shade, and the share of the pixel's blocks that hold water in the world
 * (a 4 x 4 grid of block samples per pixel), split into channels and lakes. Images of both previews go to the output folder.
 * Before them it counts, per pixel size, the rivers whose shade fades out and back in along their course ({@link Fades}), with
 * the stored widths and with the widths the preview shows.
 */
public final class PreviewWaterDensityProbe {
	private static final int SIZE = 256;
	private static final int GRID = 4;

	private PreviewWaterDensityProbe() {
	}

	public static void main(String[] args) throws Exception {
		Path directory = Path.of(args[0]);
		String domain = args[1];
		Path output = Path.of(args[2]);
		Files.createDirectories(output);
		float[] steps = args.length > 3 ? parse(Arrays.copyOfRange(args, 3, args.length)) : new float[] { 16, 32, 50, 64, 100, 128 };
		LandmassEntry entry = LandmassEntry.parse(Files.readAllBytes(directory.resolve(domain + ".landmass")), domain);
		var stored = entry.storedForm();
		var codecs = HydrologyArtifactCodecs.production();
		var store = HydrologyArtifactStore.at(directory, LandmassStore.LIMITS, codecs, CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.WORLD);
		Path rasterPath = directory.resolve(stored.raster().fileName());
		try (RasterContainer raster = RasterContainer.open(rasterPath, stored.raster(), codecs, LandmassStore.LIMITS)) {
			var index = raster.index();
			var header = StoredFormFiles.readHeader(index.header());
			var data = StoredFormFiles.readReaderData(store, stored.raster(), stored.vectors(), index.header(), header);
			RasterTileCache tiles = new RasterTileCache(rasterPath, index, 512);
			var box = entry.ownedBox();
			var reader = new FluvialReader(data.header(), tiles, data.channels());
			var island = new RealisticFluvialOverlay.Island(reader, box.minX(), box.minZ(), box.maxX(), box.maxZ(), entry.riverContinents(), tiles);
			System.out.printf(Locale.ROOT, "landmass %s: box %d,%d .. %d,%d (%d x %d blocks), spacing %.1f, %d streams%n", domain, box.minX(), box.minZ(),
				box.maxX(), box.maxZ(), box.maxX() - box.minX() + 1, box.maxZ() - box.minZ() + 1, data.header().spacing, data.channels().streamCount);
			widths(data.channels());
			for (float step : steps) {
				fades(data.channels(), step);
			}
			for (float step : steps) {
				frame(island, step, output);
			}
		}
	}

	private static float[] parse(String[] values) {
		float[] out = new float[values.length];
		for (int i = 0; i < values.length; i++) out[i] = Float.parseFloat(values[i]);
		return out;
	}

	// Wetted width by stream order over the active streams: how wide the trunks are against the tributaries.
	private static void widths(ChannelVectors v) {
		int maxOrder = 0;
		for (int s = 0; s < v.streamCount; s++) maxOrder = Math.max(maxOrder, v.order[s]);
		for (int order = 1; order <= maxOrder; order++) {
			List<Float> widths = new ArrayList<>();
			int streams = 0;
			double length = 0.0;
			for (int s = 0; s < v.streamCount; s++) {
				if (v.order[s] != order || v.kind != null && v.kind[s] != ChannelVectors.KIND_ACTIVE) continue;
				streams++;
				for (int q = v.start[s]; q + 1 < v.start[s + 1]; q++) {
					widths.add(Math.max(v.width[q], v.width[q + 1]));
					length += Math.hypot(v.x[q + 1] - v.x[q], v.z[q + 1] - v.z[q]);
				}
			}
			if (widths.isEmpty()) continue;
			widths.sort(null);
			System.out.printf(Locale.ROOT, "order %d: %d streams, %.0f blocks long, width p10 %.1f p50 %.1f p90 %.1f max %.1f%n", order, streams, length,
				widths.get(widths.size() / 10), widths.get(widths.size() / 2), widths.get(widths.size() * 9 / 10), widths.getLast());
		}
	}

	/** A fall or rise of shade this large along a course counts as fading out or back in. */
	static final float FADE = 0.2F;

	// Rivers that fade out and back in along their course at this step, with the stored widths (before step 14) and the shown ones.
	private static void fades(ChannelVectors v, float step) {
		boolean[] dry = PreviewWaterShade.dry(v);
		Fades before = Fades.count(v, dry, v.width, step);
		Fades after = Fades.count(v, dry, PreviewWaterShade.shownWidths(v, dry), step);
		System.out.printf(Locale.ROOT, "step %.0f fades: before %s; after %s%n", step, before, after);
	}

	/**
	 * Along each wet stream, upstream to downstream, the shade its segments get: a fade is a fall of {@link #FADE} or more below
	 * the shade the stream already reached, followed further down by a rise of FADE or more; a gap is a stretch left out between
	 * shown ones. A join drop is an active tributary whose last segment shows FADE or more above its receiver's segment below the
	 * join.
	 */
	record Fades(int streams, int fadingStreams, int fades, int gappedStreams, int gaps, int joins, int joinDrops) {
		static Fades count(ChannelVectors v, boolean[] dry, float[] widths, float step) {
			int streams = 0, fadingStreams = 0, fades = 0, gappedStreams = 0, gaps = 0, joins = 0, joinDrops = 0;
			for (int s = 0; s < v.streamCount; s++) {
				int a = v.start[s], b = v.start[s + 1];
				if (b - a < 2 || dry != null && dry[a]) continue;
				streams++;
				int streamFades = 0, streamGaps = 0;
				float reached = 0.0F, low = Float.NaN;
				boolean shown = false, hiddenAfterShown = false;
				for (int q = a; q + 1 < b; q++) {
					float shade = shade(widths, q, step);
					if (Float.isNaN(low)) {
						if (shade <= reached - FADE) low = shade;
					} else if (shade >= low + FADE) {
						streamFades++;
						low = Float.NaN;
						reached = shade;
					} else {
						low = Math.min(low, shade);
					}
					reached = Math.max(reached, shade);
					if (shade > 0.0F) {
						if (hiddenAfterShown) streamGaps++;
						shown = true;
						hiddenAfterShown = false;
					} else if (shown) {
						hiddenAfterShown = true;
					}
				}
				fades += streamFades;
				gaps += streamGaps;
				if (streamFades > 0) fadingStreams++;
				if (streamGaps > 0) gappedStreams++;
				int r = v.receiving[s];
				if (r >= 0 && v.end[s] == ChannelVectors.END_JOIN && (v.kind == null || v.kind[s] == ChannelVectors.KIND_ACTIVE)) {
					int join = nearestVertex(v, r, v.x[b - 1], v.z[b - 1]);
					if (join >= 0 && join + 1 < v.start[r + 1]) {
						joins++;
						if (shade(widths, join, step) <= shade(widths, b - 2, step) - FADE) joinDrops++;
					}
				}
			}
			return new Fades(streams, fadingStreams, fades, gappedStreams, gaps, joins, joinDrops);
		}

		private static float shade(float[] widths, int q, float step) {
			return PreviewWaterShade.channelShade(PreviewWaterShade.strength(Math.max(widths[q], widths[q + 1]), step));
		}

		private static int nearestVertex(ChannelVectors v, int stream, float x, float z) {
			int nearest = -1;
			double best = Double.POSITIVE_INFINITY;
			for (int q = v.start[stream]; q < v.start[stream + 1]; q++) {
				double d = (v.x[q] - x) * (double) (v.x[q] - x) + (v.z[q] - z) * (double) (v.z[q] - z);
				if (d < best) {
					best = d;
					nearest = q;
				}
			}
			return nearest;
		}

		@Override
		public String toString() {
			return String.format(Locale.ROOT, "%d of %d streams fade out and back in (%d times), %d have a hidden gap (%d), %d of %d joins drop",
				this.fadingStreams, this.streams, this.fades, this.gappedStreams, this.gaps, this.joinDrops, this.joins);
		}
	}

	private static void frame(RealisticFluvialOverlay.Island island, float step, Path output) throws Exception {
		FluvialReader reader = island.reader();
		float centreX = 0.5F * (island.minX() + island.maxX()), centreZ = 0.5F * (island.minZ() + island.maxZ());
		float originX = centreX - SIZE * step / 2, originZ = centreZ - SIZE * step / 2;
		var shade = new PreviewWaterShade(List.of(island), () -> {}, cost -> {});
		WaterFootprint footprint = new WaterFootprint();
		BlockSample sample = new BlockSample();
		int owned = 0, oldWater = 0, oldLake = 0, newWater = 0;
		double newShade = 0.0, worldWater = 0.0, worldLake = 0.0, worldChannel = 0.0;
		BufferedImage before = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
		BufferedImage after = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
		BufferedImage world = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
		long started = System.nanoTime();
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				float x0 = originX + x * step, z0 = originZ + z * step;
				int minX = (int) Math.floor(x0), minZ = (int) Math.floor(z0);
				int maxX = Math.max(minX, (int) Math.ceil(x0 + step) - 1), maxZ = Math.max(minZ, (int) Math.ceil(z0 + step) - 1);
				boolean own = reader.owned((int) (x0 + step / 2), (int) (z0 + step / 2));
				reader.footprint(minX, minZ, maxX, maxZ, footprint);
				boolean old = own && (footprint.channel || footprint.lake);
				float now = own ? shade.shade(step, minX, minZ, maxX, maxZ) : 0.0F;
				int lake = 0, channel = 0;
				if (own) {
					for (int gz = 0; gz < GRID; gz++) {
						for (int gx = 0; gx < GRID; gx++) {
							int bx = (int) Math.floor(x0 + (gx + 0.5) * step / GRID), bz = (int) Math.floor(z0 + (gz + 0.5) * step / GRID);
							reader.sample(bx, bz, reader.header().seaLevel, sample);
							byte form = RealisticFluvialOverlay.landform(sample);
							if (FluvialLandform.holdsWater(form)) {
								if (sample.landform == BlockSample.LAKE) lake++;
								else channel++;
							}
						}
					}
					owned++;
					if (old) oldWater++;
					if (old && footprint.lake) oldLake++;
					if (now > 0.0F) newWater++;
					newShade += now;
					double cells = GRID * GRID;
					worldWater += (lake + channel) / cells;
					worldLake += lake / cells;
					worldChannel += channel / cells;
				}
				int land = own ? 0x808080 : 0x202020;
				before.setRGB(x, z, old ? 0x288CC8 : land);
				after.setRGB(x, z, mix(land, 0x288CC8, now));
				world.setRGB(x, z, mix(land, 0x288CC8, (float) ((lake + channel) / (double) (GRID * GRID))));
			}
		}
		double millis = (System.nanoTime() - started) / 1e6;
		System.out.printf(Locale.ROOT, "step %.0f: %d owned pixels; preview before %.1f%% water (%.1f%% lake); after %.1f%% shown, mean shade %.1f%%; "
			+ "world %.1f%% of sampled blocks (%.1f%% lake, %.1f%% channel); %.0f ms%n", step, owned, 100.0 * oldWater / owned, 100.0 * oldLake / owned,
			100.0 * newWater / owned, 100.0 * newShade / owned, 100.0 * worldWater / owned, 100.0 * worldLake / owned, 100.0 * worldChannel / owned, millis);
		String name = String.format(Locale.ROOT, "step%03d", (int) step);
		ImageIO.write(before, "png", output.resolve(name + "-before.png").toFile());
		ImageIO.write(after, "png", output.resolve(name + "-after.png").toFile());
		ImageIO.write(world, "png", output.resolve(name + "-world.png").toFile());
	}

	private static int mix(int a, int b, float share) {
		int out = 0;
		for (int shift = 0; shift < 24; shift += 8) {
			int x = (a >>> shift) & 0xFF, y = (b >>> shift) & 0xFF;
			out |= Math.round(x + (y - x) * share) << shift;
		}
		return out;
	}
}
