package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RasterTileCache;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.State;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Damage and foreign files in a world store with one seeded and two explored landmasses, each with its reason and its scope:
 * what touches the world record or a seeded landmass fails the world (FluvialOverlayUnavailableException from the open), what
 * touches an explored landmass fails that landmass alone (StoredLandmassException, or the tile cache's exception for a tile) and
 * leaves the world, the seeded landmass and the other explored one readable. Nothing damaged is ever accepted, recomputed or
 * rewritten by a read or an ordinary commit: after every legacy row the folder is byte for byte what the damage left.
 * Decision 8 adds explicit, freshly checked repair tests separately.
 */
class LandmassStoreCorruptionTest {
	@TempDir
	static Path temp;
	static PreparedLandmass seeded, damaged, healthy;
	static LandmassEntry seededEntry, damagedEntry, healthyEntry;
	static Path template;
	static int copies;

	@BeforeAll
	static void build() throws Exception {
		seeded = StoreLandmasses.solve(0, 0);
		damaged = StoreLandmasses.solve(1, 1);
		healthy = StoreLandmasses.at(seeded, 2);
		template = temp.resolve("template");
		FluvialRepository.Identity identity = StoreLandmasses.identity();
		LandmassStore.Creation creation = LandmassStore.create(template, identity, StoreLandmasses.NODE_BUDGET);
		StoredForm form = seeded.stored();
		StoredFormFiles.Written written = StoredFormFiles.write(creation.artifacts(), identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(),
			seeded.details().domainId(), identity.unitsPerNormalized(), seeded.inputContentHash(), form);
		int[] box = RealisticFluvialOverlay.ownedBox(form);
		seededEntry = creation.seed(new WorldFluvialManifest.IslandEntryV3(0, seeded.details().domainId(), written.raster().fingerprint(),
			written.vectors().fingerprint(), written.storedFormHash(), (int) form.header.originX, (int) form.header.originZ, form.header.width, form.header.height,
			(int) form.header.spacing, box[0], box[1], box[2], box[3], true, new long[] { 5L }), 12 << 20, null);
		creation.finish();
		LandmassStore store = open(template);
		assertEquals(List.of(seededEntry), store.seeded());
		damagedEntry = store.commit(damaged).entry();
		healthyEntry = store.commit(healthy).entry();
	}

	@AfterAll
	static void release() {
		seeded = damaged = healthy = null;
	}

	// Ample heap for entry reads: the shared test JVM's garbage is no part of what this test pins (follow-up 7).
	static LandmassStore open(Path root) throws FluvialOverlayUnavailableException {
		return LandmassStore.open(root, StoreLandmasses.identity(), message -> {
		}, new LandmassStore.EntryAdmission(() -> 2L << 30, AdmissionCollector.shared()));
	}

	static Path copy() throws IOException {
		Path root = temp.resolve("copy-" + copies++);
		Path directory = Files.createDirectories(LandmassStore.directory(root));
		try (var files = Files.list(LandmassStore.directory(template))) {
			for (Path file : files.toList()) {
				Files.copy(file, directory.resolve(file.getFileName()));
			}
		}
		return root;
	}

	static Map<String, String> tree(Path root) throws IOException {
		Map<String, String> hashes = new TreeMap<>();
		try (var files = Files.list(LandmassStore.directory(root))) {
			for (Path file : files.toList()) {
				hashes.put(file.getFileName().toString(), ArtifactFingerprint.hash(Files.readAllBytes(file)).value());
			}
		}
		return hashes;
	}

	static void flip(Path file, long position) throws IOException {
		byte[] bytes = Files.readAllBytes(file);
		bytes[(int) position] ^= 0x04;
		Files.write(file, bytes);
	}

	static byte[] withTrailer(byte[] encoded) {
		int body = encoded.length - ArtifactFingerprint.BYTE_LENGTH;
		System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(encoded, body)).bytes(), 0, encoded, body, ArtifactFingerprint.BYTE_LENGTH);
		return encoded;
	}

	static Path file(Path root, String name) {
		return LandmassStore.directory(root).resolve(name);
	}

	static FluvialOverlayUnavailableException worldFails(Path root, Reason reason, String row) throws IOException {
		Map<String, String> before = tree(root);
		FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class, () -> open(root), row);
		assertEquals(reason, failure.reason(), row + ": " + failure.getMessage());
		assertEquals(before, tree(root), row + ": the store was changed");
		return failure;
	}

	/** The world opens, the seeded landmass and the untouched explored one read as solved; returns the store. */
	static LandmassStore worldAndOthersWork(Path root, String row) throws Exception {
		LandmassStore store = open(root);
		assertEquals(List.of(seededEntry), store.seeded(), row);
		LandmassStore.Lookup other = store.lookup(healthy.details().domainId());
		assertEquals(State.COMMITTED, other.state(), row);
		assertEquals(healthyEntry, other.entry(), row);
		try (LandmassStore.Opened opened = store.open(other.entry(), 4)) {
			LandmassStoreTest.assertReadsAs(healthy, opened.island());
		}
		try (LandmassStore.Opened opened = store.open(seededEntry, 4)) {
			LandmassStoreTest.assertReadsAs(seeded, opened.island());
		}
		return store;
	}

	static StoredLandmassException landmassFails(Path root, StoredLandmassException.Reason reason, StoredLandmassException.Part part, String row) throws Exception {
		Map<String, String> before = tree(root);
		LandmassStore store = worldAndOthersWork(root, row);
		String id = damaged.details().domainId();
		LandmassStore.Lookup found = store.lookup(id);
		StoredLandmassException failure;
		if (found.state() == State.DAMAGED) {
			// The entry itself cannot be used: the landmass has no entry for anyone, and is not computed again.
			failure = found.failure();
			assertNull(found.entry(), row);
			assertEquals(failure, store.lookup(id).failure(), row + ": the answer changed");
			assertEquals(failure, assertThrows(StoredLandmassException.class, () -> store.commit(damaged), row + ": a damaged entry was replaced"));
			assertThrows(StoredLandmassException.class, () -> store.adopt(damaged.details()), row);
		} else {
			// The entry is sound and names files that cannot be used: the landmass does not open, and is not computed again.
			assertEquals(State.COMMITTED, found.state(), row);
			failure = assertThrows(StoredLandmassException.class, () -> store.open(found.entry(), 4), row);
			assertThrows(StoredLandmassException.class, () -> store.open(found.entry(), 4), row + ": the answer changed");
			if (found.entry().storedForm().raster().equals(damagedEntry.storedForm().raster())) {
				// A same-raster retry verifies the lead and its agreement with the entry.
				if (part == StoredLandmassException.Part.RASTER) {
					StoredLandmassException retry = assertThrows(StoredLandmassException.class, () -> store.commit(damaged), row);
					assertEquals(id, retry.domainId(), row);
					assertEquals(StoredLandmassException.Reason.CORRUPT, retry.reason(), row);
					assertEquals(StoredLandmassException.Part.RASTER, retry.part(), row);
				} else {
					LandmassStore.Committed again = store.commit(damaged);
					assertFalse(again.rasterWritten() || again.vectorsWritten() || again.entryWritten(), row + ": a commit rewrote a committed landmass");
				}
			}
		}
		assertEquals(id, failure.domainId(), row);
		assertEquals(reason, failure.reason(), row + ": " + failure.getMessage());
		assertEquals(part, failure.part(), row + ": " + failure.getMessage());
		assertEquals(before, tree(root), row + ": the store was changed");
		LandmassStore.Inventory inventory = store.inventory();
		assertEquals(3, inventory.entries().size(), row);
		return failure;
	}

	@Test
	void explicitRepairRechecksCorruptionAndOnlyResetsTheRequestedLandmass() throws Exception {
		String id = damagedEntry.domainId();
		List<String> owned = List.of(damagedEntry.fileName(), damagedEntry.storedForm().raster().fileName(), damagedEntry.storedForm().vectors().fileName());
		for (String name : owned) {
			Path root = copy();
			Path path = file(root, name);
			flip(path, Files.size(path) - 1);
			LandmassStore store = worldAndOthersWork(root, "explicit repair " + name);
			StoredLandmassException reported = new StoredLandmassException(id, StoredLandmassException.Reason.CORRUPT,
				name.equals(damagedEntry.fileName()) ? StoredLandmassException.Part.ENTRY : StoredLandmassException.Part.RASTER, "observed damaged bytes", null);
			Map<String, String> preserved = tree(root);
			owned.forEach(preserved::remove);
			assertEquals(State.ABSENT, store.prepareRecompute(id, reported).state());
			assertEquals(preserved, tree(root), "repair changed a file outside the requested id: " + name);
			assertEquals(State.ABSENT, store.lookup(id).state());
			assertEquals(damagedEntry, store.commit(damaged).entry());
			assertEquals(tree(template), tree(root), "repair left a backup or changed the replacement");
			try (LandmassStore.Opened opened = open(root).open(open(root).lookup(id).entry(), 1)) {
				LandmassStoreTest.assertReadsAs(damaged, opened.island());
			}
		}
	}

	@Test
	void repairProtectsForeignAndUnsupportedEntriesAndOtherIds() throws Exception {
		String id = damagedEntry.domainId();
		StoredLandmassException reported = new StoredLandmassException(id, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.ENTRY,
			"stale or untrusted report", null);
		for (String kind : List.of("foreign", "newer entry", "older entry", "newer stored form", "another id")) {
			Path root = copy();
			LandmassEntry d = damagedEntry;
			byte[] replacement;
			if (kind.endsWith("entry")) {
				replacement = d.serialize();
				ByteBuffer.wrap(replacement).putInt(4, kind.startsWith("newer") ? LandmassEntry.PROFILE_VERSION + 1 : LandmassEntry.VERSION - 1);
				withTrailer(replacement);
			} else if (kind.equals("foreign") || kind.equals("another id")) {
				replacement = LandmassEntry.ready(kind.equals("foreign") ? ArtifactFingerprint.hashUtf8("another world") : d.identityKey(),
					kind.equals("another id") ? healthyEntry.domainId() : id, d.origin(), d.seededOrdinal(), d.nodeBudget(), d.coarseLand(), d.storedForm(),
					d.lattice(), d.ownedBox(), d.enclosed(), d.riverContinents()).serialize();
			} else {
				LandmassEntry.StoredFormRef stored = d.storedForm();
				replacement = LandmassEntry.ready(d.identityKey(), id, d.origin(), d.seededOrdinal(), d.nodeBudget(), d.coarseLand(),
					new LandmassEntry.StoredFormRef(stored.storedFormVersion() + 1, stored.prodAlgorithmVersion(), stored.raster(), stored.vectors(),
						stored.storedFormHash(), stored.rasterLeadBytes(), stored.rasterLeadHash()), d.lattice(), d.ownedBox(), d.enclosed(), d.riverContinents()).serialize();
			}
			Files.write(file(root, d.fileName()), replacement);
			Map<String, String> before = tree(root);
			StoredLandmassException failure = assertThrows(StoredLandmassException.class, () -> open(root).prepareRecompute(id, reported), kind);
			assertEquals(kind.equals("foreign") || kind.equals("another id") ? StoredLandmassException.Reason.BOUND_ELSEWHERE
				: StoredLandmassException.Reason.UNSUPPORTED_VERSION, failure.reason(), kind);
			assertEquals(before, tree(root), kind);
		}
		Path root = copy();
		Map<String, String> before = tree(root);
		assertThrows(StoredLandmassException.class, () -> open(root).prepareRecompute(healthyEntry.domainId(), reported));
		assertThrows(StoredLandmassException.class, () -> open(root).prepareRecompute(id,
			new StoredLandmassException(id, StoredLandmassException.Reason.CONFLICT, StoredLandmassException.Part.ENTRY, "conflict", null)));
		assertEquals(before, tree(root));
	}

	@Test
	void aStaleDamageReportLeavesHealthyAbsentAndOrphanedStatesUnchanged() throws Exception {
		String id = damagedEntry.domainId();
		Path root = copy();
		LandmassStore store = open(root);
		flip(file(root, damagedEntry.fileName()), Files.size(file(root, damagedEntry.fileName())) - 1);
		StoredLandmassException reported = store.lookup(id).failure();
		assertNotNull(reported);
		Files.write(file(root, damagedEntry.fileName()), damagedEntry.serialize());
		Map<String, String> before = tree(root);
		assertEquals(State.COMMITTED, store.prepareRecompute(id, reported).state());
		assertEquals(before, tree(root));
		Files.delete(file(root, damagedEntry.fileName()));
		before = tree(root);
		assertEquals(State.ORPHANED, open(root).prepareRecompute(id, reported).state());
		assertEquals(before, tree(root));
		Path empty = temp.resolve("repair-empty-" + copies++);
		StoreLandmasses.createEmptyStore(empty);
		before = tree(empty);
		assertEquals(State.ABSENT, open(empty).prepareRecompute(id, reported).state());
		assertEquals(before, tree(empty));
	}

	@Test
	void repairRechecksTheCurrentWorldAndDoesNotResetSeededWork() throws Exception {
		Path root = copy();
		LandmassStore store = open(root);
		StoredLandmassException reported = new StoredLandmassException(damagedEntry.domainId(), StoredLandmassException.Reason.CORRUPT,
			StoredLandmassException.Part.ENTRY, "reported", null);
		WorldRecord old = store.world();
		WorldRecord foreign = new WorldRecord(old.seed() + 1, old.dimension(), old.inputFingerprint(), old.settingsFingerprint(), old.rules(),
			old.initialNodeBudget(), old.seeded());
		Files.write(file(root, WorldRecord.FILE_NAME), foreign.serialize());
		Map<String, String> before = tree(root);
		assertEquals(StoredLandmassException.Reason.BOUND_ELSEWHERE,
			assertThrows(StoredLandmassException.class, () -> store.prepareRecompute(damagedEntry.domainId(), reported)).reason());
		assertEquals(before, tree(root));
		Files.write(file(root, WorldRecord.FILE_NAME), old.serialize());
		before = tree(root);
		assertEquals(StoredLandmassException.Reason.CONFLICT, assertThrows(StoredLandmassException.class, () -> store.prepareRecompute(seededEntry.domainId(),
			new StoredLandmassException(seededEntry.domainId(), StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.ENTRY, "reported", null))).reason());
		assertEquals(before, tree(root));
	}

	@Test
	void anyFlippedByteOfTheWorldRecordFailsTheWorld() throws Exception {
		Path root = copy();
		Path record = file(root, WorldRecord.FILE_NAME);
		byte[] original = Files.readAllBytes(record);
		for (int position = 0; position < original.length; position++) {
			byte[] flipped = original.clone();
			flipped[position] ^= 0x04;
			Files.write(record, flipped);
			FluvialOverlayUnavailableException failure = worldFails(root, Reason.CORRUPT, "world record byte " + position);
			assertNull(failure.versionDirection(), "an unverified record named a version");
		}
		Files.write(record, Arrays.copyOf(original, original.length - 1));
		worldFails(root, Reason.CORRUPT, "world record truncated");
		Files.write(record, original);
		open(root);
		Files.move(record, temp.resolve("world-record-moved-" + copies));
		FluvialOverlayUnavailableException missing = worldFails(root, Reason.CORRUPT, "world record missing");
		System.out.printf("[corruption] world record: %d single flipped bytes, a truncation and a missing record, each CORRUPT for the world; e.g. %s%n", original.length,
			missing.getMessage());
	}

	@Test
	void aWorldRecordOfAnotherVersionOrAnotherWorldIsNamedAsSuch() throws Exception {
		Path root = copy();
		Path record = file(root, WorldRecord.FILE_NAME);
		byte[] original = Files.readAllBytes(record);
		// D10 adds the canonical world rule after the ring rule, still before entries or mutable preparation choices.
		int rules = 4 * Integer.BYTES + Long.BYTES + 2 + "minecraft:overworld".length() + 2 * ArtifactFingerprint.BYTE_LENGTH + 1;
		Map<String, Integer> fields = Map.of("world record", 4, "store layout", 8, "expression", 12, "budget rule", rules, "ring rule", rules + 4,
			"canonical world rule", rules + 8, "producer algorithm", rules + 4 * Integer.BYTES);
		for (Map.Entry<String, Integer> field : new TreeMap<>(fields).entrySet()) {
			int written = ByteBuffer.wrap(original).getInt(field.getValue());
			// A store is created with the regular record version; this build also reads the migrated record of a terrain migration.
			boolean worldRecord = field.getKey().equals("world record");
			if (worldRecord) {
				assertEquals(WorldRecord.FLAT_VERSION, written, "a new store writes the regular world record");
			}
			int supported = worldRecord ? WorldRecord.VERSION : written;
			for (int delta : new int[] { -1, 1 }) {
				int version = delta < 0 ? written - 1 : supported + 1;
				byte[] changed = original.clone();
				ByteBuffer.wrap(changed).putInt(field.getValue(), version);
				Files.write(record, withTrailer(changed));
				FluvialOverlayUnavailableException failure = worldFails(root, Reason.UNSUPPORTED_VERSION, field.getKey() + " version " + version);
				assertEquals(delta < 0 ? VersionDirection.OLDER : VersionDirection.NEWER, failure.versionDirection());
				assertTrue(failure.getMessage().contains(field.getKey() + " version " + version + " (this build reads " + supported + ")"), failure.getMessage());
			}
		}
		byte[] policy = original.clone();
		policy[rules - 1] = 2;
		Files.write(record, withTrailer(policy));
		assertEquals(VersionDirection.NEWER, worldFails(root, Reason.UNSUPPORTED_VERSION, "unknown policy").versionDirection());
		Files.write(record, original);
		FluvialRepository.Identity id = StoreLandmasses.identity();
		Map<String, String> before = tree(root);
		Object[][] others = {
			{ new FluvialRepository.Identity(id.seed() ^ (1L << 40), id.inputFingerprint(), id.settingsFingerprint(), id.unitsPerNormalized(), id.seaLevel()),
				new BindingMismatch.Seed(id.seed(), id.seed() ^ (1L << 40)) },
			{ new FluvialRepository.Identity(id.seed(), ArtifactFingerprint.hashUtf8("another preset"), id.settingsFingerprint(), id.unitsPerNormalized(), id.seaLevel()),
				BindingMismatch.Field.PRESET },
			{ new FluvialRepository.Identity(id.seed(), id.inputFingerprint(), ArtifactFingerprint.hashUtf8("other settings"), id.unitsPerNormalized(), id.seaLevel()),
				BindingMismatch.Field.SETTINGS },
		};
		for (Object[] other : others) {
			FluvialOverlayUnavailableException failure = assertThrows(FluvialOverlayUnavailableException.class,
				() -> LandmassStore.open(root, (FluvialRepository.Identity) other[0], message -> {
				}));
			assertEquals(Reason.BOUND_ELSEWHERE, failure.reason());
			assertEquals(other[1], failure.bindingMismatch());
		}
		// The identity is right, but the stored forms were made for another terrain height or sea level.
		for (FluvialRepository.Identity other : List.of(new FluvialRepository.Identity(id.seed(), id.inputFingerprint(), id.settingsFingerprint(), id.unitsPerNormalized() + 64, id.seaLevel()),
			new FluvialRepository.Identity(id.seed(), id.inputFingerprint(), id.settingsFingerprint(), id.unitsPerNormalized(), id.seaLevel() + 1))) {
			assertEquals(Reason.BOUND_ELSEWHERE, assertThrows(FluvialOverlayUnavailableException.class, () -> LandmassStore.open(root, other, message -> {
			})).reason());
		}
		assertEquals(before, tree(root));
	}

	@Test
	void aDamagedOrMissingSeededLandmassFailsTheWorld() throws Exception {
		List<String> rows = new ArrayList<>();
		Path root = copy();
		Path entry = file(root, seededEntry.fileName());
		byte[] original = Files.readAllBytes(entry);
		int flips = 0;
		for (int position = 0; position < original.length; position += 3, flips++) {
			byte[] flipped = original.clone();
			flipped[position] ^= 0x04;
			Files.write(entry, flipped);
			worldFails(root, Reason.CORRUPT, "seeded entry byte " + position);
		}
		rows.add(flips + " flipped bytes of the seeded entry");
		// A sound entry that is not the one the world record names: here the same landmass with another budget.
		LandmassEntry other = LandmassEntry.ready(seededEntry.identityKey(), seededEntry.domainId(), LandmassEntry.Origin.SEEDED, 0, 3 << 20, null, seededEntry.storedForm(),
			seededEntry.lattice(), seededEntry.ownedBox(), seededEntry.enclosed(), seededEntry.riverContinents());
		Files.write(entry, other.serialize());
		assertTrue(worldFails(root, Reason.CORRUPT, "another sound entry in the seeded entry's place").getMessage().contains("not the one the world record names"));
		rows.add("a sound entry that the record does not name");
		Files.move(entry, temp.resolve("seeded-entry-moved-" + copies));
		assertTrue(worldFails(root, Reason.CORRUPT, "seeded entry missing").getMessage().contains("missing"));
		rows.add("the seeded entry missing");
		// It is never computed again: the store offers no way to commit or adopt a seeded landmass, and a lookup does not exist without an open store.
		for (String name : List.of(seededEntry.storedForm().raster().fileName(), seededEntry.storedForm().vectors().fileName())) {
			Path damagedRoot = copy();
			Path artifact = file(damagedRoot, name);
			long size = Files.size(artifact);
			for (long position : new long[] { 10, ArtifactStreams.HEADER_BYTES + 20, size / 2, size - 1 }) {
				flip(artifact, position);
				worldFails(damagedRoot, Reason.CORRUPT, name + " byte " + position);
				flip(artifact, position);
			}
			open(damagedRoot);
			Files.move(artifact, temp.resolve("seeded-artifact-moved-" + copies++));
			worldFails(damagedRoot, Reason.CORRUPT, name + " missing");
			String part = name.endsWith(ArtifactKey.suffix(ArtifactKind.RASTER)) ? "raster (envelope, header, a tile, the last byte)" : "vectors";
			rows.add("4 flipped bytes of the seeded " + part + " and the file missing");
		}
		System.out.println("[corruption] each CORRUPT for the world: " + rows);
	}

	@Test
	void aDamagedEntryOfAnExploredLandmassFailsThatLandmassAlone() throws Exception {
		Path root = copy();
		Path entry = file(root, damagedEntry.fileName());
		byte[] original = Files.readAllBytes(entry);
		int flips = 0;
		for (int position = 0; position < original.length; position += 7, flips++) {
			byte[] flipped = original.clone();
			flipped[position] ^= 0x04;
			Files.write(entry, flipped);
			landmassFails(root, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.ENTRY, "explored entry byte " + position);
		}
		Files.write(entry, Arrays.copyOf(original, original.length - 3));
		landmassFails(root, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.ENTRY, "explored entry truncated");

		byte[] future = original.clone();
		ByteBuffer.wrap(future).putInt(4, LandmassEntry.PROFILE_VERSION + 1);
		Files.write(entry, withTrailer(future));
		assertEquals(VersionDirection.NEWER, landmassFails(root, StoredLandmassException.Reason.UNSUPPORTED_VERSION, StoredLandmassException.Part.ENTRY, "entry version from the future")
			.versionDirection());

		LandmassEntry d = damagedEntry;
		LandmassEntry elsewhere = LandmassEntry.ready(ArtifactFingerprint.hashUtf8("another world"), d.domainId(), LandmassEntry.Origin.EXPLORED, -1, d.nodeBudget(), d.coarseLand(),
			d.storedForm(), d.lattice(), d.ownedBox(), d.enclosed(), d.riverContinents());
		Files.write(entry, elsewhere.serialize());
		landmassFails(root, StoredLandmassException.Reason.BOUND_ELSEWHERE, StoredLandmassException.Part.ENTRY, "entry of another world");

		LandmassEntry claimsSeeded = LandmassEntry.ready(d.identityKey(), d.domainId(), LandmassEntry.Origin.SEEDED, 1, d.nodeBudget(), d.coarseLand(), d.storedForm(), d.lattice(),
			d.ownedBox(), d.enclosed(), d.riverContinents());
		Files.write(entry, claimsSeeded.serialize());
		assertTrue(landmassFails(root, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.ENTRY, "entry that says it was seeded").getMessage()
			.contains("the world record does not name it"));

		// The other explored landmass's entry under this landmass's name.
		Files.write(entry, healthyEntry.serialize());
		landmassFails(root, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.ENTRY, "another landmass's entry under this name");
		System.out.printf("[corruption] explored entry: %d flipped bytes, a truncation, a future version, another world's entry, a false seeded claim and a misplaced entry "
			+ "each fail that landmass only%n", flips);
	}

	@Test
	void anEntryThatNamesWhatThisBuildDoesNotReadOrWhatIsNotThereFailsThatLandmassAlone() throws Exception {
		Path root = copy();
		Path entry = file(root, damagedEntry.fileName());
		LandmassEntry d = damagedEntry;
		LandmassEntry.StoredFormRef s = d.storedForm();
		int futureForm = s.storedFormVersion() + 1, futureAlgorithm = s.prodAlgorithmVersion() + 1;
		int futureRaster = s.raster().semanticVersion() + 1, futureVectors = s.vectors().semanticVersion() + 1;
		Object[][] rows = {
			{ new LandmassEntry.StoredFormRef(futureForm, s.prodAlgorithmVersion(), s.raster(), s.vectors(), s.storedFormHash(), s.rasterLeadBytes(), s.rasterLeadHash()),
				StoredLandmassException.Reason.UNSUPPORTED_VERSION, StoredLandmassException.Part.RASTER, VersionDirection.NEWER, "stored form " + futureForm },
			{ new LandmassEntry.StoredFormRef(s.storedFormVersion(), futureAlgorithm, s.raster(), s.vectors(), s.storedFormHash(), s.rasterLeadBytes(), s.rasterLeadHash()),
				StoredLandmassException.Reason.UNSUPPORTED_VERSION, StoredLandmassException.Part.RASTER, VersionDirection.NEWER, "algorithm " + futureAlgorithm },
			{ new LandmassEntry.StoredFormRef(s.storedFormVersion(), s.prodAlgorithmVersion(), new ArtifactKey(ArtifactKind.RASTER, futureRaster, s.raster().fingerprint()),
				s.vectors(), s.storedFormHash(), s.rasterLeadBytes(), s.rasterLeadHash()), StoredLandmassException.Reason.UNSUPPORTED_VERSION,
				StoredLandmassException.Part.RASTER, VersionDirection.NEWER, "raster container " + futureRaster },
			{ new LandmassEntry.StoredFormRef(s.storedFormVersion(), s.prodAlgorithmVersion(), s.raster(), new ArtifactKey(ArtifactKind.VECTORS, futureVectors, s.vectors().fingerprint()),
				s.storedFormHash(), s.rasterLeadBytes(), s.rasterLeadHash()), StoredLandmassException.Reason.UNSUPPORTED_VERSION,
				StoredLandmassException.Part.VECTORS, VersionDirection.NEWER, "vectors " + futureVectors },
			{ new LandmassEntry.StoredFormRef(s.storedFormVersion(), s.prodAlgorithmVersion(), s.raster(), s.vectors(), s.storedFormHash(), s.rasterLeadBytes(), ArtifactFingerprint.hashUtf8("another index")),
				StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.RASTER, null, "another lead hash" },
			{ new LandmassEntry.StoredFormRef(s.storedFormVersion(), s.prodAlgorithmVersion(), s.raster(), s.vectors(), ArtifactFingerprint.hashUtf8("another form"), s.rasterLeadBytes(), s.rasterLeadHash()),
				StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.RASTER, null, "another stored-form hash" },
			{ new LandmassEntry.StoredFormRef(s.storedFormVersion(), s.prodAlgorithmVersion(), healthyEntry.storedForm().raster(), healthyEntry.storedForm().vectors(), healthyEntry.storedForm().storedFormHash(),
				healthyEntry.storedForm().rasterLeadBytes(), healthyEntry.storedForm().rasterLeadHash()), StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.RASTER,
				null, "the other landmass's files" },
		};
		for (Object[] row : rows) {
			Files.write(entry, LandmassEntry.ready(d.identityKey(), d.domainId(), LandmassEntry.Origin.EXPLORED, -1, d.nodeBudget(), d.coarseLand(), (LandmassEntry.StoredFormRef) row[0],
				d.lattice(), d.ownedBox(), d.enclosed(), d.riverContinents()).serialize());
			StoredLandmassException failure = landmassFails(root, (StoredLandmassException.Reason) row[1], (StoredLandmassException.Part) row[2], (String) row[4]);
			assertEquals(row[3], failure.versionDirection(), (String) row[4]);
		}
		// Decision 19 discards entries for unreadable older producers. The current files these entries name stay available for adoption.
		for (int[] older : new int[][] {
			{ 3, 3 }, { 2, 2 }, { 4, 3 }, { 4, 4 }, { 4, 5 }, { 5, 5 }, { 5, 6 }, { 5, 7 }, { 5, 8 }, { 5, 9 }, { 5, 10 },
			{ s.storedFormVersion(), OlderBuildFiles.UNREADABLE_OLDER_ALGORITHM },
		}) {
			Files.write(entry, LandmassEntry.ready(d.identityKey(), d.domainId(), LandmassEntry.Origin.EXPLORED, -1, d.nodeBudget(), d.coarseLand(),
				new LandmassEntry.StoredFormRef(older[0], older[1], s.raster(), s.vectors(), s.storedFormHash(), s.rasterLeadBytes(), s.rasterLeadHash()),
				d.lattice(), d.ownedBox(), d.enclosed(), d.riverContinents()).serialize());
			Map<String, String> before = tree(root);
			LandmassStore store = open(root);
			assertEquals(State.ORPHANED, store.lookup(d.domainId()).state(), "stored form " + older[0] + " of algorithm " + older[1]);
			assertEquals(1, store.staleDiscarded());
			before.remove(d.fileName());
			assertEquals(before, tree(root), "only the stale entry is removed");
		}
		LandmassEntry.Lattice l = d.lattice();
		Files.write(entry, LandmassEntry.ready(d.identityKey(), d.domainId(), LandmassEntry.Origin.EXPLORED, -1, d.nodeBudget(), d.coarseLand(), s,
			new LandmassEntry.Lattice(l.originX(), l.originZ(), l.width() + 1, l.height(), l.spacing()), d.ownedBox(), d.enclosed(), d.riverContinents()).serialize());
		landmassFails(root, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.RASTER, "another lattice");
		System.out.println("[corruption] future versions and corrupt references fail only the explored landmass; unreadable older entries are removed");
	}

	@Test
	void aDamagedRasterOrVectorsFileOfAnExploredLandmassFailsThatLandmassAlone() throws Exception {
		LandmassEntry.StoredFormRef stored = damagedEntry.storedForm();
		int lead = stored.rasterLeadBytes();
		// The lead: the envelope header, the raster header, the tile index. Checked against the entry when the landmass is opened.
		for (int position : new int[] { 0, 50, ArtifactStreams.HEADER_BYTES + 12, ArtifactStreams.HEADER_BYTES + 70, lead - 40, lead - 1 }) {
			Path root = copy();
			flip(file(root, stored.raster().fileName()), position);
			landmassFails(root, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.RASTER, "raster lead byte " + position);
		}
		for (String row : List.of("missing", "truncated", "with a byte appended")) {
			Path root = copy();
			Path raster = file(root, stored.raster().fileName());
			byte[] bytes = Files.readAllBytes(raster);
			switch (row) {
				case "missing" -> Files.move(raster, temp.resolve("raster-moved-" + copies));
				case "truncated" -> Files.write(raster, Arrays.copyOf(bytes, bytes.length - 1));
				default -> Files.write(raster, Arrays.copyOf(bytes, bytes.length + 1));
			}
			landmassFails(root, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.RASTER, "raster " + row);
		}
		for (String row : List.of("flipped", "missing")) {
			Path root = copy();
			Path vectors = file(root, stored.vectors().fileName());
			if (row.equals("flipped")) {
				flip(vectors, Files.size(vectors) / 2);
			} else {
				Files.move(vectors, temp.resolve("vectors-moved-" + copies));
			}
			landmassFails(root, StoredLandmassException.Reason.CORRUPT, StoredLandmassException.Part.VECTORS, "vectors " + row);
		}
		System.out.println("[corruption] explored raster: 6 flipped lead bytes, missing, truncated, lengthened -> CORRUPT/RASTER at its open; vectors flipped, missing -> "
			+ "CORRUPT/VECTORS; world and other landmasses read");
	}

	@Test
	void screenVectorsReadWithAnIntactLeadAndDamagedRasterBody() throws Exception {
		Path root = copy();
		LandmassEntry.StoredFormRef stored = damagedEntry.storedForm();
		Path raster = file(root, stored.raster().fileName());
		assertTrue(Files.size(raster) > stored.rasterLeadBytes());
		flip(raster, stored.rasterLeadBytes());
		LandmassStore store = open(root);
		String id = damagedEntry.domainId();
		Map<String, String> before = tree(root);
		assertNull(store.screenCachedEntry(id));
		var vectors = store.readScreenVectors(id, damagedEntry.hash());
		assertNotNull(vectors);
		assertArrayEquals(damaged.stored().vectors.start, vectors.start);
		assertArrayEquals(damaged.stored().vectors.x, vectors.x);
		assertArrayEquals(damaged.stored().vectors.z, vectors.z);
		assertNull(store.screenCachedEntry(id));
		assertEquals(before, tree(root));
	}

	@Test
	void screenVectorsRequireTheExpectedEntryHashAndVerifiedArtifacts() throws Exception {
		Path root = copy();
		LandmassEntry.StoredFormRef stored = damagedEntry.storedForm();
		Path vectors = file(root, stored.vectors().fileName());
		flip(vectors, Files.size(vectors) / 2);
		LandmassStore store = open(root);
		String id = damagedEntry.domainId();
		Map<String, String> before = tree(root);
		assertNull(store.readScreenVectors(id, healthyEntry.hash()));
		assertThrows(IOException.class, () -> store.readScreenVectors(id, damagedEntry.hash()));
		assertNull(store.screenCachedEntry(id));
		assertEquals(before, tree(root));

		flip(file(root, stored.raster().fileName()), stored.rasterLeadBytes() - 1);
		before = tree(root);
		StoredLandmassException failure = assertThrows(StoredLandmassException.class, () -> store.readScreenVectors(id, damagedEntry.hash()));
		assertEquals(StoredLandmassException.Reason.CORRUPT, failure.reason());
		assertEquals(StoredLandmassException.Part.RASTER, failure.part());
		assertNull(store.screenCachedEntry(id));
		assertEquals(before, tree(root));
	}

	@Test
	void aDamagedTileOfAnExploredLandmassFailsWhenThatTileIsReadAndNothingElse() throws Exception {
		Path root = copy();
		Path raster = file(root, damagedEntry.storedForm().raster().fileName());
		RasterContainer.VerifiedIndex index = RasterContainer.openIndex(raster, damagedEntry.storedForm().raster(), HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
		List<int[]> present = new ArrayList<>();
		for (int tz = 0; tz < index.header().tilesZ(); tz++) {
			for (int tx = 0; tx < index.header().tilesX(); tx++) {
				if (index.tileMetadata(tx, tz).present()) {
					present.add(new int[] { tx, tz });
				}
			}
		}
		assertTrue(present.size() >= 2, "the test landmass has " + present.size() + " tiles");
		int[] bad = present.get(0), good = present.get(present.size() - 1);
		RasterContainer.TileMetadata metadata = index.tileMetadata(bad[0], bad[1]);
		flip(raster, ArtifactStreams.HEADER_BYTES + metadata.offset() + metadata.length() / 2);
		Map<String, String> before = tree(root);
		LandmassStore store = worldAndOthersWork(root, "damaged tile");
		LandmassStore.Lookup found = store.lookup(damaged.details().domainId());
		assertEquals(State.COMMITTED, found.state());
		// The landmass opens: its lead is intact, and no tile is read to open it.
		LandmassStore.Opened opened = store.open(found.entry(), 4);
		StoredForm.Header h = damaged.stored().header;
		int goodX = (int) (h.originX + (good[0] * StoredForm.TILE + 8) * h.spacing), goodZ = (int) (h.originZ + (good[1] * StoredForm.TILE + 8) * h.spacing);
		int badX = (int) (h.originX + (bad[0] * StoredForm.TILE + 8) * h.spacing), badZ = (int) (h.originZ + (bad[1] * StoredForm.TILE + 8) * h.spacing);
		opened.island().reader().owned(goodX, goodZ);
		RasterTileCache.TileUnavailableException failure = assertThrows(RasterTileCache.TileUnavailableException.class, () -> opened.island().reader().owned(badX, badZ));
		assertEquals(damaged.details().domainId(), failure.domainId());
		assertEquals(bad[0], failure.tileX());
		assertEquals(bad[1], failure.tileZ());
		assertNotNull(failure.getCause());
		// Never a zero correction instead: the tile fails again, and the neighbour still reads.
		assertThrows(RasterTileCache.TileUnavailableException.class, () -> opened.island().reader().owned(badX, badZ));
		opened.island().reader().owned(goodX, goodZ);
		assertEquals(before, tree(root));
		System.out.println("[corruption] explored raster, one flipped tile byte: the landmass opens, tile " + bad[0] + "," + bad[1] + " fails when read (" + failure.getMessage()
			+ "), tile " + good[0] + "," + good[1] + " and the other landmasses read");
	}
}
