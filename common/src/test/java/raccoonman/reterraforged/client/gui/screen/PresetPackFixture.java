package raccoonman.reterraforged.client.gui.screen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.mojang.serialization.JsonOps;

import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceKey;
import raccoonman.reterraforged.data.worldgen.preset.PresetClimateNoise;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities.RegistryDirectories;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * The files of a preset datapack that REALISTIC export and import read, written in their codec form where the preset datagen puts
 * them: the preset and the two terrain noises the transport identity binds, in the registry directories of the running loader or
 * of a given one. A test JVM cannot run the preset datagen (it registers RTF's content types into frozen registries), so these are
 * the same codecs the datagen applies to the same values.
 */
public final class PresetPackFixture {
	public static final String PACK_METADATA = "pack.mcmeta";
	public static final String PRESET = presetPath(RegistryDirectories.RUNNING);
	public static final List<ResourceKey<Noise>> TERRAIN_NOISES = List.of(PresetTerrainTypeNoise.GROUND, PresetClimateNoise.BIOME_EDGE_SHAPE);
	/** NeoForge's and Fabric's directories: a modded registry under its own namespace. */
	public static final RegistryDirectories LOADER = registry -> registry.location().getNamespace() + "/" + registry.location().getPath();

	private PresetPackFixture() {
	}

	public static String presetPath(RegistryDirectories directories) {
		return "data/" + FileToIdConverter.json(directories.of(RTFRegistries.PRESET)).idToFile(Preset.KEY.location()).toString().replace(':', '/');
	}

	public static String noisePath(ResourceKey<Noise> key) {
		return noisePath(RegistryDirectories.RUNNING, key);
	}

	public static String noisePath(RegistryDirectories directories, ResourceKey<Noise> key) {
		return "data/" + FileToIdConverter.json(directories.of(RTFRegistries.NOISE)).idToFile(key.location()).toString().replace(':', '/');
	}

	/** Writes the preset datapack's REALISTIC inputs under a pack root and returns their paths, in writing order. */
	public static List<String> write(Path pack, Preset preset) throws IOException {
		return write(pack, preset, RegistryDirectories.RUNNING);
	}

	public static List<String> write(Path pack, Preset preset, RegistryDirectories directories) throws IOException {
		FluvialTransportTestBootstrap.bootstrap();
		List<String> written = new ArrayList<>();
		Files.createDirectories(pack);
		Files.writeString(pack.resolve(PACK_METADATA), "{\"pack\":{\"pack_format\":48,\"description\":\"REALISTIC test preset\"}}");
		written.add(PACK_METADATA);
		String presetPath = presetPath(directories);
		write(pack, presetPath, Preset.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, preset).getOrThrow().toString());
		written.add(presetPath);
		var noises = TestContexts.noise(preset);
		for (var key : TERRAIN_NOISES) {
			String path = noisePath(directories, key);
			write(pack, path, Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, noises.getOrThrow(key).value()).getOrThrow().toString());
			written.add(path);
		}
		return written;
	}

	private static void write(Path pack, String path, String json) throws IOException {
		Path file = pack.resolve(path);
		Files.createDirectories(file.getParent());
		Files.writeString(file, json);
	}
}
