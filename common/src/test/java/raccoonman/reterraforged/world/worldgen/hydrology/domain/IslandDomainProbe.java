package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

/** Runs discovery only, on an isolated context without an overlay or saved world. */
public final class IslandDomainProbe {
	private IslandDomainProbe() {
	}

	public static void main(String[] args) throws Exception {
		if (args.length < 2 || args.length > 3) {
			throw new IllegalArgumentException("Usage: IslandDomainProbe <preset.json|default> <seed> [join-ambiguous]");
		}
		TestContexts.bootstrapMinecraft();
		Preset preset;
		if (args[0].equals("default")) {
			preset = Presets.makeRTFDefault();
		} else {
			try (Reader reader = Files.newBufferedReader(Path.of(args[0]))) {
				preset = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
			}
		}
		long seed = Long.parseLong(args[1]);
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var config = IslandDomainResolver.Config.production(preset.fluvialErosion().quality.nodeBudget());
		if (args.length == 3) {
			if (!args[2].equals("join-ambiguous")) throw new IllegalArgumentException("Unknown probe option");
			config = new IslandDomainResolver.Config(config.coarseSpacing(), config.refinementSpacing(), config.oceanGuardCells(),
				config.maxClassifiedNodes(), config.maxGuardPasses(), config.maxExtentBlocks(), true, true);
		}
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), (int) seed, TestContexts.TILE_SIZE,
			0, TestContexts.BATCH_COUNT, null);
		try {
			var heightmap = context.generator.getHeightmap();
			var terrain = TerrainSurfaceSampler.heightmap(heightmap);
			AtomicLong samples = new AtomicLong();
			TerrainSurfaceSampler sampler = (x, z, output) -> {
				samples.incrementAndGet();
				terrain.sample(x, z, output);
			};
			BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
			BlockPos anchor = nearestLand(center, sampler, config.coarseSpacing());
			long anchorSamples = samples.getAndSet(0);
			var resolver = new IslandDomainResolver(config);
			var request = IslandDomainResolver.Request.create(seed, IslandDomainFingerprint.from(preset), anchor.getX(),
				anchor.getZ(), sampler);
			System.out.printf("preset=%s seed=%d center=(%d,%d) anchor=(%d,%d) anchorSamples=%d extentLimit=%d joinAmbiguous=%s%n",
				args[0], seed, center.getX(), center.getZ(), anchor.getX(), anchor.getZ(), anchorSamples,
				config.maxExtentBlocks(), config.joinAmbiguous());
			String quiet = System.getProperty("rtf.gate.quietLock");
			boolean timing = quiet != null && quietReleased(Path.of(quiet));
			long start = System.nanoTime();
			try {
				var domain = resolver.resolve(request);
				System.out.printf("ENCLOSED: coarseLand=%d landBounds=%s samplingBounds=%s samples=%d%n",
					domain.coarseLandMask().length, domain.landBounds(), domain.samplingBounds(), samples.get());
			} catch (IllegalStateException failure) {
				System.out.printf("ABORTED: samples=%d %s%n", samples.get(), failure.getMessage());
			}
			if (timing && quietReleased(Path.of(quiet))) {
				System.out.printf("Resolver wall time: %.3f s%n", (System.nanoTime() - start) / 1.0e9);
			}
		} finally {
			context.close();
		}
	}

	private static boolean quietReleased(Path lock) throws java.io.IOException {
		try (var reader = Files.newBufferedReader(lock)) {
			return "RELEASED".equals(reader.readLine());
		}
	}

	private static BlockPos nearestLand(BlockPos center, TerrainSurfaceSampler sampler, int spacing) {
		int gx = Math.floorDiv(center.getX(), spacing);
		int gz = Math.floorDiv(center.getZ(), spacing);
		var sample = new TerrainSurfaceSampler.Sample();
		for (int radius = 0; radius <= 64; radius++) {
			for (int dz = -radius; dz <= radius; dz++) {
				for (int dx = -radius; dx <= radius; dx++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
					int x = (gx + dx) * spacing;
					int z = (gz + dz) * spacing;
					sampler.sample(x, z, sample);
					if (sample.land()) return new BlockPos(x, 0, z);
				}
			}
		}
		throw new IllegalArgumentException("No land within 64 coarse cells of the spawn search centre");
	}
}
