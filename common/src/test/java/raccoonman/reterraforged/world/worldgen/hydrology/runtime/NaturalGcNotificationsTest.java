package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import javax.management.ListenerNotFoundException;
import javax.management.Notification;
import javax.management.NotificationBroadcasterSupport;
import javax.management.NotificationFilter;
import javax.management.NotificationListener;
import javax.management.ObjectName;
import javax.management.StandardMBean;
import javax.management.openmbean.CompositeData;
import javax.management.openmbean.CompositeDataSupport;
import javax.management.openmbean.CompositeType;
import javax.management.openmbean.OpenType;
import javax.management.openmbean.SimpleType;
import javax.management.openmbean.TabularData;

import org.junit.jupiter.api.Test;

import com.sun.management.GarbageCollectionNotificationInfo;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.NaturalGcNotifications.Completion;

public class NaturalGcNotificationsTest {
    @Test
    void naturalHotSpotCausesAreAccepted() {
        for (String cause : List.of("Allocation Failure", "G1 Evacuation Pause", "G1 Humongous Allocation",
            "G1 Compaction Pause", "G1 Preventive Collection", "G1 Periodic Collection", "GCLocker Initiated GC",
            "Metadata GC Threshold", "Metadata GC Clear Soft References", "Ergonomics")) {
            assertTrue(NaturalGcNotifications.isNatural(cause), cause);
        }
    }

    @Test
    void explicitInspectionToolingAndProfilerCausesAreRejected() {
        assertFalse(NaturalGcNotifications.isNatural(null));
        for (String cause : List.of("", "  ", "No GC", "Unknown GCCause", "System.gc()", "  SYSTEM.GC()  ",
            "Diagnostic Command", "Heap Inspection Initiated GC", "Heap Dump Initiated GC", "JvmtiEnv ForceGarbageCollection",
            "JVMTI Force GC", "WhiteBox Initiated Young GC", "WhiteBox Initiated Full GC", "WhiteBox Initiated Concurrent Mark",
            "Allocation Profiler", "Profiler manual collection", "FullGCAlot", "ScavengeAlot")) {
            assertFalse(NaturalGcNotifications.isNatural(cause), cause);
        }
    }

    @Test
    void supportedBeansReportCollectorIdsRatherThanEitherClock() throws Exception {
        FakeBean first = new FakeBean("first"), second = new FakeBean("second");
        List<Completion> completed = new ArrayList<>();
        try (var subscription = NaturalGcNotifications.watch(List.of(new PlainBean(), first, second), completed::add)) {
            assertNotNull(subscription);
            first.emit("G1 Evacuation Pause", 73);
            first.emit("System.gc()", 74);
            second.emit("Metadata GC Threshold", 91);
            assertEquals(List.of(new Completion("first", 73), new Completion("second", 91)), completed);
            assertEquals(Map.of("first", 74L, "second", 91L), subscription.completedCollections());
            assertEquals(1, first.additions);
            assertEquals(1, second.additions);
        }
        assertEquals(1, first.removals);
        assertEquals(1, second.removals);
        assertEquals(0, first.active);
        assertEquals(0, second.active);
    }

    @Test
    void closeIsIdempotentAndDetachesLateCallbacks() throws Exception {
        FakeBean bean = new FakeBean("close");
        List<Completion> completed = new ArrayList<>();
        var subscription = NaturalGcNotifications.watch(List.of(bean), completed::add);
        assertNotNull(subscription);
        bean.emit("G1 Evacuation Pause", 10);
        NotificationListener late = bean.lastListener;
        subscription.close();
        subscription.close();
        bean.emit("G1 Evacuation Pause", 11);
        late.handleNotification(event(bean, "G1 Evacuation Pause", 12), bean.lastHandback);
        assertEquals(List.of(new Completion("close", 10)), completed);
        assertTrue(subscription.completedCollections().isEmpty());
        assertEquals(1, bean.removals);
        assertEquals(0, bean.active);
    }

    @Test
    void unavailableProvidersReturnNullWithoutCreatingAWorker() {
        assertNull(NaturalGcNotifications.watch(List.of(), ignored -> {}));
        assertNull(NaturalGcNotifications.watch(List.of(new PlainBean()), ignored -> {}));
        assertThrows(NullPointerException.class, () -> NaturalGcNotifications.watch((Consumer<Completion>) null));
    }

    @Test
    void partialRegistrationRollsBackIncludingAProviderThatRegistersThenThrows() throws Exception {
        for (boolean afterRegistration : new boolean[] {false, true}) {
            FakeBean first = new FakeBean("first");
            FakeBean failing = new FakeBean("failing");
            failing.failRegistration = true;
            failing.failAfterRegistration = afterRegistration;
            List<Completion> completed = new ArrayList<>();
            assertNull(NaturalGcNotifications.watch(List.of(first, failing), completed::add));
            assertEquals(1, first.removals);
            assertEquals(1, failing.removals);
            assertEquals(0, first.active);
            assertEquals(0, failing.active);
            first.lastListener.handleNotification(event(first, "G1 Evacuation Pause", 20), first.lastHandback);
            failing.lastListener.handleNotification(event(failing, "G1 Evacuation Pause", 21), failing.lastHandback);
            assertTrue(completed.isEmpty());
        }
    }

    @Test
    void oneRemovalFailureDoesNotRetainTheConsumerOrPreventOtherRemovals() throws Exception {
        FakeBean broken = new FakeBean("broken"), normal = new FakeBean("normal");
        broken.failRemoval = true;
        List<Completion> completed = new ArrayList<>();
        var subscription = NaturalGcNotifications.watch(List.of(broken, normal), completed::add);
        assertNotNull(subscription);
        subscription.close();
        assertEquals(1, broken.removals);
        assertEquals(1, normal.removals);
        assertEquals(0, normal.active);
        broken.emit("G1 Evacuation Pause", 30);
        assertTrue(completed.isEmpty());
        broken.failRemoval = false;
        broken.removeNotificationListener(broken.lastListener);
    }

    @Test
    void malformedMessagesAndThrowingConsumersDoNotBreakSubsequentNotifications() throws Exception {
        FakeBean bean = new FakeBean("malformed");
        AtomicInteger calls = new AtomicInteger();
        List<Completion> completed = new ArrayList<>();
        try (var subscription = NaturalGcNotifications.watch(List.of(bean), completion -> {
            if (calls.incrementAndGet() == 1) throw new IllegalStateException("listener race");
            completed.add(completion);
        })) {
            assertNotNull(subscription);
            Notification other = new Notification("other", bean, 1);
            bean.sendNotification(other);
            Notification malformed = new Notification(GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION, bean, 2);
            malformed.setUserData("not composite data");
            bean.sendNotification(malformed);
            CompositeType bad = new CompositeType("bad", "bad", new String[] {"bad"}, new String[] {"bad"},
                new OpenType<?>[] {SimpleType.STRING});
            malformed.setUserData(new CompositeDataSupport(bad, new String[] {"bad"}, new Object[] {"bad"}));
            bean.sendNotification(malformed);
            bean.emit("G1 Evacuation Pause", 40);
            bean.emit("G1 Evacuation Pause", 41);
            assertEquals(2, calls.get());
            assertEquals(List.of(new Completion("malformed", 41)), completed);
        }
    }

    @Test
    void countSnapshotsAreFreshImmutableAndOmitUnavailableProviders() {
        FakeBean first = new FakeBean("first"), second = new FakeBean("second");
        first.collections = 7;
        second.collections = 3;
        try (var subscription = NaturalGcNotifications.watch(List.of(first, second), ignored -> {})) {
            assertNotNull(subscription);
            Map<String, Long> before = subscription.completedCollections();
            assertEquals(Map.of("first", 7L, "second", 3L), before);
            first.collections = 8;
            second.failCounter = true;
            assertEquals(Map.of("first", 8L), subscription.completedCollections());
            assertEquals(Map.of("first", 7L, "second", 3L), before);
            assertThrows(UnsupportedOperationException.class, () -> before.put("first", 0L));
            first.collections = -1;
            assertTrue(subscription.completedCollections().isEmpty());
            second.failCounter = false;
            second.collections = 4;
            assertEquals(Map.of("second", 4L), subscription.completedCollections());
            second.visibleName = "renamed";
            assertTrue(subscription.completedCollections().isEmpty());
        }
    }

    @Test
    void lateIdsNeverMixCollectorsAndManualCompletionsStillAdvanceSnapshots() throws Exception {
        FakeBean young = new FakeBean("young"), old = new FakeBean("old");
        young.collections = 7;
        old.collections = 2;
        List<Completion> completed = new ArrayList<>();
        try (var subscription = NaturalGcNotifications.watch(List.of(young, old), completed::add)) {
            assertNotNull(subscription);
            Map<String, Long> atRefusal = subscription.completedCollections();
            young.emit("G1 Evacuation Pause", 6);
            old.emit("G1 Humongous Allocation", 3);
            assertEquals(List.of(new Completion("young", 6), new Completion("old", 3)), completed);
            assertEquals(List.of(new Completion("old", 3)), completed.stream()
                .filter(event -> event.id() > atRefusal.get(event.collector())).toList());
            young.emit("System.gc()", 8);
            assertEquals(2, completed.size());
            assertEquals(Map.of("young", 8L, "old", 3L), subscription.completedCollections());
        }
    }

    @Test
    void collectorNameSourceAndRegistrationTokenMustMatch() throws Exception {
        FakeBean first = new FakeBean("first"), other = new FakeBean("other");
        List<Completion> completed = new ArrayList<>();
        try (var subscription = NaturalGcNotifications.watch(List.of(first), completed::add)) {
            assertNotNull(subscription);
            first.sendNotification(event(first, "other", "G1 Evacuation Pause", 9, 1546));
            first.lastListener.handleNotification(event(other, "first", "G1 Evacuation Pause", 9, 1546), first.lastHandback);
            first.lastListener.handleNotification(event(first, "G1 Evacuation Pause", 9), null);
            assertTrue(completed.isEmpty());
            first.collections = 10;
            first.sendNotification(event(first.getObjectName(), "first", "G1 Evacuation Pause", 10, 1546));
            assertEquals(List.of(new Completion("first", 10)), completed);
        }
    }

    @Test
    void duplicateNamesFailClosedButRepeatedIdenticalBeansRegisterOnce() {
        FakeBean first = new FakeBean("same"), second = new FakeBean("same");
        assertNull(NaturalGcNotifications.watch(List.of(first, second), ignored -> {}));
        assertEquals(0, first.active);
        assertEquals(0, second.active);
        FakeBean repeated = new FakeBean("repeated");
        try (var subscription = NaturalGcNotifications.watch(List.of(repeated, repeated), ignored -> {})) {
            assertNotNull(subscription);
            assertEquals(1, repeated.additions);
        }
        assertEquals(1, repeated.removals);
    }

    @Test
    void concurrentCloseAndSnapshotDoNotIterateAClearedRegistrationList() throws Exception {
        FakeBean blocked = new FakeBean("blocked"), second = new FakeBean("second");
        blocked.collections = 11;
        second.collections = 4;
        blocked.counterEntered = new CountDownLatch(1);
        blocked.counterRelease = new CountDownLatch(1);
        var subscription = NaturalGcNotifications.watch(List.of(blocked, second), ignored -> {});
        assertNotNull(subscription);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var reading = executor.submit(subscription::completedCollections);
            try {
                assertTrue(TestDeadlines.await(blocked.counterEntered, 5, TimeUnit.SECONDS));
                subscription.close();
            } finally {
                blocked.counterRelease.countDown();
            }
            assertTrue(TestDeadlines.get(reading, 5, TimeUnit.SECONDS).isEmpty());
        } finally {
            subscription.close();
        }
        assertEquals(0, blocked.active);
        assertEquals(0, second.active);
        assertTrue(subscription.completedCollections().isEmpty());
    }

    public interface UsageViewMXBean {
        Map<String, MemoryUsage> getUsage();
    }

    private static Notification event(FakeBean source, String cause, long id) throws Exception {
        return event(source, source.getName(), cause, id, 1546L);
    }

    private static Notification event(Object source, String collector, String cause, long id, long end) throws Exception {
        UsageViewMXBean usageView = () -> Map.of("heap", new MemoryUsage(0, 8, 16, 32));
        TabularData usage = (TabularData) new StandardMBean(usageView, UsageViewMXBean.class, true).getAttribute("Usage");
        String[] gcNames = {"id", "startTime", "endTime", "duration", "memoryUsageBeforeGc", "memoryUsageAfterGc"};
        OpenType<?>[] gcTypes = {SimpleType.LONG, SimpleType.LONG, SimpleType.LONG, SimpleType.LONG,
            usage.getTabularType(), usage.getTabularType()};
        CompositeType gcType = new CompositeType("k9.GcInfo", "GC fixture", gcNames, gcNames, gcTypes);
        CompositeData gc = new CompositeDataSupport(gcType, gcNames, new Object[] {id, Math.max(0L, end - 1), end, 1L, usage, usage});
        String[] names = {"gcName", "gcAction", "gcCause", "gcInfo"};
        CompositeType type = new CompositeType("k9.GcNotification", "GC completion fixture", names, names,
            new OpenType<?>[] {SimpleType.STRING, SimpleType.STRING, SimpleType.STRING, gcType});
        Notification event = new Notification(GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION, source, id, 999_999L);
        event.setUserData(new CompositeDataSupport(type, names, new Object[] {collector, "end of minor GC", cause, gc}));
        return event;
    }

    private static class PlainBean implements GarbageCollectorMXBean {
        @Override public String getName() { return "unsupported"; }
        @Override public boolean isValid() { return true; }
        @Override public String[] getMemoryPoolNames() { return new String[0]; }
        @Override public long getCollectionCount() { return 0; }
        @Override public long getCollectionTime() { return 0; }
        @Override public ObjectName getObjectName() { return null; }
    }

    private static final class FakeBean extends NotificationBroadcasterSupport implements GarbageCollectorMXBean {
        private volatile String visibleName;
        private final ObjectName objectName;
        private volatile long collections;
        private int additions, removals, active;
        private boolean failRegistration, failAfterRegistration, failRemoval, failCounter;
        private NotificationListener lastListener;
        private Object lastHandback;
        private CountDownLatch counterEntered, counterRelease;

        private FakeBean(String name) {
            this.visibleName = name;
            try {
                this.objectName = new ObjectName("java.lang:type=GarbageCollector,name=" + ObjectName.quote(name));
            } catch (Exception invalid) {
                throw new AssertionError(invalid);
            }
        }

        @Override
        public void addNotificationListener(NotificationListener listener, NotificationFilter filter, Object handback) {
            this.additions++;
            this.lastListener = listener;
            this.lastHandback = handback;
            if (this.failRegistration && !this.failAfterRegistration) throw new UnsupportedOperationException("unavailable");
            super.addNotificationListener(listener, filter, handback);
            this.active++;
            if (this.failRegistration) throw new UnsupportedOperationException("registered before failure");
        }

        @Override
        public void removeNotificationListener(NotificationListener listener) throws ListenerNotFoundException {
            this.removals++;
            if (this.failRemoval) throw new SecurityException("provider refused removal");
            super.removeNotificationListener(listener);
            this.active = 0;
        }

        private void emit(String cause, long id) throws Exception {
            this.collections = Math.max(this.collections, id);
            sendNotification(event(this, cause, id));
        }

        @Override public String getName() { return this.visibleName; }
        @Override public boolean isValid() { return true; }
        @Override public String[] getMemoryPoolNames() { return new String[0]; }
        @Override public long getCollectionCount() {
            if (this.failCounter) throw new UnsupportedOperationException("counter unavailable");
            if (this.counterEntered != null) this.counterEntered.countDown();
            if (this.counterRelease != null) {
                try {
                    if (!TestDeadlines.await(this.counterRelease, 5, TimeUnit.SECONDS)) throw new AssertionError("counter was not released");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
            return this.collections;
        }
        @Override public long getCollectionTime() { return 0; }
        @Override public ObjectName getObjectName() { return this.objectName; }
    }
}
