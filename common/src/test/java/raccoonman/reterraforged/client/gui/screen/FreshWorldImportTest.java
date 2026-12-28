package raccoonman.reterraforged.client.gui.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.FluvialWorldPreflight.Refusal;

class FreshWorldImportTest {
	private final ArrayDeque<Runnable> worker = new ArrayDeque<>();
	private final ArrayDeque<Runnable> client = new ArrayDeque<>();
	private final List<String> events = new ArrayList<>();
	private final RealisticCreateCheck.Job job = new RealisticCreateCheck.Job(null, System.nanoTime());

	private void start(Supplier<Refusal> check) {
		FreshWorldImport.run(this.job, this.worker::add, this.client::add, () -> {
			this.events.add("verify");
			return check.get();
		}, () -> this.events.add("resume"), refusal -> this.events.add(refusal == null ? "close" : "refused"));
		assertTrue(this.events.isEmpty());
		assertTrue(this.client.isEmpty());
	}

	@Test
	void onlyTheClientResumesOnceAfterVerification() {
		this.start(() -> {
			this.job.committing();
			this.job.cancel();
			return null;
		});
		this.worker.remove().run();
		assertEquals(List.of("verify"), this.events);
		this.client.remove().run();
		assertEquals(List.of("verify", "resume"), this.events);
		assertTrue(this.client.isEmpty());
	}

	@Test
	void refusalNeverStartsTheServer() {
		this.start(() -> Refusal.saved("problem", "remedy"));
		this.worker.remove().run();
		this.client.remove().run();
		assertEquals(List.of("verify", "refused"), this.events);
	}

	@Test
	void cancelKeepsTheStemUntilTheReaderHasExited() {
		this.start(() -> {
			this.job.cancel();
			assertTrue(this.client.isEmpty());
			throw new CancellationException();
		});
		this.worker.remove().run();
		assertEquals(List.of("verify"), this.events);
		this.client.remove().run();
		assertEquals(List.of("verify", "close"), this.events);
	}
}
