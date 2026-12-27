package raccoonman.reterraforged.world.worldgen.hydrology;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.BootstrapContext;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.data.worldgen.preset.PresetClimateNoise;
import raccoonman.reterraforged.data.worldgen.preset.PresetTerrainTypeNoise;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

public final class FluvialTransportIdentities {
	private static final int MAXIMUM_JSON_BYTES = 8 << 20;
	// The RTF Heightmap and Climate lookups used by GeneratorContext.
	private static final List<ResourceKey<Noise>> TERRAIN_NOISES = List.of(PresetTerrainTypeNoise.GROUND, PresetClimateNoise.BIOME_EDGE_SHAPE);

	private FluvialTransportIdentities() {}

	public record StagedPreset(Preset preset, FluvialTransportIdentity identity) {}

	/** Only terrain and shaping follow the producer. All other checks keep the active world's inputs. */
	public record World(FluvialRepository.Identity repository, FluvialTransportIdentity transport) {
		public static @Nullable World forProducer(Preset preset, FluvialTransportIdentity active, int producer) {
			var repository = FluvialRepository.Identity.forProducer(preset, active.seed(), producer);
			if (repository == null) return null;
			var transport = new FluvialTransportIdentity(active.seed(), active.dimension(), active.preset(), repository.inputFingerprint(),
				repository.settingsFingerprint(), active.noiseRegistry(), active.unitsPerNormalized(), active.seaLevel(), active.policy());
			return new World(repository, transport);
		}
	}

	/**
	 * The directory of a registry's elements in a datapack. The running one is the loader's: NeoForge and Fabric patch
	 * {@link Registries#elementsDirPath} to put a modded registry under its namespace, so RTF's preset datagen writes
	 * data/reterraforged/reterraforged/worldgen/preset/preset.json there, and vanilla reads data/reterraforged/worldgen/preset.
	 */
	@FunctionalInterface
	public interface RegistryDirectories {
		RegistryDirectories RUNNING = Registries::elementsDirPath;

		String of(ResourceKey<? extends Registry<?>> registry);
	}

	/** Editor Start and preset datagen both bootstrap these two inline definitions from the preset. */
	public static StagedPreset staged(Path pack, long seed, String dimension) throws IOException {
		return staged(pack, seed, dimension, RegistryDirectories.RUNNING);
	}

	/** The staged preset of a datapack whose registry directories follow {@code directories}. */
	public static StagedPreset staged(Path pack, long seed, String dimension, RegistryDirectories directories) throws IOException {
		Preset preset;
		try (InputStream input = Files.newInputStream(resource(pack, element(directories, RTFRegistries.PRESET, Preset.KEY.location())))) {
			preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, readJson(input)).getOrThrow();
		} catch (RuntimeException invalid) {
			throw new IOException("Cannot decode the staged fluvial preset", invalid);
		}
		ArtifactFingerprint staged = noiseDigest(key -> {
			try (InputStream input = Files.newInputStream(resource(pack, element(directories, RTFRegistries.NOISE, key.location())))) {
				return Noise.DIRECT_CODEC.parse(JsonOps.INSTANCE, readJson(input)).getOrThrow();
			}
		});
		ArtifactFingerprint expected = generatedNoiseDigest(preset);
		if (!staged.equals(expected)) throw new IOException("The staged preset does not reproduce the editor terrain noise registry");
		return new StagedPreset(preset, identity(preset, seed, dimension, staged));
	}

	public static FluvialTransportIdentity active(FluvialOverlayRequest request) throws IOException {
		ArtifactFingerprint noises;
		if (request.noises() != null) {
			noises = noiseDigest(key -> request.noises().getOrThrow(key).value());
		} else if (request.resources() != null) {
			noises = noiseDigest(key -> {
				try (InputStream input = request.resources().open(element(RegistryDirectories.RUNNING, RTFRegistries.NOISE, key.location()))) {
					return Noise.DIRECT_CODEC.parse(JsonOps.INSTANCE, readJson(input)).getOrThrow();
				}
			});
		} else {
			noises = generatedNoiseDigest(request.preset());
		}
		return identity(request.preset(), request.seed(), request.dimension(), noises);
	}

	public static ArtifactFingerprint noiseFingerprint(HolderGetter<Noise> registry) throws IOException {
		return noiseDigest(key -> registry.getOrThrow(key).value());
	}

	public static void requireMatch(FluvialTransportIdentity found, FluvialTransportIdentity expected) throws FluvialOverlayUnavailableException {
		if (found.seed() != expected.seed()) {
			throw FluvialOverlayUnavailableException.boundElsewhere("The REALISTIC bundle seed differs from the world's full seed",
				new BindingMismatch.Seed(found.seed(), expected.seed()));
		}
		if (!found.dimension().equals(expected.dimension())) {
			throw FluvialOverlayUnavailableException.boundElsewhere("The REALISTIC bundle belongs to a different dimension", BindingMismatch.Field.DIMENSION);
		}
		if (!found.shaping().equals(expected.shaping()) || found.policy() != expected.policy()) {
			throw FluvialOverlayUnavailableException.boundElsewhere("The REALISTIC bundle belongs to different hydrology settings or policy",
				BindingMismatch.Field.SETTINGS);
		}
		if (!found.preset().equals(expected.preset()) || !found.terrain().equals(expected.terrain())
			|| !found.noiseRegistry().equals(expected.noiseRegistry()) || found.unitsPerNormalized() != expected.unitsPerNormalized()
			|| Double.compare(found.seaLevel(), expected.seaLevel()) != 0) {
			throw FluvialOverlayUnavailableException.boundElsewhere("The REALISTIC bundle belongs to a different effective preset or terrain",
				BindingMismatch.Field.PRESET);
		}
	}

	private static FluvialTransportIdentity identity(Preset preset, long seed, String dimension, ArtifactFingerprint noises) {
		var base = FluvialRepository.Identity.of(preset, seed);
		ArtifactFingerprint canonicalPreset = FluvialInputFingerprint.usesClimateRunoff(preset)
			? FluvialInputFingerprint.climateRunoff(preset)
			: ArtifactFingerprint.parse(PresetFingerprints.forAdmission(preset));
		return new FluvialTransportIdentity(seed, dimension, canonicalPreset, base.inputFingerprint(), base.settingsFingerprint(), noises,
			base.unitsPerNormalized(), base.seaLevel(), preset.fluvialErosion().worldPolicy);
	}

	private static ArtifactFingerprint generatedNoiseDigest(Preset preset) throws IOException {
		var registry = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
		var lookup = registry.createRegistrationLookup();
		var context = new BootstrapContext<Noise>() {
			@Override
			public Holder.Reference<Noise> register(ResourceKey<Noise> key, Noise noise, Lifecycle lifecycle) {
				return registry.register(key, noise, RegistrationInfo.BUILT_IN);
			}

			@Override
			@SuppressWarnings("unchecked")
			public <T> HolderGetter<T> lookup(ResourceKey<? extends Registry<? extends T>> key) {
				if (!RTFRegistries.NOISE.equals(key)) throw new IllegalArgumentException("Unexpected preset noise registry");
				return (HolderGetter<T>) lookup;
			}
		};
		PresetTerrainTypeNoise.bootstrap(preset, context);
		PresetClimateNoise.bootstrap(preset, context);
		registry.freeze();
		return noiseDigest(key -> registry.asLookup().getOrThrow(key).value());
	}

	@FunctionalInterface
	private interface NoiseLookup {
		Noise get(ResourceKey<Noise> key) throws IOException;
	}

	private static ArtifactFingerprint noiseDigest(NoiseLookup lookup) throws IOException {
		var resolved = new JsonObject();
		for (var key : TERRAIN_NOISES) {
			try {
				resolved.add(key.location().toString(), Noise.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, lookup.get(key)).getOrThrow());
			} catch (RuntimeException invalid) {
				throw new IOException("Cannot bind effective terrain noise " + key.location(), invalid);
			}
		}
		return ArtifactFingerprint.parse(PresetFingerprinting.sha256(resolved));
	}

	private static Path resource(Path root, ResourceLocation name) {
		return root.resolve("data").resolve(name.getNamespace()).resolve(name.getPath());
	}

	private static ResourceLocation element(RegistryDirectories directories, ResourceKey<? extends Registry<?>> registry, ResourceLocation id) {
		return FileToIdConverter.json(directories.of(registry)).idToFile(id);
	}

	private static JsonElement readJson(InputStream input) throws IOException {
		byte[] bytes = input.readNBytes(MAXIMUM_JSON_BYTES + 1);
		if (bytes.length > MAXIMUM_JSON_BYTES) throw new IOException("A fluvial identity resource exceeds its size limit");
		return JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
	}
}
