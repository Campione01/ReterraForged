package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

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
import net.minecraft.server.RegistryLayer;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialBundle;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResultIdentity;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.Presets;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

/** Done for REALISTIC presets: the transaction on real files with a fake create-world screen, and the routing of every other Done. */
class RealisticPublicationTest {
	static final long SEED = -7_000_000_000L;
	Path directory;
	FakeHost host;
	RealisticPublication publication;

	@BeforeEach
	void setUp() throws IOException {
		this.directory = Files.createTempDirectory("rtf-realistic-publication-");
		this.host = new FakeHost(this.directory);
		this.publication = new RealisticPublication(Runnable::run, Runnable::run);
	}

	@AfterEach
	void tearDown() throws IOException {
		try (Stream<Path> walk = Files.walk(this.directory)) {
			for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
				Files.deleteIfExists(path);
			}
		}
	}

	@Test
	void aPresetWithRealisticOffKeepsApplyPresetAndNothingElse() {
		Preset flat = Presets.makeRTFDefault();
		List<String> calls = new ArrayList<>();
		assertTrue(DoneRouting.done(flat, () -> calls.add("applyPreset"), failure -> calls.add("failed"), () -> {
			calls.add("realistic");
			return false;
		}), "the editor closes as before");
		assertEquals(List.of("applyPreset"), calls);

		assertFalse(DoneRouting.done(flat, () -> {
			throw new IOException("export failed");
		}, failure -> calls.add("failed: " + failure.getMessage()), () -> {
			calls.add("realistic");
			return false;
		}), "a failed applyPreset keeps the editor open, so Done saves nothing");
		assertFalse(DoneRouting.done(flat, () -> {
			throw new IllegalStateException("reload refused");
		}, failure -> calls.add("failed: " + failure.getMessage()), () -> {
			calls.add("realistic");
			return false;
		}));
		assertEquals(List.of("applyPreset", "failed: export failed", "failed: reload refused"), calls);

		Preset realistic = Presets.makeRTFDefault();
		realistic.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		assertFalse(DoneRouting.done(realistic, () -> calls.add("applyPreset"), failure -> calls.add("failed"), () -> {
			calls.add("realistic");
			return false;
		}));
		assertEquals(List.of("applyPreset", "failed: export failed", "failed: reload refused", "realistic"), calls,
			"REALISTIC goes through the transaction only");
	}

	@Test
	void withoutACurrentResultNothingIsWritten() {
		this.publication.publish(this.host, null, SEED);
		assertEquals(DatapackPublicationTransaction.State.FAILED, this.publication.transaction().state());
		assertTrue(this.host.notReady, "the editor shows the 'press Start' message");
		assertFalse(Files.exists(this.output()));
		assertEquals(0, this.host.presetWrites);
		assertNull(this.host.seed);
	}

	@Test
	void aSuccessfulPublicationWritesThePresetAndBundleAndClosesOnlyAfterTheReload() throws IOException {
		Files.writeString(this.output(), "previous");
		this.publication.publish(this.host, result(FluvialBundle.File.ofBytes("binding.bin", bytes("B")), FluvialBundle.File.ofBytes("island-0/raster.zst", bytes("R"))), SEED);
		assertEquals(DatapackPublicationTransaction.State.APPLYING, this.publication.transaction().state());
		assertFalse(this.host.forced, "a newly added pack goes through tryApplyNewDataPacks");
		assertTrue(this.host.selected.contains(RealisticPublication.PACK_ID));
		assertEquals(Set.of("pack.mcmeta", "data/reterraforged/presets/preset.json", "data/reterraforged/fluvial_bundle/binding.bin", "data/reterraforged/fluvial_bundle/island-0/raster.zst"), entries(this.output()));
		assertFalse(this.host.closed, "not closed before the reload");
		assertEquals(1, this.backups(), "the previous zip is kept until the reload succeeded");

		this.host.completion.accept(null);
		assertEquals(DatapackPublicationTransaction.State.SUCCEEDED, this.publication.transaction().state());
		assertTrue(this.host.closed);
		assertEquals(0, this.backups());
		assertEquals(SEED, this.host.seed, "the computed seed goes into the seed box");
		assertEquals(0, this.leftovers(), "no staged file or temporary directory is left");
	}

	@Test
	void committedDoneUpdatesTheExistingSeedBoxAndStateBeforeClosing() {
		var host = new SeedUiHost(this.directory);
		long seed = Long.MIN_VALUE;
		this.publication.publish(host, result(seed, () -> List.of(FluvialBundle.File.ofBytes("binding.bin", bytes("B")))), seed);
		assertEquals(DatapackPublicationTransaction.State.APPLYING, this.publication.transaction().state());
		assertEquals("old seed words", host.state.getSeed());
		assertEquals("old seed words", host.seedBox.getValue());
		assertFalse(host.closed);

		host.completion.accept(null);
		assertEquals(DatapackPublicationTransaction.State.SUCCEEDED, this.publication.transaction().state());
		assertEquals("-9223372036854775808", host.seedBox.getValue());
		assertEquals(host.seedBox.getValue(), host.state.getSeed());
		assertEquals(seed, WorldOptions.parseSeed(host.state.getSeed()).orElseThrow());
		assertEquals("name", host.nameBox.getValue(), "other edit boxes are not seed fields");
		assertTrue(host.closed);
	}

	@Test
	void refusedFailedAndFlatDoneDoNotRewriteTheSeedBoxOrState() {
		var host = new SeedUiHost(this.directory);
		var result = result(FluvialBundle.File.ofBytes("binding.bin", bytes("B")));
		this.publication.publish(host, result, SEED + 1);
		assertTrue(host.notReady, "a result for another seed is not current");
		assertEquals(0, host.presetWrites);
		assertNull(host.completion);

		this.publication.publish(host, result, SEED);
		host.completion.accept(new IOException("fixture reload failure"));
		assertEquals(DatapackPublicationTransaction.State.FAILED, this.publication.transaction().state());
		assertEquals("old seed words", host.state.getSeed());
		assertEquals("old seed words", host.seedBox.getValue());
		assertFalse(host.closed);

		Preset flat = Presets.makeRTFDefault();
		assertTrue(DoneRouting.done(flat, () -> {}, failure -> {
			throw new AssertionError("FLAT Done failed", failure);
		}, () -> {
			throw new AssertionError("FLAT Done must not publish a REALISTIC result or rewrite the seed");
		}));
		assertEquals("old seed words", host.state.getSeed());
		assertEquals("old seed words", host.seedBox.getValue());
	}

	@Test
	void anAlreadySelectedPackIsReloadedExplicitly() {
		this.host.selected.add(RealisticPublication.PACK_ID);
		this.publication.publish(this.host, result(FluvialBundle.File.ofBytes("binding.bin", bytes("B"))), SEED);
		assertEquals(DatapackPublicationTransaction.State.APPLYING, this.publication.transaction().state());
		assertTrue(this.host.forced, "tryApplyNewDataPacks would skip an unchanged selection");
	}

	@Test
	void aPackWrittenASecondTimeIsKnownToNeedAReload() throws IOException {
		var packs = this.host.packs();
		assertFalse(packs.selectWritten(RealisticPublication.PACK_ID), "a new pack changes the selection");
		assertTrue(packs.selectWritten(RealisticPublication.PACK_ID), "the same selection holds another file");
		this.host.selected.clear();
		this.host.rejectPack = true;
		assertThrows(IOException.class, () -> packs.selectWritten(RealisticPublication.PACK_ID));
	}

	@Test
	void anUnsupportedAtomicInstallLeavesThePreviousPackIntact() throws IOException {
		Files.writeString(this.output(), "previous");
		try (var archive = FileSystems.newFileSystem(this.directory.resolve("staging.zip"), Map.of("create", "true"))) {
			Path staged = archive.getPath("/preset.zip");
			Files.writeString(staged, "replacement");
			assertThrows(AtomicMoveNotSupportedException.class, () -> DatapackZipPublication.install(staged, this.output()));
			assertEquals("previous", Files.readString(this.output()));
			assertEquals("replacement", Files.readString(staged));
			assertEquals(0, this.backups());
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void failedReadOnlyInstallsPreserveTheTargetAndLeaveNoBackups() throws IOException {
		Path output = Files.writeString(this.output(), "previous");
		Files.setAttribute(output, "dos:readonly", true);
		try {
			for (int attempt = 0; attempt < 2; attempt++) {
				Path staged = Files.writeString(DatapackZipPublication.stagedPath(output), "replacement");
				assertThrows(IOException.class, () -> DatapackZipPublication.install(staged, output));
				assertEquals("previous", Files.readString(output));
				assertTrue(Files.readAttributes(output, DosFileAttributes.class).isReadOnly());
				assertEquals("replacement", Files.readString(staged));
				assertEquals(0, this.backups(), "failed installation must remove its backup");
			}
		} finally {
			// Let the fixture cleanup work even when the regression leaves a read-only backup.
			String backupPrefix = "." + output.getFileName() + ".backup-";
			try (var paths = Files.list(this.directory)) {
				for (Path file : paths.filter(path -> path.equals(output) || path.getFileName().toString().startsWith(backupPrefix)).toList()) {
					Files.setAttribute(file, "dos:readonly", false);
				}
			}
		}
	}

	@Test
	void aFailedReloadRestoresThePreviousPackAndSelectionAndKeepsTheEditor() throws IOException {
		Files.writeString(this.output(), "previous");
		this.host.selected.add("vanilla");
		this.publication.publish(this.host, result(FluvialBundle.File.ofBytes("binding.bin", bytes("B"))), SEED);
		this.host.completion.accept(new IllegalStateException("fixture reload failure"));
		assertEquals(DatapackPublicationTransaction.State.FAILED, this.publication.transaction().state());
		assertTrue(this.publication.transaction().error().contains("fixture reload failure"));
		assertEquals("previous", Files.readString(this.output()));
		assertEquals(List.of("vanilla"), this.host.selected);
		assertFalse(this.host.closed);
		assertEquals("fixture reload failure", this.host.failure);
		assertNull(this.host.seed);
		assertEquals(0, this.backups());
	}

	@Test
	void aRejectedSelectionRollsBackBeforeAnyReload() throws IOException {
		this.host.rejectPack = true;
		this.publication.publish(this.host, result(FluvialBundle.File.ofBytes("binding.bin", bytes("B"))), SEED);
		assertEquals(DatapackPublicationTransaction.State.FAILED, this.publication.transaction().state());
		assertTrue(this.publication.transaction().error().contains("could not be selected"));
		assertNull(this.host.completion, "nothing was applied");
		assertFalse(Files.exists(this.output()), "a first publication leaves no zip behind");
	}

	@Test
	void anExportFailureOrABadBundleWritesNothing() throws IOException {
		Files.writeString(this.output(), "previous");
		this.host.failPresetWrite = true;
		this.publication.publish(this.host, result(FluvialBundle.File.ofBytes("binding.bin", bytes("B"))), SEED);
		assertEquals(DatapackPublicationTransaction.State.FAILED, this.publication.transaction().state());
		assertTrue(this.publication.transaction().error().contains("fixture datagen failure"));
		assertEquals("previous", Files.readString(this.output()));
		assertEquals(0, this.leftovers());

		for (String bad : List.of("../escape.bin", "/absolute.bin", "a//b.bin", "a\\b.bin", "c:x.bin", "dir/")) {
			RealisticPublication fresh = new RealisticPublication(Runnable::run, Runnable::run);
			FakeHost host = new FakeHost(this.directory);
			fresh.publish(host, result(FluvialBundle.File.ofBytes(bad, bytes("X"))), SEED);
			assertEquals(DatapackPublicationTransaction.State.FAILED, fresh.transaction().state(), bad);
			assertEquals("previous", Files.readString(this.output()), bad);
		}
		RealisticPublication duplicate = new RealisticPublication(Runnable::run, Runnable::run);
		duplicate.publish(new FakeHost(this.directory), result(FluvialBundle.File.ofBytes("a.bin", bytes("1")), FluvialBundle.File.ofBytes("a.bin", bytes("2"))), SEED);
		assertEquals(DatapackPublicationTransaction.State.FAILED, duplicate.transaction().state());
		assertEquals(0, this.leftovers());
	}

	@Test
	void theBundlesOwnCheckCanStopThePublication() throws IOException {
		FluvialBundle refusing = new FluvialBundle() {
			@Override
			public List<File> files() {
				return List.of(File.ofBytes("binding.bin", bytes("B")));
			}

			@Override
			public void verify(Path zip) throws IOException {
				throw new IOException("binding does not match");
			}
		};
		this.publication.publish(this.host, result(refusing), SEED);
		assertEquals(DatapackPublicationTransaction.State.FAILED, this.publication.transaction().state());
		assertTrue(this.publication.transaction().error().contains("binding does not match"));
		assertFalse(Files.exists(this.output()));
	}

	// The service writes the bundle itself through export; whatever it writes beside its directory or over the preset is refused.
	@Test
	void aBundleThatWritesOutsideItsDirectoryOrOverThePresetIsRefused() throws IOException {
		Files.writeString(this.output(), "previous");
		for (String stray : List.of("data/minecraft/stray.json", "pack.mcmeta", "data/reterraforged/fluvial_bundle")) {
			FluvialBundle writing = new FluvialBundle() {
				@Override
				public List<File> files() {
					return List.of();
				}

				@Override
				public void export(Path datapackRoot) throws IOException {
					Path bundle = datapackRoot.resolve(RealisticPublication.BUNDLE_DIRECTORY + "binding.bin");
					Files.createDirectories(bundle.getParent());
					Files.writeString(bundle, "B");
					Path target = datapackRoot.resolve(stray);
					if (!Files.isDirectory(target)) {
						Files.createDirectories(target.getParent());
						Files.writeString(target, "stray");
					}
				}
			};
			RealisticPublication fresh = new RealisticPublication(Runnable::run, Runnable::run);
			FakeHost host = new FakeHost(this.directory);
			fresh.publish(host, result(writing), SEED);
			boolean refused = !stray.startsWith(RealisticPublication.BUNDLE_DIRECTORY.substring(0, RealisticPublication.BUNDLE_DIRECTORY.length() - 1));
			assertEquals(refused ? DatapackPublicationTransaction.State.FAILED : DatapackPublicationTransaction.State.APPLYING, fresh.transaction().state(), stray);
			if (refused) {
				assertEquals("previous", Files.readString(this.output()), stray);
				assertEquals(0, this.leftovers(), stray);
			}
		}
	}

	@Test
	void bundlePathsStayInsideTheBundleDirectory() throws IOException {
		assertEquals("island-0/raster.zst", RealisticPublication.checkedPath("island-0/raster.zst"));
		for (String bad : List.of("", ".", "..", "a/../b", "./a")) {
			assertThrows(IOException.class, () -> RealisticPublication.checkedPath(bad), bad);
		}
	}

	Path output() {
		return this.directory.resolve(RealisticPublication.PACK_FILE);
	}

	long backups() throws IOException {
		try (Stream<Path> list = Files.list(this.directory)) {
			return list.filter((path) -> path.getFileName().toString().contains(".backup-")).count();
		}
	}

	long leftovers() throws IOException {
		try (Stream<Path> list = Files.list(this.directory)) {
			return list.filter((path) -> path.getFileName().toString().contains(".staged-")).count();
		}
	}

	static Set<String> entries(Path zip) throws IOException {
		Set<String> names = new TreeSet<>();
		try (ZipFile file = new ZipFile(zip.toFile())) {
			file.stream().forEach((entry) -> names.add(entry.getName()));
		}
		return names;
	}

	static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.UTF_8);
	}

	static FluvialResult result(FluvialBundle.File... files) {
		List<FluvialBundle.File> list = List.of(files);
		return result(() -> list);
	}

	static FluvialResult result(FluvialBundle bundle) {
		return result(SEED, bundle);
	}

	private static FluvialResult result(long seed, FluvialBundle bundle) {
		return new FluvialResult() {
			@Override
			public FluvialResultIdentity identity() {
				return new FluvialResultIdentity("manifest", "hash", seed, "input", "settings");
			}

			@Override
			public boolean ownsAnchor(int x, int z) {
				return true;
			}

			@Override
			public FluvialOverlay overlay() {
				return null;
			}

			@Override
			public FluvialBundle bundle() {
				return bundle;
			}

			@Override
			public void release() {
			}
		};
	}

	private static final class SeedUiHost extends FakeHost {
		final WorldCreationUiState state;
		final EditBox nameBox = new EditBox(null, 308, 20, Component.translatable("selectWorld.enterName"));
		final EditBox seedBox = new EditBox(null, 308, 20, Component.translatable("selectWorld.enterSeed"));
		final TabNavigationBar tabs;

		SeedUiHost(Path directory) {
			super(directory);
			TestContexts.bootstrapMinecraft();
			var overworld = new LevelStem(null, null);
			var dimensions = new WorldDimensions(Map.of(LevelStem.OVERWORLD, overworld));
			var presets = new MappedRegistry<WorldPreset>(Registries.WORLD_PRESET, Lifecycle.stable());
			presets.register(WorldPresets.NORMAL, new WorldPreset(dimensions.dimensions()), RegistrationInfo.BUILT_IN);
			var stems = new MappedRegistry<LevelStem>(Registries.LEVEL_STEM, Lifecycle.stable());
			stems.register(LevelStem.OVERWORLD, overworld, RegistrationInfo.BUILT_IN);
			var registries = RegistryLayer.createRegistryAccess()
				.replaceFrom(RegistryLayer.WORLDGEN, new RegistryAccess.ImmutableRegistryAccess(List.of(presets, stems)).freeze());
			var settings = new WorldCreationContext(new WorldOptions(0, true, false), stems, dimensions, registries, null, WorldDataConfiguration.DEFAULT);
			this.state = new WorldCreationUiState(directory, settings, Optional.of(WorldPresets.NORMAL), OptionalLong.empty());
			this.state.setSeed("old seed words");
			this.nameBox.setValue("name");
			this.seedBox.setValue(this.state.getSeed());
			this.seedBox.setResponder(value -> this.state.setSeed(this.seedBox.getValue()));
			this.tabs = TabNavigationBar.builder(new TabManager(widget -> {}, widget -> {}), 640)
				.addTabs(tab(this.nameBox), tab(this.seedBox)).build();
			this.tabs.selectTab(0, false);
		}

		@Override
		public void writeSeed(long seed) {
			PresetConfigScreen.writePublishedSeed(this.state, List.of(this.tabs), seed);
			super.writeSeed(seed);
		}

		// The editor closes only once the published seed is in the seed box and the model.
		@Override
		public void close() {
			assertEquals(this.seed, this.state.getSettings().options().seed());
			assertEquals(Long.toString(this.seed), this.seedBox.getValue());
			super.close();
		}

		private static Tab tab(EditBox field) {
			return new Tab() {
				@Override
				public Component getTabTitle() { return field.getMessage(); }

				@Override
				public void visitChildren(Consumer<AbstractWidget> visitor) { visitor.accept(field); }

				@Override
				public void doLayout(ScreenRectangle bounds) {}
			};
		}
	}

	static class FakeHost implements RealisticPublication.Host, RealisticPublication.PackSelection {
		final Path directory;
		final List<String> selected = new ArrayList<>();
		boolean rejectPack;
		boolean failPresetWrite;
		int presetWrites;
		boolean forced;
		Consumer<Throwable> completion;
		Long seed;
		boolean closed;
		boolean notReady;
		String failure;

		FakeHost(Path directory) {
			this.directory = directory;
		}

		@Override
		public Path datapackDirectory() {
			return this.directory;
		}

		@Override
		public RealisticPublication.PackSelection packs() {
			return this;
		}

		@Override
		public void writePresetDatapack(Path directory) throws IOException {
			this.presetWrites++;
			if (this.failPresetWrite) {
				throw new IOException("fixture datagen failure");
			}
			Files.createDirectories(directory.resolve("data/reterraforged/presets"));
			Files.writeString(directory.resolve("pack.mcmeta"), "{}");
			Files.writeString(directory.resolve("data/reterraforged/presets/preset.json"), "{}");
		}

		@Override
		public void apply(boolean forceReload, Consumer<Throwable> completion) {
			this.forced = forceReload;
			this.completion = completion;
		}

		@Override
		public void writeSeed(long seed) {
			this.seed = seed;
		}

		@Override
		public void showFailure(String message, boolean notReady) {
			this.failure = message;
			this.notReady = notReady;
		}

		@Override
		public void close() {
			this.closed = true;
		}

		@Override
		public void reload() {
		}

		@Override
		public Collection<String> selected() {
			return List.copyOf(this.selected);
		}

		@Override
		public boolean add(String id) {
			if (this.rejectPack || this.selected.contains(id)) {
				return false;
			}
			return this.selected.add(id);
		}

		@Override
		public void select(Collection<String> ids) {
			this.selected.clear();
			this.selected.addAll(ids);
		}
	}
}
