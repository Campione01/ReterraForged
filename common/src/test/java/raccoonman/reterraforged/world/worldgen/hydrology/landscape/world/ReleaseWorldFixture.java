package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagKey;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialRunoffProfile;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * A world of the release 0.0.9 and what the generator reads in it there.
 * <p>
 * The files under {@value #ROOT} were written by {@link #main}, compiled against the classes of that release (commit 1512b8fb). They stand
 * for the worlds that players have and are never written again: a later build opens this world and reads the same columns, or the change
 * that prevents it is wrong. This class uses only what both builds have, so it can write another world of that release if one is needed.
 */
public final class ReleaseWorldFixture {
	static final String ROOT = "/fluvial/release-0.0.9/";
	/** 0.0.11 at a52fe7af9, this fixture's preset promoted by that release's forNewWorld(). */
	static final String DELTAS = "/fluvial/release-0.0.11/";
	/** The same fixture made by 0.0.12 at f2ee9184. */
	static final String COMPACT = "/fluvial/release-0.0.12/";
	static final String WORLD = "world.zip", PRESET = "preset.json", COLUMNS = "columns.txt", PRESETS = "presets.json", IDENTITIES = "identities.txt";
	/** The line of {@value #IDENTITIES} for the preset the owner plays, which is not in the repository. */
	static final String OWNER = "owner", OWNER_PRESET = "RTF_OWNER_PRESET";
	static final long SEED = 9;
	/** The landmass that came with the datapack, the one explored in the release, and the one no player had reached. */
	static final BlockPos SEEDED = new BlockPos(0, 0, 0), EXPLORED = new BlockPos(2560, 0, 0), UNTOUCHED = new BlockPos(-2560, 0, 0);

	/** A block rectangle from (x, z), read in every {@code step}-th column and hashed by squares. */
	private record Window(String name, int x, int z, int sizeX, int sizeZ, int square, int step) {
	}

	/** Both landmasses as single columns are read, then the lake, the rivers, their joint valley and the mouth as chunks read them. */
	private static final List<Window> STORED = List.of(new Window("seeded", -320, -320, 640, 640, 320, 8), new Window("explored", 1760, -800, 1600, 1600, 320, 8),
		new Window("valleys", 2176, -192, 704, 576, 64, 1), new Window("mouth", 2464, 640, 128, 128, 64, 1));
	private static final List<Window> ADDED = List.of(new Window("added", -3360, -800, 1600, 1600, 320, 8), new Window("valley", -2688, 0, 256, 256, 64, 1));

	private ReleaseWorldFixture() {
	}

	/** {@code <fresh working directory> <fresh output directory>}, with the classes of the release on the class path. */
	public static void main(String[] args) throws Exception {
		bootstrap();
		Path work = Files.createDirectory(Path.of(args[0]).toAbsolutePath()), output = Files.createDirectory(Path.of(args[1]).toAbsolutePath());
		Files.writeString(output.resolve(PRESET), text(encode(preset())));
		Preset preset = decode(JsonParser.parseString(Files.readString(output.resolve(PRESET))));
		var noises = noises(preset);
		Path world = Files.createDirectory(work.resolve("world"));
		begin(work, world, preset, noises);
		pack(world, output.resolve(WORLD));
		try (var session = open(world, preset, noises, System.out::println)) {
			describe(session.store());
			Files.writeString(output.resolve(COLUMNS), String.join("\n", columns(session.overlay(), preset, noises)) + "\n");
		}
		var presets = new JsonObject();
		var identities = new ArrayList<String>();
		for (var named : presets().entrySet()) {
			presets.add(named.getKey(), encode(named.getValue()));
			identities.add(identity(named.getKey(), decode(presets.get(named.getKey())), null));
		}
		identities.add(identity(OWNER, ownersPreset(System.getenv(OWNER_PRESET)), null));
		Files.writeString(output.resolve(PRESETS), text(presets));
		Files.writeString(output.resolve(IDENTITIES), String.join("\n", identities) + "\n");
	}

	/** Call it before a preset or a world of this fixture is used. */
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
		// The solver's rock table names the terrain types of a whole preset; the fixture's own has only one.
		var whole = TestContexts.preset();
		GeneratorContext.makeUncached(whole, TestContexts.noise(whole), (int) SEED, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, null).close();
	}

	/** As a player does it: prepared in the editor, started from its datapack, one more landmass reached in play. */
	private static void begin(Path work, Path world, Preset preset, HolderGetter<Noise> noises) throws Exception {
		var service = new FluvialPreparationService(work.resolve("preview"), 4);
		var prepared = service.prepare(FluvialPreparationRequest.forEditor(preset, noises, SEED), () -> false, ignored -> {});
		Path pack = work.resolve("pack");
		var artifacts = HydrologyArtifactStore.at(prepared.storeDirectory(), FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(),
			CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		WorldFluvialBundleExporter.exportPreparedV4(pack, artifacts, prepared.manifest(), prepared.canonicalLandmasses(),
			FluvialTransportIdentities.active(new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, SEED, preset, noises)));
		var origin = new PackLocationInfo("release-world", Component.literal("release-world"), PackSource.WORLD, Optional.empty());
		try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(new PathPackResources(origin, pack)))) {
			var request = new FluvialOverlayRequest(world, resources, WorldFluvialBinding.DIMENSION_ID, SEED, preset, noises);
			try (var session = (ExploredLandscape) WorldFluvialRepositoryLoader.standard().open(request).session()) {
				if (!session.overlay().owns(SEEDED.getX(), SEEDED.getZ()) || !session.overlay().owns(EXPLORED.getX(), EXPLORED.getZ())) {
					throw new IllegalStateException("The terrain has no land where the fixture needs it");
				}
			}
		}
	}

	/** Opens a begun world from its own store. Its datapack must not be asked. */
	static ExploredLandscape open(Path world, Preset preset, HolderGetter<Noise> noises, Consumer<String> log) throws FluvialOverlayUnavailableException {
		var loader = new WorldFluvialRepositoryLoader(ignored -> {
			throw new AssertionError("a begun world was opened from its datapack");
		}, 96, log, log);
		return (ExploredLandscape) loader.open(new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, SEED, preset, noises)).session();
	}

	private static void describe(LandmassStore store) throws Exception {
		var entries = new ArrayList<LandmassEntry>(store.seeded());
		store.explored().forEach(listed -> entries.add(listed.entry()));
		for (var entry : entries) {
			try (var opened = store.open(entry, 4)) {
				var vectors = opened.island().reader().vectors();
				int joins = 0, lakes = 0;
				for (byte end : vectors.end) if (end == 0) joins++;
				for (float level : vectors.lakeLevel) if (!Float.isNaN(level)) lakes++;
				System.out.println(entry.domainId() + " " + entry.origin() + " " + entry.ownedBox() + " streams " + vectors.streamCount + ", joins " + joins
					+ ", lakes " + lakes + ", block columns " + opened.island().reader().adaptiveFacts().blockFacts().columns().size() + ", rills " + entry.rills());
			}
		}
	}

	/** The columns of the two landmasses that the release stored: a hash for each square, then the first column of each kind in full. */
	static List<String> columns(FluvialOverlay overlay, Preset preset, HolderGetter<Noise> noises) {
		return columns(overlay, preset, noises, STORED);
	}

	static List<String> oldTile(FluvialOverlay overlay, Preset preset, HolderGetter<Noise> noises) {
		return columns(overlay, preset, noises, List.of(new Window("tile", 2176, -128, 128, 128, 128, 1)));
	}

	/** The columns of the landmass that the release did not store. */
	static List<String> addedColumns(FluvialOverlay overlay, Preset preset, HolderGetter<Noise> noises) {
		return columns(overlay, preset, noises, ADDED);
	}

	private static List<String> columns(FluvialOverlay overlay, Preset preset, HolderGetter<Noise> noises, List<Window> windows) {
		var lines = new ArrayList<String>();
		var examples = new TreeMap<String, String>();
		var context = GeneratorContext.makeCached(preset, noises, (int) SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, true, overlay);
		try {
			for (var window : windows) read(context, window, lines, examples);
		} finally {
			context.close();
		}
		lines.addAll(examples.values());
		return lines;
	}

	private static void read(GeneratorContext context, Window window, List<String> lines, Map<String, String> examples) {
		var cell = new Cell();
		for (int startZ = window.z; startZ < window.z + window.sizeZ; startZ += window.square) {
			for (int startX = window.x; startX < window.x + window.sizeX; startX += window.square) {
				var digest = sha256();
				for (int z = startZ; z < startZ + window.square; z += window.step) {
					for (int x = startX; x < startX + window.square; x += window.step) {
						context.lookup.applyCell(cell.reset(), x, z, window.step == 1, true);
						String column = column(cell);
						digest.update(column.getBytes(StandardCharsets.UTF_8));
						examples.putIfAbsent(kind(cell), "column " + x + " " + z + ": " + column);
					}
				}
				lines.add(window.name + " " + startX + " " + startZ + " " + HexFormat.of().formatHex(digest.digest(), 0, 8));
			}
		}
	}

	private static String kind(Cell cell) {
		var block = cell.fluvialBlock;
		return cell.fluvialLandform + " " + (block == null ? "" : block.wet() + " " + block.material() + " " + block.faces().size()) + " " + (cell.fluvialRill != null)
			+ " " + cell.fluvialGorgeWall + " " + cell.fluvialTerraceLevel + " " + Float.isNaN(cell.fluvialBankBaseHeight);
	}

	/** What the hydrology says about a column. Floats are written so that they read back exactly. */
	static String column(Cell cell) {
		var text = new StringBuilder(160);
		text.append("height ").append(cell.height).append(" water ").append(cell.fluvialWaterLevel).append(" landform ").append(cell.fluvialLandform)
			.append(" terrain ").append(cell.terrain.getName()).append(" river ").append(cell.riverMask).append(' ').append(cell.erosionMask)
			.append(" terrace ").append(cell.fluvialTerraceLevel).append(" gorge ").append(cell.fluvialGorgeWall)
			.append(" bank ").append(cell.fluvialBankBaseHeight).append(' ').append(cell.fluvialBankBaseGradient).append(" climate ").append(cell.fluvialRiverClimate);
		if (cell.fluvialRill != null) {
			text.append(" rill ").append(cell.fluvialRill.bedY()).append(' ').append(cell.fluvialRill.waterY()).append(' ').append(cell.fluvialRill.role());
		}
		var block = cell.fluvialBlock;
		if (block != null) {
			text.append(" block ").append(block.solidTopY()).append(' ').append(block.waterTopY()).append(' ').append(block.wet()).append(' ').append(block.material())
				.append(' ').append(block.materialDepth()).append(' ').append(block.bareBedrock()).append(' ').append(block.sectionOnly()).append(' ').append(block.materialOnly());
			if (block.section() != null) text.append(" section ").append(block.section().bankY()).append(' ').append(block.section().valleyFloorY());
			for (var face : block.faces()) text.append(" face ").append(face.side()).append(' ').append(face.bottomY()).append(' ').append(face.topY()).append(' ').append(face.material());
			for (var layer : block.layers()) text.append(" layer ").append(layer.bottomY()).append(' ').append(layer.topY()).append(' ').append(layer.material());
		}
		return text.toString();
	}

	/** The built-in presets with REALISTIC hydrology, and one that keeps the runoff of before the climate, whose identity covers every setting. */
	private static Map<String, Preset> presets() {
		var presets = new LinkedHashMap<String, Preset>();
		presets.put("rtf_default", Presets.makeRTFDefault());
		presets.put("legacy_default", Presets.makeLegacyDefault());
		presets.put("legacy_vanillaish", Presets.makeLegacyVanillaish());
		presets.put("legacy_beautiful", Presets.makeLegacyBeautiful());
		presets.put("legacy_lite", Presets.makeLegacyLite());
		presets.put("legacy_huge_biomes", Presets.makeLegacyHugeBiomes());
		presets.put("rtf_default_with_legacy_runoff", Presets.makeRTFDefault());
		presets.get("rtf_default_with_legacy_runoff").fluvialErosion().runoffProfile = FluvialRunoffProfile.LEGACY;
		for (var preset : presets.values()) preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return presets;
	}

	/** The preset the owner plays. Its file is older than the choice of the hydrology. */
	static Preset ownersPreset(String file) throws IOException {
		Preset preset = decode(JsonParser.parseString(Files.readString(Path.of(file))));
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return preset;
	}

	/** What a world with this preset is bound to, with {@code settings} in place of this build's own settings fingerprint. */
	static String identity(String name, Preset preset, ArtifactFingerprint settings) throws IOException {
		FluvialTransportIdentity seal = FluvialTransportIdentities.active(new FluvialOverlayRequest(Path.of("."), null, WorldFluvialBinding.DIMENSION_ID, SEED,
			preset, TestContexts.noise(preset)));
		var terrain = settings == null ? seal.terrain()
			: FluvialTransportIdentities.World.forProducer(preset, seal, StoredFormFiles.BANK_AND_LAKE_PROD_ALGORITHM_VERSION).transport().terrain();
		return name + " preset " + seal.preset() + " terrain " + terrain + " settings " + (settings == null ? seal.shaping() : settings) + " noises "
			+ seal.noiseRegistry() + " land " + IslandDomainFingerprint.from(preset).value() + " height " + seal.unitsPerNormalized() + " sea " + seal.seaLevel() + " " + seal.policy();
	}

	/** Three islands on the ground of {@link Ground}, small, with many rivers and lakes for their size. */
	private static Preset preset() {
		Preset preset = Presets.makeRTFDefault();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		preset.fluvialErosion().densityTicks = 200;
		preset.fluvialErosion().lakeAmount = 2.0;
		preset.fluvialErosion().landscapeAge = 60;
		preset.fluvialErosion().historyTicks = 150;
		preset.world().continent.continentType = ContinentType.INFINITE;
		preset.world().properties.worldHeight = Ground.WORLD_HEIGHT;
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.world().properties.spawnX = SEEDED.getX();
		preset.world().properties.spawnZ = SEEDED.getZ();
		var coast = preset.world().controlPoints;
		coast.deepOcean = -0.5F;
		coast.shallowOcean = -0.375F;
		coast.beach = -0.25F;
		coast.coast = -0.125F;
		coast.inland = -0.0625F;
		preset.island().enableArchipelago = false;
		var terrain = preset.terrain();
		terrain.general.globalHorizontalScale = 1.0F;
		terrain.general.globalVerticalScale = 0.0F;
		terrain.general.fancyMountains = false;
		for (var type : List.of(terrain.steppe, terrain.plains, terrain.hills, terrain.dales, terrain.badlands, terrain.torridonian, terrain.plateau,
			terrain.mountains, terrain.volcano)) {
			type.weight = type == terrain.plateau ? 1.0F : 0.0F;
			type.baseScale = 1.0F;
			type.verticalScale = 0.0F;
		}
		return preset;
	}

	/** The preset's noises with {@link Ground} as the ground under all terrain. */
	static HolderGetter<Noise> noises(Preset preset) {
		var original = TestContexts.noise(preset);
		var registry = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
		Holder.Reference<Noise> ground = registry.register(PresetTerrainTypeNoise.GROUND, new Ground(), RegistrationInfo.BUILT_IN);
		registry.freeze();
		return new HolderGetter<>() {
			@Override
			public Optional<Holder.Reference<Noise>> get(ResourceKey<Noise> key) {
				return PresetTerrainTypeNoise.GROUND.equals(key) ? Optional.of(ground) : original.get(key);
			}

			@Override
			public Optional<HolderSet.Named<Noise>> get(TagKey<Noise> tag) {
				return original.get(tag);
			}
		};
	}

	/**
	 * A small round island; east of it one that falls to the south, with two valleys that meet below a hollow in one of them; west of it
	 * one with a single valley. Only exact operations, so every machine has the same ground.
	 */
	public record Ground() implements Noise {
		public static final MapCodec<Ground> CODEC = MapCodec.unit(new Ground());
		static final int WORLD_HEIGHT = 256;
		private static final double SEA_FLOOR = 48, SHORE = 62, RADIUS = 720;

		private static double blocks(double x, double z) {
			if (x > 1280) return valleys(x - EXPLORED.getX(), z, 360, true);
			if (x < -1280) return valleys(x - UNTOUCHED.getX(), z, 0, false);
			double inland = 240 - Math.sqrt(x * x + z * z);
			return inland <= 0 ? SEA_FLOOR : SHORE + Math.min(inland * 0.22, 24);
		}

		private static double valleys(double x, double z, double spread, boolean hollow) {
			double inland = RADIUS - Math.max(Math.abs(x), Math.abs(z));
			if (inland <= 0) return SEA_FLOOR;
			double axis = spread * Math.min(1, Math.max(0, (320 - z) / 480));
			double land = (RADIUS - z) * 0.05 + Math.abs(Math.abs(x) - axis) * 0.2;
			if (hollow) {
				double away = (x + 210) * (x + 210) + (z + 40) * (z + 40);
				land -= 36 * Math.max(0, 1 - away / (150.0 * 150.0));
			}
			return SHORE + Math.min(inland * 0.22, land);
		}

		@Override public float compute(float x, float z, int seed) { return (float) (blocks(x, z) / WORLD_HEIGHT); }
		@Override public float minValue() { return 0.0F; }
		@Override public float maxValue() { return 1.0F; }
		@Override public Noise mapAll(Visitor visitor) { return visitor.apply(this); }
		@Override public MapCodec<? extends Noise> codec() { return CODEC; }
	}

	static Preset decode(JsonElement json) {
		return Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
	}

	private static JsonElement encode(Preset preset) {
		return Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow();
	}

	private static String text(JsonElement json) {
		return new GsonBuilder().setPrettyPrinting().create().toJson(json) + "\n";
	}

	static String resource(String name) throws IOException {
		try (InputStream input = resourceStream(name)) {
			return new String(input.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
		}
	}

	private static InputStream resourceStream(String name) throws IOException {
		String resource = name.startsWith("/") ? name : ROOT + name;
		InputStream input = ReleaseWorldFixture.class.getResourceAsStream(resource);
		if (input == null) throw new IOException("missing test resource " + resource);
		return input;
	}

	/** The world as the release left it. */
	static void unpack(Path world) throws IOException {
		unpack(world, ROOT);
	}

	static void unpack(Path world, String root) throws IOException {
		try (var zip = new ZipInputStream(resourceStream(root + WORLD))) {
			for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
				Path file = world.resolve(entry.getName());
				Files.createDirectories(file.getParent());
				Files.copy(zip, file);
			}
		}
	}

	private static void pack(Path world, Path target) throws IOException {
		var files = new TreeSet<String>();
		try (var walk = Files.walk(world)) {
			walk.filter(Files::isRegularFile).forEach(file -> files.add(world.relativize(file).toString().replace('\\', '/')));
		}
		try (var zip = new ZipOutputStream(Files.newOutputStream(target))) {
			zip.setLevel(Deflater.BEST_COMPRESSION);
			for (String name : files) {
				var entry = new ZipEntry(name);
				entry.setTimeLocal(LocalDateTime.of(2026, 12, 23, 0, 0));
				zip.putNextEntry(entry);
				Files.copy(world.resolve(name), zip);
				zip.closeEntry();
			}
		}
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException impossible) {
			throw new AssertionError(impossible);
		}
	}
}
