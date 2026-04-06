package org.example.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 模拟一个可被 Prometheus 抓取的业务系统。
 * 支持手动切换异常场景，便于触发告警规则做联调。
 */
@Service
public class MockMonitoringSystemService {

    public enum Scenario {
        NORMAL,
        CPU_HIGH,
        MEMORY_HIGH,
        SLOW_RESPONSE,
        SERVICE_DOWN
    }

    private final MeterRegistry meterRegistry;

    private final AtomicReference<Scenario> currentScenario = new AtomicReference<>(Scenario.NORMAL);
    private final AtomicReference<Double> cpuUsagePercent = new AtomicReference<>(32.0);
    private final AtomicReference<Double> memoryUsagePercent = new AtomicReference<>(48.0);
    private final AtomicReference<Double> responseLatencyMs = new AtomicReference<>(120.0);
    private final AtomicReference<Double> serviceUp = new AtomicReference<>(1.0);
    private final AtomicReference<Double> errorRatio = new AtomicReference<>(0.0);

    private Counter requestCounter;
    private Counter errorCounter;

    public MockMonitoringSystemService(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @PostConstruct
    void initMeters() {
        Gauge.builder("mock_system_cpu_usage_percent", cpuUsagePercent, AtomicReference::get)
                .description("Simulated CPU usage percentage")
                .register(meterRegistry);
        Gauge.builder("mock_system_memory_usage_percent", memoryUsagePercent, AtomicReference::get)
                .description("Simulated memory usage percentage")
                .register(meterRegistry);
        Gauge.builder("mock_system_response_latency_ms", responseLatencyMs, AtomicReference::get)
                .description("Simulated response latency in milliseconds")
                .register(meterRegistry);
        Gauge.builder("mock_system_up", serviceUp, AtomicReference::get)
                .description("Simulated service availability, 1 means up")
                .register(meterRegistry);
        Gauge.builder("mock_system_error_ratio", errorRatio, AtomicReference::get)
                .description("Simulated application error ratio from 0 to 1")
                .register(meterRegistry);

        requestCounter = Counter.builder("mock_system_requests_total")
                .description("Total simulated requests")
                .register(meterRegistry);
        errorCounter = Counter.builder("mock_system_errors_total")
                .description("Total simulated failed requests")
                .register(meterRegistry);
    }

    public Map<String, Object> getStatus() {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("scenario", currentScenario.get().name().toLowerCase());
        status.put("cpuUsagePercent", cpuUsagePercent.get());
        status.put("memoryUsagePercent", memoryUsagePercent.get());
        status.put("responseLatencyMs", responseLatencyMs.get());
        status.put("serviceUp", serviceUp.get().intValue());
        status.put("errorRatio", errorRatio.get());
        status.put("timestamp", Instant.now().toString());
        return status;
    }

    public Map<String, Object> switchScenario(String scenarioName) {
        Scenario scenario = parseScenario(scenarioName);
        currentScenario.set(scenario);
        applyScenarioBaseline(scenario);
        return getStatus();
    }

    public Map<String, Object> simulateBusinessRequest() throws InterruptedException {
        requestCounter.increment();

        Scenario scenario = currentScenario.get();
        long latency = switch (scenario) {
            case NORMAL -> randomBetween(80, 180);
            case CPU_HIGH -> randomBetween(160, 280);
            case MEMORY_HIGH -> randomBetween(120, 220);
            case SLOW_RESPONSE -> randomBetween(3500, 5200);
            case SERVICE_DOWN -> randomBetween(30, 90);
        };

        responseLatencyMs.set((double) latency);

        if (scenario == Scenario.SERVICE_DOWN) {
            errorCounter.increment();
            errorRatio.set(1.0);
            throw new IllegalStateException("simulated service outage");
        }

        Thread.sleep(latency);
        if (scenario == Scenario.CPU_HIGH) {
            cpuUsagePercent.set((double) randomBetween(88, 97));
            errorRatio.set(0.08);
        } else if (scenario == Scenario.MEMORY_HIGH) {
            memoryUsagePercent.set((double) randomBetween(87, 95));
            errorRatio.set(0.05);
        } else if (scenario == Scenario.SLOW_RESPONSE) {
            errorRatio.set(0.12);
        } else {
            errorRatio.set(0.01);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("message", "simulated business request completed");
        response.put("scenario", scenario.name().toLowerCase());
        response.put("latencyMs", latency);
        response.put("timestamp", Instant.now().toString());
        return response;
    }

    private Scenario parseScenario(String scenarioName) {
        if (scenarioName == null || scenarioName.isBlank()) {
            return Scenario.NORMAL;
        }
        return switch (scenarioName.trim().toLowerCase()) {
            case "normal" -> Scenario.NORMAL;
            case "cpu_high", "cpu-high" -> Scenario.CPU_HIGH;
            case "memory_high", "memory-high" -> Scenario.MEMORY_HIGH;
            case "slow_response", "slow-response" -> Scenario.SLOW_RESPONSE;
            case "service_down", "service-down" -> Scenario.SERVICE_DOWN;
            default -> throw new IllegalArgumentException("unsupported scenario: " + scenarioName);
        };
    }

    private void applyScenarioBaseline(Scenario scenario) {
        switch (scenario) {
            case NORMAL -> {
                cpuUsagePercent.set(35.0);
                memoryUsagePercent.set(52.0);
                responseLatencyMs.set(120.0);
                serviceUp.set(1.0);
                errorRatio.set(0.01);
            }
            case CPU_HIGH -> {
                cpuUsagePercent.set(93.0);
                memoryUsagePercent.set(58.0);
                responseLatencyMs.set(240.0);
                serviceUp.set(1.0);
                errorRatio.set(0.08);
            }
            case MEMORY_HIGH -> {
                cpuUsagePercent.set(42.0);
                memoryUsagePercent.set(91.0);
                responseLatencyMs.set(180.0);
                serviceUp.set(1.0);
                errorRatio.set(0.05);
            }
            case SLOW_RESPONSE -> {
                cpuUsagePercent.set(56.0);
                memoryUsagePercent.set(67.0);
                responseLatencyMs.set(4200.0);
                serviceUp.set(1.0);
                errorRatio.set(0.12);
            }
            case SERVICE_DOWN -> {
                cpuUsagePercent.set(15.0);
                memoryUsagePercent.set(33.0);
                responseLatencyMs.set(0.0);
                serviceUp.set(0.0);
                errorRatio.set(1.0);
            }
        }
    }

    private long randomBetween(int min, int max) {
        return ThreadLocalRandom.current().nextLong(min, max + 1L);
    }
}
