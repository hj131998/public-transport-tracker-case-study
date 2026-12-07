package com.tracker.planner;

import lombok.Data;

/**
 * Represents a single route option (primary or alternative) from the planner.
 */
@Data
public class RouteOption {
    private String type;            // "DIRECT" or "TRANSFER"
    private int transfers;          // 0 = direct, 1+ = transfers
    private String routeId;         // route identifier(s)
    private String routeName;       // display name
    private String mode;            // "SUBWAY" or "BUS"
    private String originStop;      // human-readable origin name
    private String destStop;        // human-readable destination name
    private String transferStop;    // transfer point name (null for direct)
    private double originLat;
    private double originLon;
    private double destLat;
    private double destLon;
    private double transferLat;     // 0 if no transfer
    private double transferLon;     // 0 if no transfer
    private int travelMinutes;      // estimated travel time
    private int liveDelayMinutes;   // current delay on this route
    private boolean disrupted;      // active disruption
    private int score;              // composite score (lower = better)
}
