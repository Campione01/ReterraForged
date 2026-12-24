package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RillPlanArtifact;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

class RillLandmassStoreTest {
	@Test
	void commitAndReopenKeepThePlanWithoutChangingTheRasterAndVectors(@TempDir Path directory) throws Exception {
		PreparedLandmass legacy = StoreLandmasses.solveCurrent(0, 0);
		String id = legacy.details().domainId();
		Path olderRoot = directory.resolve("legacy"), authoredRoot = directory.resolve("authored");
		LandmassStore older = create(olderRoot), interrupted = create(authoredRoot);
		LandmassEntry olderEntry = older.commit(legacy).entry();
		assertNull(olderEntry.rills());
		try (var opened = open(olderRoot).open(olderEntry, 1)) {
			assertEquals(RillPlan.EMPTY, opened.island().rills());
		}

		var box = olderEntry.ownedBox();
		var column = new RillPlan.Column(box.minX(), box.minZ(), 100, 101);
		var plan = RillPlan.of(List.of(column));
		var prepared = new PreparedLandmass(legacy.details(), legacy.stored(), legacy.storedFormHash(), legacy.inputContentHash(), plan);
		interrupted.probe((step, ignored) -> {
			if (step == LandmassStore.Step.VERIFIED) throw new IllegalStateException("stop before entry publication");
		});
		assertThrows(IllegalStateException.class, () -> interrupted.commit(prepared));
		Path staged = interrupted.directory().resolve(RillPlanArtifact.key(id, prepared.storedFormHash(), plan).fileName());
		byte[] artifact = Files.readAllBytes(staged);
		assertFalse(Files.exists(interrupted.directory().resolve(olderEntry.fileName())));
		LandmassStore authored = open(authoredRoot);
		LandmassEntry committed = authored.commit(prepared).entry();
		assertNotNull(committed.rills());
		assertArrayEquals(artifact, Files.readAllBytes(staged));
		assertEquals(olderEntry.storedForm(), committed.storedForm());
		for (var key : List.of(committed.storedForm().raster(), committed.storedForm().vectors())) {
			assertArrayEquals(Files.readAllBytes(older.directory().resolve(key.fileName())), Files.readAllBytes(authored.directory().resolve(key.fileName())));
		}
		assertFalse(authored.commit(prepared).entryWritten());
		assertThrows(StoredLandmassException.class, () -> authored.commit(legacy), "the same parent raster cannot replace a committed companion");

		LandmassStore reopened = open(authoredRoot);
		LandmassEntry entry = reopened.lookup(id).entry();
		assertEquals(committed.rills(), entry.rills());
		try (var opened = reopened.open(entry, 1)) {
			assertEquals(column, opened.island().rills().at(column.x(), column.z()));
		}
		try (var opened = reopened.open(entry, 1)) {
			assertEquals(plan, opened.island().rills());
		}

		Path companion = reopened.directory().resolve(entry.rills().fileName());
		Files.move(companion, directory.resolve("displaced-companion"));
		var missing = assertThrows(StoredLandmassException.class, () -> reopened.open(entry, 1));
		assertEquals(StoredLandmassException.Part.RILLS, missing.part());
		assertThrows(StoredLandmassException.class, () -> reopened.prepareRecompute(id, missing));
		assertThrows(StoredLandmassException.class, () -> reopened.commit(prepared));
		assertFalse(Files.exists(companion));
		assertEquals(entry.hash(), reopened.lookup(id).entry().hash());
	}

	private static LandmassStore create(Path root) throws Exception {
		StoreLandmasses.createEmptyStore(root);
		return open(root);
	}

	private static LandmassStore open(Path root) throws Exception {
		return LandmassStore.open(root, StoreLandmasses.identity(), ignored -> {});
	}
}
