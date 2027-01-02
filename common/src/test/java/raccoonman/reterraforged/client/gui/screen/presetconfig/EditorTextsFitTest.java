package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.widget.Label;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.data.worldgen.preset.settings.ContinentType;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/** Every text of the editor has its room on a screen of 640 x 400 and of 480 x 270, in English and in Chinese, by the glyphs of the game. */
class EditorTextsFitTest {
	private static final List<String> LANGUAGES = List.of("en_us", "zh_cn");
	private static final List<EditorLayout> LAYOUTS = List.of(EditorLayout.of(640, 400), EditorLayout.of(480, 270));
	private static final EditorLayout PAIR = EditorLayout.split(640, 400);
	/** Beside two maps the game's buttons scroll these, and the row of a mod cuts its name and tells it on hover. No slider and no label is among them. */
	private static final Set<String> TOO_LONG_BESIDE_A_PAIR = Set.of(
		"en_us: 'Continent Type: Improved Multiple Continents'", "en_us: 'Precomputed Islands: Quick Hydrology'", "en_us: 'Spawn Type: Nearest Continent Center'",
		"en_us: '\u25BE Advanced Evolution & Preparation'", "en_us: 'Oh The Biomes We've Gone'", "zh_cn: 'Oh The Biomes We've Gone'");
	/** On either side of a label, as the game's buttons and sliders have it. */
	private static final int MARGIN = 2;
	private static final int FIELD_MARGIN = 4;
	/** The longest among some three hundred biomes and the longest name of a biome mod in a large pack. */
	private static final List<String> LONG_BIOMES = List.of("Old Growth Golden Boreal Taiga", "Frosted Coniferous Forest", "猴面包树热带草原", "Taiga");
	private static final String LONG_MOD = "Oh The Biomes We've Gone";

	private final Language previous = Language.getInstance();
	private final Set<String> tooLong = new TreeSet<>();
	private int measured;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@AfterEach
	void restoreLanguage() {
		Language.inject(this.previous);
	}

	private static int width(String text) {
		return GameFontWidth.INSTANCE.applyAsInt(text);
	}

	private static String text(String key) {
		return Component.translatable(key).getString();
	}

	private void check(String text, int room, String where) {
		this.measured++;
		if (width(text) > room) this.tooLong.add(where + ": '" + text + "' is " + width(text) + " wide and has " + room);
	}

	private void assertAllFit(int atLeast) {
		assertEquals("", String.join("\n", this.tooLong));
		assertTrue(this.measured >= atLeast, "texts measured: " + this.measured);
	}

	@Test
	void everyRowOfEveryTabWithEveryValue() throws Exception {
		this.everyRow(LAYOUTS);
		this.assertAllFit(10_000);
	}

	@Test
	void besideTwoMapsOnlyAFewLongButtonsAreCut() throws Exception {
		this.everyRow(List.of(PAIR));
		assertEquals(TOO_LONG_BESIDE_A_PAIR, this.tooLong.stream().map(text -> text.substring(0, text.lastIndexOf(" is "))).collect(Collectors.toSet()));
		assertTrue(this.measured >= 5_000, "texts measured: " + this.measured);
	}

	private void everyRow(List<EditorLayout> layouts) throws Exception {
		var states = new ArrayList<>(EditorTabStandIn.STATES);
		states.add(preset -> {
			preset.world().continent.continentType = ContinentType.SINGLE;
			preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
			preset.fluvialErosion().fastMode = true;
		});
		for (String code : LANGUAGES) {
			GameLanguage.use(code);
			for (EditorLayout layout : layouts) {
				for (Consumer<Preset> state : states) {
					for (EditorTab tab : EditorTab.values()) this.rows(new EditorTabStandIn(tab, state, layout), code);
				}
				this.rows(new EditorTabStandIn(EditorTab.BIOMES, states.getFirst(), layout).open(SixBiomeMods.NATURES_SPIRIT), code);
				for (var row : new EditorTabStandIn(EditorTab.TERRAIN, states.getFirst(), layout).rows()) {
					if (row instanceof LandformRow landform) this.rows(new EditorTabStandIn(EditorTab.TERRAIN, states.getFirst(), layout).open(landform.name()), code);
				}
			}
		}
	}

	private void rows(EditorTabStandIn tab, String code) {
		int width = tab.layout().settingsRowWidth();
		String where = tab.layout().pair() == null ? code + " " + tab.layout().screenWidth() : code;
		for (var row : tab.rows()) {
			AbstractWidget widget = row.getWidget();
			if (row instanceof LandformRow) {
				this.check(widget.getMessage().getString(), LandformRow.nameRoom(width, width(LandformRow.shownWeight(tab.layout(), 9.95D))), where);
			} else if (row instanceof ModEntryRow) {
				for (String share : List.of("100%", text(RTFTranslationKeys.GUI_BIOME_MODS_SHARE_BELOW_ONE))) {
					int room = ModEntryRow.Layout.of(width, true, width(share)).nameRoom();
					this.check(widget.getMessage().getString(), room, where);
					this.check(LONG_MOD, room, where);
				}
			} else if (row instanceof ClimatePairRow climates) {
				int column = ClimatePairRow.columnStep(width - IndentedRow.INDENT);
				for (Checkbox box : climates.children()) this.check(box.getMessage().getString(), column - MARGIN - ClimatePairRow.NAME_X, where);
			} else if (widget instanceof Label) {
				this.check(widget.getMessage().getString(), width, where);
			} else {
				this.values(widget, width - (row instanceof IndentedRow indented ? indented.indent() : 0) - 2 * MARGIN, where);
			}
		}
	}

	private void values(AbstractWidget widget, int room, String where) {
		this.check(widget.getMessage().getString(), room, where);
		if (widget instanceof CycleButton<?> cycle) {
			String first = cycle.getMessage().getString();
			do {
				cycle.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
				this.check(cycle.getMessage().getString(), room, where);
			} while (!cycle.getMessage().getString().equals(first));
		} else if (widget instanceof Slider slider) {
			for (int percent = 0; percent <= 100; percent++) {
				slider.setValue(percent / 100.0D);
				this.check(slider.getMessage().getString(), room, where);
			}
		}
	}

	@Test
	void theTabsTheButtonsAndTheNamesOfTheShippedPresets() throws Exception {
		for (String code : LANGUAGES) {
			GameLanguage.use(code);
			for (EditorLayout layout : LAYOUTS) {
				String where = code + " " + layout.screenWidth();
				for (EditorTab tab : EditorTab.values()) this.check(tab.getTabTitle().getString(), layout.tabWidth() - 2 * MARGIN, where);

				int room = layout.settingsRowWidth() - 2 * MARGIN;
				for (String key : List.of(RTFTranslationKeys.GUI_BUTTON_CREATE, RTFTranslationKeys.GUI_BUTTON_COPY, RTFTranslationKeys.GUI_BUTTON_RENAME, RTFTranslationKeys.GUI_BUTTON_DELETE,
					RTFTranslationKeys.GUI_BUTTON_OPEN_PRESET_FOLDER, RTFTranslationKeys.GUI_BUTTON_OPEN_EXPORT_FOLDER, RTFTranslationKeys.GUI_BUTTON_EXPORT_AS_DATAPACK)) this.check(text(key), room, where);
				this.check(text(RTFTranslationKeys.GUI_INPUT_PROMPT), layout.settingsRowWidth() - 2 * FIELD_MARGIN, where);
				// The row of a preset is set in by five on either side.
				for (var preset : PresetListPage.PresetEntry.builtins(null)) this.check(PresetListPage.freeName(preset.getName().getString(), taken -> false), layout.settingsRowWidth() - 10, where);

				int compute = 0;
				List<String> labels = List.of(RTFTranslationKeys.GUI_BUTTON_START_FLUVIAL, RTFTranslationKeys.GUI_BUTTON_RECALCULATE_FLUVIAL, RTFTranslationKeys.GUI_BUTTON_CANCEL_FLUVIAL,
					RTFTranslationKeys.GUI_BUTTON_CANCELLING_FLUVIAL);
				for (String key : labels) compute = Math.max(compute, width(text(key)));
				var buttons = layout.buttonRow(compute);
				assertTrue(buttons[0].x() >= 0 && buttons[2].right() <= layout.screenWidth());
				for (String key : labels) this.check(text(key), buttons[0].width() - 2 * MARGIN, where);

				this.check(text(RTFTranslationKeys.GUI_SLIDER_ZOOM) + ": 100", layout.seedRow()[2].width() - 2 * MARGIN, where);
				if (!layout.compact()) this.check(Long.toString(Long.MIN_VALUE), layout.seedRow()[0].width() - 2 * FIELD_MARGIN, where);
			}
		}
		this.assertAllFit(100);
	}

	@Test
	void theButtonsAboveTheMapNameTheirViews() throws Exception {
		for (String code : LANGUAGES) {
			GameLanguage.use(code);
			String fit = text(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND);
			for (EditorLayout layout : LAYOUTS) {
				for (int label : new int[] { 0, width(fit) }) {
					var spans = layout.viewRow(label, false);
					String where = code + " " + layout.screenWidth();
					for (String key : List.of(RTFTranslationKeys.GUI_BUTTON_VIEW_2D, RTFTranslationKeys.GUI_BUTTON_VIEW_3D)) this.check(text(key), spans[1].width() - 2 * MARGIN, where);
					if (label != 0) this.check(fit, spans[2].width() - 2 * MARGIN, where);
					for (RenderMode view : RenderMode.values()) this.check(text(RTFTranslationKeys.enumValue(view)), spans[0].width() - 2 * MARGIN, where);
				}
			}
		}
		this.assertAllFit(100);
	}

	@Test
	void theControlsOfTwoMapsNameTheirViews() throws Exception {
		for (String code : LANGUAGES) {
			GameLanguage.use(code);
			String where = code + " pair";
			var row = PAIR.solidRow();
			for (RenderMode view : RenderMode.values()) {
				String name = text(RTFTranslationKeys.enumValue(view));
				this.check(name, PAIR.flatView().width() - 2 * MARGIN, where);
				this.check(name, row[0].width() - 2 * MARGIN, where);
			}
			for (PreviewKind kind : PreviewKind.values()) this.check(kind.label().getString(), row[2].width() - 2 * MARGIN, where);
			String fit = text(RTFTranslationKeys.GUI_BUTTON_FIT_ISLAND);
			this.check(fit, PAIR.pairFit(width(fit)).width() - 2 * MARGIN, where);
			this.check(text(RTFTranslationKeys.GUI_SLIDER_ZOOM) + ": 100", PAIR.zoomRow()[1].width() - 2 * MARGIN, where);
			this.check(Long.toString(Long.MIN_VALUE), PAIR.seedRow()[0].width() - 2 * FIELD_MARGIN, where);
			for (int quarters = 0; quarters < 4; quarters++) this.check(PreviewInfo.solidArea(131_072, quarters), PAIR.pair().columnWidth(), where);
			this.check(PreviewInfo.flatArea(131_072), PAIR.pair().columnWidth(), where);
			var properties = new WorldSettings.Properties(SpawnType.CONTINENT_CENTER, 256, 64, 63, 0);
			for (SpawnType type : SpawnType.values()) {
				properties.spawnType = type;
				assertEquals(PreviewInfo.spawn(properties), PreviewInfo.spawnBeside(properties, PAIR.pair().columnWidth(), GameFontWidth.INSTANCE), "whole without Fit Island");
				int left = PAIR.pair().columnWidth() - PAIR.pairFit(width(fit)).width() - EditorLayout.CONTROL_GAP;
				assertTrue(PreviewInfo.spawnBeside(properties, left, GameFontWidth.INSTANCE).endsWith(PreviewInfo.spawnPlace(properties)), "with its place beside Fit Island");
			}
		}
		this.assertAllFit(80);
		GameLanguage.use("zh_cn");
		assertEquals("平面 12800×12800, 立体 6400×6400 · 朝东", PreviewInfo.flatArea(12_800) + ", " + PreviewInfo.solidArea(6_400, 1));
	}

	@Test
	void theLineBelowTheMapHasTheWholeSpawn() throws Exception {
		var properties = new WorldSettings.Properties(SpawnType.WORLD_ORIGIN, 256, 64, 63, 0);
		properties.spawnX = -29_999_984;
		properties.spawnZ = -29_999_984;
		for (String code : LANGUAGES) {
			GameLanguage.use(code);
			for (EditorLayout layout : LAYOUTS) {
				int room = layout.sideWidth();
				for (SpawnType type : SpawnType.values()) {
					properties.spawnType = type;
					String spawn = PreviewInfo.spawn(properties);
					this.check(spawn, room, code);
					for (int span : new int[] { 0, 256, 16_640, 131_072 }) {
						String line = PreviewInfo.atRest(span, spawn, room, GameFontWidth.INSTANCE);
						this.check(line, room, code);
						assertTrue(line.endsWith(spawn), line);
					}
				}
			}
			properties.spawnType = SpawnType.CONTINENT_CENTER;
			String spawn = PreviewInfo.spawn(properties);
			assertEquals(PreviewInfo.area(16_640), PreviewInfo.area(16_640, LAYOUTS.getFirst().sideWidth() - width(spawn) - 6, GameFontWidth.INSTANCE), "both whole on a large screen");
		}
		this.assertAllFit(50);
		GameLanguage.use("zh_cn");
		properties.spawnType = SpawnType.CONTINENT_CENTER;
		assertEquals("16640×16640 · 出生点：最近大陆中心", PreviewInfo.atRest(16_640, PreviewInfo.spawn(properties), 180, GameFontWidth.INSTANCE));
		GameLanguage.use("en_us");
		assertEquals("Spawn: Nearest Continent Center", PreviewInfo.atRest(16_640, PreviewInfo.spawn(properties), 180, GameFontWidth.INSTANCE));
	}

	@Test
	void thePlaceUnderTheMouseKeepsItsCoordinatesAndNoNameIsCut() throws Exception {
		for (String code : LANGUAGES) {
			GameLanguage.use(code);
			for (EditorLayout layout : LAYOUTS) {
				int room = layout.sideWidth();
				for (RenderMode view : RenderMode.values()) {
					boolean mods = view == RenderMode.BIOME_MOD;
					boolean named = PreviewValueLine.key(view).equals(RTFTranslationKeys.GUI_LABEL_PREVIEW_BIOME);
					for (String biome : named ? LONG_BIOMES : List.of("-1024")) {
						for (int[] at : new int[][] { { -12_732, -4_512 }, { -29_999_984, -29_999_984 } }) {
							String terrain = text(RTFTranslationKeys.GUI_TERRAIN_MUSHROOM_ARCHIPELAGO) + " / " + text(RTFTranslationKeys.GUI_SLIDER_SHALLOW_OCEAN);
							var line = PreviewInfo.place(view, new PreviewCanvas.Place(at[0], at[1], terrain, biome, mods ? LONG_MOD : ""), room, GameFontWidth.INSTANCE);
							this.check(line.text(), room, code + " " + view);
							assertTrue(line.text().endsWith("(" + at[0] + ", " + at[1] + ")"), line.text());
							assertTrue(line.text().contains(biome) || line.beside().stream().anyMatch(name -> name.contains(biome)), line::toString);
							if (mods) assertTrue(line.text().contains(LONG_MOD) || line.beside().contains(LONG_MOD), line::toString);
						}
					}
				}
			}
		}
		this.assertAllFit(100);
		GameLanguage.use("en_us");
		var taiga = new PreviewCanvas.Place(-12_732, -4_512, "Mountains / Plateau", "Taiga", "");
		assertEquals(new PreviewInfo.PlaceLine("Mountains / Plateau · Taiga · (-12732, -4512)", List.of()), PreviewInfo.place(RenderMode.BIOME_TYPE, taiga, 270, GameFontWidth.INSTANCE));
		assertEquals(new PreviewInfo.PlaceLine("Taiga · (-12732, -4512)", List.of()), PreviewInfo.place(RenderMode.BIOME_TYPE, taiga, 180, GameFontWidth.INSTANCE), "the terrain goes first");
		var longName = new PreviewCanvas.Place(-12_732, -4_512, "Mountains", LONG_BIOMES.getFirst(), "");
		assertEquals(new PreviewInfo.PlaceLine("(-12732, -4512)", List.of("Mountains", LONG_BIOMES.getFirst())), PreviewInfo.place(RenderMode.BIOME_TYPE, longName, 180, GameFontWidth.INSTANCE));
	}
}
