package raccoonman.reterraforged.world.worldgen.cell.fluvial;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.WorldStem;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.LevelStorageSource;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.FluvialWorldPreflight;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;

/**
 * Child-JVM half of SeamClassLoadTest: runs the mod's common start (RTFCommon.bootstrap, into Minecraft's built-in registries as
 * the loaders do before they freeze them), then, unless the argument is "bootstrap", generates tiles and does uncached lookups
 * with REALISTIC off (no overlay), the way the world does, so the parent can read which classes the JVM loaded. References no seam
 * class itself.
 */
public final class SeamClassLoadProbe {
	private SeamClassLoadProbe() {}

	public static void main(String[] args) throws Exception {
		TestContexts.bootstrapMinecraft();
		Field frozen = MappedRegistry.class.getDeclaredField("frozen");
		frozen.setAccessible(true);
		List<MappedRegistry<?>> reopened = new ArrayList<>();
		for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
			if (registry instanceof MappedRegistry<?> mapped && frozen.getBoolean(mapped)) {
				frozen.setBoolean(mapped, false);
				reopened.add(mapped);
			}
		}
		RTFCommon.bootstrap();
		for (MappedRegistry<?> registry : reopened) {
			registry.freeze();
		}
		if (args.length > 0 && args[0].equals("bootstrap")) {
			System.out.println("probe done");
			System.exit(0);
		}
		Preset preset = TestContexts.preset();
		if (args.length > 0 && args[0].equals("client-preflight")) {
			var empty = new LayeredRegistryAccess<>(List.of(RegistryLayer.WORLDGEN));
			var presets = new MappedRegistry<>(RTFRegistries.PRESET, Lifecycle.stable());
			presets.register(Preset.KEY, preset, RegistrationInfo.BUILT_IN);
			var stems = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
			stems.register(LevelStem.OVERWORLD, new LevelStem(null, null), RegistrationInfo.BUILT_IN);
			var flat = empty.replaceFrom(RegistryLayer.WORLDGEN, new RegistryAccess.ImmutableRegistryAccess(List.of(presets, stems)).freeze());
			// This probe's working directory is a task-owned temp directory removed by SeamClassLoadTest.
			var saves = LevelStorageSource.createDefault(Path.of("saves"));
			try (var storage = saves.createAccess("ordinary")) {
				if (FluvialWorldPreflight.check(storage, new WorldStem(null, null, empty, null), false) != null
					|| FluvialWorldPreflight.check(storage, new WorldStem(null, null, flat, null), false) != null) {
					throw new AssertionError("preflight refused an ordinary saved world with no landscape store");
				}
			}
			System.exit(0);
		}
		GeneratorContext cached = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false);
		GeneratorContext background = GeneratorContext.makeBackground(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false);
		GeneratorContext uncached = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0, TestContexts.TILE_SIZE, 1, TestContexts.BATCH_COUNT);
		cached.cache.provide(0, 0);
		background.cache.provide(1, 0);
		try (Tile zoomed = uncached.generator.generateZoomed(0, 0, 8.0F, true).join(); Tile tile = uncached.generator.generate(0, 1).join()) {
			Cell cell = new Cell();
			for (int i = 0; i < 64; i++) {
				cached.lookup.applyCell(cell.reset(), 50_000 + i * 37, -20_000, false, true);
			}
		}
		// The template trees' river check, as the features stage runs it without an overlay: a null check, no guard class.
		if (raccoonman.reterraforged.world.worldgen.feature.template.TemplateFeature.standsInRiver(cached, net.minecraft.core.BlockPos.ZERO, new long[] { 0L })) {
			throw new IllegalStateException("a tree refused without an overlay");
		}
		// The desert crust's water check without an overlay: a null check, no guard class.
		if (raccoonman.reterraforged.world.worldgen.feature.ErodeFeature.fluvialContext(cached, net.minecraft.world.level.ChunkPos.ZERO) != null) {
			throw new IllegalStateException("a water check without an overlay");
		}
		cached.close();
		background.close();
		uncached.close();
		System.out.println("probe done");
		System.exit(0);
	}
}
