package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.TranslationCoverageTestAccess;
import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.NeighborReason;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.NeighborState;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.PreparationNeighbor;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Point;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.world.worldgen.TestContexts;

// The rows world creation left out (deferred to exploration or skipped) and the note that its island search stopped at a limit.
class HydrologyCreationRowsTest {
	private static final PreparationNeighbor DEFERRED = new PreparationNeighbor("%02x%030x".formatted(0x40, 0x40), new Point(3000, 5000),
		NeighborState.DEFERRED, NeighborReason.EXPLORATION);
	private static final PreparationNeighbor SKIPPED = new PreparationNeighbor("%02x%030x".formatted(0x41, 0x41), new Point(-7000, 900),
		NeighborState.REFUSED, NeighborReason.TIME_BUDGET);
	// The server drops rows the live page already holds; one that slips through is still shown once.
	private static final PreparationNeighbor LISTED = new PreparationNeighbor(FixtureHydrologyScreenHook.READY_LANDMASS_ID, new Point(0, 0),
		NeighborState.REFUSED, NeighborReason.NODE_BUDGET);

	private final AtomicLong clock = new AtomicLong(1_750_000_100_000L);

	@BeforeAll
	static void bootstrapMinecraft() {
		TestContexts.bootstrapMinecraft();
	}

	private HydrologyScreen open(RecordingHook hook) {
		HydrologyScreen screen = new HydrologyScreen(null, hook, HydrologyLimits.TILE_BLOCKS / 2.0D, HydrologyLimits.TILE_BLOCKS / 2.0D, this.clock::get);
		screen.width = 640;
		screen.height = 400;
		screen.font = HydrologyScreenTest.font();
		screen.init();
		return screen;
	}

	private static UnaryOperator<HydrologyUpdate.Body> page(boolean searchComplete, List<PreparationNeighbor> neighbors) {
		return body -> body instanceof HydrologySnapshot page
			? new HydrologySnapshot(page.activity(), page.settings(), page.entries(), page.nextAfter(), page.indexComplete(),
				page.pending(), page.tileStates(), searchComplete, neighbors)
			: body;
	}

	@Test
	void creationRowsFollowTheFirstPagesLiveRowsOnce() {
		HydrologyScreen screen = this.open(new RecordingHook(Runnable::run, page(true, List.of(DEFERRED, LISTED, SKIPPED))));
		var rows = screen.landmassTab().list.children();
		assertEquals(13, rows.size(), "eleven live rows and the two creation rows the page does not hold");
		assertEquals(List.of(DEFERRED.id(), SKIPPED.id()), List.of(rows.get(11).id(), rows.get(12).id()));
		assertNull(rows.get(11).landmass());
		assertEquals(DEFERRED, rows.get(11).neighbor());
		assertEquals(FixtureHydrologyScreenHook.READY_LANDMASS_ID, rows.get(0).landmass().id(), "the live row wins");
		assertEquals(HydrologyPalette.neighbor(NeighborState.REFUSED), rows.get(12).color());

		screen.landmassTab().next.onPress();
		assertEquals(2, screen.landmassTab().list.children().size(), "later pages carry live rows only");
		screen.landmassTab().previous.onPress();
		assertEquals(13, screen.landmassTab().list.children().size());
	}

	@Test
	void aCreationRowShowsWhyAndWhereAndShowOnMapGoesThere() {
		RecordingHook hook = new RecordingHook(Runnable::run, page(true, List.of(DEFERRED, SKIPPED)));
		HydrologyScreen screen = this.open(hook);
		var list = screen.landmassTab().list;
		list.setSelected(list.children().get(12));
		screen.tick();
		assertEquals(SKIPPED, screen.model().preparationNeighbor(list.getSelected().id()));
		assertFalse(screen.landmassTab().computeFull.active || screen.landmassTab().computeQuick.active, "a creation row is not on the server's list to compute");
		assertTrue(screen.landmassTab().showOnMap.active);
		screen.landmassTab().showOnMap.onPress();
		assertEquals(-6999.5D, screen.mapView().centerX(), 1e-9);
		assertEquals(900.5D, screen.mapView().centerZ(), 1e-9);

		Component head = HydrologyScreen.neighborDetailLine(SKIPPED, 0);
		assertTrue(keys(head).containsAll(List.of(RTFTranslationKeys.GUI_HYDROLOGY_NEIGHBOR_STATE_PREFIX + "REFUSED",
			RTFTranslationKeys.GUI_HYDROLOGY_NEIGHBOR_REASON_PREFIX + "TIME_BUDGET")), keys(head)::toString);
		var anchor = (TranslatableContents) HydrologyScreen.neighborDetailLine(SKIPPED, 1).getContents();
		assertEquals(RTFTranslationKeys.GUI_HYDROLOGY_DETAIL_ANCHOR, anchor.getKey());
		assertEquals(List.of(-7000, 900), List.of(anchor.getArgs()));
		assertNull(HydrologyScreen.neighborDetailLine(SKIPPED, 2));
	}

	@Test
	void thePagerSaysWhenTheIslandSearchStoppedAtItsLimit() {
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_PAGE), keys(HydrologyScreen.pagerLine(1, true, true)));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_PAGE, RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED),
			keys(HydrologyScreen.pagerLine(1, true, false)));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_PAGE, RTFTranslationKeys.GUI_HYDROLOGY_LIST_INDEXING, RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED),
			keys(HydrologyScreen.pagerLine(2, false, false)));
		HydrologyScreen screen = this.open(new RecordingHook(Runnable::run, page(false, List.of())));
		assertFalse(screen.model().neighborDiscoveryComplete());
		assertEquals(11, screen.landmassTab().list.children().size());
	}

	// A fixed set's page has no settings, so it shows as a guest's: the creation rows go under the totals.
	@Test
	void underTheTotalsTheSearchNoteAndTheCreationRows() {
		List<HydrologyScreen.NoteLine> lines = HydrologyScreen.creationNotes(false, List.of(DEFERRED, SKIPPED));
		assertEquals(4, lines.size());
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED), keys(lines.get(0).text()));
		assertEquals(List.of(RTFTranslationKeys.GUI_HYDROLOGY_CREATION_ROWS), keys(lines.get(1).text()));
		assertEquals(HydrologyPalette.neighborText(NeighborState.DEFERRED), lines.get(2).color(), "in the state's text colour");
		assertEquals(HydrologyPalette.neighborText(NeighborState.REFUSED), lines.get(3).color());
		assertTrue(HydrologyScreen.creationNotes(true, List.of()).isEmpty(), "a complete search with nothing left out says nothing");
		assertEquals(2, HydrologyScreen.creationNotes(true, List.of(SKIPPED)).size(), "a caption and the row");

		RecordingHook guest = new RecordingHook(Runnable::run, body -> body instanceof HydrologySnapshot page
			? new HydrologySnapshot(page.activity(), null, List.of(), null, true, List.of(), List.of(), false, List.of(SKIPPED))
			: body);
		HydrologyScreen screen = this.open(guest);
		assertEquals(HydrologyScreenModel.Access.GUEST, screen.model().access());
		assertEquals(List.of(SKIPPED), screen.model().preparationNeighbors());
	}

	// A neighbour that failed certification reads like the same reason on a landmass row, not like a node-budget refusal.
	@Test
	void anUncertifiedNeighborUsesTheLandmassReasonText() {
		var uncertified = new PreparationNeighbor("%02x%030x".formatted(0x42, 0x42), new Point(100, -200), NeighborState.REFUSED,
			NeighborReason.ADAPTIVE_SUPPORT_UNCERTIFIED);
		String reason = RTFTranslationKeys.GUI_HYDROLOGY_REASON_PREFIX + HydrologySnapshot.Reason.ADAPTIVE_SUPPORT_UNCERTIFIED.name();
		assertTrue(keys(HydrologyRows.neighborLine(uncertified)).contains(reason), keys(HydrologyRows.neighborLine(uncertified))::toString);
		assertTrue(keys(HydrologyScreen.neighborDetailLine(uncertified, 0)).contains(reason));
	}

	@Test
	void everyStateAndReasonTextExistsInBothLanguages() throws Exception {
		for (String code : List.of("en_us", "zh_cn")) {
			JsonObject lang = TranslationCoverageTestAccess.lang(code);
			List<String> wanted = new ArrayList<>(List.of(RTFTranslationKeys.GUI_HYDROLOGY_LIST_SEARCH_STOPPED, RTFTranslationKeys.GUI_HYDROLOGY_CREATION_ROWS));
			for (NeighborState state : NeighborState.values()) wanted.add(RTFTranslationKeys.GUI_HYDROLOGY_NEIGHBOR_STATE_PREFIX + state.name());
			for (NeighborReason reason : NeighborReason.values()) wanted.addAll(keys(HydrologyText.neighborReason(reason)));
			for (String key : wanted) {
				assertNotNull(lang.get(key), code + " " + key);
				assertFalse(lang.get(key).getAsString().isBlank(), code + " " + key);
			}
		}
	}

	// Every translation key in a component, its arguments and its siblings, in reading order.
	private static List<String> keys(Component component) {
		List<String> keys = new ArrayList<>();
		collect(component, keys);
		return keys;
	}

	private static void collect(Component component, List<String> keys) {
		if (component.getContents() instanceof TranslatableContents translatable) {
			keys.add(translatable.getKey());
			for (Object arg : translatable.getArgs()) {
				if (arg instanceof Component inner) collect(inner, keys);
			}
		}
		for (Component sibling : component.getSiblings()) collect(sibling, keys);
	}
}
