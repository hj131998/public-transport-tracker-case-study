package com.tracker.planner;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.tracker.client.TransitLandFeedFetcher;
import com.tracker.client.proto.StopNameResolver;
import com.tracker.model.VehiclePosition;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Simplified RAPTOR-style route planner.
 *
 * Algorithm:
 *   Round 0: Find direct routes (no transfer) between origin and destination
 *   Round 1: Find 1-transfer routes. A transfer point is any stop on the first route that is
 *            connected to a stop on a second route serving the destination, where "connected"
 *            means: the same stop, an official walking transfer from transfers.txt, or a stop
 *            within {@link #PROXIMITY_METERS} (nearest first). For every pair of routes the
 *            single fastest transfer point is kept.
 *
 * Scoring: composite weight of travel time + transfer penalty + live delay
 *
 * Returns ranked list of route options (primary + alternatives).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RoutePlannerEngine {

    private final RouteStopIndex routeStopIndex;
    private final StopNameResolver stopNameResolver;
    private final TransitLandFeedFetcher feedFetcher;

    private static final int TRANSFER_PENALTY_MINUTES = 5;
    private static final int DISRUPTION_PENALTY_MINUTES = 10;
    private static final int DEFAULT_TRANSFER_WALK_MINUTES = 3;
    private static final double PROXIMITY_METERS = 300.0;
    private static final int MAX_NEARBY_STOPS = 10;
    private static final int MAX_TRANSFER_OPTIONS = 10;
    private static final int MAX_RESULTS = 5;
    private static final int DEFAULT_TRAVEL_TIME = 15; // fallback if schedule data unavailable

    /** A transfer point may not make the trip longer than this multiple of the straight line... */
    private static final double MAX_DETOUR_FACTOR = 1.6;
    /** ...or than straight line + this slack (keeps short trips from being over-filtered). */
    private static final double DETOUR_SLACK_KM = 1.0;

    /** Live vehicle data (and the static GTFS used here) only exists for NYC. */
    private static final String LIVE_DATA_CITY = "NYC";

    /** Subway lines whose GTFS route_id is longer than one character (express variants, shuttles, SIR). */
    private static final Set<String> MULTI_CHAR_SUBWAY_ROUTES = Set.of("SI", "SIR", "FX", "6X", "7X", "GS", "FS");

    /**
     * Plans routes between two stops.
     *
     * @param originStopId    origin stop ID
     * @param destStopId      destination stop ID
     * @return ranked list of route options (max 5); empty when the stops are blank, the same
     *         station, or not connected by any known route
     */
    public List<RouteOption> planRoute(String originStopId, String destStopId) {
        if (isBlank(originStopId) || isBlank(destStopId)) {
            log.warn("Route planning requested with a blank stop id (origin='{}', dest='{}')", originStopId, destStopId);
            return List.of();
        }
        if (sameStation(originStopId, destStopId)) {
            log.info("Origin and destination are the same station ({}), nothing to plan", originStopId);
            return List.of();
        }

        log.info("Planning route from {} ({}) to {} ({})",
                originStopId, stopNameResolver.resolve(originStopId),
                destStopId, stopNameResolver.resolve(destStopId));

        Set<String> originRoutes = routeStopIndex.getRoutesForStop(originStopId);
        Set<String> destRoutes = routeStopIndex.getRoutesForStop(destStopId);
        log.info("Routes at origin: {} | Routes at dest: {}", originRoutes, destRoutes);

        List<RouteOption> options = new ArrayList<>();

        // Round 0: Direct routes
        options.addAll(findDirectRoutes(originStopId, destStopId));

        // Round 1: 1-transfer routes (only if we have fewer than 3 direct options)
        if (options.size() < 3) {
            options.addAll(findTransferRoutes(originStopId, destStopId));
        }

        // Score and rank
        options.forEach(this::scoreOption);
        options.sort(Comparator.comparingInt(RouteOption::getScore)
                .thenComparing(RouteOption::getRouteId));

        List<RouteOption> result = options.stream().limit(MAX_RESULTS).toList();
        log.info("Route plan: {} options found (direct={}, transfer={})",
                result.size(),
                result.stream().filter(o -> o.getTransfers() == 0).count(),
                result.stream().filter(o -> o.getTransfers() > 0).count());
        return result;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // ROUND 0: Direct routes
    // ═══════════════════════════════════════════════════════════════════════

    private List<RouteOption> findDirectRoutes(String originStopId, String destStopId) {
        Set<String> originRoutes = routeStopIndex.getRoutesForStop(originStopId);
        Set<String> destRoutes = routeStopIndex.getRoutesForStop(destStopId);

        // Intersection = routes serving both stops
        Set<String> directRoutes = new HashSet<>(originRoutes);
        directRoutes.retainAll(destRoutes);

        List<RouteOption> options = new ArrayList<>();
        for (String routeId : directRoutes) {
            int travelTime = legMinutes(routeId, originStopId, destStopId);

            RouteOption option = new RouteOption();
            option.setType("DIRECT");
            option.setTransfers(0);
            option.setRouteId(routeId);
            option.setRouteName(routeId);
            option.setMode(detectMode(routeId));
            option.setOriginStop(stopNameResolver.resolve(originStopId));
            option.setDestStop(stopNameResolver.resolve(destStopId));
            option.setTravelMinutes(travelTime);
            option.setLiveDelayMinutes(getLiveDelay(routeId));
            option.setDisrupted(isRouteDisrupted(routeId));
            setCoordinates(option, originStopId, destStopId, null);
            options.add(option);
        }
        return options;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // ROUND 1: 1-transfer routes
    // ═══════════════════════════════════════════════════════════════════════

    private List<RouteOption> findTransferRoutes(String originStopId, String destStopId) {
        Set<String> originRoutes = routeStopIndex.getRoutesForStop(originStopId);
        Set<String> destRoutes = routeStopIndex.getRoutesForStop(destStopId);
        double[] originCoords = stopNameResolver.getCoordinates(originStopId);
        double[] destCoords = stopNameResolver.getCoordinates(destStopId);

        Map<String, List<String>> nearbyMemo = new HashMap<>();
        Map<String, TransferCandidate> bestPerRoutePair = new HashMap<>();

        for (String routeA : originRoutes) {
            // A route that already reaches the destination is a direct option, not a transfer
            if (destRoutes.contains(routeA)) continue;

            // Copy: bus routes are mutated concurrently by the live feed fetcher
            for (String transferStop : new ArrayList<>(routeStopIndex.getStopsForRoute(routeA))) {
                // Skip stops that would send the rider far off course
                if (!isReasonableDetour(originCoords, destCoords, transferStop)) continue;

                for (String connected : connectedStops(transferStop, nearbyMemo)) {
                    for (String routeB : routeStopIndex.getRoutesForStop(connected)) {
                        if (routeB.equals(routeA)) continue;             // same route = not a transfer
                        if (originRoutes.contains(routeB)) continue;     // would be a direct option
                        if (!destRoutes.contains(routeB)) continue;      // routeB doesn't reach dest

                        int total = legMinutes(routeA, originStopId, transferStop)
                                + transferWalkMinutes(transferStop, connected)
                                + legMinutes(routeB, connected, destStopId);

                        String key = routeA + "→" + routeB;
                        TransferCandidate current = bestPerRoutePair.get(key);
                        if (current == null || total < current.totalMinutes()) {
                            bestPerRoutePair.put(key,
                                    new TransferCandidate(routeA, routeB, transferStop, connected, total));
                        }
                    }
                }
            }
        }

        return bestPerRoutePair.values().stream()
                .sorted(Comparator.comparingInt(TransferCandidate::totalMinutes)
                        .thenComparing(TransferCandidate::routeA)
                        .thenComparing(TransferCandidate::routeB))
                .limit(MAX_TRANSFER_OPTIONS)
                .map(c -> toTransferOption(c, originStopId, destStopId))
                .toList();
    }

    private RouteOption toTransferOption(TransferCandidate c, String originStopId, String destStopId) {
        RouteOption option = new RouteOption();
        option.setType("TRANSFER");
        option.setTransfers(1);
        option.setRouteId(c.routeA() + " → " + c.routeB());
        option.setRouteName(c.routeA() + " then " + c.routeB());
        option.setMode(detectMode(c.routeA()) + " → " + detectMode(c.routeB()));
        option.setOriginStop(stopNameResolver.resolve(originStopId));
        option.setDestStop(stopNameResolver.resolve(destStopId));
        option.setTransferStop(stopNameResolver.resolve(c.transferStop()));
        option.setTravelMinutes(c.totalMinutes());
        option.setLiveDelayMinutes(Math.max(getLiveDelay(c.routeA()), getLiveDelay(c.routeB())));
        option.setDisrupted(isRouteDisrupted(c.routeA()) || isRouteDisrupted(c.routeB()));
        setCoordinates(option, originStopId, destStopId, c.transferStop());
        return option;
    }

    /** Everything a rider can step to from this stop: itself, official transfers, nearby stops. */
    private Set<String> connectedStops(String stopId, Map<String, List<String>> nearbyMemo) {
        Set<String> connected = new LinkedHashSet<>();
        connected.add(stopId);
        connected.addAll(routeStopIndex.getTransferStops(stopId));
        connected.addAll(nearbyMemo.computeIfAbsent(stopId, this::findNearbyStops));
        return connected;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // SCORING
    // ═══════════════════════════════════════════════════════════════════════

    private void scoreOption(RouteOption option) {
        int score = option.getTravelMinutes()
                + (option.getTransfers() * TRANSFER_PENALTY_MINUTES)
                + option.getLiveDelayMinutes()
                + (option.isDisrupted() ? DISRUPTION_PENALTY_MINUTES : 0);
        option.setScore(score);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // HELPERS
    // ═══════════════════════════════════════════════════════════════════════

    /** Minutes to ride {@code routeId} from one stop to another: schedule first, geography as fallback. */
    private int legMinutes(String routeId, String fromStopId, String toStopId) {
        if (sameStation(fromStopId, toStopId)) return 0;
        int scheduled = routeStopIndex.getTravelTime(routeId, fromStopId, toStopId);
        return scheduled > 0 ? scheduled : estimateTravelTime(fromStopId, toStopId);
    }

    /** Official transfer time when transfers.txt defines one, otherwise a flat default. */
    private int transferWalkMinutes(String fromStopId, String toStopId) {
        int official = routeStopIndex.getTransferMinutes(fromStopId, toStopId);
        return official > 0 ? official : DEFAULT_TRANSFER_WALK_MINUTES;
    }

    /** Estimate travel time from geographic distance (fallback) */
    private int estimateTravelTime(String fromStopId, String toStopId) {
        double[] from = stopNameResolver.getCoordinates(fromStopId);
        double[] to = stopNameResolver.getCoordinates(toStopId);
        if (from == null || to == null) return DEFAULT_TRAVEL_TIME;

        double distKm = haversineKm(from[0], from[1], to[0], to[1]);
        return Math.max(2, (int) Math.ceil(distKm / 0.3)); // ~18 km/h average
    }

    /**
     * Indexed stops within {@link #PROXIMITY_METERS} of the given stop, NEAREST FIRST, one per
     * station (platforms of the same station are not separate transfer options).
     */
    private List<String> findNearbyStops(String stopId) {
        double[] coords = stopNameResolver.getCoordinates(stopId);
        if (coords == null) return new ArrayList<>();

        String ownStation = RouteStopIndex.baseStopId(stopId);
        Map<String, Double> distanceByStop = new HashMap<>();
        for (String otherStopId : routeStopIndex.getAllIndexedStopIds()) {
            if (RouteStopIndex.baseStopId(otherStopId).equals(ownStation)) continue;
            double[] otherCoords = stopNameResolver.getCoordinates(otherStopId);
            if (otherCoords == null) continue;
            double meters = haversineKm(coords[0], coords[1], otherCoords[0], otherCoords[1]) * 1000;
            if (meters <= PROXIMITY_METERS) distanceByStop.put(otherStopId, meters);
        }

        Map<String, String> nearestPerStation = new LinkedHashMap<>();
        distanceByStop.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .forEach(e -> nearestPerStation.putIfAbsent(RouteStopIndex.baseStopId(e.getKey()), e.getKey()));

        return nearestPerStation.values().stream().limit(MAX_NEARBY_STOPS)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    /** True unless going origin → stop → destination is wildly longer than going straight. */
    private boolean isReasonableDetour(double[] originCoords, double[] destCoords, String stopId) {
        if (originCoords == null || destCoords == null) return true; // cannot judge
        double[] stopCoords = stopNameResolver.getCoordinates(stopId);
        if (stopCoords == null) return true;

        double direct = haversineKm(originCoords[0], originCoords[1], destCoords[0], destCoords[1]);
        double via = haversineKm(originCoords[0], originCoords[1], stopCoords[0], stopCoords[1])
                + haversineKm(stopCoords[0], stopCoords[1], destCoords[0], destCoords[1]);
        return via <= Math.max(direct * MAX_DETOUR_FACTOR, direct + DETOUR_SLACK_KM);
    }

    /** Get live delay for a route from current vehicle data (exact route match only) */
    private int getLiveDelay(String routeId) {
        List<VehiclePosition> vehicles = feedFetcher.getVehiclesForRouteExact(LIVE_DATA_CITY, routeId);
        if (vehicles.isEmpty()) return 0;
        return vehicles.stream().mapToInt(VehiclePosition::getDelayMinutes).max().orElse(0);
    }

    /** Check if route has active disruptions (exact route match only) */
    private boolean isRouteDisrupted(String routeId) {
        List<VehiclePosition> vehicles = feedFetcher.getVehiclesForRouteExact(LIVE_DATA_CITY, routeId);
        return vehicles.stream().anyMatch(VehiclePosition::isDisrupted);
    }

    /** Sets origin/dest/transfer coordinates on a route option */
    private void setCoordinates(RouteOption option, String originStopId, String destStopId, String transferStopId) {
        double[] origin = stopNameResolver.getCoordinates(originStopId);
        if (origin != null) { option.setOriginLat(origin[0]); option.setOriginLon(origin[1]); }

        double[] dest = stopNameResolver.getCoordinates(destStopId);
        if (dest != null) { option.setDestLat(dest[0]); option.setDestLon(dest[1]); }

        if (transferStopId != null) {
            double[] transfer = stopNameResolver.getCoordinates(transferStopId);
            if (transfer != null) { option.setTransferLat(transfer[0]); option.setTransferLon(transfer[1]); }
        }
    }

    /**
     * Detects whether a route is subway or bus based on its ID pattern.
     *
     * Subway: single character (A-Z, 1-7), the express/shuttle variants (FX, 6X, 7X, GS, FS)
     * and Staten Island Railway (SI, SIR).
     * Bus: everything else (M15, B63, Bx12, Q58, ...)
     */
    private String detectMode(String routeId) {
        if (routeId == null || routeId.isEmpty()) return "TRANSIT";
        if (routeId.length() == 1) return "SUBWAY";
        if (MULTI_CHAR_SUBWAY_ROUTES.contains(routeId.toUpperCase())) return "SUBWAY";
        return "BUS";
    }

    private static boolean sameStation(String a, String b) {
        return RouteStopIndex.baseStopId(a).equals(RouteStopIndex.baseStopId(b));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** Haversine formula for distance between two coordinates */
    private double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double R = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    /** Best transfer found for one (routeA → routeB) pair. */
    private record TransferCandidate(String routeA, String routeB, String transferStop,
                                     String connectedStop, int totalMinutes) {}
}
