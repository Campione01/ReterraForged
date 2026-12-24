package raccoonman.reterraforged.world.worldgen.hydrology.landscape;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest.IslandEntryV3;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

class ManifestV3Test {
	private static final long SEED = 0x0123456789ab002aL;
	private static final ArtifactFingerprint INPUT = fingerprint("test input");
	private static final ArtifactFingerprint SETTINGS = fingerprint("test settings");
	private static final String SPAWN_DOMAIN = "0123456789abcdef0123456789abcdef";
	private static final String SECOND_DOMAIN = "fedcba9876543210fedcba9876543210";
	private static final long[] CONTINENTS = { Long.MIN_VALUE, -1L, 0x1_0000_0001L };
	private static final int HEADER_BYTES = 116;
	private static final int FIRST_FLAG_POS = HEADER_BYTES + 1 + 2 + 32 + 3 * 32 + 9 * 4;

	@Test
	void manifestAndArtifactKeysArePinnedAndPayloadRoundTripsExactly() throws Exception {
		WorldFluvialManifest.V3 manifest = makeManifest();
		WorldFluvialManifestSerializer.V3 serializer = serializer(manifest.key());
		byte[] payload = serializer.serialize(manifest);
		WorldFluvialManifest.V3 restored = serializer.deserialize(payload);
		assertEquals(0x464c564d, ByteBuffer.wrap(payload).getInt());
		assertEquals(3, ByteBuffer.wrap(payload).getInt(4));
		assertEquals(496, payload.length);
		assertEquals(SEED, restored.worldSeed());
		assertEquals(INPUT, restored.inputFingerprint());
		assertEquals(SETTINGS, restored.settingsFingerprint());
		assertEquals(WorldFluvialManifest.Policy.PRECOMPUTED_SET_ONLY, restored.policy());
		assertArrayEquals(manifest.islands(), restored.islands());
		assertArrayEquals(CONTINENTS, restored.island(0).riverContinents());
		assertNull(restored.island(0).rills());
		assertEquals(manifest.contentHash(), restored.contentHash());
		assertEquals("a2f5b237420f3ef26cb32c7f28c11aff897eaf7551af86f43687f9b405bed5f4", restored.island(0).rasterFingerprint().value());
		assertEquals("655e00bdffd5a1e8cddb685b34dd54dabd68047f22d37bef70272b8e938dbbd6", restored.island(0).vectorsFingerprint().value());
		assertEquals(new ArtifactKey(ArtifactKind.MANIFEST, 3,
			ArtifactFingerprint.parse("9f9e8c0bea2ea8adfdb48800f44b7a141d15048d28c5078f8fce30c1c63ec901")), restored.key());
		assertArrayEquals(payload, serializer.serialize(restored));
	}

	@Test
	void optionalRillReferenceCommitsThePreviewManifestKey() throws Exception {
		var old = makeManifest();
		var island = old.island(1);
		ArtifactKey rills = RillPlanArtifact.key(island.domainId(), island.storedFormHash(), RillPlan.EMPTY);
		var manifest = create(old.island(0), island.withRills(rills));
		assertNotEquals(old.key(), manifest.key());
		assertNotEquals(old.contentHash(), manifest.contentHash());
		var codec = serializer(manifest.key());
		byte[] payload = codec.serialize(manifest);
		assertEquals(496 + 1 + ArtifactFingerprint.BYTE_LENGTH, payload.length);
		var restored = codec.deserialize(payload);
		assertNull(restored.island(0).rills());
		assertEquals(rills, restored.island(1).rills());
		assertThrows(RequiredArtifactException.class, () -> codec.deserialize(Arrays.copyOf(payload, 496)));
	}

	@Test
	void rejectsNonCanonicalKeyDespiteValidPayloadAndIdentity() throws Exception {
		WorldFluvialManifest.V3 manifest = makeManifest();
		byte[] payload = serializer(manifest.key()).serialize(manifest);
		ArtifactKey wrongKey = new ArtifactKey(ArtifactKind.MANIFEST, 3, fingerprint("noncanonical key"));
		WorldFluvialManifestSerializer.V3 wrong = serializer(wrongKey);
		assertTrue(assertThrows(RequiredArtifactException.class, () -> wrong.deserialize(payload)).getMessage().contains("not canonical"));
		assertThrows(RequiredArtifactException.class, () -> wrong.serialize(manifest));

		// The alternative payload has its own valid content hash, but cannot occupy the original manifest key.
		var changed = WorldFluvialManifest.V3.create(SEED, INPUT, SETTINGS, new IslandEntryV3[] {
			island(0, SPAWN_DOMAIN, "spawn stored", -129, CONTINENTS), manifest.island(1)
		});
		assertTrue(assertThrows(RequiredArtifactException.class,
			() -> serializer(manifest.key()).deserialize(serializer(changed.key()).serialize(changed))).getMessage().contains("not canonical"));
	}

	@Test
	void keyIncludesAllSeedBitsAndTheOrderedOwnershipAndRiverLists() {
		var baseline = makeManifest();
		var otherBounds = island(0, SPAWN_DOMAIN, "spawn stored", -129, CONTINENTS);
		var otherContinents = island(0, SPAWN_DOMAIN, "spawn stored", -128, new long[] { Long.MIN_VALUE, -1L, 1L });
		assertNotEquals(baseline.key(), create(otherBounds, baseline.island(1)).key());
		assertNotEquals(baseline.key(), create(otherContinents, baseline.island(1)).key());
		assertNotEquals(baseline.contentHash(), create(otherContinents, baseline.island(1)).contentHash());
		assertNotEquals(baseline.key(), create(
			island(0, SECOND_DOMAIN, "second stored", -128, new long[] { 7 }),
			island(1, SPAWN_DOMAIN, "spawn stored", -128, CONTINENTS)).key());
		assertNotEquals(baseline.key(), WorldFluvialManifest.V3.create(SEED ^ (1L << 48), INPUT, SETTINGS, baseline.islands()).key());
		assertNotEquals(baseline.key(), WorldFluvialManifest.V3.create(SEED, fingerprint("other input"), SETTINGS, baseline.islands()).key());
		assertNotEquals(baseline.key(), WorldFluvialManifest.V3.create(SEED, INPUT, fingerprint("other settings"), baseline.islands()).key());
	}

	@Test
	void rejectsUnorderedDuplicateOrInvalidIslandDataAndOwnsItsArrays() {
		var manifest = makeManifest();
		assertThrows(IllegalArgumentException.class, ManifestV3Test::create);
		assertThrows(IllegalArgumentException.class, () -> create(manifest.island(1), manifest.island(0)));
		assertThrows(IllegalArgumentException.class, () -> create(manifest.island(0), island(1, SPAWN_DOMAIN, "other stored", -128, CONTINENTS)));
		assertThrows(IllegalArgumentException.class, () -> island(0, SPAWN_DOMAIN, "spawn stored", 256, CONTINENTS));
		assertThrows(IllegalArgumentException.class, () -> island(0, "g".repeat(32), "spawn stored", -128, CONTINENTS));
		assertThrows(IllegalArgumentException.class, () -> island(0, SPAWN_DOMAIN, "spawn stored", -128, new long[] { 1, -1 }));
		assertThrows(IllegalArgumentException.class, () -> island(0, SPAWN_DOMAIN, "spawn stored", -128, new long[] { -1, -1 }));
		assertThrows(IllegalArgumentException.class, () -> island(0, SPAWN_DOMAIN, "spawn stored", -128, new long[513]));

		long[] callerContinents = { -1, 1 };
		var entry = island(0, SPAWN_DOMAIN, "spawn stored", -128, callerContinents);
		IslandEntryV3[] callerIslands = { entry };
		var immutable = create(callerIslands);
		callerContinents[0] = 99;
		entry.riverContinents()[0] = 99;
		callerIslands[0] = null;
		immutable.islands()[0] = null;
		assertArrayEquals(new long[] { -1, 1 }, immutable.island(0).riverContinents());
	}

	@Test
	void rejectsFramingCorruptionVersionPayloadHashAndWrongIdentity() throws Exception {
		var manifest = makeManifest();
		var serializer = serializer(manifest.key());
		byte[] payload = serializer.serialize(manifest);
		for (int length : new int[] { 0, 7, 20, FIRST_FLAG_POS, payload.length - 1 }) {
			assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(Arrays.copyOf(payload, length)), "truncation " + length);
		}
		assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(Arrays.copyOf(payload, payload.length + 1)));
		assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(new byte[WorldFluvialManifestSerializer.V3.MAXIMUM_PAYLOAD_BYTES + 1]));
		assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(changeByte(payload, 7, 2)));
		assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(changeByte(payload, 8, 1)));
		assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(changeByte(payload, FIRST_FLAG_POS, 2)));
		assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(changeByte(payload, FIRST_FLAG_POS + 1, 3)));
		assertThrows(RequiredArtifactException.class, () -> serializer.deserialize(changeByte(payload, payload.length - 1, payload[payload.length - 1] ^ 1)));
		assertThrows(RequiredArtifactException.class, () -> new WorldFluvialManifestSerializer.V3(manifest.key(), SEED ^ (1L << 32), INPUT, SETTINGS)
			.deserialize(payload));
		assertThrows(IllegalArgumentException.class, () -> serializer(new ArtifactKey(ArtifactKind.MANIFEST, 2, manifest.key().fingerprint())));
	}

	@Test
	void legacyV2PayloadRemainsReadableAndIsNotV3() throws Exception {
		var legacy = WorldFluvialManifest.create(SEED, INPUT.value(), SETTINGS, new WorldFluvialManifest.IslandEntry[] {
			new WorldFluvialManifest.IslandEntry(0, "legacy domain", fingerprint("flow"), fingerprint("evolution"), fingerprint("landscape"),
				27, -192, 96, 33, 17, 16)
		});
		var legacySerializer = new WorldFluvialManifestSerializer(SEED, INPUT.value(), SETTINGS);
		byte[] legacyBytes = legacySerializer.serialize(legacy);
		assertEquals(2, WorldFluvialManifest.SEMANTIC_VERSION);
		assertEquals(1, HydrologyArtifactFingerprints.MANIFEST_VERSION);
		assertEquals(2, ByteBuffer.wrap(legacyBytes).getInt(4));
		assertArrayEquals(legacyBytes, legacySerializer.serialize(legacySerializer.deserialize(legacyBytes)));
		assertThrows(RequiredArtifactException.class, () -> serializer(makeManifest().key()).deserialize(legacyBytes));
		var manifest = makeManifest();
		assertThrows(RequiredArtifactException.class, () -> legacySerializer.deserialize(serializer(manifest.key()).serialize(manifest)));
	}

	private static WorldFluvialManifestSerializer.V3 serializer(ArtifactKey key) {
		return new WorldFluvialManifestSerializer.V3(key, SEED, INPUT, SETTINGS);
	}

	private static WorldFluvialManifest.V3 makeManifest() {
		return create(island(0, SPAWN_DOMAIN, "spawn stored", -128, CONTINENTS),
			island(1, SECOND_DOMAIN, "second stored", -128, new long[] { 7 }));
	}

	private static WorldFluvialManifest.V3 create(IslandEntryV3... islands) {
		return WorldFluvialManifest.V3.create(SEED, INPUT, SETTINGS, islands);
	}

	private static IslandEntryV3 island(int ordinal, String domain, String content, int minX, long[] continents) {
		ArtifactFingerprint stored = fingerprint(content);
		ArtifactFingerprint raster = HydrologyArtifactFingerprints.raster(SEED, INPUT, SETTINGS, domain, 2, 2, -192, 96, 16, 33, 17, stored);
		return new IslandEntryV3(ordinal, domain, raster, HydrologyArtifactFingerprints.vectors(raster, stored), stored,
			-192, 96, 33, 17, 16, minX, 128, 255, 255, ordinal == 0, continents);
	}

	private static ArtifactFingerprint fingerprint(String text) {
		return ArtifactFingerprint.hashUtf8(text);
	}

	private static byte[] changeByte(byte[] source, int index, int value) {
		byte[] edited = source.clone();
		edited[index] = (byte) value;
		return edited;
	}
}
