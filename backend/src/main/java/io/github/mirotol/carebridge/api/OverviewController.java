package io.github.mirotol.carebridge.api;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.mirotol.carebridge.monitoring.SystemMonitor;
import io.github.mirotol.carebridge.monitoring.SystemOverview;

/** Whether everything works, for operators and supervisors. It has no patient data. */
@RestController
class OverviewController {

    private final SystemMonitor monitor;

    OverviewController(SystemMonitor monitor) {
        this.monitor = monitor;
    }

    @GetMapping("/api/overview")
    SystemOverview find() {
        return monitor.look();
    }
}
