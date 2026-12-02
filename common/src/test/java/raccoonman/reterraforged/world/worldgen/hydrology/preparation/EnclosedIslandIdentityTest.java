package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;

class EnclosedIslandIdentityTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void twoDistinctCoarseAnchorsProduceOneManifestKey(@TempDir Path scratch) throws Exception {
		var original = FluvialPreparationServiceTest.request(42);
		var preset = original.preset();
		var config = IslandDomainResolver.Config.production(FluvialQuality.DRAFT.nodeBudget());
		BlockPos first, second;
		var context = GeneratorContext.makeUncached(preset, original.noises(), 42, TestContexts.TILE_SIZE, 0, TestContexts.BATCH_COUNT, null);
		try {
			var sampler = TerrainSurfaceSampler.heightmap(context.generator.getHeightmap());
			first = PreparationDomains.anchor(preset.world().properties.spawnType.getSearchCenter(context), sampler, config.coarseSpacing(), 64, () -> false);
			var descriptor = new IslandDomainResolver(config).resolve(IslandDomainResolver.Request.create(42,
				IslandDomainFingerprint.from(preset), first.getX(), first.getZ(), sampler));
			long[] mask = descriptor.coarseLandMask();
			long other = mask[0];
			second = coarsePosition(other, config.coarseSpacing());
			if (first.equals(second)) second = coarsePosition(mask[mask.length - 1], config.coarseSpacing());
			assertNotEquals(first, second);
			assertEquals(second, PreparationDomains.anchor(second, sampler, config.coarseSpacing(), 0, () -> false));
		} finally {
			context.close();
		}
		var store = FluvialPreparationServiceTest.store(scratch);
		var solves = new AtomicInteger();
		var service = new FluvialPreparationService(store, 1, () -> 6L << 30, input -> {
			solves.incrementAndGet();
			return HydrologySolver.solve(input);
		});
		var results = new ArrayList<FluvialPreparationResult>();
		for (BlockPos anchor : List.of(first, second)) {
			var request = new FluvialPreparationRequest(preset, original.noises(), 42, anchor);
			results.add(service.prepare(request, () -> false, ignored -> {}));
		}
		assertEquals(2, solves.get(), "both anchors must pass the real solve, not reuse the prior result");
		assertTrue(results.getFirst().islands().getFirst().lattice().enclosed());
		assertEquals(results.getFirst().manifest().island(0), results.getLast().manifest().island(0));
		assertEquals(results.getFirst().manifestKey(), results.getLast().manifestKey());
		try (var artifacts = Files.list(store.directory())) {
			assertEquals(3, artifacts.count(), "one manifest and its raster/vector pair");
		}
	}

	@Test
	void resolvedIslandKeepsTheRealAnchorAndCutIdentity() {
		var config = IslandDomainResolver.Config.production(FluvialQuality.DRAFT.nodeBudget());
		var fingerprint = new IslandDomainFingerprint("1".repeat(64));
		TerrainSurfaceSampler sampler = (x, z, out) -> out.set(1, Math.abs(x) <= 640 && Math.abs(z) <= 640 ? 1 : 0, 0.25F, 0.5F, 0, 0);
		var resolver = new IslandDomainResolver(config);
		var a = resolver.resolve(IslandDomainResolver.Request.create(42, fingerprint, 0, 0, sampler));
		var b = resolver.resolve(IslandDomainResolver.Request.create(42, fingerprint, 256, 256, sampler));
		var enclosedA = PreparationDomains.Domain.forPreparation(a, FluvialQuality.DRAFT.nodeBudget());
		var enclosedB = PreparationDomains.Domain.forPreparation(b, FluvialQuality.DRAFT.nodeBudget());
		assertEquals(enclosedA.id(), enclosedB.id());
		assertEquals(256, enclosedB.anchorX());
		assertEquals(256, enclosedB.anchorZ());
		var cutA = PreparationDomains.Domain.forPreparation(a, 3_000);
		var cutB = PreparationDomains.Domain.forPreparation(b, 3_000);
		assertFalse(cutA.plan(3_000).enclosed());
		assertFalse(cutB.plan(3_000).enclosed());
		assertEquals(a.id().value(), cutA.id());
		assertEquals(b.id().value(), cutB.id());
		assertNotEquals(cutA.id(), cutB.id());
	}

	private static BlockPos coarsePosition(long key, int spacing) {
		return new BlockPos(HydrologyDomainDescriptor.unpackX(key) * spacing, 0, HydrologyDomainDescriptor.unpackZ(key) * spacing);
	}
}
