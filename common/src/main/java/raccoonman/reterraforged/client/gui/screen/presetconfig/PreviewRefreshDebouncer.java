package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

final class PreviewRefreshDebouncer implements AutoCloseable {
	private final ScheduledThreadPoolExecutor executor;
	private ScheduledFuture<?> pending;
	private boolean closed;

	PreviewRefreshDebouncer() {
		ThreadFactory threads = task -> {
			Thread thread = new Thread(task, "RTF-Preview-Refresh");
			thread.setDaemon(true);
			return thread;
		};
		this.executor = new ScheduledThreadPoolExecutor(1, threads);
		this.executor.setRemoveOnCancelPolicy(true);
	}

	synchronized void submit(Runnable refresh) {
		if (this.closed) return;
		if (this.pending != null) this.pending.cancel(false);
		this.pending = this.executor.schedule(refresh, 150L, TimeUnit.MILLISECONDS);
	}

	@Override
	public synchronized void close() {
		if (this.closed) return;
		this.closed = true;
		if (this.pending != null) this.pending.cancel(false);
		this.pending = null;
		this.executor.shutdownNow();
	}
}