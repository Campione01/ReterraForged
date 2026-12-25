package raccoonman.reterraforged.client.gui.screen;

import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.WorldStem;
import net.minecraft.util.CommonColors;
import net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.FluvialWorldPreflight.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.ImportStage;

/** Keeps the new world's lock and resources until verified installation can hand them to vanilla. */
public final class RealisticWorldImportScreen extends Screen {
	private record Step(@Nullable ImportStage stage, int done, int total) {}

	private record Result(@Nullable Refusal refusal, @Nullable Throwable failure) {}

	private volatile Step step = new Step(null, 0, 0);
	private @Nullable Result result;
	private final LevelStorageAccess storage;
	private final WorldStem stem;
	private final Runnable launch;
	private final Consumer<Refusal> refuse;
	private boolean rendered;
	private boolean finished;
	private boolean removed;

	private RealisticWorldImportScreen(LevelStorageAccess storage, WorldStem stem, Runnable launch, Consumer<Refusal> refuse) {
		super(Component.translatable("reterraforged.gui.fluvial.import.title"));
		this.storage = storage;
		this.stem = stem;
		this.launch = launch;
		this.refuse = refuse;
	}

	/** Must be called on the client thread; if intercepted, vanilla's continuation is called only after success. */
	public static boolean begin(Minecraft minecraft, LevelStorageAccess storage, WorldStem stem, Runnable launch, Consumer<Refusal> refuse) {
		if (!FluvialWorldPreflight.needsImportScreen(stem)) {
			return false;
		}
		var screen = new RealisticWorldImportScreen(storage, stem, launch, refuse);
		minecraft.setScreen(screen);
		if (minecraft.screen != screen) {
			// A screen hook may decline or replace this screen. Leave ownership with the normal load path.
			return false;
		}
		CompletableFuture<Refusal> work = new CompletableFuture<>();
		work.whenComplete((refusal, failure) -> minecraft.execute(() -> screen.complete(new Result(refusal, failure))));
		try {
			Thread worker = new Thread(() -> {
				try {
					work.complete(FluvialWorldPreflight.check(storage, stem, true,
						(stage, done, total) -> screen.step = new Step(stage, done, total)));
				} catch (Throwable failure) {
					work.completeExceptionally(failure);
				}
			}, "ReTerraForged world import");
			worker.setDaemon(true);
			worker.start();
		} catch (RuntimeException failure) {
			work.completeExceptionally(failure);
		}
		return true;
	}

	private void complete(Result result) {
		this.result = result;
		if (this.removed) {
			this.finish(false);
		}
	}

	@Override
	public void tick() {
		if (this.rendered && this.result != null) {
			this.finish(true);
		}
	}

	@Override
	public void removed() {
		this.removed = true;
		if (this.result != null) {
			this.finish(false);
		}
	}

	private void finish(boolean active) {
		if (this.finished) return;
		this.finished = true;
		Result result = this.result;
		Refusal refusal = result.refusal();
		if (result.failure() != null) {
			RTFCommon.LOGGER.error("Could not finish the REALISTIC world import", result.failure());
			refusal = new Refusal(true, Component.translatable("reterraforged.gui.fluvial.import.failed"),
				Component.translatable("reterraforged.gui.fluvial.import.failedRemedy"), false, OptionalLong.empty());
		}
		if (active && refusal == null) {
			this.launch.run();
		} else if (active) {
			this.refuse.accept(refusal);
		} else {
			// If another screen took over, never launch later or delete a folder that may have been committed.
			try {
				this.stem.close();
			} catch (RuntimeException failure) {
				RTFCommon.LOGGER.warn("Could not close the abandoned REALISTIC world", failure);
			} finally {
				this.storage.safeClose();
			}
		}
	}

	@Override
	public boolean shouldCloseOnEsc() {
		// The read-only check is cancellable. The import owns a save and may already be making its atomic commit.
		return false;
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		this.renderBackground(graphics, mouseX, mouseY, partialTick);
		super.render(graphics, mouseX, mouseY, partialTick);
		this.rendered = true;
		Step step = this.step;
		int x = this.width / 2, y = this.height / 2;
		int width = Math.min(240, Math.max(24, this.width - 32));
		int left = x - width / 2;
		Component status = switch (step.stage()) {
			case null -> Component.translatable("reterraforged.gui.fluvial.import.preparing");
			case COPYING -> Component.translatable("reterraforged.gui.fluvial.import.copying", step.done(), step.total());
			case VERIFYING -> Component.translatable("reterraforged.gui.fluvial.import.verifying", step.done(), step.total());
			case INSTALLING -> Component.translatable("reterraforged.gui.fluvial.import.installing");
		};
		graphics.drawCenteredString(this.font, this.title, x, y - 28, CommonColors.WHITE);
		graphics.drawCenteredString(this.font, status, x, y - 10, CommonColors.WHITE);
		graphics.fill(left, y + 8, left + width, y + 14, 0xFF3A3A3A);
		if (step.total() > 0) {
			int filled = (int) ((long) width * step.done() / step.total());
			graphics.fill(left, y + 8, left + filled, y + 14, 0xFFE0E0E0);
		} else {
			int segment = width / 4, span = width - segment;
			int distance = (int) (Util.getMillis() / 8 % (2 * span));
			int start = left + Math.min(distance, 2 * span - distance);
			graphics.fill(start, y + 8, start + segment, y + 14, 0xFFE0E0E0);
		}
	}
}
