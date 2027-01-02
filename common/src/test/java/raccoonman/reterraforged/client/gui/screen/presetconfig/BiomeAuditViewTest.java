package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BiomeAuditView.Counts;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BiomeAuditView.Filter;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BiomeAuditView.Line;
import raccoonman.reterraforged.client.gui.screen.presetconfig.EditorLayout.Span;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Phase;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Row;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Snapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Status;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Entry;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Kind;

/** What the page of the biome check lists and in which order, and where its parts stand. */
class BiomeAuditViewTest {
	private static final int MARGIN = 2;

	private final Language previous = Language.getInstance();
	private final List<Entry> entries = new ArrayList<>();
	private final BiomeAuditView view = new BiomeAuditView(id -> id.location().getPath());

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	private void biome(String mod, String name, boolean subsurface) {
		this.entries.add(new Entry(ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath(mod, name)), mod, mod.toUpperCase(java.util.Locale.ROOT), Kind.CANDIDATE, "source",
			subsurface, List.of(), List.of(), List.of()));
	}

	private void show(Phase phase, Status... status) {
		List<Row> rows = new ArrayList<>();
		for (int i = 0; i < status.length; i++) {
			boolean found = status[i] == Status.FOUND;
			rows.add(new Row(this.entries.get(i), status[i], found ? new BlockPos(i, 70, 0) : null, found ? i : Double.NaN));
		}
		this.view.update(new Snapshot(phase, 0, 0L, 0L, rows));
	}

	/** Mods in capitals, with a colon while they are open; biomes by their name. */
	private List<String> lines() {
		return this.view.lines().stream().map(line -> !line.heading() ? this.view.name(line.biome()) : line.mod().name() + (this.view.open(line.mod()) ? ":" : "")).toList();
	}

	@Test
	void theOrderHoldsWhileTheSearchGoesOnAndPutsWhatIsMissingFirstAtItsEnd() {
		this.biome("a", "beach", false);
		this.biome("a", "alps", false);
		this.biome("b", "cave", true);
		this.biome("b", "dunes", false);
		this.show(Phase.SEARCHING, Status.UNSEEN, Status.UNSEEN, Status.UNSEEN, Status.EXCLUDED);
		assertEquals(List.of("B:", "dunes", "cave", "A:", "alps", "beach"), this.lines());
		this.show(Phase.SEARCHING, Status.UNSEEN, Status.FOUND, Status.FOUND, Status.EXCLUDED);
		assertEquals(List.of("B:", "dunes", "cave", "A:", "alps", "beach"), this.lines());
		assertEquals(new Counts(4, 2, 1, 1), this.view.counts());
		assertEquals(2.0D / 3.0D, this.view.foundShare());
		this.show(Phase.FINISHED, Status.TIMED_OUT, Status.FOUND, Status.FOUND, Status.EXCLUDED);
		assertEquals(List.of("A:", "beach", "alps", "B:", "dunes", "cave"), this.lines());
		assertEquals("1 1 2", this.view.lines().getFirst().mod().found() + " " + this.view.lines().getFirst().mod().issues() + " " + this.view.lines().getFirst().mod().size());
	}

	@Test
	void whatIsLookedForIsOpenAndAfterwardsTheModsAreAsThePlayerLeftThem() {
		for (String mod : List.of("minecraft", "one", "three", "two")) {
			this.biome(mod, mod + "_forest", false);
			this.biome(mod, mod + "_cave", true);
		}
		this.show(Phase.STOPPED, Status.FOUND, Status.FOUND, Status.FOUND, Status.UNKNOWN, Status.FOUND, Status.UNSEEN, Status.OTHER_DIMENSION, Status.FOUND);
		assertEquals(List.of("ONE", "THREE", "MINECRAFT", "TWO"), this.lines(), "more than three mods are closed at first");
		this.view.openOrClose(this.view.lines().getLast().mod());
		List<String> left = this.lines();
		assertEquals(List.of("ONE", "THREE", "MINECRAFT", "TWO:", "two_cave", "two_forest"), left);

		this.view.search(" CAVE ");
		assertEquals(List.of("ONE:", "one_cave", "THREE:", "three_cave", "MINECRAFT:", "minecraft_cave", "TWO:", "two_cave"), this.lines());
		assertEquals(" CAVE ", this.view.typed());
		this.view.openOrClose(this.view.lines().getFirst().mod());
		assertEquals("ONE", this.lines().getFirst());
		this.view.search("three");
		assertEquals(List.of("THREE:", "three_cave", "three_forest"), this.lines(), "the name of a mod brings all of it");
		this.view.search("nothing");
		assertTrue(this.lines().isEmpty());
		this.view.search("");
		assertEquals(left, this.lines());

		this.view.filter(Filter.ISSUES);
		assertEquals(List.of("ONE:", "one_cave", "THREE:", "three_cave"), this.lines());
		this.view.filter(Filter.OTHER_DIMENSION);
		assertEquals(List.of("TWO:", "two_forest"), this.lines());
		this.view.filter(Filter.MODDED);
		assertFalse(this.lines().contains("MINECRAFT"));
		this.view.filter(Filter.SUBSURFACE);
		assertEquals(List.of("ONE", "THREE", "MINECRAFT", "TWO:", "two_cave"), this.lines());
	}

	@Test
	void anotherCheckBeginsWithoutTheRowsOfTheLastOne() {
		this.biome("a", "beach", false);
		this.show(Phase.FINISHED, Status.FOUND);
		Line before = this.view.lines().getLast();
		this.show(Phase.READING);
		assertTrue(this.view.lines().isEmpty());
		this.entries.clear();
		this.biome("a", "beach", false);
		this.show(Phase.SEARCHING, Status.UNSEEN);
		assertFalse(this.view.lines().contains(before), "a row of the list is never one of an earlier check");
	}

	@Test
	void thePageStandsAsItIsDrawn() {
		var large = BiomeAuditLayout.of(640, 400);
		assertEquals("12+292 308+144 456+84 544+84 y29", row(large));
		assertEquals("12,54 488+140,56 12+616,68+300 250+140,376 372", places(large));
		assertEquals("594 21 31 16 38", large.rowWidth() + " " + large.rowPitch() + " " + large.reasonPitch() + " " + large.indent() + " " + large.locateWidth());
		var small = BiomeAuditLayout.of(480, 270);
		assertEquals("8+180 192+116 312+76 392+80 y27", row(small));
		assertEquals("8,50 382+90,52 8+464,62+179 185+110,247 244", places(small));
		assertEquals("442 20 30 12 34", small.rowWidth() + " " + small.rowPitch() + " " + small.reasonPitch() + " " + small.indent() + " " + small.locateWidth());
	}

	private static String span(Span span) {
		return span.x() + "+" + span.width();
	}

	private static String row(BiomeAuditLayout layout) {
		var shown = new StringBuilder();
		for (Span span : layout.toolbar()) shown.append(span(span)).append(' ');
		return shown.append('y').append(layout.toolbarY()).toString();
	}

	private static String places(BiomeAuditLayout layout) {
		return layout.statusX() + "," + layout.statusY() + " " + span(layout.bar()) + "," + layout.barY() + " " + span(layout.list()) + "," + layout.listY() + "+" + layout.listHeight() + " "
			+ span(layout.back()) + "," + layout.backY() + " " + layout.footerY();
	}

	@Test
	void itsTextsHaveTheirRoomInBothLanguages() throws Exception {
		for (String code : List.of("en_us", "zh_cn")) {
			GameLanguage.use(code);
			for (var layout : List.of(BiomeAuditLayout.of(640, 400), BiomeAuditLayout.of(480, 270))) {
				for (Filter filter : Filter.values()) fits(filter.label(), layout.toolbar()[1].width() - 2 * MARGIN);
				for (String key : List.of(RTFTranslationKeys.GUI_AUDIT_STOP, RTFTranslationKeys.GUI_AUDIT_RESTART)) fits(Component.translatable(key), layout.toolbar()[2].width() - 2 * MARGIN);
				fits(Component.translatable(RTFTranslationKeys.GUI_AUDIT_EXPORT), layout.toolbar()[3].width() - 2 * MARGIN);
				var counts = new Counts(4_321, 3_210, 1_234, 1_234);
				for (Phase phase : List.of(Phase.SEARCHING, Phase.STOPPED, Phase.FINISHED, Phase.FAILED)) {
					fits(BiomeAuditScreen.status(new Snapshot(phase, 29_999_984, 0L, 119_999L, List.of()), counts), layout.bar().x() - EditorLayout.CONTROL_GAP - layout.statusX());
				}
				fits(BiomeAuditList.reason(), layout.rowWidth() - layout.indent() - 7);
			}
		}
	}

	@Test
	void aSearchThatCouldNotLookEverywhereIsNotCalledDone() throws Exception {
		var counts = new Counts(65, 31, 0, 22);
		var finished = new Snapshot(Phase.FINISHED, 24_144, 0L, 90_000L, List.of());
		for (String code : List.of("en_us", "zh_cn")) {
			GameLanguage.use(code);
			String start = Component.translatable(RTFTranslationKeys.GUI_BUTTON_START_FLUVIAL).getString();
			assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, start).getString(),
				BiomeAuditScreen.status(new Snapshot(Phase.FINISHED, 0, 0L, 0L, List.of(), true, false), counts).getString());
			assertEquals(Component.translatable(RTFTranslationKeys.GUI_AUDIT_STATUS_STOPPED, 31, 0, 22).getString(), BiomeAuditScreen.status(finished.timeout(), counts).getString());
			assertEquals(Component.translatable(RTFTranslationKeys.GUI_AUDIT_STATUS_DONE, 31, 0, 22).getString(), BiomeAuditScreen.status(finished, counts).getString());
		}
	}

	private static void fits(Component text, int room) {
		int width = GameFontWidth.INSTANCE.applyAsInt(text.getString());
		assertTrue(width <= room, text.getString() + " is " + width + " wide and has " + room);
	}
}
