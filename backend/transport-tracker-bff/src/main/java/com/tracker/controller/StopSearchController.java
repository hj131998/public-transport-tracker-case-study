package com.tracker.controller;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.tracker.client.proto.StopNameResolver;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;

/**
 * Stop search / autocomplete endpoint for the route planner.
 * Searches across all 18,000+ loaded stops (subway + bus).
 */
@RestController
@RequestMapping("/api/v1/stops")
@RequiredArgsConstructor
@Tag(name = "Stops", description = "Stop search and autocomplete")
public class StopSearchController {

    private final StopNameResolver stopNameResolver;

    @GetMapping("/search")
    @Operation(summary = "Search stops by name (autocomplete)")
    public ResponseEntity<List<StopResult>> searchStops(
            @RequestParam String q,
            @RequestParam(defaultValue = "10") int limit) {

        if (q == null || q.trim().length() < 2) {
            return ResponseEntity.ok(List.of());
        }

        String query = q.trim().toUpperCase();
        List<StopResult> results = stopNameResolver.searchStops(query, limit);
        return ResponseEntity.ok(results);
    }

    public record StopResult(String stopId, String name, double lat, double lon) {}
}
