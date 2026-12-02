package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;

import raccoonman.reterraforged.RTFCommon;

/**
 * Export as Datapack on the preset list, written off the client thread. The export's toast comes up when it starts and stays
 * while the zip is written; when the export ends only the toast's text changes, so the outcome shows in the frame that ends it.
 * Written on the client thread, a REALISTIC bundle stopped the screen for about 7 s with nothing on it, and a toast added after
 * that still had to slide in.
 */
final class DatapackExport {
	private final Executor background;
	private final Executor client;
	private boolean busy;

	DatapackExport(Executor background, Executor client) {
		this.background = background;
		this.client = client;
	}

	/** Whether an export is being written; the editor screen cannot be left meanwhile. */
	boolean busy() {
		return this.busy;
	}

	/**
	 * On the client thread: shows the notice, writes off the thread, then on the client thread again shows the outcome on the same
	 * notice and, when the zip was written, runs {@code written}. Returns false, doing nothing, while another export is being written.
	 */
	boolean start(Path output, Writer writer, Notice notice, Runnable written) {
		if (this.busy) {
			return false;
		}
		this.busy = true;
		notice.exporting(output);
		try {
			this.background.execute(() -> {
				Throwable failure = null;
				try {
					writer.write();
				} catch (Throwable thrown) {
					failure = thrown;
				}
				Throwable outcome = failure;
				this.client.execute(() -> this.finish(output, outcome, notice, written));
			});
		} catch (RuntimeException rejected) {
			this.finish(output, rejected, notice, written);
		}
		return true;
	}

	private void finish(Path output, Throwable failure, Notice notice, Runnable written) {
		this.busy = false;
		if (failure == null) {
			notice.exported(output);
			written.run();
			return;
		}
		Throwable cause = unwrap(failure);
		RTFCommon.LOGGER.error("Failed to export the datapack to {}", output, cause);
		notice.failed(output, cause.getMessage() == null || cause.getMessage().isBlank() ? cause.toString() : cause.getMessage());
	}

	private static Throwable unwrap(Throwable failure) {
		Throwable cause = failure;
		while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
			cause = cause.getCause();
		}
		return cause;
	}

	/** Writes the datapack zip; for the Export button it runs off the client thread, with what it needs taken beforehand. */
	@FunctionalInterface
	interface Writer {
		void write() throws IOException;
	}

	/** The one toast an export shows, from its start to its outcome. */
	interface Notice {
		void exporting(Path output);

		void exported(Path output);

		void failed(Path output, String reason);
	}
}
