package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SyntheticIsland;

/**
 * Small solved landmasses for the store's tests, without Minecraft: the synthetic island of the core's fixtures, shrunk to a
 * lattice of 288 x 288 nodes at 8 blocks (3 x 3 raster tiles), solved by the frozen solver with the pipeline's node kinds and
 * ownership. One solved terrain serves as several landmasses, the same stored form under another id each, so a test gets many
 * distinct landmasses from few solves. A solved landmass can be written to a folder and read back by another JVM
 * (the kill tests' children), which then needs no solver.
 */
public final class StoreLandmasses {
	public static final long SEED = 0x7a11_0000_0000_002aL;
	public static final int UNITS = 256;
	public static final double SEA = 62.0;
	public static final int NODES = 288;
	public static final int SPACING = 8;
	public static final int NODE_BUDGET = 1_000_000;
	private static final int COARSE = 256;
	private static final double SCALE = 3.0;
	private static final String[][] SMALL_ISLAND = {
		{ "erosion", "areaChannel", "15000" }, { "erosion", "areaFloodplain", "15000" }, { "erosion", "channelWidthCoefficient", "0.03" },
		{ "erosion", "lakeMinDepth", "1" }, { "erosion", "lakeMinArea", "432" }, { "erosion", "channelHeadArea", "8000" },
		{ "network", "areaChannel", "15000" }, { "network", "widthCoefficient", "0.03" },
	};

	private StoreLandmasses() {
	}

	/** The identity of the tests' world. */
	public static FluvialRepository.Identity identity() {
		return new FluvialRepository.Identity(SEED, ArtifactFingerprint.hashUtf8("landmass store test input"), ArtifactFingerprint.hashUtf8("landmass store test settings"),
			UNITS, SEA);
	}

	public static String domainId(int index) {
		return ArtifactFingerprint.hashUtf8("landmass store test landmass " + index).value().substring(0, LandmassEntry.DOMAIN_ID_LENGTH);
	}

	/** A world store with no seeded entry, created in place. */
	public static void createEmptyStore(Path root) throws IOException {
		LandmassStore.create(root, identity(), NODE_BUDGET).finish();
	}

	/** Solves a synthetic island for the current store writer under landmass {@code index}; about a second. */
	public static PreparedLandmass solve(int terrain, int index) {
		return prepared(index, solve(terrain).withCurrentStoredFormVersion());
	}

	/** Solves the same terrain for tests that publish through the current store writer. */
	static PreparedLandmass solveCurrent(int terrain, int index) {
		return solve(terrain, index);
	}

	private static HydrologyResult solve(int terrain) {
		int originX = terrain * 4096 - 8192, originZ = 1024 - terrain * 2048;
		SyntheticIsland island = new SyntheticIsland(100 + terrain, SEA, NODES * SPACING * SCALE / 2, NODES * SPACING * SCALE / 2, 0.36 * NODES * SPACING * SCALE);
		int n = NODES * NODES;
		float[] base = new float[n], erodibility = new float[n], rain = new float[n];
		int anchor = 0;
		for (int j = 0; j < NODES; j++) {
			for (int i = 0; i < NODES; i++) {
				int node = j * NODES + i;
				double x = i * SPACING * SCALE, z = j * SPACING * SCALE;
				base[node] = (float) island.height(x, z);
				erodibility[node] = (float) island.erodibility(x, z);
				rain[node] = Drivers.rain((float) island.moisture(x, z), 0f, 1f);
				if (base[node] > base[anchor]) {
					anchor = node;
				}
			}
		}
		byte[] land = new byte[n];
		int[] queue = new int[n];
		int head = 0, tail = 0;
		land[anchor] = 1;
		queue[tail++] = anchor;
		while (head < tail) {
			int c = queue[head++];
			int i = c % NODES, j = c / NODES;
			for (int[] step : new int[][] { { 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 } }) {
				int a = i + step[0], b = j + step[1];
				if (a < 0 || b < 0 || a >= NODES || b >= NODES) {
					continue;
				}
				int m = b * NODES + a;
				if (land[m] == 0 && base[m] > SEA) {
					land[m] = 1;
					queue[tail++] = m;
				}
			}
		}
		byte[] kinds = InputRules.nodeKinds(base, land, SEA);
		byte[] owned = InputRules.ownership(kinds, NODES, NODES, InputRules.OWN_RING);
		ErosionParameters.Builder erosion = ErosionParameters.builder();
		erosion.set("seaLevel", Double.toString(SEA));
		erosion.set("threads", "2");
		ChannelNetwork.Parameters network = new ChannelNetwork.Parameters();
		for (String[] p : SMALL_ISLAND) {
			if (p[0].equals("network")) {
				network.set(p[1], p[2]);
			} else {
				erosion.set(p[1], p[2]);
			}
		}
		HydrologyResult result = HydrologySolver.solve(new HydrologyInput(originX, originZ, SPACING, NODES, NODES, SEA, base, kinds, owned, erodibility, rain,
			erosion.build(), network, new ReadParameters(), null));
		if (result.empty) {
			throw new IllegalStateException("test terrain " + terrain + " solved empty: " + result.emptyReason);
		}
		return result;
	}

	/** The same stored form as another landmass: under that landmass's id (the store does not look at where a landmass lies). */
	public static PreparedLandmass at(PreparedLandmass solved, int index) {
		return prepared(index, solved.stored(), solved.storedFormHash());
	}

	private static PreparedLandmass prepared(int index, HydrologyResult result) {
		return prepared(index, result.stored, ArtifactFingerprint.parse(result.contentHash));
	}

	private static PreparedLandmass prepared(int index, StoredForm stored, ArtifactFingerprint hash) {
		return new PreparedLandmass(details(index, stored), stored, hash, ArtifactFingerprint.hashUtf8("landmass store test input of " + index));
	}

	/** What a producer would say of the landmass, here read from the stored form: land is every owned node that is not ocean. */
	public static PreparedLandmass.Details details(int index, StoredForm stored) {
		StoredForm.Header h = stored.header;
		TreeSet<Long> coarse = new TreeSet<>();
		for (StoredForm.Tile tile : stored.tiles) {
			if (tile == null) {
				continue;
			}
			for (int b = StoredForm.APRON_LO; b < StoredForm.APRON_LO + StoredForm.TILE; b++) {
				for (int a = StoredForm.APRON_LO; a < StoredForm.APRON_LO + StoredForm.TILE; a++) {
					int flags = tile.flags[b * StoredForm.EDGE + a];
					if ((flags & StoredForm.OWNED) != 0 && (flags & StoredForm.OCEAN) == 0) {
						int x = (int) (h.originX + (tile.tx * StoredForm.TILE + a - StoredForm.APRON_LO) * h.spacing);
						int z = (int) (h.originZ + (tile.tz * StoredForm.TILE + b - StoredForm.APRON_LO) * h.spacing);
						coarse.add(((long) Math.floorDiv(x, COARSE) << 32) | Integer.toUnsignedLong(Math.floorDiv(z, COARSE)));
					}
				}
			}
		}
		return new PreparedLandmass.Details(domainId(index), NODE_BUDGET, true, new long[] { index, 1000L + index },
			CoarseLand.of(COARSE, coarse.stream().mapToLong(Long::longValue).toArray()));
	}

	/** Writes the landmasses for another JVM: raster and vectors through StoredFormFiles, and a list of their indices and keys. */
	public static void save(Path folder, Map<Integer, PreparedLandmass> landmasses) throws IOException {
		FluvialRepository.Identity identity = identity();
		HydrologyArtifactStore store = new HydrologyArtifactStore(folder, LandmassStore.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		List<String> lines = new ArrayList<>();
		for (Map.Entry<Integer, PreparedLandmass> landmass : new TreeMap<>(landmasses).entrySet()) {
			PreparedLandmass prepared = landmass.getValue();
			StoredFormFiles.Written written = StoredFormFiles.write(store, identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(),
				prepared.details().domainId(), identity.unitsPerNormalized(), prepared.inputContentHash(), prepared.stored());
			lines.add(landmass.getKey() + " " + written.raster().fingerprint().value() + " " + written.vectors().fingerprint().value());
		}
		Files.write(folder.resolve("landmasses.txt"), lines, StandardCharsets.US_ASCII);
	}

	public static Map<Integer, PreparedLandmass> load(Path folder) throws IOException {
		HydrologyArtifactStore store = new HydrologyArtifactStore(folder, LandmassStore.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		Map<Integer, PreparedLandmass> landmasses = new TreeMap<>();
		for (String line : Files.readAllLines(folder.resolve("landmasses.txt"), StandardCharsets.US_ASCII)) {
			String[] parts = line.split(" ");
			int index = Integer.parseInt(parts[0]);
			StoredForm stored = StoredFormFiles.read(store, LandmassStore.LIMITS,
				new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, ArtifactFingerprint.parse(parts[1])),
				new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, ArtifactFingerprint.parse(parts[2])));
			landmasses.put(index, prepared(index, stored, ArtifactFingerprint.parse(raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash.of(stored))));
		}
		return landmasses;
	}
}
