package raccoonman.reterraforged.client.gui.screen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.function.Consumer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.WorldStem;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.DamagedMark;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Checks a persistent Overworld before the client hands the world and its datapacks to the integrated server. */
public final class FluvialWorldPreflight {
	private FluvialWorldPreflight() {
	}

	/**
	 * Why a world was refused, then what the player can do, for a world being created or a saved one. {@code suggestedSeed} is
	 * the seed a selected datapack's landscape was calculated for when that seed is all that differs.
	 */
	public record Refusal(boolean creatingWorld, Component problem, Component remedy, boolean deleteNewWorld, OptionalLong suggestedSeed) {
		public Refusal {
			Objects.requireNonNull(problem, "problem");
			Objects.requireNonNull(remedy, "remedy");
			Objects.requireNonNull(suggestedSeed, "suggestedSeed");
		}

		static Refusal saved(String problem, String remedy) {
			return new Refusal(false, Component.translatable(problem), Component.translatable(remedy), false, OptionalLong.empty());
		}

		public Component title() {
			return Component.translatable(this.creatingWorld ? RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_TITLE : RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_TITLE);
		}
	}

	@Nullable
	public static Refusal check(LevelStorageAccess storage, WorldStem stem, boolean creatingWorld) {
		Preset preset = realisticPreset(stem);
		if (preset == null) {
			return checkInactivePreset(storage, creatingWorld);
		}
		if (!hasOverworld(stem)) {
			return null;
		}
		return Realistic.check(storage, stem, preset, creatingWorld);
	}

	private static @Nullable Preset realisticPreset(WorldStem stem) {
		RegistryAccess registries = stem.registries().compositeAccess();
		return registries.lookup(RTFRegistries.PRESET).flatMap(presets -> presets.get(Preset.KEY))
			.map(holder -> holder.value()).filter(preset -> preset.rivers().hydrologyMode == HydrologyMode.REALISTIC).orElse(null);
	}

	private static boolean hasOverworld(WorldStem stem) {
		return stem.registries().compositeAccess().lookup(Registries.LEVEL_STEM).flatMap(stems -> stems.get(LevelStem.OVERWORLD)).isPresent();
	}

	public static boolean deferCreation(LevelStorageAccess storage, WorldStem stem, Runnable resume, Consumer<Refusal> refused) {
		Preset preset = realisticPreset(stem);
		if (preset == null || !hasOverworld(stem)) return false;
		FreshWorldImport.start(storage, stem, Realistic.request(storage, stem, preset), resume, refused);
		return true;
	}

	private static @Nullable Refusal checkInactivePreset(@Nullable LevelStorageAccess storage, boolean creatingWorld) {
		if (creatingWorld || storage == null) {
			return null;
		}
		Path worldRoot = storage.getLevelPath(LevelResource.ROOT);
		try {
			if (isOrdinaryDirectory(worldRoot.resolve("data/reterraforged/hydrology"))) {
				return Realistic.checkInactivePreset(worldRoot);
			}
		} catch (NoSuchFileException absent) {
			// Ordinary worlds have no hydrology directory (an interrupted import may also have no committed store).
		} catch (IOException failure) {
			Log.LOGGER.warn("Could not inspect the saved landscape at {}", worldRoot, failure);
		}
		return null;
	}

	public static void closeRefusedWorld(LevelStorageAccess storage, WorldStem stem, Refusal refusal) {
		closeWorld(storage, stem, refusal.deleteNewWorld());
	}

	static void closeWorld(LevelStorageAccess storage, WorldStem stem, boolean deleteNewWorld) {
		try {
			stem.close();
			// deleteLevel requires the held lock and removes it at the end. Never delete an unproven folder.
			if (deleteNewWorld && isFresh(storage, true)) {
				storage.deleteLevel();
			}
		} catch (IOException | RuntimeException failure) {
			Log.LOGGER.warn("Could not clean up refused world {}", storage.getLevelId(), failure);
		} finally {
			storage.safeClose();
		}
	}

	private static boolean canDeleteWithoutLevelData(LevelStorageAccess storage) throws IOException {
		var directory = storage.getLevelDirectory();
		Path world = directory.path();
		return !storage.hasWorldData()
			&& Files.notExists(directory.dataFile(), LinkOption.NOFOLLOW_LINKS)
			&& Files.notExists(directory.oldDataFile(), LinkOption.NOFOLLOW_LINKS)
			&& isOrdinaryDirectory(world)
			&& storage.parent().getBaseDir().toRealPath().equals(world.toRealPath().getParent());
	}

	private static boolean isOrdinaryDirectory(Path path) throws IOException {
		BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		return attributes.isDirectory() && !attributes.isOther();
	}

	static boolean isFresh(LevelStorageAccess storage, boolean afterVerification) {
		try {
			if (!canDeleteWithoutLevelData(storage)) {
				return false;
			}
			var directory = storage.getLevelDirectory();
			Path datapacks = storage.getLevelPath(LevelResource.DATAPACK_DIR);
			// Before verification, stock creation has only acquired the lock and copied the selected datapacks.
			try (var entries = Files.newDirectoryStream(directory.path())) {
				for (Path entry : entries) {
					if (entry.equals(directory.lockFile()) && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
						continue;
					}
					if (entry.equals(datapacks) && isOrdinaryDirectory(entry)) {
						continue;
					}
					// An unsuccessful import can leave empty parent directories after removing its staging store.
					if (afterVerification && entry.equals(directory.path().resolve("data"))
						&& onlyEmptyImportDirectories(entry, entry.resolve("reterraforged/hydrology"))) {
						continue;
					}
					return false;
				}
			}
			return true;
		} catch (IOException | RuntimeException failure) {
			Log.LOGGER.warn("Could not establish that refused-world cleanup is safe for {}", storage.getLevelId(), failure);
			return false;
		}
	}

	private static boolean onlyEmptyImportDirectories(Path directory, Path importParent) throws IOException {
		if (!isOrdinaryDirectory(directory)) {
			return false;
		}
		try (var entries = Files.newDirectoryStream(directory)) {
			for (Path child : entries) {
				if (!importParent.startsWith(child) || !onlyEmptyImportDirectories(child, importParent)) {
					return false;
				}
			}
		}
		return true;
	}

	private static final class Log {
		private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");
	}

	// Keep hydrology classes out of the outer class until a REALISTIC preset or a possible store is found.
	static final class Realistic {
		/** Where builds of the fixed-set layout kept a world's landscape. */
		static final String FIXED_SET_DIRECTORY = "v1";

		@FunctionalInterface
		interface Verifier {
			void verify(FluvialOverlayRequest request) throws FluvialOverlayUnavailableException;
		}

		@Nullable
		static Refusal check(LevelStorageAccess storage, WorldStem stem, Preset preset, boolean creatingWorld) {
			return verify(request(storage, stem, preset), creatingWorld, creatingWorld && isFresh(storage, false), WorldFluvialRepositoryLoader.standard()::verify);
		}

		static FluvialOverlayRequest request(LevelStorageAccess storage, WorldStem stem, Preset preset) {
			// The world's own noise registry, as the server binds with it: its datapack files lie wherever the loader keeps them.
			HolderGetter<Noise> noises = stem.registries().compositeAccess().lookup(RTFRegistries.NOISE)
				.<HolderGetter<Noise>>map(lookup -> lookup).orElse(null);
			return new FluvialOverlayRequest(storage.getLevelPath(LevelResource.ROOT), stem.resourceManager(),
				WorldFluvialBinding.DIMENSION_ID, stem.worldData().worldGenOptions().seed(), preset, noises);
		}

		// The fixed set's binding in its committed location is evidence of an older build's world even if the file is damaged.
		// Otherwise the loader's own guard decides, as on a dedicated server: an Overworld store or its initialization receipt
		// means the world has accepted its landscape and needs its preset back.
		static @Nullable Refusal checkInactivePreset(Path worldRoot) throws IOException {
			Path store = WorldFluvialRepositoryLoader.storeRoot(worldRoot, WorldFluvialBinding.DIMENSION_ID);
			if (isMarker(store.resolve(FIXED_SET_DIRECTORY), WorldFluvialBinding.FILE_NAME)
				&& !isMarker(store.resolve("v" + LandmassStore.LAYOUT_VERSION), WorldRecord.FILE_NAME)) {
				Log.LOGGER.warn("Refused to open saved REALISTIC world at {}: its landscape is of the fixed-set layout of an older build", worldRoot);
				return Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY);
			}
			try {
				WorldFluvialRepositoryLoader.requireInactivePresetAllowed(worldRoot, WorldFluvialBinding.DIMENSION_ID);
				return null;
			} catch (FluvialOverlayUnavailableException committed) {
				Log.LOGGER.warn("Refused to open saved REALISTIC world at {} without its ReTerraForged datapack", worldRoot, committed);
				return Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DATAPACK_MISSING, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DATAPACK_MISSING_REMEDY);
			}
		}

		private static boolean isMarker(Path committed, String fileName) throws IOException {
			try {
				return isOrdinaryDirectory(committed) && Files.isRegularFile(committed.resolve(fileName), LinkOption.NOFOLLOW_LINKS);
			} catch (NoSuchFileException absent) {
				return false;
			}
		}

		@Nullable
		static Refusal verify(FluvialOverlayRequest request, boolean creatingWorld, boolean deleteNewWorld, Verifier verifier) {
			try {
				verifier.verify(request);
				return null;
			} catch (FluvialOverlayUnavailableException failure) {
				Log.LOGGER.warn("REALISTIC landscape check refused world at {}", request.worldRoot(), failure);
				return refusal(failure, creatingWorld, deleteNewWorld);
			}
		}

		/**
		 * What went wrong, then what to do. A saved world keeps everything it needs in its folder, so it is restored from a
		 * backup; a world being created can take another datapack, a recalculation or, for a seed mismatch, the datapack's seed.
		 * Only the version refusals are raised before anything is written, so only they say that the world was not changed.
		 */
		static Refusal refusal(FluvialOverlayUnavailableException failure, boolean creatingWorld, boolean deleteNewWorld) {
			return creatingWorld ? created(failure, deleteNewWorld) : saved(failure);
		}

		private static Refusal saved(FluvialOverlayUnavailableException failure) {
			VersionDirection version = failure.versionDirection();
			if (version != null) {
				return switch (version) {
					case OLDER -> Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY);
					case NEWER -> Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_NEWER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_NEWER_REMEDY);
				};
			}
			DamagedMark mark = failure.damagedMark();
			if (mark != null) {
				return new Refusal(false, Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED_MARK,
					Component.translatable(RTFTranslationKeys.enumValue(mark.damage())), mark.fileName()),
					Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED_MARK_REMEDY), false, OptionalLong.empty());
			}
			return switch (failure.reason()) {
				// The loader reports a missing or mismatched receipt and an incomplete commit as damage, with its own detail.
				case MISSING, CORRUPT -> Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE);
				// A version without a direction comes from a header that failed its own checks; no installed reader reads nothing.
				case UNSUPPORTED_VERSION, NOT_INSTALLED -> Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_UNSUPPORTED,
					RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_UNSUPPORTED_REMEDY);
				case NOT_ENOUGH_MEMORY -> Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MEMORY, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MEMORY_REMEDY);
				case BOUND_ELSEWHERE -> Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MISMATCH, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE);
			};
		}

		private static Refusal created(FluvialOverlayUnavailableException failure, boolean deleteNewWorld) {
			VersionDirection version = failure.versionDirection();
			String problem;
			String remedy;
			Object[] problemArguments = {};
			Object[] remedyArguments = {};
			OptionalLong suggestedSeed = OptionalLong.empty();
			if (version != null) {
				problem = version == VersionDirection.OLDER ? RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_OLDER : RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_NEWER;
				remedy = version == VersionDirection.OLDER ? RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_VERSION_REMEDY
					: RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_NEWER_REMEDY;
			} else {
				switch (failure.reason()) {
					case MISSING -> {
						problem = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISSING;
						remedy = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISSING_REMEDY;
					}
					case CORRUPT -> {
						problem = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_DAMAGED;
						remedy = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_DAMAGED_REMEDY;
					}
					case UNSUPPORTED_VERSION, NOT_INSTALLED -> {
						problem = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_UNSUPPORTED;
						remedy = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_VERSION_REMEDY;
					}
					case NOT_ENOUGH_MEMORY -> {
						problem = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MEMORY;
						remedy = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MEMORY_REMEDY;
					}
					case BOUND_ELSEWHERE -> {
						remedy = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISMATCH_REMEDY;
						switch (failure.bindingMismatch()) {
							case BindingMismatch.Seed seed -> {
								String prepared = Long.toString(seed.preparedSeed());
								String world = Long.toString(seed.worldSeed());
								problem = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED;
								problemArguments = new Object[] { prepared, world };
								remedy = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED_REMEDY;
								remedyArguments = new Object[] { prepared, world };
								suggestedSeed = OptionalLong.of(seed.preparedSeed());
							}
							case BindingMismatch.Field.PRESET -> problem = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_PRESET;
							case BindingMismatch.Field.SETTINGS -> problem = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SETTINGS;
							case null, default -> problem = RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_IDENTITY;
						}
					}
					default -> throw new IllegalStateException("Unknown refusal reason " + failure.reason());
				}
			}
			return new Refusal(true, Component.translatable(problem, problemArguments), Component.translatable(remedy, remedyArguments),
				deleteNewWorld, suggestedSeed);
		}
	}
}
