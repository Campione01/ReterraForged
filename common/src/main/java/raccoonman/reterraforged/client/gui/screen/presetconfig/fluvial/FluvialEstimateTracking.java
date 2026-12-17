package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.jetbrains.annotations.Nullable;

/**
 * Joins the estimate session to the held result's spawn check. An automatic spawn change needs the canonical primary island of its
 * estimate; the island belongs to the estimate key, not to the draft, so it is kept with the key and checked again whenever a
 * confirmation is wanted, whether the run found it before or after the draft last changed.
 */
public final class FluvialEstimateTracking {
	/** Starts one estimate; {@code primary} is where the run reports the primary island, or null when it must not. */
	@FunctionalInterface
	public interface Run {
		CompletableFuture<Optional<FluvialEstimateSession.Forecast>> start(BooleanSupplier cancelled, @Nullable Consumer<String> primary);
	}

	private FluvialEstimateTracking() {
	}

	/**
	 * Names the estimate the editor now shows and, when the held result waits for a spawn confirmation ({@code confirm}), answers it
	 * at once if this key already has its primary island.
	 */
	public static void update(FluvialEstimateSession session, FluvialPreviewCoordinator coordinator, Object key,
		@Nullable Consumer<String> confirm, Run run) {
		// A run reports from its own thread. The island is bound to the key it was found for, and that key is compared with the
		// current one on the client thread, in the same step that reads the current draft, so a policy switched in between cannot
		// borrow another policy's island.
		session.update(key, cancelled -> run.start(cancelled, primary -> coordinator.executeOnClient(() -> {
			if (session.recordPrimary(key, primary)) {
				coordinator.confirmCurrentSpawn(primary);
			}
		})));
		String known = session.primary();
		if (confirm != null && known != null) {
			confirm.accept(known);
		}
	}
}
