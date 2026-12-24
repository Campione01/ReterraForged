package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyAvailability;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;

/** What the screen keeps of the server's updates, and what it must forget. */
class HydrologyScreenModelTest {
	private static final HydrologyMapTile.Key KEY = FixtureHydrologyScreenHook.MAP_TILE_KEY;
	private long sequence = 1000;

	// The model after the fixture answered an OPEN of its tile.
	private static HydrologyScreenModel opened() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreenModel model = new HydrologyScreenModel(hook.availability());
		new HydrologyViewSession(hook, 3, model, new HydrologyControls(() -> 1), () -> 0, () -> {}).start(HydrologyViewSessionTest.TILE);
		return model;
	}

	private HydrologyUpdate update(long session, HydrologyUpdate.Body body) {
		return new HydrologyUpdate(session, 3, ++this.sequence, body);
	}

	private static HydrologySnapshot page(HydrologyScreenModel model, List<HydrologyMapTile.States> states) {
		HydrologySnapshot.Settings settings = model.settings();
		return new HydrologySnapshot(model.activity(), settings, model.rows(), model.nextPageCursor(), true, model.pending(), states);
	}

	@Test
	void anOwnersStateFollowsTheSnapshotsOfTheSameGeometry() {
		HydrologyScreenModel model = opened();
		HydrologyMapTile tile = model.tile(KEY);
		int index = tile.owners().stream().map(HydrologyMapTile.Owner::id).toList().indexOf(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID);
		List<HydrologySnapshot.State> states = new ArrayList<>(tile.owners().stream().map(HydrologyMapTile.Owner::state).toList());
		states.set(index, HydrologySnapshot.State.COMPUTING);
		int version = model.tileVersion(KEY);

		model.accept(this.update(41, page(model, List.of(new HydrologyMapTile.States(KEY, tile.geometryRevision() + 1, states)))));
		assertEquals(HydrologySnapshot.State.UNCOMPUTED, model.tile(KEY).owners().get(index).state(), "another geometry's states do not apply");
		assertEquals(version, model.tileVersion(KEY));

		model.accept(this.update(41, page(model, List.of(new HydrologyMapTile.States(KEY, tile.geometryRevision(), states)))));
		assertEquals(HydrologySnapshot.State.COMPUTING, model.tile(KEY).owners().get(index).state());
		assertEquals(version + 1, model.tileVersion(KEY), "the picture is painted again");

		model.accept(this.update(41, page(model, List.of(new HydrologyMapTile.States(KEY, tile.geometryRevision(), states)))));
		assertEquals(version + 1, model.tileVersion(KEY), "unchanged states leave the picture alone");
	}

	@Test
	void aGuestPageLeavesNoGeometryOnScreen() {
		HydrologyScreenModel model = opened();
		model.accept(this.update(41, new HydrologySnapshot(model.activity(), null, List.of(), null, true, List.of(), List.of())));
		assertEquals(HydrologyScreenModel.Access.GUEST, model.access());
		assertNull(model.tile(KEY), "no geometry for a guest");
		assertNull(model.river(KEY));
		assertTrue(model.rows().isEmpty());
		assertNotNull(model.activity(), "a guest still sees the totals");
	}

	@Test
	void aNewSessionForgetsTheOldOnesMapAndPages() {
		HydrologyScreenModel model = opened();
		model.turnToNextPage();
		model.accept(this.update(42, new HydrologySnapshot(model.activity(), model.settings(), List.of(), null, true, List.of(), List.of())));
		assertEquals(42, model.sessionId());
		assertNull(model.tile(KEY), "the old session's map is gone");
		assertEquals(1, model.pageNumber());
		assertNull(model.pageCursor());
	}

	@Test
	void losingAvailabilityForgetsEverything() {
		HydrologyScreenModel model = opened();
		model.turnToNextPage();
		int version = model.version();
		model.setAvailability(HydrologyAvailability.UNSUPPORTED);
		assertEquals(HydrologyScreenModel.Access.NONE, model.access());
		assertEquals(0, model.sessionId());
		assertNull(model.activity());
		assertNull(model.tile(KEY));
		assertEquals(1, model.pageNumber());
		assertTrue(model.version() > version, "the lists empty themselves");
	}

	@Test
	void ownersAndSamplesAreReadAtTheirBlocks() {
		HydrologyScreenModel model = opened();
		int anchor = 8 * HydrologyLimits.GRID_SPACING;
		assertEquals(FixtureHydrologyScreenHook.READY_LANDMASS_ID, model.ownerAt(anchor + 100, anchor + 200).id());
		assertEquals(HydrologyMapTile.SEA, model.sampleAt(10, 10));
		assertNull(model.ownerAt(10, 10), "sea has no owner");
		assertEquals(HydrologyMapTile.UNKNOWN, model.sampleAt(63 * HydrologyLimits.GRID_SPACING + 5, 5));
		assertEquals(HydrologyMapTile.LAND_UNKNOWN_OWNER, model.sampleAt(61 * HydrologyLimits.GRID_SPACING, 3 * HydrologyLimits.GRID_SPACING + 1));
		assertEquals(HydrologyMapTile.UNKNOWN, model.sampleAt(-1, -1), "no tile there yet");
		assertNull(model.ownerAt(-1, -1));
	}

	@Test
	void pagesKeepTheirCursorsBothWays() {
		HydrologyScreenModel model = opened();
		assertFalse(model.hasPreviousPage());
		assertNull(model.turnToPreviousPage());
		String next = model.nextPageCursor();
		assertNotNull(next);
		assertEquals(next, model.turnToNextPage());
		assertEquals(next, model.pageCursor());
		assertEquals(2, model.pageNumber());
		assertTrue(model.hasPreviousPage());
		assertNull(model.turnToPreviousPage(), "the first page starts at no cursor");
		assertNull(model.pageCursor());
		assertEquals(1, model.pageNumber());
	}

	@Test
	void theMapKnowsALandmassByIdOnAnyPage() {
		HydrologyScreenModel model = opened();
		String other = "0d" + "0".repeat(29) + "d";
		assertNull(model.row(other), "landmass 13 is on page 2");
		HydrologyMapTile.Owner owner = model.owner(other);
		assertNotNull(owner, "the map knows it");
		assertEquals(HydrologySnapshot.State.REFUSED, owner.state());
		assertNull(model.owner(null));
		assertNull(model.owner("ff" + "0".repeat(30)));
	}

	@Test
	void aRowIsFoundByItsIdOnTheCurrentPage() {
		HydrologyScreenModel model = opened();
		assertEquals(HydrologySnapshot.State.UNCOMPUTED, model.row(FixtureHydrologyScreenHook.UNCOMPUTED_LANDMASS_ID).state());
		assertNull(model.row(null));
		assertNull(model.row("ff" + "0".repeat(30)));
	}
}
