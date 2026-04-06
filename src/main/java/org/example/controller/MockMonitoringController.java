package org.example.controller;

import org.example.service.MockMonitoringSystemService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/mock-system")
public class MockMonitoringController {

    private final MockMonitoringSystemService mockMonitoringSystemService;

    public MockMonitoringController(MockMonitoringSystemService mockMonitoringSystemService) {
        this.mockMonitoringSystemService = mockMonitoringSystemService;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return mockMonitoringSystemService.getStatus();
    }

    @PostMapping("/scenario/{scenario}")
    public Map<String, Object> switchScenario(@PathVariable String scenario) {
        return mockMonitoringSystemService.switchScenario(scenario);
    }

    @GetMapping("/api/orders")
    public ResponseEntity<Map<String, Object>> simulateBusinessRequest() throws InterruptedException {
        try {
            return ResponseEntity.ok(mockMonitoringSystemService.simulateBusinessRequest());
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of(
                            "message", ex.getMessage(),
                            "status", 503
                    ));
        }
    }
}
