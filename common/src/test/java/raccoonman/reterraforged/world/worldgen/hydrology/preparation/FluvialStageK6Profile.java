package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Records loaded class resources, then delegates unchanged to the existing full-preparation profiler. */
public final class FluvialStageK6Profile {
	static final String CACHE_CLASS = "raccoonman.reterraforged.world.worldgen.noise.module.ErosionInputCache";
	private static final Gson JSON = new GsonBuilder().setPrettyPrinting().serializeNulls().create();
	private static final List<String> WATCHED = List.of(
		"raccoonman.reterraforged.world.worldgen.noise.module.Noises",
		"raccoonman.reterraforged.world.worldgen.cell.terrain.Populators",
		"raccoonman.reterraforged.world.worldgen.noise.module.Erosion",
		CACHE_CLASS,
		"raccoonman.reterraforged.world.worldgen.hydrology.preparation.LatticeSampler",
		"raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologicalConditioner",
		"raccoonman.reterraforged.world.worldgen.hydrology.v2.FlowRouting",
		"raccoonman.reterraforged.world.worldgen.hydrology.v2.LateralPlanation",
		"raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService",
		"raccoonman.reterraforged.world.worldgen.hydrology.v2.StageTimer");

	private FluvialStageK6Profile() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length == 1 && args[0].equals("--help")) {
			FluvialStageKProfile.main(args);
			return;
		}
		var options = FluvialStageKProfile.Options.parse(args);
		ClassLoader loader = FluvialStageK6Profile.class.getClassLoader();
		var record = new JsonObject();
		record.addProperty("schema", 1);
		record.addProperty("createdUtc", Instant.now().toString());
		record.addProperty("delegate", FluvialStageKProfile.class.getName());
		record.addProperty("initializationRequested", false);
		record.add("wrapper", describeClass(FluvialStageK6Profile.class.getName(), loader));
		var classes = new JsonArray();
		for (String name : WATCHED) classes.add(describeClass(name, loader));
		record.add("classes", classes);
		writeFreshSidecar(options.output(), record);
		FluvialStageKProfile.main(args);
	}

	static JsonObject describeClass(String name, ClassLoader loader) throws ClassNotFoundException, IOException {
		var entry = new JsonObject();
		entry.addProperty("class", name);
		entry.addProperty("optional", name.equals(CACHE_CLASS));
		Class<?> type;
		try {
			type = Class.forName(name, false, loader);
		} catch (ClassNotFoundException absent) {
			if (!name.equals(CACHE_CLASS)) throw absent;
			entry.addProperty("present", false);
			entry.addProperty("resource", (String) null);
			entry.addProperty("sha256", (String) null);
			entry.addProperty("bytes", (Number) null);
			return entry;
		}
		var resource = type.getResource("/" + type.getName().replace('.', '/') + ".class");
		if (resource == null) throw new IOException("Missing resource for loaded class " + name);
		byte[] bytes;
		try (var stream = resource.openStream()) { bytes = stream.readAllBytes(); }
		entry.addProperty("present", true);
		entry.addProperty("resource", resource.toString());
		entry.addProperty("bytes", bytes.length);
		try {
			entry.addProperty("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
		} catch (NoSuchAlgorithmException impossible) {
			throw new AssertionError(impossible);
		}
		return entry;
	}

	static Path writeFreshSidecar(Path requested, JsonObject record) throws IOException {
		Path absolute = requested.toAbsolutePath().normalize();
		if (absolute.getParent() == null) throw new IOException("A fresh output directory with an existing parent is required");
		Path output = absolute.getParent().toRealPath().resolve(absolute.getFileName());
		if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Profiler output already exists: " + output);
		Path sidecar = output.resolveSibling(output.getFileName() + ".classes.json");
		record.addProperty("output", output.toString());
		try (var writer = Files.newBufferedWriter(sidecar, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			JSON.toJson(record, writer);
		}
		return sidecar;
	}
}
