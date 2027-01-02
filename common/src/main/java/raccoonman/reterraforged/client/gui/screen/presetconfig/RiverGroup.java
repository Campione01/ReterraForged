package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;

import net.minecraft.client.gui.components.AbstractWidget;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.SettingsHost.Change;
import raccoonman.reterraforged.client.gui.widget.Slider;
import raccoonman.reterraforged.client.gui.widget.ValueButton;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.RiverSettings;

/** RTF's own rivers, lakes and wetlands: those of the whole world, or of the land that no computation reaches. */
final class RiverGroup extends SettingsGroup {
	private final RiverSettings rivers;
	private final FoldButton fold;
	private final ValueButton<Integer> seedOffset;
	private final Slider riverCount;
	private final Course mainRivers;
	private final Course branchRivers;
	private final Slider lakeChance;
	private final Slider lakeMinStartDistance;
	private final Slider lakeMaxStartDistance;
	private final List<Slider> lakeShape;
	private final List<Slider> wetlands;

	RiverGroup(SettingsHost editor) {
		super(editor);
		RiverSettings rivers = this.rivers = editor.preset().rivers();
		this.fold = new FoldButton(editor, RTFTranslationKeys.GUI_SECTION_LEGACY_RIVERS);
		this.seedOffset = this.seed(rivers.seedOffset, RTFTranslationKeys.GUI_BUTTON_RIVER_SEED_OFFSET, value -> rivers.seedOffset = value);
		this.riverCount = this.whole(rivers.riverCount, 0, 30, RTFTranslationKeys.GUI_SLIDER_RIVER_COUNT, Change.MAP, value -> rivers.riverCount = value);
		this.mainRivers = new Course(RTFTranslationKeys.GUI_LABEL_MAIN_RIVERS, rivers.mainRivers);
		this.branchRivers = new Course(RTFTranslationKeys.GUI_LABEL_BRANCH_RIVERS, rivers.branchRivers);

		RiverSettings.Lake lake = rivers.lakes;
		this.lakeChance = this.real(lake.chance, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_LAKE_CHANCE, Change.MAP, value -> lake.chance = value);
		this.lakeMinStartDistance = this.real(lake.minStartDistance, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_LAKE_MIN_START_DISTANCE, Change.MAP,
			value -> lake.minStartDistance = value);
		this.lakeMaxStartDistance = this.real(lake.maxStartDistance, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_LAKE_MAX_START_DISTANCE, Change.MAP,
			value -> lake.maxStartDistance = value);
		this.lakeShape = List.of(
			this.whole(lake.depth, 1, 20, RTFTranslationKeys.GUI_SLIDER_LAKE_DEPTH, Change.MAP, value -> lake.depth = value).covering(lake.depth, 0),
			this.whole(lake.sizeMin, 1, 100, RTFTranslationKeys.GUI_SLIDER_LAKE_SIZE_MIN, Change.MAP, value -> lake.sizeMin = value),
			this.whole(lake.sizeMax, 1, 500, RTFTranslationKeys.GUI_SLIDER_LAKE_SIZE_MAX, Change.MAP, value -> lake.sizeMax = value),
			this.whole(lake.minBankHeight, 1, 10, RTFTranslationKeys.GUI_SLIDER_LAKE_MIN_BANK_HEIGHT, Change.MAP, value -> lake.minBankHeight = value).covering(lake.minBankHeight, 0),
			this.whole(lake.maxBankHeight, 1, 10, RTFTranslationKeys.GUI_SLIDER_LAKE_MAX_BANK_HEIGHT, Change.MAP, value -> lake.maxBankHeight = value).covering(lake.maxBankHeight, 0));

		RiverSettings.Wetland wetland = rivers.wetlands;
		this.wetlands = List.of(
			this.real(wetland.chance, 0.0F, 1.0F, RTFTranslationKeys.GUI_SLIDER_WETLAND_CHANCE, Change.MAP, value -> wetland.chance = value),
			this.whole(wetland.sizeMin, 50, 500, RTFTranslationKeys.GUI_SLIDER_WETLAND_SIZE_MIN, Change.MAP, value -> wetland.sizeMin = value).covering(wetland.sizeMin, 1),
			this.whole(wetland.sizeMax, 50, 500, RTFTranslationKeys.GUI_SLIDER_WETLAND_SIZE_MAX, Change.MAP, value -> wetland.sizeMax = value).covering(wetland.sizeMax, 1));
	}

	@Override
	void show(Rows rows) {
		// Beside computed rivers these are for what is left over, so they are folded.
		if (this.rivers.hydrologyMode != HydrologyMode.REALISTIC) rows.heading(RTFTranslationKeys.GUI_SECTION_LEGACY_RIVERS);
		else if (!rows.unfolded(this.fold)) return;
		rows.add(this.seedOffset, this.riverCount);
		this.mainRivers.show(rows);
		this.branchRivers.show(rows);
		rows.heading(RTFTranslationKeys.GUI_LABEL_LAKES)
			.add(this.lakeChance)
			.addNamed(this.lakeMinStartDistance, RTFTranslationKeys.GUI_LABEL_LAKES, RTFTranslationKeys.GUI_SLIDER_LAKE_MIN_START_DISTANCE)
			.addNamed(this.lakeMaxStartDistance, RTFTranslationKeys.GUI_LABEL_LAKES, RTFTranslationKeys.GUI_SLIDER_LAKE_MAX_START_DISTANCE)
			.add(this.lakeShape.toArray(AbstractWidget[]::new));
		rows.heading(RTFTranslationKeys.GUI_LABEL_WETLANDS).add(this.wetlands.toArray(AbstractWidget[]::new));
	}

	private final class Course {
		private final String name;
		private final String[] names = { RTFTranslationKeys.GUI_SLIDER_RIVER_BED_DEPTH, RTFTranslationKeys.GUI_SLIDER_RIVER_MIN_BANK_HEIGHT,
			RTFTranslationKeys.GUI_SLIDER_RIVER_MAX_BANK_HEIGHT, RTFTranslationKeys.GUI_SLIDER_RIVER_BED_WIDTH, RTFTranslationKeys.GUI_SLIDER_RIVER_BANK_WIDTH,
			RTFTranslationKeys.GUI_SLIDER_RIVER_FADE };
		private final Slider[] sliders;

		private Course(String name, RiverSettings.River river) {
			this.name = name;
			RiverGroup group = RiverGroup.this;
			this.sliders = new Slider[] {
				group.whole(river.bedDepth, 1, 10, this.names[0], Change.MAP, value -> river.bedDepth = value).covering(river.bedDepth, 0),
				group.whole(river.minBankHeight, 0, 10, this.names[1], Change.MAP, value -> river.minBankHeight = value),
				group.whole(river.maxBankHeight, 1, 10, this.names[2], Change.MAP, value -> river.maxBankHeight = value).covering(river.maxBankHeight, 0),
				group.whole(river.bedWidth, 1, 20, this.names[3], Change.MAP, value -> river.bedWidth = value),
				group.whole(river.bankWidth, 1, 50, this.names[4], Change.MAP, value -> river.bankWidth = value),
				group.real(river.fade, 0.0F, 1.0F, this.names[5], Change.MAP, value -> river.fade = value) };
		}

		private void show(Rows rows) {
			rows.heading(this.name);
			for (int i = 0; i < this.sliders.length; i++) rows.addNamed(this.sliders[i], this.name, this.names[i]);
		}
	}
}
