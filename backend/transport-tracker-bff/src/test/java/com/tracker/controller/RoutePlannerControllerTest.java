package com.tracker.controller;

import java.util.List;

import org.junit.jupiter.api.Test;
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
import com.tracker.planner.RouteOption;
import com.tracker.planner.RoutePlannerEngine;

@WebMvcTest(controllers = RoutePlannerController.class,
        excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = WebConfig.class))
class RoutePlannerControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockBean private RoutePlannerEngine plannerEngine;

    @Test
    void planRoute_returnsOptions() throws Exception {
        RouteOption option = new RouteOption();
        option.setType("DIRECT");
        option.setRouteId("L");
        option.setScore(10);
        when(plannerEngine.planRoute("O", "D")).thenReturn(List.of(option));

        mockMvc.perform(get("/api/v1/planner/plan")
                        .param("fromStopId", "O").param("toStopId", "D"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].routeId").value("L"))
                .andExpect(jsonPath("$[0].type").value("DIRECT"));
    }

    @Test
    void planRoute_missingParam_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/planner/plan").param("fromStopId", "O"))
                .andExpect(status().isBadRequest());
    }
}
