package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Checkbox;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.TestFonts;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings.ModSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;

/** The rows of the biome mods on the Biomes tab, used through their own buttons, sliders and checkboxes. */
class BiomeSettingsPageTest {
	private static final String SWITCH = RTFTranslationKeys.GUI_BUTTON_BIOME_DISTRIBUTION;
	private static final String SIZE = RTFTranslationKeys.GUI_SLIDER_BIOME_OVERALL_SIZE;
	private static final String HEADING = RTFTranslationKeys.GUI_LABEL_BIOME_MODS;
	private static final String SEARCH = "search";
	private static final String FREQUENCY = RTFTranslationKeys.GUI_SLIDER_BIOME_MOD_FREQUENCY;
	private static final List<String> OPEN = List.of(FREQUENCY, climates(BiomeClimate.SNOW, BiomeClimate.COLD), climates(BiomeClimate.TEMPERATE, BiomeClimate.WARM),
		climates(BiomeClimate.HOT_AND_DRY));
	private static final List<String> MODS = List.of(SixBiomeMods.NATURES_SPIRIT, SixBiomeMods.BIOMES_WEVE_GONE, SixBiomeMods.REGIONS_UNEXPLORED,
		SixBiomeMods.MINECRAFT, SixBiomeMods.YOUKAIS_HOMECOMING, SixBiomeMods.SAMURAI_DYNASTY);

	private final WidgetList<AbstractWidget> rows = new WidgetList<>(null, 194, 205, 30, 25);
	private final Preset preset = TestContexts.preset();
	private final BiomeSettings settings = this.preset.biomes();
	private int regenerated;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theRowsFollowTheSwitchTheModsAndTheOpenOne() {
		this.open(SixBiomeMods.all());
		assertEquals(rows(List.of(SWITCH, SIZE, HEADING), MODS), this.names());
		assertEquals(List.of("30%", "26%", "22%", "20%", "2%", RTFTranslationKeys.GUI_BIOME_MODS_SHARE_BELOW_ONE), this.shares());

		this.press(SixBiomeMods.BIOMES_WEVE_GONE);
		assertEquals(rows(List.of(SWITCH, SIZE, HEADING), MODS.subList(0, 2), OPEN, MODS.subList(2, 6)), this.names());
		this.press(SixBiomeMods.MINECRAFT);
		assertEquals(rows(List.of(SWITCH, SIZE, HEADING), MODS.subList(0, 4), OPEN, MODS.subList(4, 6)), this.names());
		this.press(SixBiomeMods.MINECRAFT);
		assertEquals(rows(List.of(SWITCH, SIZE, HEADING), MODS), this.names());

		this.turnOnOrOff();
		assertEquals(List.of(SWITCH), this.names());
		this.turnOnOrOff();
		assertEquals(rows(List.of(SWITCH, SIZE, HEADING), MODS), this.names());
	}

	@Test
	void withoutModsOnlyTheSwitchAndTheSizeAreThere() {
		this.open(SixBiomeMods.minecraftAlone());
		assertEquals(List.of(SWITCH, SIZE), this.names());
		this.rows.replaceEntries(List.of());
		this.open(null);
		assertEquals(List.of(SWITCH, SIZE), this.names());
	}

	@Test
	void moreThanEightModsCanBeSearched() {
		this.open(SixBiomeMods.with(8));
		assertFalse(this.names().contains(SEARCH));
		this.rows.replaceEntries(List.of());
		this.open(SixBiomeMods.with(20));
		assertEquals(rows(List.of(SWITCH, SIZE, HEADING, SEARCH), MODS), this.names().subList(0, 10));
		assertEquals(24, this.names().size());

		EditBox box = (EditBox) this.widgets().filter(EditBox.class::isInstance).findFirst().orElseThrow();
		box.setValue("RE");
		assertEquals(List.of(SWITCH, SIZE, HEADING, SEARCH, SixBiomeMods.NATURES_SPIRIT, SixBiomeMods.REGIONS_UNEXPLORED), this.names());
		box.setValue("");
		assertEquals(24, this.names().size());
	}

	@Test
	void aDraggedFrequencyChangesTheSharesButNotTheOrder() {
		this.open(SixBiomeMods.all());
		this.press(SixBiomeMods.BIOMES_WEVE_GONE);
		List<String> opened = this.names();
		for (int percent = ModSettings.SHARE_PERCENT.min(); percent <= ModSettings.SHARE_PERCENT.max(); percent++) {
			this.drag(FREQUENCY, percent);
			assertEquals(percent, this.mod("biomeswevegone").sharePercent);
			assertEquals(opened, this.names());
		}
		assertEquals(List.of("20%", "51%", "14%", "13%", "1%", RTFTranslationKeys.GUI_BIOME_MODS_SHARE_BELOW_ONE), this.shares());
	}

	@Test
	void aModThatIsTurnedOffClosesAndTheOthersShareItsLand() {
		this.open(SixBiomeMods.all());
		this.press(SixBiomeMods.NATURES_SPIRIT);
		this.tick(SixBiomeMods.NATURES_SPIRIT);
		assertFalse(this.mod("natures_spirit").enabled);
		assertEquals(rows(List.of(SWITCH, SIZE, HEADING), MODS), this.names());
		assertFalse(this.modRow(SixBiomeMods.NATURES_SPIRIT).getWidget().active);
		assertEquals(List.of("\u2014", "37%", "31%", "29%", "2%", RTFTranslationKeys.GUI_BIOME_MODS_SHARE_BELOW_ONE), this.shares());
	}

	@Test
	void theLastModStaysOn() {
		this.open(SixBiomeMods.all());
		MODS.subList(1, 6).forEach(this::tick);
		Checkbox last = this.modRow(SixBiomeMods.NATURES_SPIRIT).box();
		assertFalse(last.active);
		assertTrue(last.selected());
		assertNotNull(last.getTooltip());
		this.tick(SixBiomeMods.MINECRAFT);
		assertTrue(last.active);
		assertNull(last.getTooltip());
	}

	@Test
	void theLastClimateStaysAndOneWithoutBiomesCannotBeChosen() {
		this.open(SixBiomeMods.all());
		this.press(SixBiomeMods.YOUKAIS_HOMECOMING);
		for (BiomeClimate climate : BiomeClimate.values()) {
			boolean has = climate == BiomeClimate.COLD || climate == BiomeClimate.TEMPERATE;
			assertEquals(has, this.climate(climate).active, climate.name());
			assertEquals(has, this.climate(climate).selected(), climate.name());
			assertNull(this.climate(climate).getTooltip(), climate.name());
		}
		this.climate(BiomeClimate.COLD).onPress();
		assertEquals(EnumSet.complementOf(EnumSet.of(BiomeClimate.COLD)), this.mod("youkaishomecoming").climates);
		assertFalse(this.climate(BiomeClimate.TEMPERATE).active);
		assertTrue(this.climate(BiomeClimate.TEMPERATE).selected());
		assertNotNull(this.climate(BiomeClimate.TEMPERATE).getTooltip());
		assertTrue(this.climate(BiomeClimate.COLD).active);
		this.climate(BiomeClimate.COLD).onPress();
		assertTrue(this.climate(BiomeClimate.TEMPERATE).active);
	}

	@Test
	void onlyWhatDiffersIsWrittenAndTheSwitchKeepsIt() throws IOException {
		this.settings.mods.put("not_installed", new ModSettings(false, 40, EnumSet.of(BiomeClimate.WARM)));
		String saved = this.saved();
		this.open(SixBiomeMods.all());
		this.press(SixBiomeMods.NATURES_SPIRIT);
		assertEquals(saved, this.saved(), "opening the page and a mod");
		assertEquals(0, this.regenerated);

		this.drag(SIZE, 150);
		this.drag(FREQUENCY, 40);
		this.climate(BiomeClimate.SNOW).onPress();
		this.tick(SixBiomeMods.MINECRAFT);
		assertEquals(4, this.regenerated);
		String changed = this.saved();
		assertFalse(changed.contains("regions_unexplored"));
		this.turnOnOrOff();
		this.turnOnOrOff();
		assertEquals(changed, this.saved(), "off and on again");

		this.drag(SIZE, 100);
		this.drag(FREQUENCY, 100);
		this.climate(BiomeClimate.SNOW).onPress();
		this.tick(SixBiomeMods.MINECRAFT);
		assertEquals(saved, this.saved(), "all of it taken back");
	}

	/** The numbers of the design for a screen of 480 x 270: rows of 256 pixels, and of 248 with the indent. */
	@Test
	void theEnglishTextsFitTheSmallestScreen() throws Exception {
		var english = TranslationCoverageTest.lang("en_us");
		int row = EditorLayout.of(480, 270).settingsRowWidth();
		int margins = 4;
		assertEquals(256, row);
		assertEquals(237, ModEntryRow.Layout.boxX(row));

		ModEntryRow.Layout widest = ModEntryRow.Layout.of(row, true, width("30%"));
		assertEquals(18, widest.nameX());
		assertEquals(213, widest.shareX());
		for (String mod : MODS) {
			assertEquals(mod, PreviewLegendLayout.shorten(mod, widest.nameRoom(), GameFontWidth.INSTANCE));
		}
		ModEntryRow.Layout chinese = ModEntryRow.Layout.of(row, true, width("\u4e0d\u5230 1%"));
		assertEquals(197, chinese.shareX());
		assertTrue(width(SixBiomeMods.SAMURAI_DYNASTY) <= chinese.nameRoom());

		int column = ClimatePairRow.columnStep(row - IndentedRow.INDENT);
		assertEquals(126, column);
		for (BiomeClimate climate : BiomeClimate.values()) {
			String name = english.get(RTFTranslationKeys.enumValue(climate)).getAsString();
			assertTrue(ClimatePairRow.NAME_X + width(name) <= column - margins, name);
		}
		assertTrue(width(english.get(SWITCH).getAsString() + ": OFF") <= row - margins);
		assertTrue(width(english.get(SIZE).getAsString() + ": 200%") <= row - margins);
		assertTrue(width(english.get(FREQUENCY).getAsString() + ": 300%") <= row - IndentedRow.INDENT - margins);
	}

	private void open(@Nullable BiomeOverview overview) {
		var shown = new SettingsGroup.Rows();
		var group = new BiomeGroup[1];
		group[0] = new BiomeGroup(new SettingsHost() {
			@Override
			public Preset preset() {
				return BiomeSettingsPageTest.this.preset;
			}

			@Override
			public void changed(Change what) {
				assertEquals(Change.MAP, what);
				BiomeSettingsPageTest.this.regenerated++;
			}

			@Override
			public Folds folds() {
				return new Folds();
			}

			@Override
			public EditorLayout layout() {
				return EditorLayout.of(480, 270);
			}

			@Override
			public void showRows() {
				BiomeSettingsPageTest.this.rows.replaceEntries(shown.of(List.of(group[0])));
			}
		});
		group[0].editor.showRows();
		group[0].readMods(overview, TestFonts.fixedWidth());
	}

	private String saved() throws IOException {
		return PresetFiles.text(PresetEntry.encode(this.preset));
	}

	private ModSettings mod(String id) {
		return this.settings.mods.get(id);
	}

	private void turnOnOrOff() {
		((CycleButton<?>) this.rows.children().getFirst().getWidget()).mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
	}

	private void press(String mod) {
		((AbstractButton) this.modRow(mod).getWidget()).onPress();
	}

	private void tick(String mod) {
		this.modRow(mod).box().onPress();
	}

	private void drag(String name, int percent) {
		Slider slider = (Slider) this.widgets().filter(Slider.class::isInstance).filter(row -> name(row).equals(name)).findFirst().orElseThrow();
		slider.setValue(slider.getSliderValue(percent));
		slider.applyValue();
		assertTrue(slider.getMessage().getString().contains(percent + "%"), slider.getMessage().getString());
	}

	private Checkbox climate(BiomeClimate climate) {
		return this.rows.children().stream().filter(ClimatePairRow.class::isInstance).flatMap(row -> ((ClimatePairRow) row).children().stream())
			.filter(box -> key(box.getMessage()).equals(RTFTranslationKeys.enumValue(climate))).findFirst().orElseThrow();
	}

	private ModEntryRow modRow(String mod) {
		return this.modRows().filter(row -> name(row.getWidget()).equals(mod)).findFirst().orElseThrow();
	}

	private Stream<ModEntryRow> modRows() {
		return this.rows.children().stream().filter(ModEntryRow.class::isInstance).map(ModEntryRow.class::cast);
	}

	private List<String> shares() {
		return this.modRows().map(row -> row.share().getContents() instanceof TranslatableContents text ? text.getKey() : row.share().getString()).toList();
	}

	private Stream<AbstractWidget> widgets() {
		return this.rows.children().stream().map(WidgetList.Entry::getWidget);
	}

	// Without the settings of the biomes that follow the mods, which are always there.
	private List<String> names() {
		List<String> names = this.rows.children().stream().map(row -> row instanceof ClimatePairRow pair
			? String.join("|", pair.children().stream().map(box -> key(box.getMessage())).toList()) : name(row.getWidget())).toList();
		List<String> after = this.preset.managesBiomes()
			? List.of(RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE, RTFTranslationKeys.GUI_SLIDER_VOLCANO_BIOME_USAGE, RTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES,
				RTFTranslationKeys.GUI_AUDIT_OPEN)
			: List.of(RTFTranslationKeys.GUI_BUTTON_CUSTOM_BIOME_FEATURES, RTFTranslationKeys.GUI_AUDIT_OPEN);
		int mods = names.size() - after.size();
		assertEquals(after, names.subList(mods, names.size()));
		return names.subList(0, mods);
	}

	private static String name(AbstractWidget row) {
		if (row instanceof EditBox) return SEARCH;
		if (!(row.getMessage().getContents() instanceof TranslatableContents text)) return row.getMessage().getString();
		// A setting reads "name: value", a heading only its name.
		return text.getArgs().length == 0 ? text.getKey() : key((Component) text.getArgs()[0]);
	}

	private static String key(Component text) {
		return ((TranslatableContents) text.getContents()).getKey();
	}

	private static String climates(BiomeClimate... climates) {
		return String.join("|", Arrays.stream(climates).map(RTFTranslationKeys::enumValue).toList());
	}

	private static int width(String text) {
		return GameFontWidth.INSTANCE.applyAsInt(text);
	}

	@SafeVarargs
	private static List<String> rows(List<String>... parts) {
		List<String> rows = new ArrayList<>();
		for (List<String> part : parts) rows.addAll(part);
		return rows;
	}
}
