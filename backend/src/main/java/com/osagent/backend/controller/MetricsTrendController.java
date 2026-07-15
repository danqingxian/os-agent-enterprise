package com.osagent.backend.controller;

import com.osagent.backend.common.ApiResponse;
import com.osagent.backend.service.MetricsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/metrics")
public class MetricsTrendController {

    @Autowired
    private MetricsService metricsService;

    @GetMapping("/trend")
    public ApiResponse<Map<String, Object>> getTrend(@RequestParam(defaultValue = "24h") String range) {
        return ApiResponse.ok(metricsService.getTrendData(range));
    }
}
