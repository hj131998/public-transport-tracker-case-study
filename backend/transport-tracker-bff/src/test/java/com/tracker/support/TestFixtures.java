package com.tracker.support;

import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;

import java.util.List;

/**
 * Reusable test data builders so individual tests stay focused on behaviour.
 */
public final class TestFixtures {

    private TestFixtures() {
    }

    public static VehiclePosition vehicle(int delayMinutes, boolean disrupted, CrowdingLevel crowding) {
        return VehiclePosition.builder()
                .vehicleId("V-" + delayMinutes)
                .lat(40.75).lon(-73.99)
                .nextStop("14th St")
                .eta(delayMinutes + " min")
                .crowding(crowding)
                .delayMinutes(delayMinutes)
                .disrupted(disrupted)
                .build();
    }

    public static VehiclePosition onTimeVehicle() {
        return vehicle(0, false, CrowdingLevel.LOW);
    }

    public static List<VehiclePosition> oneOnTimeVehicle() {
        return List.of(onTimeVehicle());
    }
}
