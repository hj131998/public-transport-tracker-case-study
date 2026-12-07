package com.tracker.controller;

import java.util.List;

import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.ComponentScan.Filter;
import org.springframework.context.annotation.FilterType;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tracker.config.WebConfig;
import com.tracker.model.RoutePlan;
import com.tracker.model.TransitResponse;
import com.tracker.model.VehiclePosition;
import com.tracker.model.enums.CrowdingLevel;
import com.tracker.model.enums.DataSource;
import com.tracker.model.enums.TransitMode;
import com.tracker.service.TransitAggregatorService;

@WebMvcTest(controllers = TransitController.class,
        excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = WebConfig.class))
class TransitControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockBean private TransitAggregatorService aggregatorService;

    @Test
    void getTransitData_returnsResponse() throws Exception {
        TransitResponse response = TransitResponse.builder()
                .city("NYC").routeId("L").dataSource(DataSource.LIVE).offline(false).build();
        when(aggregatorService.aggregate(eq("NYC"), eq("L"), eq(TransitMode.BUS))).thenReturn(response);

        mockMvc.perform(get("/api/v1/transit").param("city", "NYC").param("route", "L"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.city").value("NYC"))
                .andExpect(jsonPath("$.routeId").value("L"));
    }

    @Test
    void getTransitData_withSubwayMode() throws Exception {
        when(aggregatorService.aggregate(eq("NYC"), eq("L"), eq(TransitMode.SUBWAY)))
                .thenReturn(TransitResponse.builder().city("NYC").routeId("L").build());

        mockMvc.perform(get("/api/v1/transit")
                        .param("city", "NYC").param("route", "L").param("mode", "SUBWAY"))
                .andExpect(status().isOk());
    }

    @Test
    void getTransitData_missingRequiredParam_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/transit").param("city", "NYC"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getTransitData_invalidModeEnum_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/transit")
                        .param("city", "NYC").param("route", "L").param("mode", "PLANE"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("mode")));
    }

    @Test
    void getTransitData_blankRoute_returns400WithFieldName() throws Exception {
        mockMvc.perform(get("/api/v1/transit").param("city", "NYC").param("route", ""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("route")));
    }

    @Test
    void getVehicles_returnsList() throws Exception {
        List<VehiclePosition> vehicles = List.of(
                VehiclePosition.builder().vehicleId("V1").crowding(CrowdingLevel.LOW).build());
        when(aggregatorService.getVehicles(eq("NYC"), eq("L"), any())).thenReturn(vehicles);

        mockMvc.perform(get("/api/v1/transit/L/vehicles").param("city", "NYC"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].vehicleId").value("V1"));
    }

    @Test
    void getAlerts_returnsList() throws Exception {
        when(aggregatorService.getAlerts(eq("NYC"), eq("L"), any())).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/transit/L/alerts").param("city", "NYC"))
                .andExpect(status().isOk());
    }

    @Test
    void planRoute_returnsPlan() throws Exception {
        when(aggregatorService.planRoute("NYC", "A", "B"))
                .thenReturn(RoutePlan.builder().estimatedMinutes(20).build());

        mockMvc.perform(get("/api/v1/routes/plan")
                        .param("city", "NYC").param("from", "A").param("to", "B"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estimatedMinutes").value(20));
    }

    @Test
    void getAlternatives_appendsAltSuffix() throws Exception {
        when(aggregatorService.planRoute("NYC", "L", "L-ALT"))
                .thenReturn(RoutePlan.builder().estimatedMinutes(25).build());

        mockMvc.perform(get("/api/v1/routes/L/alternatives").param("city", "NYC"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estimatedMinutes").value(25));
    }
}
