package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Random;
import java.util.function.BiPredicate;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/** Proves the coarse island geometry, deliberately without asserting any persisted identity. */
public final class IslandAnchorInvarianceTest {
	private static final IslandDomainResolver.Config CONFIG = IslandDomainResolver.Config.production(FluvialQuality.BALANCED.nodeBudget());
	private static final IslandDomainFingerprint SYNTHETIC = new IslandDomainFingerprint("1".repeat(64));
	private static final int SAMPLES = 50;
	private static final long RANDOM_SEED = 0x525446414e43484fL;

	public static void main(String[] args) throws IOException {
		if (args.length != 1) throw new IllegalArgumentException("Usage: IslandAnchorInvarianceTest <owner-preset.json>");
		new IslandAnchorInvarianceTest().coarseMaskAndBoundsAreInvariantFromEverySyntheticLandCell();
		TestContexts.bootstrapMinecraft();
		Preset owner;
		try (var reader = Files.newBufferedReader(Path.of(args[0]))) {
			owner = Preset.DIRECT_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
		}
		checkReference("owner", owner, 42);
		checkReference("default", Presets.makeRTFDefault(), 0);
	}

	@Test
	void coarseMaskAndBoundsAreInvariantFromEverySyntheticLandCell() {
		checkSynthetic("rectangle", (x, z) -> Math.abs(x) <= 640 && Math.abs(z) <= 900, 0, 0, 35);
		checkSynthetic("negative-coordinate L", (x, z) -> x >= -1536 && x <= -512 && z >= -768 && z <= 256
			&& (x <= -1280 || z >= 0), -1536, 0, 16);
		checkSynthetic("ring", (x, z) -> Math.abs(x) <= 640 && Math.abs(z) <= 640
			&& (Math.abs(x) >= 400 || Math.abs(z) >= 400), 512, 0, 16);
	}

	private static void checkSynthetic(String name, BiPredicate<Integer, Integer> land, int x, int z, int cells) {
		TerrainSurfaceSampler sampler = (sx, sz, out) -> out.set(1, land.test(sx, sz) ? 1 : 0, 0.25F, 0.5F, 0, 0);
		var resolver = new IslandDomainResolver(CONFIG);
		var expected = resolve(name, resolver, 42, SYNTHETIC, sampler, x, z);
		long[] mask = expected.coarseLandMask();
		assertEquals(cells, mask.length, name + " coarse cells (prevents a trivial one-cell fixture)");
		for (long start : mask) compare(name, resolver, 42, SYNTHETIC, sampler, expected, mask, start);
		System.out.printf("%s: all %d start cells agree, sampling bounds %s%n", name, mask.length, expected.samplingBounds());
	}

	private static void checkReference(String name, Preset preset, int seed) {
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.BALANCED;
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), seed, TestContexts.TILE_SIZE, 0,
			TestContexts.BATCH_COUNT, null);
		try {
			var sampler = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
			BlockPos center = preset.world().properties.spawnType.getSearchCenter(context);
			BlockPos anchor = PreparationDomains.anchor(center, sampler, CONFIG.coarseSpacing(), 64, () -> false);
			if (anchor == null) throw new AssertionError(name + " seed " + seed + " has no land anchor near " + center);
			var resolver = new IslandDomainResolver(CONFIG);
			var fingerprint = IslandDomainFingerprint.from(preset);
			var expected = resolve(name, resolver, seed, fingerprint, sampler, anchor.getX(), anchor.getZ());
			long[] mask = expected.coarseLandMask();
			long baseline = HydrologyDomainDescriptor.pack(Math.floorDiv(anchor.getX(), CONFIG.coarseSpacing()),
				Math.floorDiv(anchor.getZ(), CONFIG.coarseSpacing()));
			if (mask.length <= SAMPLES || Arrays.binarySearch(mask, baseline) < 0) {
				throw new AssertionError(name + " seed " + seed + " cannot supply " + SAMPLES + " alternate start cells");
			}
			var random = new Random(RANDOM_SEED);
			var starts = new LinkedHashSet<Long>();
			while (starts.size() < SAMPLES) {
				long start = mask[random.nextInt(mask.length)];
				if (start != baseline) starts.add(start);
			}
			System.out.printf("%s seed %d: checking %d alternate starts, PRNG seed %016x, baseline anchor (%d, %d), %d coarse land cells, sampling bounds %s%n",
				name, seed, starts.size(), RANDOM_SEED, anchor.getX(), anchor.getZ(), mask.length, expected.samplingBounds());
			for (long start : starts) compare(name, resolver, seed, fingerprint, sampler, expected, mask, start);
			System.out.printf("%s seed %d: all %d alternate starts agree%n", name, seed, starts.size());
		} finally {
			context.close();
		}
	}

	private static void compare(String name, IslandDomainResolver resolver, long seed, IslandDomainFingerprint fingerprint,
		TerrainSurfaceSampler sampler, HydrologyDomainDescriptor expected, long[] mask, long start) {
		int x = Math.multiplyExact(HydrologyDomainDescriptor.unpackX(start), CONFIG.coarseSpacing());
		int z = Math.multiplyExact(HydrologyDomainDescriptor.unpackZ(start), CONFIG.coarseSpacing());
		var actual = resolve(name, resolver, seed, fingerprint, sampler, x, z);
		String pair = name + " seed " + seed + ": baseline (" + expected.canonicalAnchorX() + ", " + expected.canonicalAnchorZ()
			+ ") vs alternate (" + x + ", " + z + ")";
		assertArrayEquals(mask, actual.coarseLandMask(), pair + " sorted coarse land mask");
		assertEquals(expected.landBounds(), actual.landBounds(), pair + " land bounds");
		assertEquals(expected.samplingBounds(), actual.samplingBounds(), pair + " sampling bounds");
	}

	private static HydrologyDomainDescriptor resolve(String name, IslandDomainResolver resolver, long seed, IslandDomainFingerprint fingerprint,
		TerrainSurfaceSampler sampler, int x, int z) {
		try {
			return resolver.resolve(IslandDomainResolver.Request.create(seed, fingerprint, x, z, sampler));
		} catch (RuntimeException failure) {
			throw new AssertionError(name + " seed " + seed + ": resolution failed for start (" + x + ", " + z + ")", failure);
		}
	}
}
