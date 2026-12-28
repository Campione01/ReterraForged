package raccoonman.reterraforged.client.gui.screen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.world.level.DataPackConfig;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.storage.PrimaryLevelData;
import net.minecraft.world.level.validation.DirectoryValidator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.DatapackApplicationBridge;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetConfigScreen;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.BindingMismatch;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.BundleHeader;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * The REALISTIC check of a world being created, run when Create is pressed: the Create World screen still holds every setting and
 * nothing has been written. Vanilla removes the screen's temporary datapacks once it creates the world folder, so a refusal after
 * that point could not go back to the screen. The packs are chosen as the world load will choose them, and the binding of the
 * pack that wins there alone decides. The checks that need no landmass payload run here; the payloads are read by
 * {@link RealisticCreateCheck} off the client thread. The import itself still happens when the world loads.
 */
public final class RealisticCreatePreflight {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private RealisticCreatePreflight() {
	}

	public sealed interface Outcome permits Proceed, AdoptSeed, Refuse {
	}

	public record Proceed() implements Outcome {
	}

	/** The seed field was blank, so the world takes the seed the selected datapack's landscape was calculated for. */
	public record AdoptSeed(long seed) implements Outcome {
	}

	public record Refuse(FluvialWorldPreflight.Refusal refusal) implements Outcome {
	}

	@FunctionalInterface
	public interface BundleCheck {
		void verify(long seed) throws FluvialOverlayUnavailableException;
	}

	/** A blank seed field would give the world a random seed; it takes the selected datapack's seed instead of being refused. */
	public static Outcome decide(boolean seedBlank, long seed, BundleCheck check) {
		try {
			check.verify(seed);
			return new Proceed();
		} catch (FluvialOverlayUnavailableException failure) {
			if (seedBlank && failure.bindingMismatch() instanceof BindingMismatch.Seed mismatch) {
				try {
					check.verify(mismatch.preparedSeed());
					return new AdoptSeed(mismatch.preparedSeed());
				} catch (FluvialOverlayUnavailableException other) {
					return refuse(other);
				}
			}
			return refuse(failure);
		}
	}

	private static Outcome refuse(FluvialOverlayUnavailableException failure) {
		LOGGER.warn("REALISTIC landscape check refused the world being created", failure);
		return new Refuse(FluvialWorldPreflight.Realistic.refusal(failure, true, false));
	}

	/** Puts {@code seed} into the Create World screen's seed field and model, then shows the screen again. */
	public static void useSeed(WorldCreationUiState state, List<? extends GuiEventListener> screenChildren, long seed, Runnable reopen) {
		PresetConfigScreen.writePublishedSeed(state, screenChildren, seed);
		reopen.run();
	}

	/**
	 * Whether vanilla may create the world now. A refusal is shown with its ways back to this screen; a pack whose payloads have
	 * not been read for these settings starts that check, which presses Create again when it passes.
	 */
	public static boolean allowsCreate(CreateWorldScreen screen) {
		Minecraft minecraft = Minecraft.getInstance();
		DatapackApplicationBridge bridge = (DatapackApplicationBridge) screen;
		RealisticCreateCheck.State state = bridge.reterraforged$createCheck();
		if (state.checking()) {
			return false;
		}
		long pressed = System.nanoTime();
		WorldCreationUiState ui = screen.getUiState();
		WorldCreationContext settings = ui.getSettings();
		RegistryAccess registries = settings.worldgenLoadContext();
		Preset preset = registries.lookup(RTFRegistries.PRESET).flatMap(presets -> presets.get(Preset.KEY)).map(holder -> holder.value()).orElse(null);
		if (preset == null || preset.rivers().hydrologyMode != HydrologyMode.REALISTIC
			|| !settings.selectedDimensions().dimensions().containsKey(LevelStem.OVERWORLD)) {
			return true;
		}
		HolderGetter<Noise> noises = registries.lookup(RTFRegistries.NOISE).<HolderGetter<Noise>>map(lookup -> lookup).orElse(null);
		FreshWorldImport.clearPending();
		Path worldRoot = minecraft.getLevelSource().getBaseDir().resolve(ui.getTargetFolder());
		Path folder = bridge.reterraforged$tempDataPackDir();
		LoadedPacks packs;
		try {
			packs = LoadedPacks.open(folder, minecraft.getLevelSource().getWorldDirValidator(), levelConfiguration(settings));
		} catch (IOException | RuntimeException unreadable) {
			// The packs the world will load cannot be read here; the check when the world loads decides instead.
			LOGGER.warn("Could not read the datapacks of the world being created; the REALISTIC check runs when it loads", unreadable);
			return true;
		}
		boolean handedOver = false;
		try {
			List<String> files = folderFiles(folder);
			WorldFluvialRepositoryLoader loader = WorldFluvialRepositoryLoader.standard();
			BundleHeader[] header = new BundleHeader[1];
			long seed = settings.options().seed();
			Outcome outcome = decide(WorldOptions.parseSeed(ui.getSeed()).isEmpty(), seed,
				(candidate) -> header[0] = loader.verifyBundleHeader(request(worldRoot, packs, candidate, preset, noises)));
			switch (outcome) {
				case Refuse refuse -> {
					showRefusal(minecraft, screen, refuse.refusal());
					return false;
				}
				case AdoptSeed adopt -> {
					PresetConfigScreen.writePublishedSeed(ui, screen.children(), adopt.seed());
					seed = adopt.seed();
				}
				case Proceed proceed -> {
				}
			}
			long checked = seed;
			var key = new RealisticCreateCheck.Key(packs.packs(), files, header[0].binding(), checked);
			handedOver = true;
			boolean allowed = RealisticCreateCheck.proceed(state, key,
				job -> job.proof = loader.verifyForCreate(request(worldRoot, packs, checked, preset, noises), job),
				packs, new ScreenHost(minecraft, screen, state, ui.getSettings()), pressed);
			if (allowed) FreshWorldImport.offer(worldRoot, state.takeProof());
			return allowed;
		} catch (IOException | RuntimeException unreadable) {
			LOGGER.warn("Could not read the datapacks of the world being created; the REALISTIC check runs when it loads", unreadable);
			return true;
		} finally {
			if (!handedOver) {
				packs.close();
			}
		}
	}

	private static FluvialOverlayRequest request(Path worldRoot, LoadedPacks packs, long seed, Preset preset, @Nullable HolderGetter<Noise> noises) {
		return new FluvialOverlayRequest(worldRoot, packs.resources(), WorldFluvialBinding.DIMENSION_ID, seed, preset, noises);
	}

	static void showRefusal(Minecraft minecraft, CreateWorldScreen screen, FluvialWorldPreflight.Refusal refusal) {
		Runnable back = () -> minecraft.setScreen(screen);
		minecraft.setScreen(new RealisticRefusalScreen(refusal, RealisticRefusalScreen.choices(refusal, back,
			(seed) -> useSeed(screen.getUiState(), screen.children(), seed, back))));
	}

	/** The files of the screen's datapack folder, which Create copies into the world, with their sizes and modification times. */
	static List<String> folderFiles(@Nullable Path folder) throws IOException {
		if (folder == null || !Files.isDirectory(folder)) {
			return List.of();
		}
		List<String> listed = new ArrayList<>();
		try (Stream<Path> walk = Files.walk(folder)) {
			for (Path file : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
				listed.add(folder.relativize(file).toString().replace('\\', '/') + " " + Files.size(file) + " " + Files.getLastModifiedTime(file).toMillis());
			}
		}
		Collections.sort(listed);
		return List.copyOf(listed);
	}

	/** Whether the screen still has the settings a check was made for. The game replaces them with every other seed, world type and datapack. */
	static boolean stillCurrent(WorldCreationContext checked, WorldCreationUiState state) {
		return state.getSettings() == checked;
	}

	/** The Create World screen as the full check's host: the check runs on a thread of its own and reports on the client thread. */
	private record ScreenHost(Minecraft minecraft, CreateWorldScreen screen, RealisticCreateCheck.State state, WorldCreationContext checked) implements RealisticCreateCheck.Host {
		@Override
		public void later(long delayMillis, Runnable task) {
			CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS, this.minecraft).execute(task);
		}

		@Override
		public void onClientThread(Runnable task) {
			this.minecraft.execute(task);
		}

		@Override
		public void offClientThread(Runnable task) {
			Thread thread = new Thread(task, "ReTerraForged Create check");
			thread.setDaemon(true);
			thread.start();
		}

		@Override
		public boolean waiting(RealisticCreateCheck.Job job) {
			return this.minecraft.screen == this.screen || this.minecraft.screen instanceof RealisticCreateCheckScreen progress && progress.job() == job;
		}

		@Override
		public void showProgress(RealisticCreateCheck.Job job) {
			this.minecraft.setScreen(new RealisticCreateCheckScreen(job, () -> RealisticCreateCheck.cancel(this.state, job, this)));
		}

		@Override
		public void showCreate() {
			if (this.minecraft.screen != this.screen) {
				this.minecraft.setScreen(this.screen);
			}
		}

		@Override
		public void showRefusal(FluvialWorldPreflight.Refusal refusal) {
			RealisticCreatePreflight.showRefusal(this.minecraft, this.screen, refusal);
		}

		@Override
		public void create() {
			// Other settings may need no check at all, so Create would make a world nobody has asked for.
			if (stillCurrent(this.checked, this.screen.getUiState())) ((DatapackApplicationBridge) this.screen).reterraforged$create();
			else LOGGER.info("Create was not pressed again: the settings changed while the datapack was checked");
		}
	}

	/** The configuration the level is created with: a debug world gets the default packs, as CreateWorldScreen gives it. */
	static WorldDataConfiguration levelConfiguration(WorldCreationContext settings) {
		boolean debug = settings.selectedDimensions().bake(settings.datapackDimensions()).specialWorldProperty() == PrimaryLevelData.SpecialWorldProperty.DEBUG;
		return debug ? WorldDataConfiguration.DEFAULT : settings.dataConfiguration();
	}

	/**
	 * The resources of the packs the world will load, chosen as WorldLoader.PackConfig chooses them when the world is created:
	 * from a fresh repository, a pack the configuration neither enables nor disables can be enabled automatically, and one whose
	 * features are not enabled is dropped. The configuration is copied, since the load adds the mod packs to the one it is given.
	 */
	public static CloseableResourceManager loadedPacks(PackRepository fresh, WorldDataConfiguration configuration) {
		DataPackConfig packs = configuration.dataPacks();
		WorldDataConfiguration copy = new WorldDataConfiguration(new DataPackConfig(packs.getEnabled(), packs.getDisabled()), configuration.enabledFeatures());
		return new WorldLoader.PackConfig(fresh, copy, false, false).createResourceManager().getSecond();
	}

	/** The loaded packs of a world being created, in load order; an empty folder of its own stands in when the screen made none. */
	record LoadedPacks(CloseableResourceManager resources, List<String> packs, @Nullable Path ownFolder) implements AutoCloseable {
		/** @param folder the screen's temporary datapack folder, which Create copies into the world, or null when there is none */
		static LoadedPacks open(@Nullable Path folder, DirectoryValidator validator, WorldDataConfiguration configuration) throws IOException {
			Path own = folder == null ? Files.createTempDirectory("reterraforged-create-") : null;
			try {
				PackRepository repository = ServerPacksSource.createPackRepository(folder == null ? own : folder, validator);
				CloseableResourceManager resources = loadedPacks(repository, configuration);
				return new LoadedPacks(resources, List.copyOf(repository.getSelectedIds()), own);
			} catch (RuntimeException failure) {
				if (own != null) {
					Files.deleteIfExists(own);
				}
				throw failure;
			}
		}

		// Closing never fails the check: what it decided stands.
		@Override
		public void close() {
			this.resources.close();
			if (this.ownFolder != null) {
				try {
					Files.deleteIfExists(this.ownFolder);
				} catch (IOException left) {
					LOGGER.warn("Could not remove the empty datapack folder {}", this.ownFolder, left);
				}
			}
		}
	}
}
