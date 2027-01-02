package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import org.junit.jupiter.api.Test;

/** What the frames of the preview are made from, prepared in the background: the edits of the player are the keys. */
class LatestInBackgroundTest {
	private final Queue<Runnable> background = new ArrayDeque<>(), client = new ArrayDeque<>();
	private final LatestInBackground<String, String> latest = new LatestInBackground<>(this.background::add, this.client::add);
	private final List<String> events = new ArrayList<>();

	private void ask(String edit, String caller) {
		this.latest.ask(edit, () -> {
			if (edit.equals("broken")) throw new IllegalStateException("cannot be made");
			this.events.add("make " + edit);
			return "land of " + edit;
		}, () -> this.events.add(caller + " has the " + this.latest.get()), failure -> this.events.add(caller + ": " + failure.getMessage()));
	}

	private void run() {
		while (!this.background.isEmpty()) this.background.remove().run();
		while (!this.client.isEmpty()) this.client.remove().run();
	}

	@Test
	void itIsMadeOncePerEditAndThenThereAtOnce() {
		this.ask("first", "a");
		assertTrue(this.events.isEmpty(), "nothing is made while the player waits");
		assertNull(this.latest.get());
		this.run();
		this.ask("first", "b");
		assertEquals(List.of("make first", "a has the land of first", "b has the land of first"), this.events);
		assertTrue(this.background.isEmpty());
	}

	@Test
	void anotherAskForTheSameEditTakesTheAnswer() {
		this.ask("first", "a");
		this.ask("first", "b");
		this.run();
		assertEquals(List.of("make first", "b has the land of first"), this.events);
	}

	@Test
	void aNewerEditReplacesTheOneOnItsWayAndTheLastOneMadeStaysMeanwhile() {
		this.ask("first", "a");
		this.run();
		this.events.clear();
		this.ask("second", "b");
		assertEquals("land of first", this.latest.get());
		this.ask("third", "c");
		this.run();
		assertEquals(List.of("make second", "make third", "c has the land of third"), this.events);
		assertTrue(this.latest.isFrom("third"));
	}

	@Test
	void afterAFailureTheLastOneStaysAndTheNextAskTriesAgain() {
		this.ask("first", "a");
		this.run();
		this.events.clear();
		this.ask("broken", "b");
		this.run();
		this.ask("broken", "c");
		this.run();
		assertEquals(List.of("b: cannot be made", "c: cannot be made"), this.events);
		assertEquals("land of first", this.latest.get());
	}

	@Test
	void aFailureIsToldToTheOneWhoAskedLast() {
		this.ask("broken", "a");
		this.ask("broken", "b");
		this.run();
		assertEquals(List.of("b: cannot be made"), this.events);
	}

	@Test
	void aClosedEditorHearsNothing() {
		this.ask("first", "a");
		this.latest.forget();
		this.run();
		assertEquals(List.of("make first"), this.events);
		assertNull(this.latest.get());
	}
}
