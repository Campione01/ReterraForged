package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldLandmassLoaderTest.assertNoStore;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldLandmassLoaderTest.bundleProof;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldLandmassLoaderTest.namedBundle;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldLandmassLoaderTest.request;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldLandmassLoaderTest.tree;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.BundleCheckProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.BundleHeader;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.CreateProof;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldLandmassLoaderTest.World;

final class CreateProofChecks {
	private CreateProofChecks() {}

	static void compareImports(World world, Path baseline) throws Exception {
		var selected = tree(world.bundle());
		var live = request(world);
		var ordinary = new FluvialOverlayRequest(baseline, null, live.dimension(), live.seed(), live.preset());
		var checker = world.loader(namedBundle(world.bundle()));
		long start = System.nanoTime();
		var proof = checker.verifyForCreate(live, BundleCheckProgress.NONE);
		long checkNanos = System.nanoTime() - start;
		assertNotNull(proof);
		assertEquals(Map.of(), tree(world.root()), "Create must leave the target untouched");

		var island = bundleProof.manifest().islands().getFirst();
		var geometry = bundleProof.canonical().geometry().keySet().iterator().next();
		var source = namedBundle(world.bundle(), world.opened()::add);
		var reused = measure(world.loader(source), live, proof);
		for (var key : List.of(geometry, island.raster().key(), island.vectors().key())) {
			assertEquals(1, Collections.frequency(world.opened(), key.fileName()), "final payload opens for " + key);
		}
		world.opened().clear();
		var full = measure(world.loader(source), ordinary, null);
		assertEquals(2, Collections.frequency(world.opened(), island.raster().key().fileName()), "ordinary validation and copy");
		assertEquals(full.header, reused.header);
		assertEquals(1, reused.header.landmasses());
		assertTrue(Files.isRegularFile(world.layout().resolve(LandmassEntry.fileName(island.domainId()))));
		assertTrue(WorldInitializationReceipt.exists(world.store()));
		var installed = tree(world.root());
		assertEquals(tree(baseline), installed, "the store, import proof, ownership index and receipt must match byte for byte");
		assertEquals(selected, tree(world.bundle()));
		System.out.println("[create proof] seed=" + live.seed() + " island=" + island.domainId() + " payloadBytes=" + reused.header.payloadBytes()
			+ " installedFiles=" + installed.size() + " createNs=" + checkNanos + " withProofNs=" + reused.elapsedNanos
			+ " withProofPhasesNs=" + reused.phases + " ordinaryNs=" + full.elapsedNanos + " ordinaryPhasesNs=" + full.phases);
	}

	private static Timing measure(WorldFluvialRepositoryLoader loader, FluvialOverlayRequest request, @Nullable CreateProof proof)
		throws FluvialOverlayUnavailableException {
		var timing = new Timing();
		long start = System.nanoTime();
		loader.verifyFresh(request, proof, timing);
		timing.elapsedNanos = System.nanoTime() - start;
		assertEquals(List.of("validate", "copy", "staging", "reopen"), List.copyOf(timing.phases.keySet()));
		assertNotNull(timing.header);
		assertEquals(timing.header.payloadBytes(), timing.verified);
		return timing;
	}

	private static final class Timing implements BundleCheckProgress {
		final Map<String, Long> phases = new LinkedHashMap<>();
		BundleHeader header;
		long verified;
		long elapsedNanos;

		@Override public void started(BundleHeader header) { this.header = header; }
		@Override public void bytes(long verified) { this.verified = verified; }

		@Override
		public void phase(String name, long nanos) {
			assertNull(this.phases.put(name, nanos), "duplicate phase " + name);
		}
	}

	static void rejectChangedFrame(World world) throws Exception {
		var request = request(world);
		var proof = world.loader(namedBundle(world.bundle())).verifyForCreate(request, BundleCheckProgress.NONE);
		var ref = bundleProof.canonical().geometry().values().iterator().next();
		assertEquals(CompressionCodec.DEFLATE, ref.codec());
		Path path = world.bundle().resolve(ref.key().fileName());
		byte[] original = Files.readAllBytes(path);
		byte[] alternate = SealedWorldImportTest.withAlternateDeflateLevel(original);
		assertFalse(Arrays.equals(original, alternate));
		Files.write(path, alternate);
		var header = ArtifactStreams.verify(path, ref.key(), HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
		assertEquals(ref, WorldFluvialManifestV4.EnvelopeRef.of(header), "the new frame must have the same lengths and decoded digest");
		var changed = tree(world.bundle());
		var loader = world.loader(namedBundle(world.bundle()));
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.verifyFresh(request, proof, BundleCheckProgress.NONE));
		assertEquals(Reason.CORRUPT, failure.reason(), failure::getMessage);
		assertInstanceOf(VerifiedBundleSource.Changed.class, failure.getCause());
		assertTrue(failure.getMessage().contains(ref.key().fileName()), failure::getMessage);
		assertNoStore(world);
		assertEquals(changed, tree(world.bundle()));
	}

	static void cancelDuringCopy(World world) throws Exception {
		var request = request(world);
		var selected = tree(world.bundle());
		var proof = world.loader(namedBundle(world.bundle())).verifyForCreate(request, BundleCheckProgress.NONE);
		var geometry = bundleProof.canonical().geometry().keySet().iterator().next();
		var raster = bundleProof.manifest().islands().getFirst().raster().key();
		long outlineBytes = Files.size(world.bundle().resolve(geometry.fileName()));
		long rasterBytes = Files.size(world.bundle().resolve(raster.fileName()));
		var progress = new BundleCheckProgress() {
			long copied;

			@Override
			public void bytes(long verified) {
				this.copied = verified;
				if (verified > outlineBytes) {
					assertTrue(Files.isDirectory(world.store().getParent()), "the copy must have reached private staging");
					assertFalse(Files.exists(world.store()), "the store was published during the copy");
				}
			}

			@Override public boolean cancelled() { return this.copied > outlineBytes; }
		};
		var loader = world.loader(namedBundle(world.bundle()));
		assertThrows(CancellationException.class, () -> loader.verifyFresh(request, proof, progress));
		assertTrue(progress.copied > outlineBytes && progress.copied < outlineBytes + rasterBytes, "cancelled inside the raster");
		assertNoStore(world);
		assertEquals(selected, tree(world.bundle()));
	}
}
