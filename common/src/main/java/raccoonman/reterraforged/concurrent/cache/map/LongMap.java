package raccoonman.reterraforged.concurrent.cache.map;

import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import java.util.function.Consumer;
import java.util.function.Supplier;

public interface LongMap<T> {
    int size();
    
    void clear();
    
    void remove(long key);
    
    void remove(long key, Consumer<T> ifPreset);
    
    int removeIf(Predicate<T> predicate);

    /** Remove this object only. Maps without a keyed identity operation keep the original scan. */
    default void removeIfSame(long key, T entry) {
        this.removeIf(mapped -> mapped == entry);
    }
    
    void put(long key, T value);
    
    T get(long key);

    /** Read without waiting, distinguishing a temporarily unavailable map from a missing key. */
    default T getIfAvailable(long key, Supplier<? extends RuntimeException> unavailable) {
        throw unavailable.get();
    }
    
    T computeIfAbsent(long key, LongFunction<T> computer);

    /** How often entries came or went so far: while it stays the same, {@link #get} answers as before. Only a map that keeps count has it. */
    default int changes() {
        throw new UnsupportedOperationException();
    }
    
    default <V> V map(long key, LongFunction<T> factory, Function<T, V> mapper) {
        return mapper.apply(this.computeIfAbsent(key, factory));
    }
}
