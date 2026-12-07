package com.tracker.controller;

import com.tracker.planner.RouteOption;
import com.tracker.planner.RoutePlannerEngine;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Route planner API — stop-to-stop transit routing using
 * RAPTOR-style BFS with live delay enrichment.
 */
@RestController
@RequestMapping("/api/v1/planner")
@RequiredArgsConstructor
@Validated
@Tag(name = "Route Planner", description = "Transit route planning between stops")
public class RoutePlannerController {

    private final RoutePlannerEngine plannerEngine;

    @GetMapping("/plan")
    @Operation(summary = "Plan route between two stops, returns ranked options with alternatives")
    public ResponseEntity<List<RouteOption>> planRoute(
            @RequestParam @NotBlank String fromStopId,
            @RequestParam @NotBlank String toStopId) {
        List<RouteOption> options = plannerEngine.planRoute(fromStopId, toStopId);
        return ResponseEntity.ok(options);
    }
}
