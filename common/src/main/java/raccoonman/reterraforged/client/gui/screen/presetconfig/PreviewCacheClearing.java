package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyPreviewCache.ClearResult;

/**
 * The editor's Clear Preview Cache action: the preview cache's own clear on the I/O pool, its result back on the client thread
 * as one line of what was freed and what stayed in use. It is offered only while no calculation runs.
 */
final class PreviewCacheClearing {
	private final Supplier<ClearResult> clear;
	private final Executor io;
	private final Executor client;
	private boolean running;
	@Nullable
	private Component status;

	PreviewCacheClearing(Supplier<ClearResult> clear, Executor io, Executor client) {
		this.clear = clear;
		this.io = io;
		this.client = client;
	}

	/** Whether Clear can start: none is running and no calculation holds pins in the cache. */
	boolean available(boolean calculating) {
		return !this.running && !calculating;
	}

	boolean running() {
		return this.running;
	}

	/** Starts one Clear; {@code finished} runs on the client thread once its line is ready. */
	void start(Runnable finished) {
		if (this.running) {
			return;
		}
		this.running = true;
		CompletableFuture.supplyAsync(this.clear, this.io).whenCompleteAsync((result, failure) -> {
			this.running = false;
			if (failure != null) {
				RTFCommon.LOGGER.warn("Could not clear the REALISTIC preview cache", failure);
				this.status = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_FAILED);
			} else {
				if (!result.failures().isEmpty()) {
					RTFCommon.LOGGER.warn("Preview cache files that could not be removed: {}", result.failures());
				}
				this.status = describe(result);
			}
			finished.run();
		}, this.client);
	}

	/** The line of the last finished Clear, or null before the first. */
	@Nullable
	Component status() {
		return this.status;
	}

	static Component describe(ClearResult result) {
		if (result.removedFiles() == 0 && result.pinnedBytes() == 0 && result.failures().isEmpty()) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_EMPTY);
		}
		MutableComponent line = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_CLEARED, Integer.toString(result.removedFiles()),
			size(result.removedBytes()));
		// Each further sentence carries its own separator, which Chinese does not use.
		if (result.pinnedBytes() > 0) {
			line.append(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_KEPT, size(result.pinnedBytes())));
		}
		if (!result.failures().isEmpty()) {
			line.append(Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_CACHE_NOT_REMOVED, Integer.toString(result.failures().size())));
		}
		return line;
	}

	/** Bytes in the largest binary unit that keeps the number at or above one. */
	static String size(long bytes) {
		if (bytes < 1024) {
			return bytes + " B";
		}
		String[] units = { "KB", "MB", "GB", "TB" };
		double value = bytes / 1024.0;
		int unit = 0;
		while (value >= 1024 && unit < units.length - 1) {
			value /= 1024;
			unit++;
		}
		return String.format(Locale.ROOT, "%.1f %s", value, units[unit]);
	}
}
