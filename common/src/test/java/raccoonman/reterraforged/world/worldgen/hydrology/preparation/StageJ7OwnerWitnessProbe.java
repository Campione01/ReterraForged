package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.FineLandComponents;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/** Functional resolution only: the real owner/0 case that stopped the earlier area rule. */
public final class StageJ7OwnerWitnessProbe {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("StageJ7OwnerWitnessProbe <lab-owner-preset.json>");
        byte[] input = Files.readAllBytes(Path.of(args[0]));
        TestContexts.bootstrapMinecraft();
        Preset preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(new String(input, java.nio.charset.StandardCharsets.UTF_8))).getOrThrow();
        preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
        var noises = TestContexts.noise(preset);
        var api = new LandmassPreparation(preset, noises, 0);
        var work = PreparationWork.fixed(1, Thread.NORM_PRIORITY - 1, () -> false);
        var first = api.resolve(new BlockPos(10520, 0, -14400), work);
        if (!(first instanceof LandmassPreparation.UnownedLand unowned) || unowned.closed() == null) {
            throw new AssertionError("Expected a closed unowned component, found " + first);
        }
        var component = unowned.closed();
        long[] nodes = component.nodes();
        long area = (long) nodes.length * 16 * 16;
        if (area >= FineLandComponents.AREA_THRESHOLD) throw new AssertionError("The witness is not a small unowned island");
        JsonArray starts = new JsonArray();
        for (int index : new int[] {0, nodes.length / 2, nodes.length - 1}) {
            long node = nodes[index];
            int x = HydrologyDomainDescriptor.unpackX(node) * 16, z = HydrologyDomainDescriptor.unpackZ(node) * 16;
            var result = api.resolve(new BlockPos(x, 0, z), work);
            if (!(result instanceof LandmassPreparation.UnownedLand other) || other.closed() == null
                || !Arrays.equals(nodes, other.closed().nodes())) throw new AssertionError("Resolution changed at " + x + "," + z);
            JsonObject row = new JsonObject();
            row.addProperty("x", x);
            row.addProperty("z", z);
            row.addProperty("sameClosedComponent", true);
            starts.add(row);
        }
        var output = new JsonObject();
        output.addProperty("presetSha256", ArtifactFingerprint.hash(input).value());
        output.addProperty("seed", 0);
        output.addProperty("outcome", "UNOWNED_SMALL_COMPONENT");
        output.addProperty("fixedResolutionBlocks", 16);
        output.addProperty("nodes", nodes.length);
        output.addProperty("areaAtFixedResolution", area);
        output.addProperty("closed", true);
        output.addProperty("solveInvoked", false);
        output.add("additionalStarts", starts);
        var context = GeneratorContext.makeUncached(preset, noises, 0, 3, 0, 2, null);
        try {
            var nearest = new NearestCoarseLand(256, TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()), () -> false);
            long node = nearest.nearest(10520, -14400);
            int x = HydrologyDomainDescriptor.unpackX(node) * 256, z = HydrologyDomainDescriptor.unpackZ(node) * 256;
            output.addProperty("nearestCoarseX", x);
            output.addProperty("nearestCoarseZ", z);
            output.addProperty("queryDistanceToCoarse", Math.hypot(x - 10520, z + 14400));
        } finally { context.close(); }
        System.out.println(new GsonBuilder().setPrettyPrinting().create().toJson(output));
    }
}
