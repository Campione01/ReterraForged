package raccoonman.reterraforged.world.worldgen.biome.territory;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.resources.ResourceLocation;

/** RTF's own files that name single biomes, each with the reason beside it. */
final class NamedBiomes {
	private static final String FOLDER = "/META-INF/biomes/";

	private NamedBiomes() {
	}

	/** @param value reads what the file says about one biome */
	static <T> Map<ResourceLocation, T> read(String file, Function<JsonObject, T> value) {
		try (var input = NamedBiomes.class.getResourceAsStream(FOLDER + file)) {
			Map<ResourceLocation, T> named = new HashMap<>();
			JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject().entrySet()
				.forEach(entry -> named.put(ResourceLocation.parse(entry.getKey()), value.apply(entry.getValue().getAsJsonObject())));
			return named;
		} catch (IOException unreadable) {
			throw new IllegalStateException("Unreadable file of RTF's own: " + FOLDER + file, unreadable);
		}
	}
}
