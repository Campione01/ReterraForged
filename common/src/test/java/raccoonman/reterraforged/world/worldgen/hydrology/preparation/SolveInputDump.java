package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.DataOutputStream;
import java.io.BufferedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

/**
 * Manual: the solver input the legacy reference path builds for one island, written as big-endian arrays (base.f32, kind.u8,
 * owned.u8, rain.f32, erodibility.f32) and the parameter maps, to compare it with a lab dump.
 * Usage: SolveInputDump <preset.json> <seed> <quality> <fresh output dir>
 */
public final class SolveInputDump {
	private SolveInputDump() {
	}

	public static void main(String[] args) throws Exception {
		Path out = Files.createDirectories(Path.of(args[3]).toAbsolutePath().normalize());
		TestContexts.bootstrapMinecraft();
		Preset preset;
		try (var reader = Files.newBufferedReader(Path.of(args[0]))) {
			preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.valueOf(args[2]);
		preset.fluvialErosion().maximumComputedIslands = 1;
		var captured = new AtomicReference<HydrologyInput>();
		var service = FluvialPreparationService.legacyReference(new HydrologyArtifactStore(out.resolve("store"), ArtifactLimits.PREVIEW,
			HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE), 16, () -> 7L << 30, input -> {
				captured.set(input);
				return HydrologySolver.solve(input);
			});
		var result = service.prepare(new FluvialPreparationRequest(preset, TestContexts.noise(preset), Long.parseLong(args[1])), () -> false, ignored -> {});
		HydrologyInput in = captured.get();
		try (var o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(out.resolve("base.f32"))))) { for (float v : in.baseElevation) o.writeFloat(v); }
		try (var o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(out.resolve("rain.f32"))))) { for (float v : in.rain) o.writeFloat(v); }
		try (var o = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(out.resolve("erodibility.f32"))))) { for (float v : in.erodibility) o.writeFloat(v); }
		Files.write(out.resolve("kind.u8"), in.nodeKind);
		Files.write(out.resolve("owned.u8"), in.owned);
		Files.writeString(out.resolve("input.txt"), "lattice " + in.originX + " " + in.originZ + " " + in.spacing + " " + in.width + " " + in.height + " sea " + in.seaLevel
			+ "\nerosion " + in.erosion.asMap() + "\nnetwork " + in.network.asMap() + "\nread " + in.read.asMap()
			+ "\nstoredFormHash " + result.islands().getFirst().storedFormHash().value() + "\n");
		System.out.println("SOLVE_INPUT_DUMP " + result.islands().getFirst().storedFormHash().value() + " -> " + out);
		System.exit(0);
	}
}
