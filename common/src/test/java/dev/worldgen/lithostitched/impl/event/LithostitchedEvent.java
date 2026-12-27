package dev.worldgen.lithostitched.impl.event;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

public class LithostitchedEvent<T> {
	private final List<T> listeners = new ArrayList<>();
	private final Function<List<T>, T> toAll;

	public LithostitchedEvent(Function<List<T>, T> toAll) {
		this.toAll = toAll;
	}

	public void register(T listener) {
		this.listeners.add(listener);
	}

	public T invoker() {
		return this.toAll.apply(this.listeners);
	}
}
