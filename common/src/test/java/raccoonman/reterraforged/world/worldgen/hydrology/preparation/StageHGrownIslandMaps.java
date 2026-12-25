package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Locale;
import javax.imageio.ImageIO;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Manual Stage H evidence: maps only what real preparation publishes, never a simulated solve. */
public final class StageHGrownIslandMaps {
	private static final int WORKERS = 16;
	private static final long MINIMUM_FREE = 3L << 30;
	private static final int PAD = 24;
	private static final int TOP = 78;
	private static final Color BACKGROUND = new Color(0x111C26);
	private static final Color UNOWNED = new Color(0x21394E);
	private static final Color OWNED_LAND = new Color(0x69AB83);
	private static final Color OWNED_OCEAN = new Color(0x73BDD9);
	private static final Color ORIGINAL = new Color(0xF9C874);
	private static final Color CONTACT = new Color(0xF1A4CD);
	private static final Color FRAME = new Color(0x879CAC);

	private StageHGrownIslandMaps() {
	}

	public static void main(String[] args) throws IOException {
		if (args.length != 3) throw new IllegalArgumentException(
			"Usage: StageHGrownIslandMaps <owner-preset.json> <existing-scratch-root> <fresh-output-dir>");
		Path scratch = Path.of(args[1]).toRealPath();
		Path requested = Path.of(args[2]).toAbsolutePath().normalize();
		if (!Files.isDirectory(scratch) || scratch.getParent() == null || requested.getParent() == null) {
			throw new IOException("Use a bounded scratch root and a fresh output directory");
		}
		Path outputParent = requested.getParent().toRealPath();
		checkSpace(scratch);
		checkSpace(outputParent);
		Path output = Files.createDirectory(outputParent.resolve(requested.getFileName()));
		ImageIO.setUseCache(false);
		TestContexts.bootstrapMinecraft();
		Preset owner;
		try (var input = Files.newBufferedReader(Path.of(args[0]))) {
			owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(input)).getOrThrow();
		}
		boolean allReady = true;
		for (var quality : new FluvialQuality[] { FluvialQuality.DRAFT, FluvialQuality.FAST }) {
			allReady &= run("default", Presets.makeRTFDefault(), 48, quality, -384, 400, scratch, output);
			allReady &= run("owner", owner, 4, quality, -5760, quality == FluvialQuality.DRAFT ? -23544 : -23552, scratch, output);
		}
		if (!allReady) throw new IOException("Stage H did not rescue all four preparation cases");
	}

	private static boolean run(String name, Preset base, int seed, FluvialQuality quality, int contactX, int contactZ,
		Path scratch, Path output) throws IOException {
		String label = name + "-" + seed + "-" + quality.name().toLowerCase(Locale.ROOT);
		checkSpace(scratch);
		checkSpace(output);
		Preset preset = base.copy();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = quality;
		var noises = TestContexts.noise(preset);
		var request = new FluvialPreparationRequest(preset, noises, seed);
		var original = discover(preset, noises, seed, quality);
		var planned = original.plan(quality.nodeBudget());
		require(planned.enclosed() && onBorder(planned, contactX, contactZ), "Historical contact is outside the original frame: " + label);

		Path child = Files.createTempDirectory(scratch, "stage-h-map-" + label + "-");
		System.out.printf("STAGE_H_SCRATCH %s %s%n", label, child);
		var store = new HydrologyArtifactStore(child, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		FluvialPreparationResult result;
		try {
			result = new FluvialPreparationService(store, WORKERS).prepare(request, () -> false, ignored -> {});
		} catch (IOException failure) {
			var refusal = FluvialPreparationRefusedException.find(failure);
			if (refusal == null || failure.getSuppressed().length != 0 || refusal.getSuppressed().length != 0) throw failure;
			System.out.printf("STAGE_H_REFUSED %s kind=%s border=%s solver_excluded=%d detail=%s%n",
				label, refusal.kind(), refusal.border(), refusal.excludedNodes(), refusal.getMessage());
			return false;
		}
		var serializer = new WorldFluvialManifestSerializer.V3(result.manifestKey(), seed, request.inputFingerprint(), request.settingsFingerprint());
		var manifest = store.readRequired(result.manifestKey(), serializer);
		var entries = manifest.islands();
		require(result.storeDirectory().equals(store.directory()) && manifest.key().equals(result.manifestKey())
			&& manifest.contentHash() == result.manifest().contentHash() && manifest.worldSeed() == seed
			&& manifest.inputFingerprint().equals(request.inputFingerprint()) && manifest.settingsFingerprint().equals(request.settingsFingerprint())
			&& Arrays.equals(entries, result.manifest().islands()), "Published manifest mismatch: " + label);
		require(entries.length == 1 && result.islands().size() == 1 && result.skippedCandidates().isEmpty(),
			"Expected one prepared island and no skipped candidates: " + label);
		var entry = entries[0];
		var report = result.islands().getFirst();
		var grown = report.lattice();
		require(report.excludedNodes() == 0 && grown.enclosed() && entry.enclosed() && entry.selectionOrdinal() == 0
			&& entry.domainId().equals(report.domainId()) && entry.domainId().equals(original.id())
			&& entry.originX() == grown.originX() && entry.originZ() == grown.originZ() && entry.width() == grown.width()
			&& entry.height() == grown.height() && entry.spacing() == grown.spacing() && entry.storedFormHash().equals(report.storedFormHash())
			&& grown.originX() <= planned.originX() && grown.originZ() <= planned.originZ()
			&& grown.maxX() >= planned.maxX() && grown.maxZ() >= planned.maxZ() && grown.nodes() > planned.nodes()
			&& grown.nodes() <= quality.nodeBudget() && grown.spacing() == planned.spacing()
			&& (planned.originX() - grown.originX()) % grown.spacing() == 0 && (planned.originZ() - grown.originZ()) % grown.spacing() == 0,
			"Expected enclosed growth with the original domain, spacing and phase: " + label);

		StoredForm form;
		try (var raster = store.openRaster(entry.rasterKey())) {
			var header = raster.header();
			require(header.domainId().equals(entry.domainId()) && header.storedFormHash().equals(entry.storedFormHash())
				&& header.inputContentHash().equals(report.inputContentHash()) && header.unitsPerNormalized() == report.unitsPerNormalized()
				&& header.seaLevel() == report.seaLevel() && header.originX() == grown.originX() && header.originZ() == grown.originZ()
				&& header.spacing() == grown.spacing() && header.width() == grown.width() && header.height() == grown.height(),
				"Published raster header mismatch: " + label);
			form = StoredFormFiles.read(store, raster, entry.rasterKey(), entry.vectorsKey(), () -> false);
		}
		var map = ownershipMap(form, grown, planned);
		var counts = map.counts();
		require(counts.land() > 0 && counts.ocean() > 0 && counts.addedLand() > 0
			&& counts.land() + counts.ocean() == report.ownedNodes(),
			"Published tile ownership count mismatch: " + label);
		int padding = Math.ceilDiv(grown.spacing(), 2) + 1;
		require(entry.ownedMinX() == grown.blockX(counts.minX()) - padding && entry.ownedMinZ() == grown.blockZ(counts.minZ()) - padding
			&& entry.ownedMaxX() == grown.blockX(counts.maxX()) + padding && entry.ownedMaxZ() == grown.blockZ(counts.maxZ()) + padding,
			"Published ownership bounds mismatch: " + label);
		System.out.printf("STAGE_H_READY %s previously=ISLAND_NOT_ENCLOSED original=%s contact=(%d,%d) final=%s spacing=%d"
			+ " dimensions=%dx%d nodes=%d growth_w_n_e_s=%d,%d,%d,%d land=%d solver_excluded=%d owned=%d owned_land=%d"
			+ " owned_ocean=%d owned_land_outside_original=%d owned_bounds=(%d,%d)..(%d,%d) stored_hash=%s manifest=%s%n",
			label, bounds(planned), contactX, contactZ,
			bounds(grown), grown.spacing(), grown.width(), grown.height(), grown.nodes(), planned.originX() - grown.originX(),
			planned.originZ() - grown.originZ(), grown.maxX() - planned.maxX(), grown.maxZ() - planned.maxZ(), report.landNodes(),
			report.excludedNodes(), report.ownedNodes(), counts.land(), counts.ocean(), counts.addedLand(), entry.ownedMinX(), entry.ownedMinZ(),
			entry.ownedMaxX(), entry.ownedMaxZ(), entry.storedFormHash().value(), result.manifestKey().fingerprint().value());
		decorate(map.image(), name, seed, quality, grown, planned, contactX, contactZ, counts);
		checkSpace(scratch);
		checkSpace(output);
		try (var target = Files.newOutputStream(output.resolve(label + ".png"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			require(ImageIO.write(map.image(), "png", target), "No PNG writer");
		}
		return true;
	}

	private static PreparationDomains.Domain discover(Preset preset, HolderGetter<Noise> noises, int seed, FluvialQuality quality)
		throws IOException {
		int budget = quality.nodeBudget();
		var config = IslandDomainResolver.Config.production(budget);
		var context = GeneratorContext.makeUncached(preset, noises, seed, 3, 0, 2, null);
		try {
			var heightmap = context.generator.getHeightmap();
			var sampler = TerrainSurfaceSampler.heightmap(heightmap);
			var center = preset.world().properties.spawnType.getSearchCenter(context);
			var anchor = PreparationDomains.anchor(center, sampler, config.coarseSpacing(), 64, () -> false);
			require(anchor != null, "Could not reconstruct original anchor for seed " + seed);
			return PreparationDomains.discover(heightmap, sampler, anchor, seed, IslandDomainFingerprint.from(preset), config,
				budget, preset.fluvialErosion().effectiveMaximumComputedIslands(preset.world().continent.continentType), () -> false).getFirst();
		} finally {
			context.close();
		}
	}

	private static OwnershipMap ownershipMap(StoredForm form, PreparationLattice grid, PreparationLattice original) {
		var image = new BufferedImage(Math.max(920, grid.width() + PAD * 2), grid.height() + TOP + 105, BufferedImage.TYPE_INT_RGB);
		int[] pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
		int stride = image.getWidth();
		Arrays.fill(pixels, BACKGROUND.getRGB());
		for (int j = 0; j < grid.height(); j++) {
			int start = (TOP + j) * stride + PAD;
			Arrays.fill(pixels, start, start + grid.width(), UNOWNED.getRGB());
		}
		int land = 0, ocean = 0, addedLand = 0;
		int minX = grid.width(), minZ = grid.height(), maxX = -1, maxZ = -1;
		int oldMinX = pixel(original.originX(), grid.originX(), grid.spacing(), 0);
		int oldMinZ = pixel(original.originZ(), grid.originZ(), grid.spacing(), 0);
		int oldMaxX = oldMinX + original.width() - 1;
		int oldMaxZ = oldMinZ + original.height() - 1;
		for (var tile : form.tiles) {
			if (tile == null) continue;
			int i0 = tile.tx * StoredForm.TILE, j0 = tile.tz * StoredForm.TILE;
			int width = Math.min(StoredForm.TILE, grid.width() - i0);
			int height = Math.min(StoredForm.TILE, grid.height() - j0);
			for (int j = 0; j < height; j++) {
				int source = (j + StoredForm.APRON_LO) * StoredForm.EDGE + StoredForm.APRON_LO;
				int dest = (TOP + j0 + j) * stride + PAD + i0;
				for (int i = 0; i < width; i++) {
					int flags = tile.flags[source + i];
					if ((flags & StoredForm.OWNED) == 0) continue;
					int x = i0 + i, z = j0 + j;
					minX = Math.min(minX, x);
					minZ = Math.min(minZ, z);
					maxX = Math.max(maxX, x);
					maxZ = Math.max(maxZ, z);
					if ((flags & StoredForm.OCEAN) != 0) {
						ocean++;
						pixels[dest + i] = OWNED_OCEAN.getRGB();
					} else {
						land++;
						if (x < oldMinX || x > oldMaxX || z < oldMinZ || z > oldMaxZ) addedLand++;
						pixels[dest + i] = OWNED_LAND.getRGB();
					}
				}
			}
		}
		return new OwnershipMap(image, new Counts(land, ocean, addedLand, minX, minZ, maxX, maxZ));
	}

	private static void decorate(BufferedImage image, String name, int seed, FluvialQuality quality, PreparationLattice grid,
		PreparationLattice original, int contactX, int contactZ, Counts counts) {
		Graphics2D g = image.createGraphics();
		try {
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 27));
			g.setColor(Color.WHITE);
			g.drawString(name + " seed " + seed + " / " + quality + " / published ownership", PAD, 35);
			g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 17));
			g.drawString("North up (-Z)  |  Origin (" + grid.originX() + ", " + grid.originZ() + ")  |  " + grid.width() + " x "
				+ grid.height() + " nodes  |  1 px = " + grid.spacing() + " blocks  |  READY, 0 solver-excluded", PAD, 61);
			int bottom = TOP + grid.height();
			g.setColor(FRAME);
			g.drawRect(PAD - 2, TOP - 2, grid.width() + 3, grid.height() + 3);
			var dashed = new BasicStroke(1.4f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[] { 8, 5 }, 0);
			g.setStroke(dashed);
			g.setColor(ORIGINAL);
			g.drawRect(pixel(original.originX(), grid.originX(), grid.spacing(), PAD), pixel(original.originZ(), grid.originZ(), grid.spacing(), TOP),
				original.width() - 1, original.height() - 1);
			g.setStroke(new BasicStroke(1.5f));
			int cx = pixel(contactX, grid.originX(), grid.spacing(), PAD), cz = pixel(contactZ, grid.originZ(), grid.spacing(), TOP);
			g.setColor(CONTACT);
			cross(g, cx, cz, 8);

			int x = swatch(g, PAD, bottom + 30, OWNED_LAND, "Owned land");
			x = swatch(g, x, bottom + 30, OWNED_OCEAN, "Owned ocean");
			x = swatch(g, x, bottom + 30, UNOWNED, "Not owned");
			g.setStroke(dashed);
			g.setColor(ORIGINAL);
			g.drawLine(x, bottom + 25, x + 22, bottom + 25);
			x = legendText(g, x + 29, bottom + 30, "Original frame");
			g.setStroke(new BasicStroke(1.5f));
			g.setColor(CONTACT);
			cross(g, x + 8, bottom + 25, 5);
			legendText(g, x + 22, bottom + 30, "Original first contact");
			g.setColor(Color.WHITE);
			g.drawLine(PAD, bottom + 62, PAD + 96, bottom + 62);
			g.drawLine(PAD, bottom + 57, PAD, bottom + 67);
			g.drawLine(PAD + 96, bottom + 57, PAD + 96, bottom + 67);
			g.drawString(96 * grid.spacing() + " blocks", PAD + 109, bottom + 67);
			g.drawString(String.format(Locale.ROOT, "Contact (%d, %d)  |  %,d owned nodes", contactX, contactZ,
				counts.land() + counts.ocean()), PAD, bottom + 91);
		} finally {
			g.dispose();
		}
	}

	private static int swatch(Graphics2D g, int x, int y, Color color, String label) {
		g.setColor(color);
		g.fillRect(x, y - 13, 16, 14);
		if (color == UNOWNED) {
			g.setColor(FRAME);
			g.drawRect(x, y - 13, 15, 13);
		}
		return legendText(g, x + 23, y, label);
	}

	private static int legendText(Graphics2D g, int x, int y, String label) {
		g.setColor(Color.WHITE);
		g.drawString(label, x, y);
		return x + g.getFontMetrics().stringWidth(label) + 23;
	}

	private static void cross(Graphics2D g, int x, int y, int radius) {
		g.drawOval(x - radius, y - radius, radius * 2, radius * 2);
		g.drawLine(x - radius - 3, y, x + radius + 3, y);
		g.drawLine(x, y - radius - 3, x, y + radius + 3);
	}

	private static boolean onBorder(PreparationLattice grid, int x, int z) {
		return x >= grid.originX() && x <= grid.maxX() && z >= grid.originZ() && z <= grid.maxZ()
			&& (x == grid.originX() || x == grid.maxX() || z == grid.originZ() || z == grid.maxZ())
			&& (x - grid.originX()) % grid.spacing() == 0 && (z - grid.originZ()) % grid.spacing() == 0;
	}

	private static int pixel(int block, int origin, int spacing, int offset) {
		return offset + (block - origin) / spacing;
	}

	private static String bounds(PreparationLattice grid) {
		return "(" + grid.originX() + "," + grid.originZ() + ")..(" + grid.maxX() + "," + grid.maxZ() + ")";
	}

	private static void checkSpace(Path path) throws IOException {
		long available = Files.getFileStore(path).getUsableSpace();
		require(available > MINIMUM_FREE, "Stage H maps need more than 3 GiB free at " + path + "; available bytes: " + available);
	}

	private static void require(boolean condition, String detail) throws IOException {
		if (!condition) throw new IOException(detail);
	}

	private record Counts(int land, int ocean, int addedLand, int minX, int minZ, int maxX, int maxZ) {
	}

	private record OwnershipMap(BufferedImage image, Counts counts) {
	}
}
