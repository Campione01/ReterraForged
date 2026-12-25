package raccoonman.reterraforged.client.gui.screen;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import com.mojang.serialization.Lifecycle;
import com.sun.nio.file.ExtendedOpenOption;

import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.FolderRepositorySource;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.PrimaryLevelData;
import net.minecraft.world.level.validation.DirectoryValidator;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.CanonicalRepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RepositoryFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleExporter;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

class FluvialWorldPreflightTest {
	private static final long WRONG_SEED = RealIslandFixture.SEED ^ (1L << 63);
	private static CanonicalRepositoryFiles.Geometry fixtureGeometry;

	@TempDir
	Path scratch;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		FluvialTransportTestBootstrap.bootstrap();
		fixtureGeometry = CanonicalRepositoryFiles.resolve(RealIslandFixture.get());
	}

	@Test
	void offAndAbsentPresetDoNotLookAtStorageOrResources() {
		// Creation does not consult storage or datapack resources when REALISTIC is off.
		assertNull(FluvialWorldPreflight.check(null, new WorldStem(null, null, registries(null), null), true));
		assertNull(FluvialWorldPreflight.check(null, new WorldStem(null, null, registries(TestContexts.preset()), null), true));
	}

	// The known v4 predecessor of this fixture world: the store bytes the accepted GUI build (62ee989) wrote, before the sealed
	// layout v5. This build refuses it as older and leaves it as it is (D332), where that build migrated it.
	@Test
	void theKnownV4PredecessorIsRefusedAsOlderAndLeftAsItIs() throws IOException {
		try (var storage = this.saves().createAccess("previous-terrain");
		     var stem = stem(RealIslandFixture.SEED, new Resources(this.presetPack()))) {
			Path root = storage.getLevelPath(LevelResource.ROOT);
			writeEntry(root, "level.dat");
			writeEntry(root, "region/r.0.0.mca");
			Path storeRoot = WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID);
			Path v4 = Files.createDirectories(storeRoot.resolve("v4"));
			for (String name : List.of(WorldRecord.FILE_NAME, "exploration.settings")) {
				try (var input = FluvialWorldPreflightTest.class.getResourceAsStream("/fluvial/known-v4-predecessor/v4/" + name)) {
					assertNotNull(input, name);
					Files.copy(input, v4.resolve(name));
				}
			}
			assertEquals("32709cba558213b5c4d0655b269db3e0a57b1365151502f34b45ae7644bf0b94",
				ArtifactFingerprint.hash(Files.readAllBytes(v4.resolve(WorldRecord.FILE_NAME))).value(), "the predecessor's world record");
			Map<Path, ArtifactFingerprint> before = worldFiles(root);
			assertVersionFailure(root, stem, "UNSUPPORTED_VERSION: The landscape in " + storeRoot + " has store version 4 (this build reads "
				+ LandmassStore.LAYOUT_VERSION + ")", VersionDirection.OLDER);
			assertEquals(FluvialWorldPreflight.Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY),
				FluvialWorldPreflight.check(storage, stem, false));
			assertEquals(before, worldFiles(root), "the refused predecessor was changed");
			assertFalse(Files.exists(LandmassStore.directory(storeRoot)), "nothing was written beside the older store");
		}
	}

	@Test
	void reopeningWithoutThePresetDoesNotModifyAnImportedWorld() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		LevelStorageSource saves = this.saves();
		try (var storage = saves.createAccess("imported"); var importStem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			assertNull(FluvialWorldPreflight.check(storage, importStem, true));
			assertTrue(Files.isRegularFile(receipt(storage.getLevelPath(LevelResource.ROOT))), "the import left its initialization receipt");
		}
		try (var storage = saves.createAccess("imported")) {
			Path root = storage.getLevelDirectory().path();
			writeEntry(root, "level.dat");
			writeEntry(root, "region/r.0.0.mca");
			writeEntry(root, "datapacks/map-notes.txt");
			Map<Path, ArtifactFingerprint> original = worldFiles(root);
			Resources resources = new Resources((Path) null);
			var missingPreset = new WorldStem(resources, null, registries(null), null);
			var refusal = FluvialWorldPreflight.check(storage, missingPreset, false);
			assertMissingPack(refusal);
			assertMissingPack(FluvialWorldPreflight.check(storage, new WorldStem(null, null, registries(TestContexts.preset()), null), false));
			assertNull(FluvialWorldPreflight.check(storage, missingPreset, true), "a creation must not use this saved-world rule");
			FluvialWorldPreflight.closeRefusedWorld(storage, missingPreset, refusal);
			assertTrue(resources.closed);
			assertEquals(original, worldFiles(root));
		}
		try (var reopened = saves.createAccess("imported")) {
			assertTrue(reopened.hasWorldData(), "the world remains and its lock was released");
		}
	}

	@Test
	void aDamagedOrOtherVersionWorldRecordStillProtectsTheWorld() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		LevelStorageSource saves = this.saves();
		try (var storage = saves.createAccess("imported"); var importStem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			assertNull(FluvialWorldPreflight.check(storage, importStem, true));
		}
		try (var storage = saves.createAccess("imported")) {
			Path record = LandmassStore.directory(WorldFluvialRepositoryLoader.storeRoot(storage.getLevelPath(LevelResource.ROOT), WorldFluvialBinding.DIMENSION_ID))
				.resolve(WorldRecord.FILE_NAME);
			byte[] current = Files.readAllBytes(record);
			WorldStem missingPreset = new WorldStem(null, null, registries(null), null);
			for (byte[] bytes : List.of(new byte[] {1, 2, 3}, changedBindingInt(current, Integer.BYTES, WorldRecord.VERSION + 1),
				changedBindingInt(current, Integer.BYTES, WorldRecord.FLAT_VERSION - 1))) {
				Files.write(record, bytes);
				assertMissingPack(FluvialWorldPreflight.check(storage, missingPreset, false));
				assertArrayEquals(bytes, Files.readAllBytes(record));
			}
		}
	}

	// A world of the fixed set: the four files the import of that layout kept, the bundle's own bytes, in v1.
	@Test
	void aWorldOfTheFixedSetIsRefusedAsOlderWithOrWithoutItsDatapackAndLeftAsItIs() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportLegacyFixture(pack);
		Path bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		byte[] current = Files.readAllBytes(bundle.resolve(WorldFluvialBinding.FILE_NAME));
		LevelStorageSource saves = this.saves();
		try (var storage = saves.createAccess("fixed-set"); var withPack = stem(RealIslandFixture.SEED, new Resources(pack))) {
			Path root = storage.getLevelDirectory().path();
			writeEntry(root, "level.dat");
			Path store = WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID);
			Path v1 = Files.createDirectories(store.resolve(FluvialWorldPreflight.Realistic.FIXED_SET_DIRECTORY));
			try (var files = Files.list(bundle)) {
				for (Path file : files.toList()) {
					Files.copy(file, v1.resolve(file.getFileName()));
				}
			}
			Path binding = v1.resolve(WorldFluvialBinding.FILE_NAME);
			var older = FluvialWorldPreflight.Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY);
			WorldStem missingPreset = new WorldStem(null, null, registries(null), null);
			for (byte[] bytes : List.of(current, new byte[] {1, 2, 3}, changedBindingInt(current, Integer.BYTES, WorldFluvialBinding.VERSION - 1))) {
				Files.write(binding, bytes);
				Map<Path, ArtifactFingerprint> before = worldFiles(root);
				assertEquals(older, FluvialWorldPreflight.check(storage, missingPreset, false), "without the preset");
				assertEquals(older, FluvialWorldPreflight.check(storage, withPack, false), "with its datapack");
				assertEquals(before, worldFiles(root), "the refused world was changed");
				assertFalse(Files.exists(LandmassStore.directory(store)), "the datapack was imported beside the older landscape");
			}
		}
	}

	@Test
	void aBundleWithoutCanonicalMetadataIsRefusedAsOlderWithoutAnImport() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportLegacyFixture(pack);
		LevelStorageSource saves = this.saves();
		for (boolean creating : new boolean[] { true, false }) {
			try (var storage = saves.createAccess(creating ? "fresh" : "saved"); var stem = stem(RealIslandFixture.SEED, new Resources(pack))) {
				Path root = storage.getLevelPath(LevelResource.ROOT);
				if (!creating) {
					writeEntry(root, "level.dat");
				}
				Map<Path, ArtifactFingerprint> before = worldFiles(root);
				assertVersionFailure(root, stem, "UNSUPPORTED_VERSION: World fluvial binding binding: unsupported version 3 (this build reads " + WorldFluvialBinding.VERSION
					+ ") Use a matching preset datapack.", VersionDirection.OLDER);
				var expected = creating ? created(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_VERSION_REMEDY, true)
					: FluvialWorldPreflight.Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY);
				assertEquals(expected, FluvialWorldPreflight.check(storage, stem, creating));
				assertFalse(Files.exists(WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID)));
				assertEquals(before, worldFiles(root), "refusal must not change the world");
			}
		}
	}

	// Without its preset a world is guarded as the dedicated server guards it: by the Overworld store or its initialization
	// receipt. Another dimension's store and an interrupted import's staging do not count.
	@Test
	void onlyTheOverworldStoreOrItsReceiptProtectsAWorldWithoutItsPreset() throws IOException {
		try (var storage = this.saves().createAccess("ordinary")) {
			Path root = storage.getLevelPath(LevelResource.ROOT);
			WorldStem missingPreset = new WorldStem(null, null, registries(null), null);
			assertNull(FluvialWorldPreflight.check(storage, missingPreset, false));
			Path overworld = WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID);
			Path staging = overworld.resolveSibling("." + overworld.getFileName() + ".import-interrupted");
			Path nether = WorldFluvialRepositoryLoader.storeRoot(root, "minecraft:the_nether");
			for (String marker : List.of("v" + LandmassStore.LAYOUT_VERSION + "/" + WorldRecord.FILE_NAME,
				FluvialWorldPreflight.Realistic.FIXED_SET_DIRECTORY + "/" + WorldFluvialBinding.FILE_NAME)) {
				for (Path nonOverworldStore : List.of(staging, nether)) {
					Path file = nonOverworldStore.resolve(marker);
					Files.createDirectories(file.getParent());
					Files.write(file, new byte[] {1});
					assertNull(FluvialWorldPreflight.check(storage, missingPreset, false), marker + " in " + nonOverworldStore);
				}
			}
			Path receipt = receipt(root);
			Files.write(receipt, new byte[] {1});
			assertMissingPack(FluvialWorldPreflight.check(storage, missingPreset, false));
			assertNull(FluvialWorldPreflight.check(storage, missingPreset, true), "a creation must not use this saved-world rule");
			Files.delete(receipt);
			assertNull(FluvialWorldPreflight.check(storage, missingPreset, false));
			Files.createDirectories(overworld.resolve(FluvialWorldPreflight.Realistic.FIXED_SET_DIRECTORY + "/" + WorldFluvialBinding.FILE_NAME));
			assertMissingPack(FluvialWorldPreflight.check(storage, missingPreset, false));
		}
	}

	// M1 refuses a saved store without the receipt that binds it, or with another one, and a receipt whose store is gone; the
	// remedy, its matching store and receipt back, opens the world again, and a datapack never re-imports beside the receipt.
	@Test
	void aMissingOrForeignReceiptOrAMissingStoreRefusesAsDamagedUntilTheStoreIsRestored() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		LevelStorageSource saves = this.saves();
		try (var storage = saves.createAccess("saved"); var importStem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			assertNull(FluvialWorldPreflight.check(storage, importStem, true));
		}
		try (var saved = saves.createAccess("saved"); var savedStem = stem(RealIslandFixture.SEED, new Resources(this.presetPack()));
		     var withBundle = stem(RealIslandFixture.SEED, new Resources(pack))) {
			Path root = saved.getLevelPath(LevelResource.ROOT);
			writeEntry(root, "level.dat");
			assertNull(FluvialWorldPreflight.check(saved, savedStem, false));
			Path store = WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID);
			Path receipt = receipt(root);
			byte[] bound = Files.readAllBytes(receipt);
			Path backup = this.scratch.resolve("backup");
			Files.createDirectories(backup);

			Files.move(receipt, backup.resolve("receipt"));
			assertDamaged(saved, savedStem, "The world initialization receipt is missing");
			Files.write(receipt, changedBindingInt(bound, Integer.BYTES * 2, 7));
			assertDamaged(saved, savedStem, "The initialization receipt does not bind the committed world record and bundle");
			Files.delete(receipt);
			Files.move(backup.resolve("receipt"), receipt);
			assertNull(FluvialWorldPreflight.check(saved, savedStem, false), "its own receipt opens the world again");

			Files.move(store, backup.resolve("store"));
			Map<Path, ArtifactFingerprint> without = worldFiles(root);
			assertDamaged(saved, savedStem, "the initialized landscape store is missing");
			assertDamaged(saved, withBundle, "the initialized landscape store is missing");
			assertEquals(without, worldFiles(root), "the datapack was imported beside the receipt");
			Files.move(backup.resolve("store"), store, StandardCopyOption.ATOMIC_MOVE);
			assertNull(FluvialWorldPreflight.check(saved, savedStem, false), "the restored store opens the world again");
		}
	}

	@Test
	void aSavedWorldCanReimportWhenItsMatchingDatapackIsStillPresent() throws IOException {
		Path pack = this.scratch.resolve("pack");
		StoredFormFiles.Written written = this.exportCanonicalFixture(pack);
		try (var storage = this.saves().createAccess("saved"); var stem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			Path root = storage.getLevelDirectory().path();
			writeEntry(root, "level.dat");
			assertNull(FluvialWorldPreflight.check(storage, stem, false));
			Path store = WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID);
			Path v2 = LandmassStore.directory(store);
			assertTrue(Files.isRegularFile(v2.resolve(WorldRecord.FILE_NAME)), "the import wrote the world record");
			assertFalse(Files.exists(v2.resolve(WorldFluvialBinding.FILE_NAME)), "the binding is transport and is not kept");
			assertFalse(Files.exists(store.resolve(FluvialWorldPreflight.Realistic.FIXED_SET_DIRECTORY)));
			Path bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
			for (String name : List.of(written.raster().fileName(), written.vectors().fileName())) {
				assertArrayEquals(Files.readAllBytes(bundle.resolve(name)), Files.readAllBytes(v2.resolve(name)), name);
			}
		}
	}

	// A client's world datapack keeps the preset and its noises in the loader's directories (data/reterraforged/reterraforged/...),
	// where a path read of vanilla's directories finds nothing: the preflight binds with the world's own noise registry instead.
	@Test
	void aSavedWorldWhosePresetLiesInTheLoadersDirectoriesOpensThroughItsNoiseRegistry() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		LevelStorageSource saves = this.saves();
		try (var storage = saves.createAccess("saved"); var importStem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			assertNull(FluvialWorldPreflight.check(storage, importStem, true));
		}
		Path loaderPack = this.scratch.resolve("loader-pack");
		PresetPackFixture.write(loaderPack, RealIslandFixture.get().preset, PresetPackFixture.LOADER);
		try (var saved = saves.createAccess("saved"); var resources = new Resources(loaderPack)) {
			Path root = saved.getLevelPath(LevelResource.ROOT);
			writeEntry(root, "level.dat");
			Map<Path, ArtifactFingerprint> before = worldFiles(root);
			var withRegistry = new WorldStem(resources, null, registries(RealIslandFixture.get().preset), worldData(RealIslandFixture.SEED));
			assertNull(FluvialWorldPreflight.check(saved, withRegistry, false));
			var pathsOnly = new WorldStem(resources, null, registries(RealIslandFixture.get().preset, false), worldData(RealIslandFixture.SEED));
			assertReason(Reason.CORRUPT, false, FluvialWorldPreflight.check(saved, pathsOnly, false));
			assertEquals(before, worldFiles(root));
		}
	}

	@ParameterizedTest
	@EnumSource(Reason.class)
	void eachVerifierReasonNamesItsReasonAndRemedyAndOnlyFreshWorldsBecomeEligibleForDeletion(Reason reason) {
		FluvialOverlayRequest request = new FluvialOverlayRequest(this.scratch, null, WorldFluvialBinding.DIMENSION_ID, 1L, null);
		for (boolean fresh : new boolean[] { false, true }) {
			FluvialWorldPreflight.Refusal refusal = FluvialWorldPreflight.Realistic.verify(request, fresh, fresh, actual -> {
				assertEquals(request, actual);
				throw new FluvialOverlayUnavailableException(reason, "debug details must not reach the player");
			});
			assertEquals(fresh, refusal.deleteNewWorld());
			assertReason(reason, fresh, refusal);
		}
	}

	@Test
	void aWrappedSeedMismatchRetainsBothSignedLongsAndStillUsesCreationAdvice() {
		var mismatch = new BindingMismatch.Seed(Long.MAX_VALUE, Long.MIN_VALUE);
		var original = FluvialOverlayUnavailableException.boundElsewhere("original diagnostic", mismatch);
		var wrapped = new FluvialOverlayUnavailableException(Reason.BOUND_ELSEWHERE, "wrapped diagnostic", original);
		assertEquals(Reason.BOUND_ELSEWHERE, wrapped.reason());
		assertEquals("BOUND_ELSEWHERE: wrapped diagnostic", wrapped.getMessage());
		assertSame(original, wrapped.getCause());
		assertSame(mismatch, wrapped.bindingMismatch());
		assertNull(new FluvialOverlayUnavailableException(Reason.CORRUPT, "other kind of failure", wrapped).bindingMismatch());
		var request = new FluvialOverlayRequest(this.scratch, null, WorldFluvialBinding.DIMENSION_ID, Long.MIN_VALUE, null);
		var refusal = FluvialWorldPreflight.Realistic.verify(request, true, false, actual -> { throw wrapped; });
		assertFalse(refusal.deleteNewWorld(), "a creation is not necessarily a proven fresh folder");
		assertDetail(refusal, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED_REMEDY,
			"9223372036854775807", "-9223372036854775808");
		assertEquals(OptionalLong.of(Long.MAX_VALUE), refusal.suggestedSeed(), "the datapack's seed is offered");
	}

	@Test
	void aDimensionMismatchIsAnIdentityMismatch() {
		var request = new FluvialOverlayRequest(this.scratch, null, WorldFluvialBinding.DIMENSION_ID, 1L, null);
		for (boolean creating : new boolean[] { false, true }) {
			var refusal = FluvialWorldPreflight.Realistic.verify(request, creating, false, actual -> {
				throw FluvialOverlayUnavailableException.boundElsewhere("unavailable dimension", BindingMismatch.Field.DIMENSION);
			});
			assertDetail(refusal, creating ? RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_IDENTITY : RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MISMATCH,
				creating ? RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISMATCH_REMEDY : RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE);
		}
	}

	@ParameterizedTest
	@CsvSource({ "0, binding", "1, store", "2, manifest", "3, raster", "4, vectors", "5, stored form", "6, algorithm", "7, expression" })
	void bothVersionDirectionsAreRefusedInTheDatapack(int field, String name) throws Exception {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		Path binding = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY).resolve(WorldFluvialBinding.FILE_NAME);
		byte[] original = Files.readAllBytes(binding);
		int offset = (field + 1) * Integer.BYTES;
		int supported = ByteBuffer.wrap(original).getInt(offset);
		try (var fresh = this.saves().createAccess("fresh"); var importStem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			Path freshRoot = fresh.getLevelPath(LevelResource.ROOT);
			Path freshStore = WorldFluvialRepositoryLoader.storeRoot(freshRoot, WorldFluvialBinding.DIMENSION_ID);
			for (int delta : new int[] {1, -1}) {
				var direction = delta < 0 ? VersionDirection.OLDER : VersionDirection.NEWER;
				var expected = delta < 0 ? created(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_VERSION_REMEDY, true)
					: created(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_NEWER, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_NEWER_REMEDY, true);
				Files.write(binding, changedBindingInt(original, offset, supported + delta));
				// Older producer data, the stored form and solver algorithm included, is refused, never imported without its landmasses.
				assertVersionFailure(freshRoot, importStem, "UNSUPPORTED_VERSION: World fluvial binding " + name + ": unsupported version " + (supported + delta)
					+ " (this build reads " + supported + ") Use a matching preset datapack.", direction);
				assertEquals(expected, FluvialWorldPreflight.check(fresh, importStem, true));
				assertFalse(Files.exists(freshStore), "a refused bundle must not create a store");
			}
		}
	}

	@ParameterizedTest
	@CsvSource({ "1, world record", "2, store layout", "3, expression" })
	void bothVersionDirectionsAreRefusedInTheSavedStore(int field, String name) throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		LevelStorageSource saves = this.saves();
		try (var saved = saves.createAccess("saved"); var importStem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			assertNull(FluvialWorldPreflight.check(saved, importStem, false));
		}
		try (var saved = saves.createAccess("saved"); var savedStem = stem(RealIslandFixture.SEED, new Resources(this.presetPack()))) {
			Path savedRoot = saved.getLevelPath(LevelResource.ROOT);
			Path savedStore = WorldFluvialRepositoryLoader.storeRoot(savedRoot, WorldFluvialBinding.DIMENSION_ID);
			Path record = LandmassStore.directory(savedStore).resolve(WorldRecord.FILE_NAME);
			byte[] original = Files.readAllBytes(record);
			int offset = field * Integer.BYTES;
			int written = ByteBuffer.wrap(original).getInt(offset);
			int supported = field == 1 ? WorldRecord.VERSION : written;
			for (int delta : new int[] {-1, 1}) {
				var direction = delta < 0 ? VersionDirection.OLDER : VersionDirection.NEWER;
				var expected = delta < 0 ? FluvialWorldPreflight.Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_OLDER_REMEDY)
					: FluvialWorldPreflight.Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_NEWER, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_NEWER_REMEDY);
				int version = delta < 0 ? written - 1 : supported + 1;
				byte[] modified = changedBindingInt(original, offset, version);
				Files.write(record, modified);
				Map<Path, ArtifactFingerprint> before = worldFiles(savedRoot);
				assertVersionFailure(savedRoot, savedStem, "UNSUPPORTED_VERSION: the landscape in " + savedStore + " has " + name + " version " + version
					+ " (this build reads " + supported + ")", direction);
				assertEquals(expected, FluvialWorldPreflight.check(saved, savedStem, false));
				assertEquals(before, worldFiles(savedRoot), "refusal must not change the saved world");
			}
		}
	}

	@Test
	void anUntrustedHeaderDoesNotReportAVersionDirection() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		Path binding = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY).resolve(WorldFluvialBinding.FILE_NAME);
		byte[] original = Files.readAllBytes(binding);
		byte[] badChecksum = original.clone();
		ByteBuffer.wrap(badChecksum).putInt(Integer.BYTES, WorldFluvialBinding.VERSION + 1);
		byte[] badMagic = changedBindingInt(badChecksum, 0, 0);
		try (var storage = this.saves().createAccess("fresh"); var stem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			for (byte[] damaged : List.of(badChecksum, badMagic, Arrays.copyOf(original, Integer.BYTES))) {
				Files.write(binding, damaged);
				var request = new FluvialOverlayRequest(storage.getLevelPath(LevelResource.ROOT), stem.resourceManager(),
					WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, RealIslandFixture.get().preset);
				var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> WorldFluvialRepositoryLoader.standard().verify(request));
				assertEquals(Reason.CORRUPT, failure.reason());
				assertNull(failure.versionDirection());
				assertReason(Reason.CORRUPT, true, FluvialWorldPreflight.check(storage, stem, true));
			}
		}
	}

	@Test
	void verifiesARealBundleThenReopensTheSameStoreWithoutDatapacks() throws IOException {
		Path pack = this.scratch.resolve("pack");
		StoredFormFiles.Written written = this.exportCanonicalFixture(pack);
		LevelStorageSource saves = this.saves();
		Path root = saves.getLevelPath("fresh");
		Path store = LandmassStore.directory(WorldFluvialRepositoryLoader.storeRoot(root, WorldFluvialBinding.DIMENSION_ID));
		Path record = store.resolve(WorldRecord.FILE_NAME);
		try (var storage = saves.createAccess("fresh"); var stem = stem(RealIslandFixture.SEED, new Resources(pack))) {
			assertNull(FluvialWorldPreflight.check(storage, stem, true));
			assertFalse(((Resources) stem.resourceManager()).closed, "success must keep Minecraft's resource manager open");
			assertArrayEquals(Files.readAllBytes(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY).resolve(written.raster().fileName())),
				Files.readAllBytes(store.resolve(written.raster().fileName())));
		}
		Map<Path, ArtifactFingerprint> imported = worldFiles(root);
		try (var storage = saves.createAccess("fresh"); var stem = stem(RealIslandFixture.SEED, new Resources(this.presetPack()))) {
			assertNull(FluvialWorldPreflight.check(storage, stem, false));
			assertEquals(imported, worldFiles(root));
			assertTrue(Files.isRegularFile(record));
			if (OS.WINDOWS.isCurrentOs()) {
				// Windows denies this open if a previous reader still owns the raster handle.
				try (FileChannel exclusive = FileChannel.open(store.resolve(written.raster().fileName()), StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_READ)) {
					assertTrue(exclusive.size() > 0);
				}
			}
			var wrongSeed = new WorldStem(stem.resourceManager(), null, stem.registries(), worldData(WRONG_SEED));
			var refusal = FluvialWorldPreflight.check(storage, wrongSeed, false);
			assertFalse(refusal.deleteNewWorld());
			assertDetail(refusal, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MISMATCH, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE);
			assertTrue(refusal.suggestedSeed().isEmpty(), "a saved world has no seed field");
			assertEquals(imported, worldFiles(root));
		}
	}

	@Test
	void wrongSeedInItsHighBitsRefusesAndDeletesTheJustCreatedWorld() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		LevelStorageSource saves = this.saves();
		Path root = saves.getLevelPath("fresh");
		try (var storage = saves.createAccess("fresh")) {
			Files.createDirectories(storage.getLevelPath(LevelResource.DATAPACK_DIR));
			Resources resources = new Resources(pack);
			WorldStem stem = stem(WRONG_SEED, resources);
			assertEquals((int) RealIslandFixture.SEED, (int) WRONG_SEED);
			var request = new FluvialOverlayRequest(root, resources, WorldFluvialBinding.DIMENSION_ID, WRONG_SEED, RealIslandFixture.get().preset);
			var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> WorldFluvialRepositoryLoader.standard().verify(request));
			assertBindingFailure(failure, new BindingMismatch.Seed(RealIslandFixture.SEED, WRONG_SEED), "The REALISTIC bundle seed differs from the world's full seed");
			var refusal = FluvialWorldPreflight.check(storage, stem, true);
			assertDetail(refusal, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED_REMEDY,
				Long.toString(RealIslandFixture.SEED), Long.toString(WRONG_SEED));
			assertEquals(OptionalLong.of(RealIslandFixture.SEED), refusal.suggestedSeed());
			assertTrue(refusal.deleteNewWorld());
			FluvialWorldPreflight.closeRefusedWorld(storage, stem, refusal);
			assertTrue(resources.closed, "the stem must release its datapacks");
			assertTrue(Files.notExists(root), "a refused creation must not leave a half-created world");
		}
	}

	@Test
	void theRealBundleDistinguishesPresetFromSettingsAndOffersRecomputation() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		LevelStorageSource saves = this.saves();
		Preset terrain = RealIslandFixture.get().preset.copy();
		terrain.climate().moisture.seedOffset += 1;
		Preset settings = RealIslandFixture.get().preset.copy();
		settings.fluvialErosion().erosionStrength = 0.75;
		try (var storage = saves.createAccess("world"); var resources = new Resources(pack)) {
			assertBundleMismatch(storage, resources, terrain, BindingMismatch.Field.PRESET, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_PRESET,
				"The REALISTIC bundle belongs to a different effective preset or terrain");
			assertBundleMismatch(storage, resources, settings, BindingMismatch.Field.SETTINGS, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SETTINGS,
				"The REALISTIC bundle belongs to different hydrology settings or policy");
		}
	}

	// Create reads the selected datapack before any world folder exists: what it refuses is shown on the Create World screen,
	// and nothing is written. A blank seed field takes the datapack's seed.
	@Test
	void createChecksTheSelectedDatapackWithoutWritingAnything() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		Path saves = this.scratch.resolve("saves");
		Path root = saves.resolve("New World");
		Preset terrain = RealIslandFixture.get().preset.copy();
		terrain.climate().moisture.seedOffset += 1;
		Preset phacelle = RealIslandFixture.get().preset.copy();
		phacelle.filters().erosion.phacelleScale += 0.1F;
		Preset material = RealIslandFixture.get().preset.copy();
		material.surface().erosion().screeValue += 0.01F;
		Preset decorator = RealIslandFixture.get().preset.copy();
		decorator.miscellaneous().erosionDecorator = !decorator.miscellaneous().erosionDecorator;
		Preset plainStone = RealIslandFixture.get().preset.copy();
		plainStone.miscellaneous().plainStoneErosion = !plainStone.miscellaneous().plainStoneErosion;
		Preset strata = RealIslandFixture.get().preset.copy();
		strata.miscellaneous().strataRegionSize++;
		Preset oreStone = RealIslandFixture.get().preset.copy();
		oreStone.miscellaneous().oreCompatibleStoneOnly = !oreStone.miscellaneous().oreCompatibleStoneOnly;
		try (var resources = new Resources(pack); var presetOnly = new Resources(this.presetPack())) {
			assertEquals(new RealisticCreatePreflight.Proceed(), RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, resources, RealIslandFixture.get().preset)));
			for (Preset materialOnly : List.of(material, decorator, plainStone, strata, oreStone)) {
				assertEquals(new RealisticCreatePreflight.Proceed(), RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, resources, materialOnly)),
					"pure surface-material edits do not invalidate a prepared bundle");
			}
			var staleFilter = assertInstanceOf(RealisticCreatePreflight.Refuse.class,
				RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, resources, phacelle))).refusal();
			assertDetail(staleFilter, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_PRESET, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISMATCH_REMEDY);
			assertEquals(new RealisticCreatePreflight.AdoptSeed(RealIslandFixture.SEED), RealisticCreatePreflight.decide(true, WRONG_SEED, bundle(root, resources, RealIslandFixture.get().preset)));
			var seed = assertInstanceOf(RealisticCreatePreflight.Refuse.class,
				RealisticCreatePreflight.decide(false, WRONG_SEED, bundle(root, resources, RealIslandFixture.get().preset))).refusal();
			assertDetail(seed, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED_REMEDY,
				Long.toString(RealIslandFixture.SEED), Long.toString(WRONG_SEED));
			assertEquals(OptionalLong.of(RealIslandFixture.SEED), seed.suggestedSeed());
			var preset = assertInstanceOf(RealisticCreatePreflight.Refuse.class, RealisticCreatePreflight.decide(true, RealIslandFixture.SEED, bundle(root, resources, terrain))).refusal();
			assertDetail(preset, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_PRESET, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISMATCH_REMEDY);
			var missing = assertInstanceOf(RealisticCreatePreflight.Refuse.class,
				RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, presetOnly, RealIslandFixture.get().preset))).refusal();
			assertReason(Reason.MISSING, true, missing);
		}
		Files.delete(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY).resolve(CanonicalLandmassFile.FILE_NAME));
		try (var resources = new Resources(pack)) {
			var damaged = assertInstanceOf(RealisticCreatePreflight.Refuse.class,
				RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, resources, RealIslandFixture.get().preset)),
				"a datapack without its canonical file is refused").refusal();
			assertReason(Reason.CORRUPT, true, damaged);
		}
		Path legacy = this.scratch.resolve("legacy");
		this.exportLegacyFixture(legacy);
		try (var resources = new Resources(legacy)) {
			var older = assertInstanceOf(RealisticCreatePreflight.Refuse.class,
				RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, resources, RealIslandFixture.get().preset))).refusal();
			assertEquals(created(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_OLDER, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_VERSION_REMEDY, false), older);
		}
		assertTrue(Files.notExists(saves), "Create's check writes no world folder");
	}

	// An older editor pack for another seed may stay enabled below the pack that wins. The winner's binding alone decides:
	// Create goes on at its seed, and with the order turned around the older pack's seed is the one refused and offered.
	@Test
	void onlyTheWinningPacksBindingDecidesCreate() throws IOException {
		Path winner = this.scratch.resolve("winner");
		this.exportCanonicalFixture(winner);
		Path older = this.olderPackFor(winner, this.scratch.resolve("older"));
		Path root = this.scratch.resolve("saves").resolve("New World");
		Preset preset = RealIslandFixture.get().preset;
		try (var stack = Resources.of(older, winner)) {
			assertEquals(new RealisticCreatePreflight.Proceed(), RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, stack, preset)),
				"the pack on top decides; the older pack below it does not stop Create");
		}
		try (var stack = Resources.of(winner, older)) {
			var refusal = assertInstanceOf(RealisticCreatePreflight.Refuse.class,
				RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, stack, preset)), "the older pack on top decides").refusal();
			assertEquals(OptionalLong.of(WRONG_SEED), refusal.suggestedSeed(), "the seed offered is the winning pack's");
		}
		assertTrue(Files.notExists(root.getParent()), "nothing is written");
	}

	// The world load chooses its packs from a fresh repository: a pack in the world's folder that the screen's configuration
	// neither enables nor disables is enabled on its own and goes on top, unless it needs a feature the world does not enable.
	// Create checks those packs, not the screen's list.
	@Test
	void createChecksThePacksTheWorldLoadsIncludingOneEnabledAutomatically() throws IOException {
		Path folder = this.scratch.resolve("datapacks");
		Path winner = folder.resolve("winner");
		this.exportCanonicalFixture(winner);
		this.olderPackFor(winner, folder.resolve("older"));
		Path experimental = this.olderPackFor(winner, folder.resolve("experimental"));
		Files.writeString(experimental.resolve(PresetPackFixture.PACK_METADATA),
			"{\"pack\":{\"pack_format\":48,\"description\":\"needs a feature\"},\"features\":{\"enabled\":[\"minecraft:trade_rebalance\"]}}");
		Path root = this.scratch.resolve("saves").resolve("New World");
		Preset preset = RealIslandFixture.get().preset;
		var configuration = new WorldDataConfiguration(new DataPackConfig(List.of("file/older"), List.of()), FeatureFlags.DEFAULT_FLAGS);
		var repository = new PackRepository(new FolderRepositorySource(folder, PackType.SERVER_DATA, PackSource.WORLD, new DirectoryValidator(path -> true)));
		try (var loaded = RealisticCreatePreflight.loadedPacks(repository, configuration)) {
			assertEquals(List.of("file/older", "file/winner"), List.copyOf(repository.getSelectedIds()),
				"the load enables the new pack on top and leaves out the one that needs a feature");
			assertEquals(new RealisticCreatePreflight.Proceed(), RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, loaded, preset)),
				"the pack the load enables on its own wins");
		}
		assertEquals(List.of("file/older"), configuration.dataPacks().getEnabled(), "the screen's configuration is left as it was");
		repository.setSelected(List.of("file/older"));
		try (var screenOnly = new MultiPackResourceManager(PackType.SERVER_DATA, repository.openAllSelected())) {
			assertInstanceOf(RealisticCreatePreflight.Refuse.class, RealisticCreatePreflight.decide(false, RealIslandFixture.SEED, bundle(root, screenOnly, preset)),
				"the screen's list alone would refuse the seed the world loads with");
		}
		assertTrue(Files.notExists(root.getParent()), "nothing is written");
	}

	// Create's cheap checks open the binding, the manifest and the canonical file only, so a damaged landmass payload passes
	// them; the full check reads every payload as the import does and refuses it before any folder exists.
	@Test
	void theCheapChecksOpenNoPayloadAndTheFullCheckRefusesADamagedOne() throws Exception {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		Path root = this.scratch.resolve("saves").resolve("New World");
		var request = (java.util.function.Function<Resources, FluvialOverlayRequest>) (resources) -> new FluvialOverlayRequest(root, resources,
			WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, RealIslandFixture.get().preset);
		var loader = WorldFluvialRepositoryLoader.standard();
		WorldFluvialRepositoryLoader.BundleHeader header;
		try (var resources = new Resources(pack)) {
			header = loader.verifyBundleHeader(request.apply(resources));
		}
		assertEquals(payloadFiles(pack).values().stream().mapToLong(Long::longValue).sum(), header.payloadBytes(), "the header counts every payload byte");
		assertEquals(1, header.landmasses());
		assertEquals(payloadFiles(pack).keySet().stream().filter(name -> name.endsWith(".domain.rtfh")).count(), header.outlineFiles());
		damageMiddle(rasterFile(pack));
		try (var resources = new Resources(pack)) {
			assertEquals(header, assertDoesNotThrow(() -> loader.verifyBundleHeader(request.apply(resources)), "the cheap checks open no landmass payload"));
			var refused = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.verifyBundle(request.apply(resources)));
			assertEquals(Reason.CORRUPT, refused.reason(), "the full check reads the damaged raster");
		}
		assertTrue(Files.notExists(root.getParent()), "nothing is written");
	}

	// The full check reports each payload it finishes and every byte it reads, and stops inside a payload once cancelled.
	@Test
	void theFullCheckReportsItsProgressAndStopsInsideAPayloadOnceCancelled() throws Exception {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		Path root = this.scratch.resolve("saves").resolve("New World");
		var loader = WorldFluvialRepositoryLoader.standard();
		try (var resources = new Resources(pack)) {
			var request = new FluvialOverlayRequest(root, resources, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, RealIslandFixture.get().preset);
			var job = new RealisticCreateCheck.Job(RealisticCreateCheckTest.KEY, System.nanoTime());
			loader.verifyBundle(request, job);
			assertEquals(job.outlineFilesTotal(), job.outlineFilesDone());
			assertTrue(job.outlineFilesTotal() > 0);
			assertEquals(1, job.landmassesDone());
			assertEquals(1.0F, job.fraction(), "every payload byte is read");

			long[] read = {0};
			boolean[] cancelled = {false};
			var stopping = new WorldFluvialRepositoryLoader.BundleCheckProgress() {
				long total;

				@Override
				public void started(WorldFluvialRepositoryLoader.BundleHeader header) {
					this.total = header.payloadBytes();
				}

				@Override
				public void bytes(long bytes) {
					read[0] = bytes;
					cancelled[0] = bytes > 0;
				}

				@Override
				public boolean cancelled() {
					return cancelled[0];
				}
			};
			assertThrows(CancellationException.class, () -> loader.verifyBundle(request, stopping), "a cancelled check ends without a verdict");
			assertTrue(read[0] > 0 && read[0] < stopping.total, "it stops inside the payloads: " + read[0] + " of " + stopping.total);
		}
		assertTrue(Files.notExists(root.getParent()), "nothing is written");
	}

	// The whole Create flow over the real loader: Cancel while the payloads are read returns to Create World, a damaged payload is
	// refused with the way back, and neither leaves a world folder.
	@Test
	void aCancelOrARefusalFromThePayloadsLeavesNoWorldFolder() throws IOException {
		Path pack = this.scratch.resolve("pack");
		this.exportCanonicalFixture(pack);
		Path saves = this.scratch.resolve("saves");
		Path root = saves.resolve("New World");
		var loader = WorldFluvialRepositoryLoader.standard();

		var host = new RealisticCreateCheckTest.FakeHost();
		var state = new RealisticCreateCheck.State();
		var resources = new Resources(pack);
		var request = new FluvialOverlayRequest(root, resources, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, RealIslandFixture.get().preset);
		boolean[] interrupted = {false};
		RealisticCreateCheck.proceed(state, RealisticCreateCheckTest.KEY, (progress) -> {
			var job = (RealisticCreateCheck.Job) progress;
			try {
				loader.verifyBundle(request, new WorldFluvialRepositoryLoader.BundleCheckProgress() {
					@Override
					public void started(WorldFluvialRepositoryLoader.BundleHeader header) {
						job.started(header);
					}

					@Override
					public void bytes(long read) {
						job.bytes(read);
						if (!job.cancelled()) {
							// The player presses Cancel on the progress screen while the first payload is read.
							RealisticCreateCheck.cancel(state, job, host);
						}
					}

					@Override
					public boolean cancelled() {
						return job.cancelled();
					}
				});
			} catch (CancellationException stopped) {
				interrupted[0] = job.fraction() < 1.0F;
				throw stopped;
			}
		}, resources, host, System.nanoTime());
		host.runTimers();
		host.runChecks();
		host.runClient();
		assertTrue(interrupted[0], "the check stopped inside the payloads");
		assertEquals(List.of("progress", "create screen"), host.events, "Cancel goes back to Create World and Create is not pressed");
		assertTrue(resources.closed, "the packs are closed after the stop");
		assertTrue(Files.notExists(saves), "a cancelled check leaves no world folder");

		damageMiddle(rasterFile(pack));
		var refusing = new RealisticCreateCheckTest.FakeHost();
		var damaged = new Resources(pack);
		var damagedRequest = new FluvialOverlayRequest(root, damaged, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, RealIslandFixture.get().preset);
		assertFalse(RealisticCreateCheck.proceed(new RealisticCreateCheck.State(), RealisticCreateCheckTest.KEY,
			(progress) -> loader.verifyBundle(damagedRequest, progress), damaged, refusing, System.nanoTime()));
		refusing.runChecks();
		refusing.runClient();
		assertEquals(List.of("refusal"), refusing.events, "a damaged payload is refused and Create is not pressed");
		assertReason(Reason.CORRUPT, true, refusing.refusals.getFirst());
		assertTrue(Files.notExists(saves), "a refused check leaves no world folder");
	}

	private static Map<String, Long> payloadFiles(Path pack) throws IOException {
		Map<String, Long> sizes = new TreeMap<>();
		try (var files = Files.list(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY))) {
			for (Path file : files.toList()) {
				String name = file.getFileName().toString();
				if (name.endsWith(".domain.rtfh") || name.endsWith(".raster.rtfh") || name.endsWith(".vectors.rtfh")) {
					sizes.put(name, Files.size(file));
				}
			}
		}
		return sizes;
	}

	private static Path rasterFile(Path pack) throws IOException {
		try (var files = Files.list(pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY))) {
			return files.filter(file -> file.getFileName().toString().endsWith(".raster.rtfh")).findFirst().orElseThrow();
		}
	}

	private static void damageMiddle(Path file) throws IOException {
		byte[] bytes = Files.readAllBytes(file);
		bytes[bytes.length / 2] ^= 0x5A;
		Files.write(file, bytes);
	}

	// A copy of the pack whose binding names another seed, as an earlier Done for that seed left it.
	private Path olderPackFor(Path pack, Path copy) throws IOException {
		try (var files = Files.walk(pack)) {
			for (Path source : files.toList()) {
				Path target = copy.resolve(pack.relativize(source).toString());
				if (Files.isDirectory(source)) {
					Files.createDirectories(target);
				} else {
					Files.copy(source, target);
				}
			}
		}
		Path binding = copy.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY).resolve(WorldFluvialBinding.FILE_NAME);
		Files.write(binding, changedBindingLong(Files.readAllBytes(binding), BINDING_SEED_OFFSET, WRONG_SEED));
		return copy;
	}

	private static RealisticCreatePreflight.BundleCheck bundle(Path root, ResourceManager resources, Preset preset) {
		return (seed) -> WorldFluvialRepositoryLoader.standard().verifyBundle(new FluvialOverlayRequest(root, resources, WorldFluvialBinding.DIMENSION_ID, seed, preset));
	}

	@ParameterizedTest
	@CsvSource({ "false, '', '', false", "true, '', '', true", "true, level.dat, '', false", "true, level.dat_old, '', false",
		"true, region/r.0.0.mca, '', false", "true, '', level.dat_old, false", "true, '', added, false",
		"true, '', data/reterraforged/hydrology/, true", "true, '', data/reterraforged/other, false" })
	void onlyAProvenNewWorldIsDeletedAndKeptWorldsAreUnlocked(boolean creating, String before, String after, boolean deleted) throws IOException {
		LevelStorageSource saves = this.saves();
		Path root = saves.getLevelPath("world");
		try (var storage = saves.createAccess("world")) {
			writeEntry(root, before);
			Resources resources = new Resources(this.presetPack());
			WorldStem stem = stem(RealIslandFixture.SEED, resources);
			var refusal = FluvialWorldPreflight.check(storage, stem, creating);
			assertReason(Reason.MISSING, creating, refusal);
			writeEntry(root, after);
			FluvialWorldPreflight.closeRefusedWorld(storage, stem, refusal);
			assertTrue(resources.closed);
			assertEquals(deleted, Files.notExists(root));
			if (!deleted) {
				try (var reopened = saves.createAccess("world")) {
					assertEquals(root, reopened.getLevelDirectory().path());
				}
				for (String entry : List.of(before, after)) {
					if (!entry.isEmpty()) {
						assertEquals("original", Files.readString(root.resolve(entry)));
					}
				}
			}
		}
	}

	private static void writeEntry(Path root, String entry) throws IOException {
		if (entry.endsWith("/")) {
			Files.createDirectories(root.resolve(entry));
		} else if (!entry.isEmpty()) {
			Path file = root.resolve(entry);
			Files.createDirectories(file.getParent());
			Files.writeString(file, "original");
		}
	}

	private static Map<Path, ArtifactFingerprint> worldFiles(Path root) throws IOException {
		Map<Path, ArtifactFingerprint> files = new TreeMap<>();
		try (var paths = Files.walk(root)) {
			for (Path path : paths.filter(Files::isRegularFile).toList()) {
				if (!path.equals(root.resolve("session.lock"))) {
					files.put(root.relativize(path), ArtifactFingerprint.hash(Files.readAllBytes(path)));
				}
			}
		}
		return files;
	}

	private static void assertMissingPack(FluvialWorldPreflight.Refusal refusal) {
		assertEquals(FluvialWorldPreflight.Refusal.saved(RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DATAPACK_MISSING,
			RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DATAPACK_MISSING_REMEDY), refusal);
	}

	// A V4 datapack as Done writes it: the preset datapack's REALISTIC inputs in codec form, then the bundle bound to them.
	private StoredFormFiles.Written exportCanonicalFixture(Path pack) throws IOException {
		var fixture = RealIslandFixture.get();
		PresetPackFixture.write(pack, fixture.preset);
		var descriptor = fixtureGeometry.descriptor();
		String domainId = descriptor.id().value();
		var identity = FluvialRepository.Identity.of(fixture.preset, RealIslandFixture.SEED);
		var store = new HydrologyArtifactStore(this.scratch.resolve("prepared"), FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		// Only the transport identity changes here; the preflight still reads the existing solved payload.
		var written = StoredFormFiles.write(store, RealIslandFixture.SEED, identity.inputFingerprint(), identity.settingsFingerprint(), domainId,
			identity.unitsPerNormalized(), ArtifactFingerprint.hashUtf8("real island fixture " + fixture.islandX + "," + fixture.islandZ), fixture.result.stored);
		var island = new WorldFluvialManifest.IslandEntryV3(0, domainId, written.raster().fingerprint(), written.vectors().fingerprint(), written.storedFormHash(),
			fixture.originX, fixture.originZ, fixture.width, fixture.height, fixture.spacing, fixture.box[0], fixture.box[1], fixture.box[2], fixture.box[3],
			true, fixture.riverContinents);
		var manifest = WorldFluvialManifest.V3.create(RealIslandFixture.SEED, identity.inputFingerprint(), identity.settingsFingerprint(),
			new WorldFluvialManifest.IslandEntryV3[] { island });
		store.write(manifest.key(), manifest, new WorldFluvialManifestSerializer.V3(manifest.key(), RealIslandFixture.SEED, identity.inputFingerprint(), identity.settingsFingerprint()));
		var geometryKeys = CanonicalRepositoryFiles.writeGeometry(store, fixtureGeometry);
		WorldFluvialBundleExporter.exportCanonical(pack, store, manifest,
			Map.of(domainId, new CanonicalLandmassFile.Prepared(descriptor, fixture.preset.fluvialErosion().quality.nodeBudget(), geometryKeys)));
		return written;
	}

	// A datapack of an older build: its preset datapack with the bundle that build wrote, without canonical metadata.
	private void exportLegacyFixture(Path pack) throws IOException {
		PresetPackFixture.write(pack, RealIslandFixture.get().preset);
		RepositoryFiles files = RepositoryFiles.write(RealIslandFixture.get(), this.scratch.resolve("prepared"));
		WorldFluvialBundleExporter.export(pack, files.store, files.manifest);
	}

	// The world's preset datapack without a bundle, as a saved REALISTIC world keeps it once its landscape is imported.
	private Path presetPack() throws IOException {
		Path pack = this.scratch.resolve("preset-pack");
		if (!Files.exists(pack)) {
			PresetPackFixture.write(pack, RealIslandFixture.get().preset);
		}
		return pack;
	}

	private LevelStorageSource saves() {
		return LevelStorageSource.createDefault(this.scratch.resolve("saves"));
	}

	// What happened and what to do for a refusal without a version direction or binding mismatch, for a new or a saved world.
	private static void assertReason(Reason expected, boolean creating, FluvialWorldPreflight.Refusal refusal) {
		String[] texts = creating ? switch (expected) {
			case MISSING -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISSING, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISSING_REMEDY };
			case CORRUPT -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_DAMAGED, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_DAMAGED_REMEDY };
			case UNSUPPORTED_VERSION, NOT_INSTALLED -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_UNSUPPORTED,
				RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_VERSION_REMEDY };
			case BOUND_ELSEWHERE -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_IDENTITY, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISMATCH_REMEDY };
			case NOT_ENOUGH_MEMORY -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MEMORY, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MEMORY_REMEDY };
		} : switch (expected) {
			case MISSING, CORRUPT -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_DAMAGED, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE };
			case UNSUPPORTED_VERSION, NOT_INSTALLED -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_UNSUPPORTED,
				RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_UNSUPPORTED_REMEDY };
			case BOUND_ELSEWHERE -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MISMATCH, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE };
			case NOT_ENOUGH_MEMORY -> new String[] { RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MEMORY, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MEMORY_REMEDY };
		};
		assertDetail(refusal, texts[0], texts[1]);
		assertTrue(refusal.suggestedSeed().isEmpty());
	}

	private static FluvialWorldPreflight.Refusal created(String problem, String remedy, boolean deleteNewWorld) {
		return new FluvialWorldPreflight.Refusal(true, Component.translatable(problem), Component.translatable(remedy), deleteNewWorld, OptionalLong.empty());
	}

	private static void assertDamaged(LevelStorageSource.LevelStorageAccess storage, WorldStem stem, String diagnostic) {
		var request = new FluvialOverlayRequest(storage.getLevelPath(LevelResource.ROOT), stem.resourceManager(), WorldFluvialBinding.DIMENSION_ID,
			RealIslandFixture.SEED, RealIslandFixture.get().preset);
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> WorldFluvialRepositoryLoader.standard().verify(request));
		assertEquals(Reason.CORRUPT, failure.reason(), failure::getMessage);
		assertTrue(failure.getMessage().contains(diagnostic), failure::getMessage);
		var refusal = FluvialWorldPreflight.check(storage, stem, false);
		assertFalse(refusal.deleteNewWorld());
		assertReason(Reason.CORRUPT, false, refusal);
	}

	// Where M1 publishes the initialization receipt of a world's Overworld store.
	private static Path receipt(Path worldRoot) {
		Path store = WorldFluvialRepositoryLoader.storeRoot(worldRoot, WorldFluvialBinding.DIMENSION_ID);
		return store.resolveSibling(store.getFileName() + ".initialized");
	}

	// The two paragraphs of a refusal and its title; only the seed remedy repeats the seeds of its problem.
	private static void assertDetail(FluvialWorldPreflight.Refusal refusal, String problem, String remedy, Object... arguments) {
		assertNotNull(refusal);
		var happened = assertInstanceOf(TranslatableContents.class, refusal.problem().getContents());
		assertEquals(problem, happened.getKey());
		assertArrayEquals(arguments, happened.getArgs());
		var todo = assertInstanceOf(TranslatableContents.class, refusal.remedy().getContents());
		assertEquals(remedy, todo.getKey());
		assertArrayEquals(remedy.equals(RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_SEED_REMEDY) ? arguments : new Object[0], todo.getArgs());
		assertTrue(refusal.problem().getSiblings().isEmpty() && refusal.remedy().getSiblings().isEmpty(), "two separate paragraphs");
		assertEquals(Component.translatable(problem.startsWith("reterraforged.gui.fluvial.createRefused.") ? RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_TITLE
			: RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_TITLE), refusal.title());
	}

	private static void assertBindingFailure(FluvialOverlayUnavailableException failure, BindingMismatch mismatch, String diagnostic) {
		assertEquals(Reason.BOUND_ELSEWHERE, failure.reason());
		assertEquals(mismatch, failure.bindingMismatch());
		assertEquals("BOUND_ELSEWHERE: " + diagnostic, failure.getMessage());
	}

	// The v4 binding's seed follows its magic and eight versions.
	private static final int BINDING_SEED_OFFSET = 9 * Integer.BYTES;

	private static byte[] changedBindingLong(byte[] original, int offset, long value) {
		byte[] result = original.clone();
		ByteBuffer.wrap(result).putLong(offset, value);
		int bodyLength = result.length - ArtifactFingerprint.BYTE_LENGTH;
		System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(result, bodyLength)).bytes(), 0, result, bodyLength, ArtifactFingerprint.BYTE_LENGTH);
		return result;
	}

	private static byte[] changedBindingInt(byte[] original, int offset, int value) {
		byte[] result = original.clone();
		ByteBuffer.wrap(result).putInt(offset, value);
		int bodyLength = result.length - ArtifactFingerprint.BYTE_LENGTH;
		System.arraycopy(ArtifactFingerprint.hash(Arrays.copyOf(result, bodyLength)).bytes(), 0, result, bodyLength, ArtifactFingerprint.BYTE_LENGTH);
		return result;
	}

	private static void assertVersionFailure(Path root, WorldStem stem, String message, VersionDirection direction) {
		var request = new FluvialOverlayRequest(root, stem.resourceManager(), WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, RealIslandFixture.get().preset);
		var failure = assertThrows(FluvialOverlayUnavailableException.class, () -> WorldFluvialRepositoryLoader.standard().verify(request));
		assertEquals(Reason.UNSUPPORTED_VERSION, failure.reason(), failure::getMessage);
		assertEquals(direction, failure.versionDirection());
		assertEquals(message, failure.getMessage());
	}

	private static void assertBundleMismatch(LevelStorageSource.LevelStorageAccess storage, Resources resources, Preset preset,
		BindingMismatch.Field mismatch, String detail, String diagnostic) {
		var request = new FluvialOverlayRequest(storage.getLevelPath(LevelResource.ROOT), resources, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, preset);
		assertBindingFailure(assertThrows(FluvialOverlayUnavailableException.class, () -> WorldFluvialRepositoryLoader.standard().verify(request)), mismatch, diagnostic);
		var stem = new WorldStem(resources, null, registries(preset), worldData(RealIslandFixture.SEED));
		assertDetail(FluvialWorldPreflight.check(storage, stem, true), detail, RTFTranslationKeys.GUI_FLUVIAL_CREATE_REFUSED_MISMATCH_REMEDY);
		assertDetail(FluvialWorldPreflight.check(storage, stem, false), RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_MISMATCH, RTFTranslationKeys.GUI_FLUVIAL_LOAD_REFUSED_RESTORE);
	}

	// The world's registries as the integrated server loads them from its datapacks: the preset and its noises.
	private static LayeredRegistryAccess<RegistryLayer> registries(Preset preset) {
		return registries(preset, true);
	}

	private static LayeredRegistryAccess<RegistryLayer> registries(Preset preset, boolean withNoises) {
		MappedRegistry<Preset> presets = new MappedRegistry<>(RTFRegistries.PRESET, Lifecycle.stable());
		MappedRegistry<Noise> noises = new MappedRegistry<>(RTFRegistries.NOISE, Lifecycle.stable());
		if (preset != null) {
			presets.register(Preset.KEY, preset, RegistrationInfo.BUILT_IN);
			if (withNoises) {
				var generated = TestContexts.noise(preset);
				for (var key : PresetPackFixture.TERRAIN_NOISES) {
					noises.register(key, generated.getOrThrow(key).value(), RegistrationInfo.BUILT_IN);
				}
			}
		}
		MappedRegistry<LevelStem> stems = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
		// Preflight only asks whether the Overworld is in the registries, not whether it can be generated.
		stems.register(LevelStem.OVERWORLD, new LevelStem(null, null), RegistrationInfo.BUILT_IN);
		var layers = withNoises ? List.<Registry<?>>of(presets, noises, stems) : List.<Registry<?>>of(presets, stems);
		return new LayeredRegistryAccess<>(List.of(RegistryLayer.WORLDGEN))
			.replaceFrom(RegistryLayer.WORLDGEN, new RegistryAccess.ImmutableRegistryAccess(layers).freeze());
	}

	private static WorldStem stem(long seed, Resources resources) {
		return new WorldStem(resources, null, registries(RealIslandFixture.get().preset), worldData(seed));
	}

	private static PrimaryLevelData worldData(long seed) {
		var settings = new LevelSettings("world", GameType.SURVIVAL, false, Difficulty.NORMAL, false, new GameRules(), WorldDataConfiguration.DEFAULT);
		return new PrimaryLevelData(settings, new WorldOptions(seed, true, false), PrimaryLevelData.SpecialWorldProperty.NONE, Lifecycle.stable());
	}

	private static final class Resources extends MultiPackResourceManager {
		boolean closed;

		Resources(Path pack) {
			super(PackType.SERVER_DATA, pack == null ? List.of() : List.<PackResources>of(new PathPackResources(
				new PackLocationInfo("fixture", Component.literal("fixture"), PackSource.WORLD, Optional.empty()), pack)));
		}

		private Resources(List<PackResources> packs) {
			super(PackType.SERVER_DATA, packs);
		}

		/** The packs bottom first: the last one wins. */
		static Resources of(Path... packs) {
			return new Resources(Arrays.stream(packs).<PackResources>map(pack -> new PathPackResources(new PackLocationInfo("file/" + pack.getFileName(),
				Component.literal(pack.getFileName().toString()), PackSource.WORLD, Optional.empty()), pack)).toList());
		}

		@Override
		public void close() {
			this.closed = true;
			super.close();
		}
	}
}
