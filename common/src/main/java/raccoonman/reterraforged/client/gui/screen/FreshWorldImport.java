package raccoonman.reterraforged.client.gui.screen;

import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.server.WorldStem;
import net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess;
import raccoonman.reterraforged.client.gui.screen.FluvialWorldPreflight.Refusal;
import raccoonman.reterraforged.client.gui.screen.RealisticCreateCheck.Job;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.CreateProof;

/** The client owns the stem and lock until the worker has stopped using them, including after Cancel. */
final class FreshWorldImport {
	private record Pending(Path root, CreateProof proof) {}

	// Client thread only. A subsequent press replaces a pass that vanilla didn't use.
	private static @Nullable Pending pending;

	private FreshWorldImport() {}

	static void clearPending() {
		pending = null;
	}

	static void offer(Path root, @Nullable CreateProof proof) {
		pending = proof == null ? null : new Pending(root.normalize(), proof);
	}

	static void start(LevelStorageAccess storage, WorldStem stem, FluvialOverlayRequest request, Runnable resume, Consumer<Refusal> refused) {
		var minecraft = Minecraft.getInstance();
		var pass = pending;
		clearPending();
		var proof = pass != null && pass.root().equals(request.worldRoot().normalize()) ? pass.proof() : null;
		var job = new Job(null, System.nanoTime());
		var screen = new RealisticCreateCheckScreen(job, job::cancel);
		minecraft.setScreen(screen);
		boolean fresh = FluvialWorldPreflight.isFresh(storage, false);
		run(job, task -> Thread.ofPlatform().daemon().name("ReTerraForged landscape import").start(task), minecraft,
			() -> FluvialWorldPreflight.Realistic.verify(request, true, fresh,
				live -> WorldFluvialRepositoryLoader.standard().verifyFresh(live, proof, job)),
			resume, refusal -> {
				FluvialWorldPreflight.closeWorld(storage, stem, fresh);
				if (minecraft.screen != screen) return;
				if (refusal != null) refused.accept(refusal);
				else minecraft.setScreen(new SelectWorldScreen(new TitleScreen()));
			});
	}

	static void run(Job job, Executor worker, Executor client, Supplier<Refusal> check, Runnable resume, Consumer<Refusal> abort) {
		worker.execute(() -> {
			Refusal refusal;
			try {
				refusal = check.get();
			} catch (CancellationException cancelled) {
				client.execute(() -> abort.accept(null));
				return;
			} catch (RuntimeException | Error failure) {
				client.execute(() -> {
					abort.accept(null);
					throw failure;
				});
				return;
			}
			client.execute(() -> {
				if (job.cancelled()) abort.accept(null);
				else if (refusal != null) abort.accept(refusal);
				else resume.run();
			});
		});
	}
}
