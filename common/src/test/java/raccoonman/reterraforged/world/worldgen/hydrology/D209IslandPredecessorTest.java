package raccoonman.reterraforged.world.worldgen.hydrology;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.IslandGenerationMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.WorldRecord;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;

class D209IslandPredecessorTest {
	private static final long SEED = 42L;
	@TempDir Path scratch;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@ParameterizedTest
	@EnumSource(value = IslandGenerationMode.class, names = {"LEGACY", "ENHANCED"})
	void enabledEnhancedRefusesEitherPredecessorProjectionWithoutMigration(IslandGenerationMode oldMode) throws Exception {
		assertPredecessorRefused(preset(IslandGenerationMode.ENHANCED), oldMode);
	}

	@Test
	void explicitLegacyDoesNotAdoptAStoreThatWasEnhanced() throws Exception {
		assertPredecessorRefused(preset(IslandGenerationMode.LEGACY), IslandGenerationMode.ENHANCED);
	}

	@Test
	void disabledModesShareTheEffectiveFingerprintButKeepBothHistoricalProjections() {
		Preset legacy = preset(IslandGenerationMode.LEGACY);
		legacy.island().enableArchipelago = false;
		Preset enhanced = legacy.copy();
		enhanced.island().generationMode = IslandGenerationMode.ENHANCED;
		assertEquals(FluvialInputFingerprint.from(legacy), FluvialInputFingerprint.from(enhanced));
		assertEquals(IslandDomainFingerprint.from(legacy), IslandDomainFingerprint.from(enhanced));
		assertNotEquals(FluvialInputFingerprint.legacyFrom(legacy), FluvialInputFingerprint.legacyFrom(enhanced));
		assertNotEquals(IslandDomainFingerprint.legacyFrom(legacy), IslandDomainFingerprint.legacyFrom(enhanced));
		assertEquals(FluvialInputFingerprint.legacyFrom(legacy),
			FluvialInputFingerprint.legacyFrom(enhanced, IslandGenerationMode.LEGACY));
	}

	private void assertPredecessorRefused(Preset current, IslandGenerationMode oldMode) throws Exception {
		Path record = oldStore(current, oldMode);
		byte[] before = Files.readAllBytes(record);
		List<Path> paths = worldPaths();
		var loader = new WorldFluvialRepositoryLoader(request -> {
			throw new AssertionError("An existing predecessor must be refused before consulting a datapack");
		}, 2, ignored -> {}, ignored -> {});
		var request = new FluvialOverlayRequest(this.scratch, null, WorldFluvialBinding.DIMENSION_ID, SEED, current);
		var verify = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.verify(request));
		var opening = assertThrows(FluvialOverlayUnavailableException.class, () -> loader.open(request));
		for (var refusal : List.of(verify, opening)) {
			assertEquals(Reason.UNSUPPORTED_VERSION, refusal.reason(), "store version precedes island projection identity");
			assertEquals(VersionDirection.OLDER, refusal.versionDirection(), "the predecessor is an older store");
		}
		assertEquals(paths, worldPaths(), "refusal must leave the world tree intact");
		assertArrayEquals(before, Files.readAllBytes(record), "refusal must preserve the predecessor record");
	}

	private List<Path> worldPaths() throws IOException {
		try (var paths = Files.walk(this.scratch)) {
			return paths.sorted().toList();
		}
	}

	private Path oldStore(Preset current, IslandGenerationMode oldMode) throws IOException {
		var identity = FluvialRepository.Identity.of(current, SEED);
		var bytes = new ByteArrayOutputStream();
		try (var record = new DataOutputStream(bytes)) {
			record.writeInt(0x52544657);
			record.writeInt(2); // Flat world record before M1.
			record.writeInt(4); // Predecessor store layout.
			record.writeInt(1); // Expression version.
			record.writeLong(SEED);
			record.writeUTF(WorldFluvialBinding.DIMENSION_ID);
			record.write(FluvialInputFingerprint.legacyFrom(current, oldMode).bytes());
			record.write(identity.settingsFingerprint().bytes());
			record.writeByte(1); // Follows exploration.
			record.writeInt(1); // Budget rule.
			record.writeInt(1); // Sea ring rule.
			record.writeInt(7); // Canonical world rule.
			record.writeInt(current.fluvialErosion().quality.nodeBudget());
			record.writeShort(0); // No seeded entries.
			record.write(ArtifactFingerprint.hash(bytes.toByteArray()).bytes());
		}
		Path root = WorldFluvialRepositoryLoader.storeRoot(this.scratch, WorldFluvialBinding.DIMENSION_ID);
		Path layout = Files.createDirectories(root.resolve("v4"));
		return Files.write(layout.resolve(WorldRecord.FILE_NAME), bytes.toByteArray());
	}

	private static Preset preset(IslandGenerationMode mode) {
		Preset preset = TestContexts.preset();
		preset.island().enableArchipelago = true;
		preset.island().generationMode = mode;
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		return preset;
	}
}
