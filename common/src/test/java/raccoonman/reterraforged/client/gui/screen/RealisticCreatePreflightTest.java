package raccoonman.reterraforged.client.gui.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.mojang.serialization.Lifecycle;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.tabs.Tab;
import net.minecraft.client.gui.components.tabs.TabManager;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;

class RealisticCreatePreflightTest {
	private static final long PREPARED = 20261126L;

	@Test
	void aMatchingDatapackLetsCreateGoOnAfterOneCheck() {
		List<Long> checked = new ArrayList<>();
		var outcome = RealisticCreatePreflight.decide(false, PREPARED, checked::add);
		assertEquals(new RealisticCreatePreflight.Proceed(), outcome);
		assertEquals(List.of(PREPARED), checked);
	}

	@Test
	void aBlankSeedTakesTheDatapacksSeedWithoutARefusal() {
		List<Long> checked = new ArrayList<>();
		var outcome = RealisticCreatePreflight.decide(true, 12345L, (seed) -> {
			checked.add(seed);
			requireSeed(seed);
		});
		assertEquals(new RealisticCreatePreflight.AdoptSeed(PREPARED), outcome);
		assertEquals(List.of(12345L, PREPARED), checked, "the datapack's seed is checked before it is taken");
	}

	@Test
	void aTypedSeedIsRefusedWithTheDatapacksSeedOffered() {
		TestContexts.bootstrapMinecraft();
		var outcome = RealisticCreatePreflight.decide(false, 12345L, RealisticCreatePreflightTest::requireSeed);
		var refusal = assertInstanceOf(RealisticCreatePreflight.Refuse.class, outcome).refusal();
		assertEquals(OptionalLong.of(PREPARED), refusal.suggestedSeed());
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED, ((TranslatableContents) refusal.problem().getContents()).getKey());
		assertEquals(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_TITLE), refusal.title());
		assertEquals(false, refusal.deleteNewWorld(), "nothing was written that could be deleted");
	}

	// Taking the datapack's seed does not hide another mismatch: the refusal is the one the adopted seed meets.
	@Test
	void aBlankSeedStillRefusesADatapackForAnotherPreset() {
		TestContexts.bootstrapMinecraft();
		var outcome = RealisticCreatePreflight.decide(true, 12345L, (seed) -> {
			requireSeed(seed);
			throw FluvialOverlayUnavailableException.boundElsewhere("preset", BindingMismatch.Field.PRESET);
		});
		var refusal = assertInstanceOf(RealisticCreatePreflight.Refuse.class, outcome).refusal();
		assertEquals(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_PRESET, ((TranslatableContents) refusal.problem().getContents()).getKey());
		assertEquals(OptionalLong.empty(), refusal.suggestedSeed());
	}

	@Test
	void useSeedWritesTheSeedFieldAndTheModelThenReturnsToCreateWorld(@TempDir Path directory) {
		TestContexts.bootstrapMinecraft();
		var overworld = new LevelStem(null, null);
		var dimensions = new WorldDimensions(Map.of(LevelStem.OVERWORLD, overworld));
		var presets = new MappedRegistry<WorldPreset>(Registries.WORLD_PRESET, Lifecycle.stable());
		presets.register(WorldPresets.NORMAL, new WorldPreset(dimensions.dimensions()), RegistrationInfo.BUILT_IN);
		var stems = new MappedRegistry<LevelStem>(Registries.LEVEL_STEM, Lifecycle.stable());
		stems.register(LevelStem.OVERWORLD, overworld, RegistrationInfo.BUILT_IN);
		var registries = RegistryLayer.createRegistryAccess()
			.replaceFrom(RegistryLayer.WORLDGEN, new RegistryAccess.ImmutableRegistryAccess(List.of(presets, stems)).freeze());
		var settings = new WorldCreationContext(new WorldOptions(12345L, true, false), stems, dimensions, registries, null, WorldDataConfiguration.DEFAULT);
		var state = new WorldCreationUiState(directory, settings, Optional.of(WorldPresets.NORMAL), OptionalLong.empty());
		state.setSeed("12345");
		var seedBox = new EditBox(null, 308, 20, Component.translatable("selectWorld.enterSeed"));
		seedBox.setValue(state.getSeed());
		seedBox.setResponder((value) -> state.setSeed(value));
		var tabs = TabNavigationBar.builder(new TabManager((widget) -> {}, (widget) -> {}), 640).addTabs(tab(seedBox)).build();
		tabs.selectTab(0, false);
		int[] reopened = {0};

		RealisticCreatePreflight.useSeed(state, List.of(tabs), PREPARED, () -> reopened[0]++);

		assertEquals("20261126", seedBox.getValue());
		assertEquals("20261126", state.getSeed());
		assertEquals(PREPARED, state.getSettings().options().seed());
		assertEquals(1, reopened[0], "back to Create World");

		var checked = state.getSettings();
		assertTrue(RealisticCreatePreflight.stillCurrent(checked, state));
		seedBox.setValue(Long.toString(PREPARED ^ (1L << 52)));
		assertFalse(RealisticCreatePreflight.stillCurrent(checked, state), "a pass that comes late does not press Create for another seed");
	}

	private static void requireSeed(long seed) throws FluvialOverlayUnavailableException {
		if (seed != PREPARED) {
			throw FluvialOverlayUnavailableException.boundElsewhere("seed", new BindingMismatch.Seed(PREPARED, seed));
		}
	}

	private static Tab tab(EditBox field) {
		return new Tab() {
			@Override
			public Component getTabTitle() {
				return field.getMessage();
			}

			@Override
			public void visitChildren(Consumer<AbstractWidget> visitor) {
				visitor.accept(field);
			}

			@Override
			public void doLayout(ScreenRectangle bounds) {
			}
		};
	}
}
