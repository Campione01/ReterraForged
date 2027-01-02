package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;
import com.terraformersmc.biolith.impl.biome.BiomeCoordinator;

import dev.worldgen.lithostitched.api.event.AddBiomeInjectorsEvent;
import dev.worldgen.lithostitched.api.registry.LithostitchedRegistries;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.AddPoints;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.Climate.Parameter;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldOptions;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.TestFonts;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetListPage.PresetEntry;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.widget.WidgetList;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeClimate;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.BiomeSettings.ModSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.util.PosUtil;
import terrablender.DimensionTypeTags;
import terrablender.api.Region;
import terrablender.api.RegionType;
import terrablender.api.Regions;
import terrablender.config.TerraBlenderConfig;
import terrablender.core.TerraBlender;

/**
 * A program of {@link BiomeSettingsOfModsTest}: the tab with the biome mods as a player opens it, from the registries of the Create World
 * screen to the rows and the map, with the game's own biomes and invented ones that come through the three real libraries, and one of a
 * volcano that RTF knows by its name. The game's window and the widgets of the previews are not here.
 */
public final class BiomeSettingsOfModsProbe {
	private static final int SEED = 42;
	/** Of the frame: far enough out to show every climate. */
	private static final int BATCHES = 2, BLOCKS_A_SAMPLE = 200;
	/** Of the land that is counted in each world: places along one side, and blocks between them. */
	private static final int PLACES = 80, BLOCKS_APART = 3407;
	/** The mods in the order of the page, by what they get where the player has changed nothing. */
	private static final List<String> MODS = List.of("minecraft", "The Region Mod", "points_mod", "placed_mod", "peaks_mod", "biomeswevegone");
	private static final String SWITCH = RTFTranslationKeys.GUI_BUTTON_BIOME_DISTRIBUTION;
	private static final String SIZE = RTFTranslationKeys.GUI_SLIDER_BIOME_OVERALL_SIZE;
	private static final String HEADING = RTFTranslationKeys.GUI_LABEL_BIOME_MODS;
	private static final Parameter ANY = Parameter.span(-1, 1), INLAND = Parameter.span(-0.11F, 1), SURFACE = Parameter.point(0);
	private static final Parameter SNOW = Parameter.span(-1, -0.45F), COLD = Parameter.span(-0.45F, -0.15F), TEMPERATE = Parameter.span(-0.15F, 0.2F),
		WARM = Parameter.span(0.2F, 0.55F), HOT = Parameter.span(0.55F, 1);
	private static final Parameter DRY = Parameter.span(-1, -0.1F), WET = Parameter.span(-0.1F, 1), MOUNTAINS = Parameter.span(-1, -0.375F);

	/** The biomes of the mods with the number each has for its temperature. */
	private static final Map<String, Float> BIOMES = Map.of(
		"region_mod:maple_forest", 0.7F, "region_mod:frozen_steppe", -0.5F, "region_mod:pine_barrens", 0.25F,
		"points_mod:red_desert", 2.0F, "points_mod:dry_grove", 1.1F,
		"peaks_mod:crag", 0.6F,
		"placed_mod:heath", 0.8F,
		"biomeswevegone:crag_gardens", 0.95F);

	private final Queue<Runnable> background = new ArrayDeque<>(), client = new ArrayDeque<>();

	private BiomeSettingsOfModsProbe() {
	}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		TerraBlender.CONFIG = new TerraBlenderConfig(Path.of("config/terrablender.toml"));
		var program = new BiomeSettingsOfModsProbe();
		RegistryAccess.Frozen game = registries(List.of());
		program.theGameAloneLeavesTheSwitchAndTheSize(game);

		RegistryAccess.Frozen modded = registries(List.of(modPack(Path.of("mods"), BIOMES)));
		placeTheBiomesOfTheMods(modded.registryOrThrow(Registries.BIOME));
		program.theModsArriveInTheOpenTab(modded);
		program.anEditorThatWasClosedGetsNothing(modded);
		program.aModThatIsOffHasNoShareAndNoPlaceOnTheMap(modded);
		program.theSharesAreThoseOfTheLand(modded);
		// Last, because from now on nobody can read the biomes that come through Lithostitched.
		AddBiomeInjectorsEvent.EVENT.register((access, consumer) -> {
			throw new IllegalStateException("not the library that RTF knows");
		});
		program.aLibraryThatCannotBeReadLeavesTheSwitchAndTheSize(modded);
	}

	private void theGameAloneLeavesTheSwitchAndTheSize(RegistryAccess.Frozen registries) throws Exception {
		TestTab page = new TestScreen(registries).openBiomes();
		this.read();
		this.arrive();
		assertEquals(List.of(SWITCH, SIZE), page.names());
		assertNull(page.biomeMods());
	}

	private void theModsArriveInTheOpenTab(RegistryAccess.Frozen registries) throws Exception {
		TestScreen screen = new TestScreen(registries);
		TestTab page = screen.openBiomes();
		assertEquals(List.of(SWITCH, SIZE), page.names());
		assertNull(page.biomeMods());
		page.layOut();
		assertEquals(1, this.background.size(), "a window of another size while the mods are read");
		this.read();
		assertEquals(List.of(SWITCH, SIZE), page.names(), "nothing changes outside the client thread");
		this.arrive();
		assertEquals(withMods(), page.names());
		assertNotNull(page.biomeMods());

		assertEquals(withMods(), screen.openBiomes().names(), "another preset in the same screen has them at once");
		assertTrue(this.background.isEmpty() && this.client.isEmpty());
	}

	private void anEditorThatWasClosedGetsNothing(RegistryAccess.Frozen registries) throws Exception {
		TestScreen screen = new TestScreen(registries);
		TestTab left = screen.openBiomes();
		left.close();
		this.read();
		this.arrive();
		assertEquals(List.of(SWITCH, SIZE), left.names());
		assertNull(left.biomeMods());
		assertEquals(withMods(), screen.openBiomes().names(), "opened again");
	}

	private void aLibraryThatCannotBeReadLeavesTheSwitchAndTheSize(RegistryAccess.Frozen registries) throws Exception {
		TestTab page = new TestScreen(registries).openBiomes();
		this.read();
		this.arrive();
		assertEquals(List.of(SWITCH, SIZE), page.names());
		assertNull(page.biomeMods());
	}

	private void aModThatIsOffHasNoShareAndNoPlaceOnTheMap(RegistryAccess.Frozen registries) throws Exception {
		TestTab page = new TestScreen(registries).openBiomes();
		this.read();
		this.arrive();
		assertTrue(modsOnTheMap(page).contains("points_mod"));

		page.row("points_mod").box().onPress();
		BiomeSettings settings = page.preset().biomes();
		assertFalse(settings.mods.get("points_mod").enabled);
		Map<String, Double> shares = page.biomeMods().overview().shares(settings, page.preset().rulesVersion());
		assertEquals(0.0, shares.get("points_mod"));
		assertEquals(MODS.size(), shares.size());
		assertEquals(1.0, shares.values().stream().mapToDouble(Double::doubleValue).sum(), 1.0E-9);
		Set<String> without = modsOnTheMap(page);
		assertFalse(without.contains("points_mod"));
		assertTrue(without.contains("minecraft") && without.contains("The Region Mod"), without.toString());
	}

	/** The mods of the places of one real frame of the map, by the way the preview goes. */
	private static Set<String> modsOnTheMap(TestTab page) {
		Preset preset = page.preset();
		var context = PreviewTerrain.makeContext(preset, TestContexts.noise(preset), SEED, BATCHES, Runnable::run, null);
		var center = context.lookup.getHeightmap().continent().getNearestCenter(0, 0);
		BiomeModMap.Source source = page.biomeMods();
		var placement = source.overview().placement(preset, context.lookup.getHeightmap());
		var tile = context.generator.generateZoomed(PosUtil.unpackLeft(center), PosUtil.unpackRight(center), BLOCKS_A_SAMPLE, false).join();
		int size = tile.getBlockSize().size();
		BiomeMap map = BiomeModMap.of(tile, size, context.levels, placement, source);
		Set<String> mods = new TreeSet<>();
		for (int i = 0; i < size * size; i++) mods.add(source.modName(map, i % size, i / size));
		context.close();
		return mods;
	}

	/** What the rows promise against the biomes of places all over four worlds, as it comes and with other settings. */
	private void theSharesAreThoseOfTheLand(RegistryAccess.Frozen registries) {
		BiomeOverview overview = BiomeOverview.read(registries);
		Set<ResourceKey<Biome>> land = overview.mods().stream().flatMap(mod -> mod.biomes().stream()).collect(Collectors.toSet());
		assertTrue(land.contains(key("biomeswevegone:crag_gardens")));
		var estimate = overview.biomes(managed()).snapshot().land();
		assertTrue(estimate.volcanic().isEmpty());
		assertTrue(estimate.biomes().stream().anyMatch(biome -> biome.biome().equals(key("points_mod:red_desert"))));
		Map<ResourceKey<Biome>, String> owners = new HashMap<>();
		overview.mods().forEach(mod -> mod.biomes().forEach(biome -> owners.put(biome, mod.id())));
		Preset changed = managed();
		changed.biomes().mods.put("region_mod", new ModSettings(true, 300, EnumSet.of(BiomeClimate.TEMPERATE, BiomeClimate.COLD)));
		changed.biomes().mods.put("minecraft", new ModSettings(true, 50, EnumSet.allOf(BiomeClimate.class)));
		List<Preset> presets = List.of(managed(), changed);
		List<Map<String, Integer>> found = List.of(new HashMap<>(), new HashMap<>());
		for (int seed = 0; seed < 4; seed++) {
			var context = PreviewTerrain.makeContext(presets.getFirst(), TestContexts.noise(presets.getFirst()), seed, BATCHES, Runnable::run, null);
			var heightmap = context.lookup.getHeightmap();
			List<BiomeOverview.Placement> placements = presets.stream().map(preset -> overview.placement(preset, heightmap)).toList();
			var cell = new Cell();
			for (int i = 0; i < PLACES * PLACES; i++) {
				heightmap.apply(cell.reset(), (i % PLACES - PLACES / 2) * BLOCKS_APART, (i / PLACES - PLACES / 2) * BLOCKS_APART, true);
				for (int which = 0; which < presets.size(); which++) {
					ResourceKey<Biome> biome = placements.get(which).biome(cell);
					if (land.contains(biome)) found.get(which).merge(owners.get(biome), 1, Integer::sum);
				}
			}
			context.close();
		}
		for (int which = 0; which < presets.size(); which++) {
			Map<String, Integer> counted = found.get(which);
			double all = counted.values().stream().mapToInt(Integer::intValue).sum();
			assertTrue(all > 5_000, counted.toString());
			Map<String, Double> shares = overview.shares(presets.get(which).biomes(), presets.get(which).rulesVersion());
			shares.forEach((mod, share) -> assertEquals(share, counted.getOrDefault(mod, 0) / all, 0.025, () -> mod + " in " + counted + ", expected " + shares));
		}
	}

	private static List<String> withMods() {
		List<String> rows = new ArrayList<>(List.of(SWITCH, SIZE, HEADING));
		rows.addAll(MODS);
		return rows;
	}

	private static Preset managed() {
		return TestContexts.withRules(TestContexts.preset(), WorldRules.BIOME_MANAGEMENT);
	}

	/** The reading, on a thread of its own as in the game. */
	private void read() throws InterruptedException {
		Thread worker = new Thread(() -> run(this.background), "background");
		worker.start();
		worker.join();
	}

	private void arrive() {
		run(this.client);
	}

	private static void run(Queue<Runnable> tasks) {
		for (Runnable task = tasks.poll(); task != null; task = tasks.poll()) task.run();
	}

	private static void placeTheBiomesOfTheMods(Registry<Biome> biomes) {
		Regions.register(new TestRegion("region_mod:overworld", List.of(
			Pair.of(land(TEMPERATE, WET, ANY), key("region_mod:maple_forest")),
			Pair.of(land(SNOW, DRY, ANY), key("region_mod:frozen_steppe")),
			Pair.of(land(COLD, WET, ANY), key("region_mod:pine_barrens")))));
		AddBiomeInjectorsEvent.EVENT.register((registries, consumer) -> {
			consumer.accept(ResourceLocation.parse("points_mod:land"), new AddPoints(LevelStem.OVERWORLD, new Climate.ParameterList<>(List.of(
				Pair.of(land(HOT, ANY, ANY), biomes.getHolderOrThrow(key("points_mod:red_desert"))),
				Pair.of(land(WARM, WET, ANY), biomes.getHolderOrThrow(key("points_mod:dry_grove")))))));
			consumer.accept(ResourceLocation.parse("peaks_mod:peaks"), new AddPoints(LevelStem.OVERWORLD, new Climate.ParameterList<>(List.of(
				Pair.of(land(TEMPERATE, ANY, MOUNTAINS), biomes.getHolderOrThrow(key("peaks_mod:crag")))))));
		});
		BiomeCoordinator.OVERWORLD.addReplacement(Biomes.PLAINS, key("placed_mod:heath"), 0.5);
	}

	private static Climate.ParameterPoint land(Parameter temperature, Parameter humidity, Parameter erosion) {
		return Climate.parameters(temperature, humidity, INLAND, erosion, SURFACE, ANY, 0);
	}

	private static ResourceKey<Biome> key(String name) {
		return ResourceKey.create(Registries.BIOME, ResourceLocation.parse(name));
	}

	/** The mods' biomes as files, in the way a mod has them. */
	static PackResources modPack(Path folder, Map<String, Float> biomes) throws IOException {
		for (Map.Entry<String, Float> biome : biomes.entrySet()) {
			ResourceLocation name = ResourceLocation.parse(biome.getKey());
			Path file = folder.resolve("data").resolve(name.getNamespace()).resolve("worldgen/biome").resolve(name.getPath() + ".json");
			Files.createDirectories(file.getParent());
			Files.writeString(file, """
				{"has_precipitation": true, "temperature": %s, "downfall": 0.5, "carvers": {}, "features": [], "spawners": {}, "spawn_costs": {},
				 "effects": {"fog_color": 0, "sky_color": 0, "water_color": 0, "water_fog_color": 0}}""".formatted(biome.getValue()));
		}
		return new PathPackResources(new PackLocationInfo("mods", Component.literal("mods"), PackSource.BUILT_IN, Optional.empty()), folder);
	}

	/** The layers up to world generation as the game loads them for the Create World screen, with the tags of the biomes. */
	static RegistryAccess.Frozen registries(List<PackResources> mods) throws Exception {
		var packs = ServerPacksSource.createVanillaTrustedRepository();
		packs.reload();
		packs.setSelected(List.of("vanilla"));
		List<PackResources> all = new ArrayList<>(packs.openAllSelected());
		all.addAll(mods);
		try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, all)) {
			RegistryAccess.Frozen loaded = RegistryDataLoader.load(resources, RegistryLayer.createRegistryAccess().getAccessForLoading(RegistryLayer.WORLDGEN),
				RegistryDataLoader.WORLDGEN_REGISTRIES);
			Registry<Biome> biomes = loaded.registryOrThrow(Registries.BIOME);
			Map<TagKey<Biome>, List<Holder<Biome>>> tags = new HashMap<>();
			new TagLoader<Holder<Biome>>(biomes::getHolder, Registries.tagsDirPath(Registries.BIOME)).loadAndBuild(resources)
				.forEach((name, members) -> tags.put(TagKey.create(Registries.BIOME, name), List.copyOf(members)));
			biomes.bindTags(tags);
			var types = loaded.registryOrThrow(Registries.DIMENSION_TYPE);
			types.bindTags(Map.of(DimensionTypeTags.OVERWORLD_REGIONS, List.of(types.getHolderOrThrow(BuiltinDimensionTypes.OVERWORLD))));

			List<Registry<?>> layer = new ArrayList<>();
			loaded.registries().forEach(entry -> layer.add(entry.value()));
			layer.add(new MappedRegistry<>(LithostitchedRegistries.BIOME_INJECTOR, Lifecycle.stable()).freeze());
			layer.add(new MappedRegistry<>(LithostitchedRegistries.REGION, Lifecycle.stable()).freeze());
			return new RegistryAccess.ImmutableRegistryAccess(layer).freeze();
		}
	}

	private static final class TestRegion extends Region {
		private final List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> points;

		TestRegion(String name, List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> points) {
			super(ResourceLocation.parse(name), RegionType.OVERWORLD, 3);
			this.points = points;
		}

		@Override
		public void addBiomes(Registry<Biome> registry, Consumer<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> mapper) {
			this.points.forEach(mapper);
		}
	}

	/** The editor of a Create World screen with these registries. What it hands to its two executors waits until the program runs it. */
	private final class TestScreen extends PresetConfigScreen {
		private final PresetEntry entry = new PresetEntry(Component.literal("Mine"), managed(), false, button -> { });
		private final WorldCreationContext context;

		TestScreen(RegistryAccess.Frozen registries) {
			super(new FluvialPreviewCoordinator(Runnable::run, () -> 0L), BiomeSettingsOfModsProbe.this.background::add, BiomeSettingsOfModsProbe.this.client::add, null);
			this.font = TestFonts.fixedWidth();
			this.context = new WorldCreationContext(new WorldOptions(SEED, true, false), null, null,
				RegistryLayer.createRegistryAccess().replaceFrom(RegistryLayer.WORLDGEN, registries), null, WorldDataConfiguration.DEFAULT);
		}

		TestTab openBiomes() {
			this.edit(this.entry);
			return new TestTab(this);
		}

		@Override
		void mapEdited() {
		}

		@Override
		void biomeModsChanged(boolean arrived) {
		}

		@Override
		public WorldCreationContext getSettings() {
			return this.context;
		}

		@Override
		public void rebuildWidgets() {
		}

		@Override
		void show(Screen screen) {
		}
	}

	/** The Biomes tab of the editor's own list. */
	private static final class TestTab {
		private final TestScreen screen;
		private final SettingsPanel panel;
		private WidgetList<AbstractWidget> list;

		TestTab(TestScreen screen) {
			this.screen = screen;
			this.panel = new SettingsPanel(screen, new EditorHydrology(screen));
			this.panel.show(EditorTab.BIOMES);
			this.layOut();
		}

		/** What a window of another size does. */
		void layOut() {
			this.list = this.panel.init(null, EditorLayout.of(480, 270));
		}

		void close() {
			this.panel.close();
		}

		Preset preset() {
			return this.screen.editedPreset();
		}

		BiomeModMap.Source biomeMods() {
			return this.panel.biomeMods();
		}

		ModEntryRow row(String mod) {
			return this.list.children().stream().filter(ModEntryRow.class::isInstance).map(ModEntryRow.class::cast)
				.filter(row -> name(row.getWidget()).equals(mod)).findFirst().orElseThrow();
		}

		/** The rows before the other settings of the biomes. */
		List<String> names() {
			List<String> names = this.list.children().stream().map(WidgetList.Entry::getWidget).map(TestTab::name).toList();
			return names.subList(0, names.indexOf(RTFTranslationKeys.GUI_SLIDER_MOUNTAIN_BIOME_USAGE));
		}

		private static String name(AbstractWidget row) {
			if (!(row.getMessage().getContents() instanceof TranslatableContents text)) return row.getMessage().getString();
			// A setting reads "name: value", a heading only its name.
			return text.getArgs().length == 0 ? text.getKey() : ((TranslatableContents) ((Component) text.getArgs()[0]).getContents()).getKey();
		}
	}
}
