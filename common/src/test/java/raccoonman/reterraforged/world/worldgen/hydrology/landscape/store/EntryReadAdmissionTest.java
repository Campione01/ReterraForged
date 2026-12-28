package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainIntegrity;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;

/** Review B m7: the entry bound follows the fine-region ceiling, and an entry read short of heap is a session refusal. */
class EntryReadAdmissionTest {
	private static final long SEED = 0x7000_0000_0000_0007L;
	private static final IslandDomainFingerprint PRESET = new IslandDomainFingerprint(ArtifactFingerprint.hashUtf8("entry bound fixture").value());
	private static final ArtifactFingerprint WORLD = ArtifactFingerprint.hashUtf8("entry bound world");

	@TempDir Path temp;

	@Test
	void theEntryBoundHoldsALandmassAtTheFineRegionCeiling() {
		int small = 1000, large = 3000;
		long smallBytes = entry(small).serialize().length, largeBytes = entry(large).serialize().length;
		long perNode = Math.ceilDiv(largeBytes - smallBytes, large - small);
		assertTrue(perNode <= 16, "a sparse coarse land and a fine-only mask cost 8 bytes a node each: " + perNode);
		int ceiling = CanonicalLandmassResolver.Limits.PRODUCTION.maxFineRegionNodes();
		assertTrue(smallBytes + perNode * (ceiling - small) <= LandmassEntry.MAXIMUM_BYTES, "an entry at the ceiling fits the bound");
		assertEquals(2L * Long.BYTES * ceiling + (1 << 20), LandmassEntry.MAXIMUM_BYTES, "two masks and one MiB for metadata");
	}

	@Test
	void anEntryReadShortOfHeapIsASessionRefusalNotDamage() throws Exception {
		var identity = new FluvialRepository.Identity(SEED, ArtifactFingerprint.hashUtf8("input"), ArtifactFingerprint.hashUtf8("settings"), 192, 63.0);
		LandmassStore.create(this.temp, identity, FluvialQuality.DRAFT.nodeBudget()).finish();
		var written = entry(4);
		var store = LandmassStore.open(this.temp, identity, ignored -> {});
		store.commitRefusal(written.domainId(), FluvialQuality.DRAFT.nodeBudget(), written.coarseLand(),
			new PreparedLandmass.Refusal("TOO_LARGE", false, "fixture"));
		var reopened = LandmassStore.open(this.temp, identity, ignored -> {});
		reopened.entryReadHeap(() -> 1);
		assertThrows(LandmassStore.MemoryRefusedException.class, () -> reopened.lookup(written.domainId()));
		reopened.entryReadHeap(() -> 1L << 30);
		assertEquals(LandmassStore.State.COMMITTED, reopened.lookup(written.domainId()).state(), "the refusal was not remembered as damage");
	}

	/** A legacy-rivers entry whose fine-only identity and sparse coarse land both have the given number of nodes. */
	static LandmassEntry entry(int nodes) {
		long[] mask = new long[nodes];
		for (int i = 0; i < nodes; i++) mask[i] = HydrologyDomainDescriptor.pack(1 + 4096 * i, 1);
		Arrays.sort(mask);
		var descriptor = descriptor(mask);
		return LandmassEntry.legacyRivers(WORLD, descriptor.id().value(), FluvialQuality.DRAFT.nodeBudget(), CoarseLand.of(16, mask), "TOO_LARGE",
			"fixture", descriptor);
	}

	private static HydrologyDomainDescriptor descriptor(long[] nodes) {
		LandmassKind kind = LandmassKind.FINE_ONLY;
		long anchor = nodes[0];
		int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
		for (long node : nodes) {
			if (raccoonman.reterraforged.world.worldgen.hydrology.domain.NearestCoarseLand.compareSigned(node, anchor) < 0) anchor = node;
			int x = HydrologyDomainDescriptor.unpackX(node) * kind.spacing(), z = HydrologyDomainDescriptor.unpackZ(node) * kind.spacing();
			minX = Math.min(minX, x); minZ = Math.min(minZ, z); maxX = Math.max(maxX, x); maxZ = Math.max(maxZ, z);
		}
		int x = HydrologyDomainDescriptor.unpackX(anchor) * kind.spacing(), z = HydrologyDomainDescriptor.unpackZ(anchor) * kind.spacing();
		HydrologyBounds land = new HydrologyBounds(minX, minZ, maxX, maxZ), sample = land.expand(2 * kind.spacing());
		long[] empty = new long[0];
		long hash = HydrologyDomainIntegrity.hash(SEED, PRESET.value(), kind.identityVersion(), x, z, land, sample, kind.spacing(), 16, 2, nodes, empty, empty);
		return new HydrologyDomainDescriptor(HydrologyDomainId.create(SEED, PRESET, x, z, kind.identityVersion()), SEED, PRESET, kind.identityVersion(),
			x, z, land, sample, kind.spacing(), 16, 2, nodes, empty, empty, hash);
	}
}
