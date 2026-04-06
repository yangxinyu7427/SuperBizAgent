package org.example.service;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 后台自动压测触发器。
 * 周期性切换场景并发起模拟请求，持续制造可观测的指标波动。
 */
@Service
public class MockLoadGeneratorService {

    private static final Logger logger = LoggerFactory.getLogger(MockLoadGeneratorService.class);

    private final MockMonitoringSystemService mockMonitoringSystemService;
    private final Executor loadGeneratorExecutor;

    @Value("${mock-system.load-generator.enabled:true}")
    private boolean enabled;

    @Value("${mock-system.load-generator.requests-per-tick:4}")
    private int requestsPerTick;

    @Value("${mock-system.load-generator.tick-interval-ms:3000}")
    private long tickIntervalMs;

    @Value("${mock-system.load-generator.scenario-rotate-interval-ms:45000}")
    private long scenarioRotateIntervalMs;

    private final MockMonitoringSystemService.Scenario[] scenarioPlan = new MockMonitoringSystemService.Scenario[]{
            MockMonitoringSystemService.Scenario.NORMAL,
            MockMonitoringSystemService.Scenario.CPU_HIGH,
            MockMonitoringSystemService.Scenario.NORMAL,
            MockMonitoringSystemService.Scenario.MEMORY_HIGH,
            MockMonitoringSystemService.Scenario.NORMAL,
            MockMonitoringSystemService.Scenario.SLOW_RESPONSE,
            MockMonitoringSystemService.Scenario.NORMAL,
            MockMonitoringSystemService.Scenario.SERVICE_DOWN
    };

    private final AtomicInteger scenarioIndex = new AtomicInteger(0);

    public MockLoadGeneratorService(MockMonitoringSystemService mockMonitoringSystemService,
                                    @Qualifier("loadGeneratorExecutor") Executor loadGeneratorExecutor) {
        this.mockMonitoringSystemService = mockMonitoringSystemService;
        this.loadGeneratorExecutor = loadGeneratorExecutor;
    }

    @Scheduled(initialDelayString = "${mock-system.load-generator.initial-delay-ms:15000}",
            fixedDelayString = "${mock-system.load-generator.tick-interval-ms:3000}")
    public void generateTraffic() {
        if (!enabled) {
            return;
        }

        int taskCount = Math.max(1, requestsPerTick);
        List<Integer> requestIds = new ArrayList<>(taskCount);
        for (int i = 0; i < taskCount; i++) {
            requestIds.add(i + 1);
        }

        for (Integer requestId : requestIds) {
            loadGeneratorExecutor.execute(() -> executeOneRequest(requestId));
        }
    }

    @Scheduled(initialDelayString = "${mock-system.load-generator.initial-delay-ms:15000}",
            fixedDelayString = "${mock-system.load-generator.scenario-rotate-interval-ms:45000}")
    public void rotateScenario() {
        if (!enabled) {
            return;
        }

        int nextIndex = scenarioIndex.getAndUpdate(current -> (current + 1) % scenarioPlan.length);
        MockMonitoringSystemService.Scenario scenario = scenarioPlan[nextIndex];
        mockMonitoringSystemService.switchScenario(scenario.name().toLowerCase());

        logger.info("自动压测切换场景: {}, tickIntervalMs={}, requestsPerTick={}, scenarioRotateIntervalMs={}",
                scenario.name().toLowerCase(),
                tickIntervalMs,
                requestsPerTick,
                scenarioRotateIntervalMs);
    }

    private void executeOneRequest(int requestId) {
        try {
            mockMonitoringSystemService.simulateBusinessRequest();
        } catch (Exception ex) {
            logger.info("自动压测请求失败: requestId={}, reason={}", requestId, ex.getMessage());
        }
    }

    @PreDestroy
    void shutdown() {
        logger.info("自动压测触发器停止");
    }
}
