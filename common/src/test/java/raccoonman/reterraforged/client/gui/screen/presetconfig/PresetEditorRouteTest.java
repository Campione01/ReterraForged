package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.page.LinkedPageScreen.Page;

/** The editor pages form one chain that reads the same in both directions. */
class PresetEditorRouteTest {
	private static final List<Class<?>> CHAIN = List.of(
		WorldSettingsPage.class,
		SurfaceSettingsPage.class,
		CaveSettingsPage.class,
		ClimateSettingsPage.class,
		TerrainSettingsPage.class,
		FakeWaterBiomeSettingsPage.class,
		IslandSettingsPage.class,
		RiverSettingsPage.class,
		RealisticHydrologySettingsPage.class,
		RealisticAdvancedSettingsPage.class,
		FilterSettingsPage.class,
		StructureSettingsPage.class,
		MiscellaneousPage.class
	);

	@Test
	void routesStepOneAtATime() {
		PresetEditorRoute[] routes = PresetEditorRoute.values();
		assertEquals(CHAIN.size(), routes.length);
		assertFalse(routes[0].previous().isPresent());
		assertFalse(routes[routes.length - 1].next().isPresent());
		for (PresetEditorRoute route : routes) {
			route.next().ifPresent((next) -> assertEquals(Optional.of(route), next.previous()));
		}
	}

	@Test
	void pagesFollowTheRouteForwardAndBack() {
		List<Class<?>> forward = new ArrayList<>();
		Optional<Page> page = Optional.of(new WorldSettingsPage(null, null));
		while (page.isPresent()) {
			forward.add(page.get().getClass());
			page = page.get().next();
		}
		assertEquals(CHAIN, forward);

		List<Class<?>> backward = new ArrayList<>();
		page = Optional.of(new MiscellaneousPage(null, null));
		// The world page leads back to the preset list, which is not built here: it creates the preset folders.
		while (page.isPresent()) {
			backward.add(0, page.get().getClass());
			page = page.get() instanceof WorldSettingsPage ? Optional.empty() : page.get().previous();
		}
		assertEquals(CHAIN, backward);
	}
}
