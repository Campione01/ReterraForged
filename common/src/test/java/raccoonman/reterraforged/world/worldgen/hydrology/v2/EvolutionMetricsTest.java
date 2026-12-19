package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.reflect.Proxy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EvolutionMetricsTest {
    @Test
    void phasesStillAdvanceWithoutCpuSupport() {
        var clock = (ThreadMXBean) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[] {ThreadMXBean.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getAllThreadIds" -> new long[0];
                case "getThreadInfo" -> new ThreadInfo[0];
                case "isCurrentThreadCpuTimeSupported", "isThreadCpuTimeSupported" -> false;
                default -> throw new UnsupportedOperationException(method.getName());
            });
        var metrics = new EvolutionMetrics(clock);
        EvolutionMetrics.admission(metrics, "route");
        assertEquals("route", EvolutionMetrics.admission(metrics, "publish"));
    }
}
