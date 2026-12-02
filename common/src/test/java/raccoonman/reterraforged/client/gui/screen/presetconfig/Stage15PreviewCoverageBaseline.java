package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.WaterFootprint;

public final class Stage15PreviewCoverageBaseline {
	private static final double BASE = 100.0;
	private static final float LAKE_LEVEL = 78.0F;
	private static final int MIN_X = 1, MAX_X = 2, MIN_Z = 4, MAX_Z = 8;
	private static final int SPACING = 8;

	private Stage15PreviewCoverageBaseline() {
	}

	public static void main(String[] args) {
		try (var preparation = new RealisticPreparation(Path.of("stage15-in-memory"));
			var horizontal = fixture(preparation, false);
			var vertical = fixture(preparation, true);
			var lakeIslet = fixture(preparation, false, true, () -> {})) {
			// At every zoom, the one-block channel lies on the shared edge of two fractional pixels.
			// Transposing it exercises both lower and upper bounds of both axes.
		for (Frame frame : List.of(new Frame(-107, -67, 1, 8), new Frame(-107, -67, 2, 8),
				new Frame(-129, -129, 32, 5), new Frame(-129, -129, 64, 4))) {
				boolean coarse = frame.step() > 8;
				checkExact(horizontal, frame, "horizontal", MIN_Z | MAX_Z, true, coarse);
				checkExact(vertical, frame.transpose(), "vertical", MIN_X | MAX_X, true, coarse);
			}
			checkExact(lakeIslet, new Frame(-30, 2, 1, 27), "dry islet and thin lake strip", 0, true, true);
			checkExact(lakeIslet, new Frame(-30, 2, 2, 14), "dry islet and thin lake strip", 0, true, true);
			checkLakeWitnesses(lakeIslet);
			checkCancellationAndBudget(preparation);
		}
		System.out.println("K15 preview footprint baseline passed");
	}

	private static void checkExact(Fixture fixture, Frame frame, String label, int requiredEdges, boolean needsDry, boolean needsLake) {
		RealisticMarks marks = frame.marks(fixture.result());
		// Pixels wider than the lattice spacing generalise: a channel shows by its width against the pixel (step 13, Love's
		// item 4), so the one-block channel leaves them, and lakes keep the footprint's answer on islands without raster tiles.
		boolean coarse = frame.step() > SPACING;
		int dry = 0, lakeOnly = 0, centreMisses = 0, channelEdges = 0, hidden = 0;
		BlockSample sample = new BlockSample();
		WaterFootprint footprint = new WaterFootprint();
		for (int z = 0; z < frame.size(); z++) {
			for (int x = 0; x < frame.size(); x++) {
				int minX = frame.firstX() + x * frame.step(), minZ = frame.firstZ() + z * frame.step();
				// The fixture starts a fractional block into (minX, minZ), so both ends include a partial block.
				int maxX = minX + frame.step(), maxZ = minZ + frame.step();
				boolean channel = false, lake = false;
				int allWetOnEdges = MIN_X | MAX_X | MIN_Z | MAX_Z;
				for (int bz = minZ; bz <= maxZ; bz++) {
					for (int bx = minX; bx <= maxX; bx++) {
						fixture.reader().sample(bx, bz, BASE, sample);
						channel |= sample.landform == BlockSample.CHANNEL;
						lake |= sample.landform == BlockSample.LAKE;
						if (water(sample)) {
							allWetOnEdges &= (bx == minX ? MIN_X : 0) | (bx == maxX ? MAX_X : 0)
								| (bz == minZ ? MIN_Z : 0) | (bz == maxZ ? MAX_Z : 0);
						}
					}
				}
				boolean expected = channel || lake;
				if (coarse) {
					fixture.reader().footprint(minX, minZ, maxX, maxZ, footprint);
					expected = footprint.lake;
					if (channel && !lake && !footprint.lake) hidden++;
				}
				require(marks.water(x, z) == expected, label + " step " + frame.step() + " pixel " + x + "," + z
					+ " bounds [" + minX + "," + minZ + " .. " + maxX + "," + maxZ + "] expected water=" + expected);
				if (!channel && !lake) dry++;
				if (lake && !channel) lakeOnly++;
				if (channel && !lake) {
					channelEdges |= allWetOnEdges;
					fixture.reader().sample(minX + frame.step() / 2, minZ + frame.step() / 2, BASE, sample);
					if (!water(sample)) centreMisses++;
				}
			}
		}
		require(!needsDry || dry > 0, "fixture must exercise dry pixels");
		require(!needsLake || lakeOnly > 0, "fixture must exercise lake pixels without a channel");
		require((channelEdges & requiredEdges) == requiredEdges, "fixture lost its edge-only channel witnesses: " + label + " step " + frame.step());
		require(requiredEdges == 0 || frame.step() == 1 || centreMisses > 0, "fixture must catch narrow channels missed by the centre");
		require(!coarse || hidden > 0, "coarse pixels must leave the one-block channel out: " + label + " step " + frame.step());
		System.out.printf("K15 %s step %d: %d pixels, %d dry, %d lake-only, %d channels missed by centre, %d narrow channel pixels left out%n",
			label, frame.step(), frame.size() * frame.size(), dry, lakeOnly, centreMisses, hidden);
	}

	private static void checkLakeWitnesses(Fixture fixture) {
		BlockSample sample = new BlockSample();
		fixture.reader().sample(-16, 16, BASE, sample);
		require(sample.owned && !water(sample), "expected the owned dry islet at (-16, 16)");
		for (int z : new int[] { 8, 24 }) {
			fixture.reader().sample(-16, z, BASE, sample);
			require(sample.landform == BlockSample.LAKE, "wet lake must flank the islet north and south");
		}
		for (int x : new int[] { -24, -8 }) {
			fixture.reader().sample(x, 16, BASE, sample);
			require(sample.landform == BlockSample.LAKE, "wet lake must flank the islet east and west");
		}
		for (int z : new int[] { 7, 9 }) {
			fixture.reader().sample(-16, z, BASE, sample);
			require(!water(sample), "the wet strip's adjacent blocks must be dry");
		}
		for (int step : new int[] { 1, 2 }) {
			require(!RealisticMarks.of(fixture.result(), -16, 16, step, 1).water(0, 0),
				"owned islet was filled at exact step " + step);
		}
		require(!RealisticMarks.of(fixture.result(), -20, 12, 8, 1).water(0, 0), "lattice-spacing pixels must still be exact");
		require(RealisticMarks.of(fixture.result(), -16, 7, 2, 1).water(0, 0), "one-block lake strip was lost at step 2");
		require(RealisticMarks.of(fixture.result(), -16, 16, 9, 1).water(0, 0), "coarse lake footprint was lost");
	}

	private static void checkCancellationAndBudget(RealisticPreparation preparation) {
		AtomicBoolean current = new AtomicBoolean(true);
		AtomicInteger reads = new AtomicInteger();
		try (Fixture fixture = fixture(preparation, false, false, () -> {
			if (reads.incrementAndGet() == 2) current.set(false);
		})) {
			try {
				RealisticMarks.of(fixture.result(), -140, -140, 8, 8, current::get);
				throw new AssertionError("superseded exact mark work published a frame");
			} catch (CancellationException expected) {
				require(reads.get() == 2, "superseded marks issued another tile lookup");
			}
			reads.set(0);
			try {
				RealisticMarks.of(fixture.result(), -140, -140, 64, 2, () -> true, 2);
				throw new AssertionError("coarse marks exceeded the budget without failing");
			} catch (IllegalStateException expected) {
				require(expected.getMessage().contains("work budget") && reads.get() == 1,
					"the budget must stop before calling the oversized coarse footprint");
			}
		}
	}

	private static boolean water(BlockSample sample) {
		return sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE;
	}

	private static Fixture fixture(RealisticPreparation preparation, boolean vertical) {
		return fixture(preparation, vertical, false, () -> {});
	}

	private static Fixture fixture(RealisticPreparation preparation, boolean vertical, boolean islet, Runnable onTileRead) {
		int origin = -160, spacing = 8, nodes = 40;
		var header = new StoredForm.Header(origin, origin, spacing, nodes, nodes, 63.0, new ReadParameters());
		int entries = StoredForm.EDGE * StoredForm.EDGE;
		byte[] flags = new byte[entries];
		for (int z = StoredForm.APRON_LO; z < StoredForm.APRON_LO + nodes; z++) {
			int row = z * StoredForm.EDGE + StoredForm.APRON_LO;
			Arrays.fill(flags, row, row + nodes, (byte) StoredForm.OWNED);
		}
		short[] zFinal = new short[entries];
		Arrays.fill(zFinal, (short) (BASE / StoredForm.Z_QUANTUM));
		short[] lake = new short[entries];
		int lakeX = ((vertical ? 16 : -16) - origin) / spacing, lakeZ = ((vertical ? -16 : 16) - origin) / spacing;
		// A dry node at the centre of eight lake nodes. The small depth against high dry ground makes the
		// section across each outside face just one block wide, while the middle remains a dry islet.
		for (int dz = -1; dz <= 1; dz++) {
			for (int dx = -1; dx <= 1; dx++) {
				if (islet == (dx == 0 && dz == 0)) continue;
				int e = (lakeZ + dz + StoredForm.APRON_LO) * StoredForm.EDGE + lakeX + dx + StoredForm.APRON_LO;
				flags[e] |= StoredForm.LAKE;
				zFinal[e] = (short) ((LAKE_LEVEL - 1.0) / StoredForm.Z_QUANTUM);
				lake[e] = 1;
			}
		}
		var tile = new StoredForm.Tile(0, 0, new short[entries], zFinal, flags, lake);

		int indexSize = nodes * spacing / ChannelVectors.INDEX_CELL;
		int[] segments = new int[indexSize * indexSize], starts = new int[segments.length + 1];
		// Every index cell lists the single segment. Integer endpoints and a constant width make its
		// continuous band hit equivalent to a wetted block for these axis-aligned integer rectangles.
		for (int i = 0; i < segments.length; i++) starts[i + 1] = i + 1;
		float[] along = { -104.0F, -30.0F }, across = { -65.0F, -65.0F };
		var vectors = ChannelVectors.of(new int[] { 0, 2 }, vertical ? across : along, vertical ? along : across,
			new float[] { 81.0F, 80.0F }, new float[] { 2.0F, 2.0F }, new float[] { 1.0F, 1.0F }, new int[] { 1 },
			new int[] { -1 }, new byte[] { ChannelVectors.END_OCEAN }, new float[] { LAKE_LEVEL }, new int[] { lakeZ * nodes + lakeX },
			origin, origin, indexSize, indexSize, starts, segments);
		var stored = new StoredForm(header, new StoredForm.Tile[] { tile }, vectors);
		var reader = new FluvialReader(header, (tx, tz) -> {
			onTileRead.run();
			return tx == 0 && tz == 0 ? tile : null;
		}, vectors);
		int[] box = RealisticFluvialOverlay.ownedBox(stored);
		int unitsPerNormalized = 256;
		var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, box[0], box[1], box[2], box[3])), unitsPerNormalized);
		var entry = new WorldFluvialManifest.IslandEntryV3(0, vertical ? "1".repeat(32) : "0".repeat(32),
			ArtifactFingerprint.hashUtf8("stage15-raster"), ArtifactFingerprint.hashUtf8("stage15-vectors"), ArtifactFingerprint.hashUtf8("stage15-stored"),
			origin, origin, nodes, nodes, spacing, box[0], box[1], box[2], box[3], true, new long[0]);
		var identity = new FluvialRepository.Identity(15L, ArtifactFingerprint.hashUtf8("stage15-input"),
			ArtifactFingerprint.hashUtf8("stage15-settings"), unitsPerNormalized, header.seaLevel);
		var manifest = WorldFluvialManifest.V3.create(identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(),
			new WorldFluvialManifest.IslandEntryV3[] { entry });
		var prepared = new FluvialPreparationResult(Path.of("stage15-in-memory"), manifest, List.of(), 0L);
		// Exercise the production result with an already-open in-memory overlay. No solver, store or export is used.
		var result = preparation.new ServiceResult(null, prepared, new FluvialRepository.Opened(overlay, identity, manifest));
		return new Fixture(reader, result);
	}

	private record Frame(int firstX, int firstZ, int step, int size) {
		private Frame transpose() {
			return new Frame(this.firstZ, this.firstX, this.step, this.size);
		}

		private RealisticMarks marks(FluvialResult result) {
			return RealisticMarks.of(result, this.firstX + 0.25F, this.firstZ + 0.25F, this.step, this.size);
		}
	}

	private record Fixture(FluvialReader reader, FluvialResult result) implements AutoCloseable {
		@Override
		public void close() {
			this.result.release();
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
