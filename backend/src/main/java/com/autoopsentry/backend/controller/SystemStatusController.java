package com.autoopsentry.backend.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.autoopsentry.backend.service.SystemStatusService;

@RestController
@RequestMapping("/api/system")
public class SystemStatusController {

    private final SystemStatusService systemStatus;

    public SystemStatusController(SystemStatusService systemStatus) {
        this.systemStatus = systemStatus;
    }

    @GetMapping("/status")
    public SystemStatusService.SystemStatus status() {
        return systemStatus.check();
    }
}
