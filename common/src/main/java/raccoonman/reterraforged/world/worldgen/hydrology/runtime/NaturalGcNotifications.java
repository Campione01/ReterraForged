package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import javax.management.ListenerNotFoundException;
import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;

import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.GcInfo;

/** Completion notifications only: no collection requests, executor or polling thread. */
public final class NaturalGcNotifications {
    private NaturalGcNotifications() {
    }

    public record Completion(String collector, long id) {}

    public interface Subscription extends AutoCloseable {
        /** Fresh completed counts, including manual collections; missing collectors have no reliable counter. */
        Map<String, Long> completedCollections();

        @Override
        void close();
    }

    /**
     * Reports natural completion ids paired with their collectors; no comparison between JVM and GC clock origins is needed.
     * Returns null when no supported emitter can be subscribed to. An already-running callback may finish during close.
     */
    public static Subscription watch(Consumer<Completion> completed) {
        Objects.requireNonNull(completed);
        try {
            return watch(ManagementFactory.getGarbageCollectorMXBeans(), completed);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static Subscription watch(List<? extends GarbageCollectorMXBean> beans, Consumer<Completion> completed) {
        Objects.requireNonNull(beans);
        ListenerSubscription subscription = new ListenerSubscription(Objects.requireNonNull(completed));
        try {
            for (GarbageCollectorMXBean bean : beans) {
                if (!(bean instanceof NotificationEmitter emitter)) continue;
                String collector = bean.getName();
                if (collector == null || collector.isBlank()) throw new IllegalArgumentException("Unnamed GC emitter");
                boolean duplicate = false;
                for (Registration prior : subscription.registrations) {
                    if (prior.emitter() == emitter && prior.collector().equals(collector)) {
                        duplicate = true;
                        break;
                    }
                    if (prior.emitter() == emitter || prior.collector().equals(collector)) {
                        throw new IllegalArgumentException("Ambiguous GC collector identity");
                    }
                }
                if (duplicate) continue;
                Registration registration = new Registration(collector, bean, emitter, bean.getObjectName());
                // Include the current emitter in rollback even if a provider registers and then throws.
                subscription.registrations.add(registration);
                emitter.addNotificationListener(subscription,
                    event -> GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(event.getType()), registration);
            }
            if (subscription.registrations.isEmpty()) {
                subscription.close();
                return null;
            }
            subscription.armed = true;
            return subscription;
        } catch (RuntimeException | LinkageError unavailable) {
            subscription.close();
            return null;
        }
    }

    static boolean isNatural(String cause) {
        if (cause == null) return false;
        String normalized = cause.trim().toLowerCase(Locale.ROOT);
        return !normalized.isEmpty() && !normalized.equals("no gc") && !normalized.contains("unknown")
            && !normalized.contains("system.gc") && !normalized.contains("diagnostic command")
            && !normalized.contains("heap inspection") && !normalized.contains("heap dump")
            && !normalized.contains("jvmti") && !normalized.contains("whitebox") && !normalized.contains("profiler")
            && !normalized.equals("fullgcalot") && !normalized.equals("scavengealot");
    }

    private record Registration(String collector, GarbageCollectorMXBean bean, NotificationEmitter emitter, ObjectName objectName) {
        boolean matchesSource(Object source) {
            return source == this.emitter || this.objectName != null && this.objectName.equals(source);
        }
    }

    private static final class ListenerSubscription implements Subscription, NotificationListener {
        // Written only before armed is published; close never mutates the list while a snapshot may be reading it.
        private final List<Registration> registrations = new ArrayList<>();
        private final AtomicBoolean closed = new AtomicBoolean();
        private volatile Consumer<Completion> completed;
        private volatile boolean armed;

        private ListenerSubscription(Consumer<Completion> completed) {
            this.completed = completed;
        }

        @Override
        public Map<String, Long> completedCollections() {
            if (!this.armed || this.closed.get()) return Map.of();
            Map<String, Long> counts = new LinkedHashMap<>();
            for (Registration registration : this.registrations) {
                try {
                    if (!registration.collector().equals(registration.bean().getName())) continue;
                    long count = registration.bean().getCollectionCount();
                    if (count >= 0L) counts.put(registration.collector(), count);
                } catch (RuntimeException | LinkageError unavailable) {
                    // A failed provider is missing, never an invented zero or a stale previous count.
                }
            }
            return this.closed.get() ? Map.of() : Map.copyOf(counts);
        }

        @Override
        public void handleNotification(Notification notification, Object handback) {
            if (!this.armed || this.closed.get()
                || !GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(notification.getType())
                || !(handback instanceof Registration registration) || !owns(registration)
                || !registration.matchesSource(notification.getSource())
                || !(notification.getUserData() instanceof CompositeData data)) return;
            try {
                GarbageCollectionNotificationInfo notificationInfo = GarbageCollectionNotificationInfo.from(data);
                GcInfo info = notificationInfo.getGcInfo();
                if (info == null || info.getId() <= 0L || !registration.collector().equals(notificationInfo.getGcName())
                    || !isNatural(notificationInfo.getGcCause())) return;
                Consumer<Completion> consumer = this.completed;
                if (consumer != null && !this.closed.get()) consumer.accept(new Completion(registration.collector(), info.getId()));
            } catch (RuntimeException | LinkageError ignored) {
                // A malformed provider message or a racing caller must not disrupt JVM notification dispatch.
            }
        }

        private boolean owns(Registration registration) {
            for (Registration registered : this.registrations) if (registered == registration) return true;
            return false;
        }

        @Override
        public void close() {
            if (!this.closed.compareAndSet(false, true)) return;
            this.armed = false;
            // Detach the caller even if a broken provider refuses listener removal.
            this.completed = null;
            for (Registration registration : this.registrations) {
                try {
                    registration.emitter().removeNotificationListener(this);
                } catch (ListenerNotFoundException | RuntimeException | LinkageError ignored) {
                    // Still attempt every other registered emitter.
                }
            }
        }
    }
}
