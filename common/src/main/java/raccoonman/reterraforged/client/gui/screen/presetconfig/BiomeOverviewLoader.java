package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.RegistryAccess;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;

/** Reads the biome mods for one editor screen: once, in the background, and again only when the screen has other registries. Belongs to the client thread. */
final class BiomeOverviewLoader {
	private final Function<RegistryAccess, BiomeOverview> reader;
	private final Executor background;
	private final Executor client;
	@Nullable
	private RegistryAccess registries;
	private CompletableFuture<BiomeOverview> overview;
	/** Null until a preview asks. */
	@Nullable
	private CompletableFuture<PreviewBiomes> biomes;

	/** @param reader may give null; asked in the background */
	BiomeOverviewLoader(Function<RegistryAccess, BiomeOverview> reader, Executor background, Executor client) {
		this.reader = reader;
		this.background = background;
		this.client = client;
	}

	/**
	 * @param arrived gets the overview, or null where it cannot be read, on the client thread: at once if it is there already, else when it
	 *     is, whatever has become of the page by then
	 */
	void load(RegistryAccess registries, Consumer<BiomeOverview> arrived) {
		this.ask(registries);
		if (this.overview.isDone()) {
			arrived.accept(this.overview.join());
		} else {
			// A task of the client reports its own failure, a stage of the future would keep it to itself.
			this.overview.thenAccept(found -> this.client.execute(() -> arrived.accept(found)));
		}
	}

	/** For the frames of the previews, which wait for it on threads of their own. It is never cancelled. In it is null where nothing can be read. */
	CompletableFuture<PreviewBiomes> biomes(RegistryAccess registries) {
		this.ask(registries);
		if (this.biomes == null) this.biomes = this.overview.thenApplyAsync(found -> readBiomes(registries, found), this.background);
		return this.biomes;
	}

	private void ask(RegistryAccess registries) {
		if (this.registries == registries) return;
		this.registries = registries;
		this.overview = CompletableFuture.supplyAsync(() -> this.read(registries), this.background);
		this.biomes = null;
	}

	@Nullable
	private static PreviewBiomes readBiomes(RegistryAccess registries, @Nullable BiomeOverview overview) {
		try {
			return PreviewBiomes.read(registries, overview);
		} catch (RuntimeException | LinkageError failure) {
			RTFCommon.LOGGER.error("Could not read the biomes of the new world, so the previews show rough types of them", failure);
			return null;
		}
	}

	@Nullable
	private BiomeOverview read(RegistryAccess registries) {
		try {
			return this.reader.apply(registries);
		} catch (RuntimeException | LinkageError failure) {
			// The code of any mod can run in here. The page goes on without the list.
			RTFCommon.LOGGER.error("Could not read the biomes of the installed mods, so the biome settings do not list them", failure);
			return null;
		}
	}
}
