package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.world.level.ChunkPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreRefinement.WetColumn;

/** Read the published island in WORLD mode. Never prepare, export, or touch its artifact timestamps. */
final class A8ShoreFixture implements AutoCloseable {
	// Server performance.conf for this product. Tile coordinates are signed; shift, do not divide towards zero.
	static final int TILE_SIZE = 3, BATCH_COUNT = 6, SIDE = 16 << TILE_SIZE;
	static final int PER_COHORT = 64;
	// Seed 14, production algorithm 25, built at 5cdae18a. Keep the historical A8 test selectors.
	private static final String RUN = "20261219-045945-417526-T2-14-Gate5c";
	private static final String SETTINGS = "1f99e77ce6e516d64e09fb226df5bed2029257a085c0d37943352577abfd2419";
	private static final String MANIFEST = "ebcdbcf7a9a0984e802f122fb0269838517364dacbac6a60665ee9dc01cafbaf";
	final FluvialRepository.Opened store;
	final RealisticFluvialOverlay overlay;
	final GeneratorContext context;
	final FluvialReader reader;
	final List<WetColumn> shores;
	final Set<Long> refined = new HashSet<>();
	final Map<ChunkPos, String> chunks = new LinkedHashMap<>();

	static boolean enabled() {
		return System.getenv("RTF_GATE_OUTPUT") != null || !System.getenv().getOrDefault("RTF_A8_RUN", "").isBlank();
	}

	static A8ShoreFixture open() throws Exception {
		Path preset = Path.of(System.getenv("RTF_OWNER_PRESET"));
		String run = System.getenv("RTF_A8_RUN");
		// The delivery gate supplies round6/fixtures/owner-preset/owner-preset.json.
		// A missing published product must fail the gate, never silently skip the matrix.
		Path source = run == null || run.isBlank()
			? preset.resolveSibling("../../../bench/runs").resolve(RUN).normalize() : Path.of(run);
		return new A8ShoreFixture(source, preset);
	}

	static Path reportDirectory() throws IOException {
		String report = System.getenv("RTF_CACHE_REPORT");
		return Files.createDirectories(report == null
			? Path.of(System.getenv("RTF_GATE_OUTPUT"), "cache-matrix-v25") : Path.of(report));
	}

	private A8ShoreFixture(Path run, Path presetFile) throws Exception {
		TestContexts.bootstrapMinecraft();
		Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(Files.readString(presetFile))).getOrThrow();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().fastMode = false;
		preset.fluvialErosion().maximumComputedIslands = 1;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		var noise = TestContexts.noise(preset);
		var request = FluvialPreparationRequest.forEditor(preset, noise, 14);
		var meta = JsonParser.parseString(Files.readString(run.resolve("meta.json"))).getAsJsonObject();
		assertEquals(14, meta.get("seed").getAsInt());
		assertEquals("10447733384787487526", meta.get("worldHash").getAsString());
		assertEquals(MANIFEST + ".manifest.rtfh", meta.get("manifest").getAsString());
		assertEquals(meta.get("input").getAsString(), request.inputFingerprint().value());
		// The product keeps the settings identity of its producer; this build's names newer rules.
		assertEquals(SETTINGS, meta.get("settings").getAsString());
		var identity = new FluvialRepository.Identity(14, request.inputFingerprint(), ArtifactFingerprint.parse(SETTINGS),
			meta.get("unitsPerNormalized").getAsInt(), meta.get("seaLevel").getAsDouble());
		var key = new ArtifactKey(ArtifactKind.MANIFEST, WorldFluvialManifest.V3.SEMANTIC_VERSION, ArtifactFingerprint.parse(MANIFEST));
		store = FluvialRepository.open(run.resolve("product"), key, identity, RasterTileCache.DEFAULT_CAPACITY);
		overlay = store.overlay();
		reader = overlay.islands().getFirst().reader();
		shores = reader.adaptiveFacts().lakeShore().columns();
		assertEquals(223, shores.size(), "v25 certified shore census");
		for (WetColumn s : shores) refined.add(ChunkPos.asLong(s.x(), s.z()));
		context = GeneratorContext.makeCached(request.preset(), noise, 14, TILE_SIZE, BATCH_COUNT, false, overlay);
	}

	static ChunkPos tile(ChunkPos p) {
		return new ChunkPos(p.x >> TILE_SIZE, p.z >> TILE_SIZE);
	}

	static ChunkPos tileAt(int x, int z) {
		return new ChunkPos(x >> (4 + TILE_SIZE), z >> (4 + TILE_SIZE));
	}

	// Distance in blocks to the nearest column IN ANOTHER TILE. The first column at either edge is distance 1.
	static int edge(int x, int z) {
		return Math.min(axisEdge(x), axisEdge(z));
	}

	private static int axisEdge(int x) {
		int local = Math.floorMod(x, SIDE);
		return Math.min(local + 1, SIDE - local);
	}

	private static int gap(int x, int min) {
		return Math.max(0, Math.max(min - x, x - min - 15));
	}

	private boolean reaches(ChunkPos p) {
		return overlay.intersects(p.getMinBlockX() - 1, p.getMinBlockZ() - 1, p.getMaxBlockX() + 1, p.getMaxBlockZ() + 1);
	}

	// Invert the support of a 16x16 chunk. A distance of 17 is guaranteed, 64 is the settle limit;
	// step tracing can visit 72 plus one cardinal neighbour. Only a lookup trace demonstrates a conditional hit.
	void select(Path directory) throws IOException {
		Map<ChunkPos, Integer> cross = new HashMap<>();
		Set<ChunkPos> owners = new HashSet<>(), shield = new HashSet<>(), near = new HashSet<>();
		for (WetColumn s : shores) {
			int cx = s.x() >> 4, cz = s.z() >> 4;
			owners.add(new ChunkPos(cx, cz));
			for (int z = cz - 5; z <= cz + 5; z++) {
				for (int x = cx - 5; x <= cx + 5; x++) {
					ChunkPos p = new ChunkPos(x, z);
					int dx = gap(s.x(), x << 4), dz = gap(s.z(), z << 4), d = Math.max(dx, dz);
					if (d > 73 || Math.min(dx, dz) > 72) continue;
					near.add(p);
					if (tile(p).equals(tileAt(s.x(), s.z())) || !reaches(p)) continue;
					cross.merge(p, d, Math::min);
					if (dx + dz == 1) shield.add(p);
				}
			}
		}
		// The planner samples the full settle halo and its outer ring even before tracing flows.
		cross.keySet().stream().filter(p -> cross.get(p) <= FluvialWaterPlanner.SETTLE_RADIUS + 1)
			.sorted(Comparator.<ChunkPos>comparingInt(cross::get).thenComparingInt(p -> p.z).thenComparingInt(p -> p.x))
			.limit(PER_COHORT).forEach(p -> chunks.put(p, "shore"));
		assertEquals(PER_COHORT, chunks.size(), "mandatory cross-tile shore readers");
		controls(near);
		assertEquals(2 * PER_COHORT, chunks.size(), "shore readers and settled controls");

		try (var out = Files.newBufferedWriter(directory.resolve("coverage.tsv"))) {
			out.write("chunkX\tchunkZ\tnearestCross\tshieldD4\townsRefined\tcohort\n");
			var all = new HashSet<>(cross.keySet());
			all.addAll(owners);
			all.addAll(chunks.keySet());
			for (var p : all.stream().sorted(Comparator.comparingInt((ChunkPos p) -> p.z).thenComparingInt(p -> p.x)).toList()) {
				out.write(p.x + "\t" + p.z + "\t" + cross.get(p) + "\t" + shield.contains(p) + "\t" + owners.contains(p)
					+ "\t" + chunks.getOrDefault(p, "-") + "\n");
			}
		}
	}

	// Ordinary channel chunks beyond even the trace bound. Include river mouths for the treasure predicate.
	private void controls(Set<ChunkPos> near) {
		var v = reader.vectors();
		var sample = new BlockSample();
		for (int pass = 0; pass < 2; pass++) {
			int goal = pass == 0 ? PER_COHORT + PER_COHORT / 2 : PER_COHORT * 2;
			for (int stream = 0; stream < v.streamCount && chunks.size() < goal; stream++) {
				if (v.kind != null && v.kind[stream] != ChannelVectors.KIND_ACTIVE) continue;
				if (pass == 0 && v.end[stream] != ChannelVectors.END_OCEAN) continue;
				for (int i = v.start[stream + 1] - 1; i >= v.start[stream] && chunks.size() < goal; i--) {
					int x = Math.round(v.x[i]), z = Math.round(v.z[i]);
					ChunkPos p = new ChunkPos(x >> 4, z >> 4);
					if (near.contains(p) || chunks.containsKey(p)) continue;
					reader.sample(x, z, 200.0, sample);
					if (sample.owned && sample.landform == BlockSample.CHANNEL && Math.floor(sample.water) > (int) sample.height
							&& hasSettledWater(p)) {
						chunks.put(p, "control");
						if (pass == 0) break;
					}
				}
			}
		}
	}

	private boolean hasSettledWater(ChunkPos p) {
		// Qualify against HOT only. A dry miss in either cold arm must fail the test, not remove a control.
		Cell cell = new Cell();
		var plan = FluvialWaterPlanner.plan(context.levels, (x, z) -> {
			context.lookup.applyCell(cell.reset(), x, z, true, false);
			return cell;
		}, p.getMinBlockX(), p.getMinBlockZ());
		for (int i = 0; i < WaterPlan.COLUMNS; i++) {
			if (plan.hasWater(i) && plan.profile(i).length > 0) return true;
		}
		return false;
	}

	@Override
	public void close() {
		context.close();
		store.close();
	}
}
