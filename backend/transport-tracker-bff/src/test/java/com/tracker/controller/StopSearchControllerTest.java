package com.tracker.controller;

import java.util.List;

import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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

import com.tracker.client.proto.StopNameResolver;
import com.tracker.config.WebConfig;
import com.tracker.controller.StopSearchController.StopResult;

@WebMvcTest(controllers = StopSearchController.class,
        excludeFilters = @Filter(type = FilterType.ASSIGNABLE_TYPE, classes = WebConfig.class))
class StopSearchControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockBean private StopNameResolver stopNameResolver;

    @Test
    void search_returnsMatches() throws Exception {
        when(stopNameResolver.searchStops(eq("UNION"), anyInt()))
                .thenReturn(List.of(new StopResult("L06", "Union Sq", 40.7, -73.9)));

        mockMvc.perform(get("/api/v1/stops/search").param("q", "union"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].stopId").value("L06"))
                .andExpect(jsonPath("$[0].name").value("Union Sq"));
    }

    @Test
    void search_shortQuery_returnsEmptyWithoutSearching() throws Exception {
        mockMvc.perform(get("/api/v1/stops/search").param("q", "a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());

        verify(stopNameResolver, never()).searchStops(org.mockito.ArgumentMatchers.anyString(), anyInt());
    }

    @Test
    void search_respectsLimitParam() throws Exception {
        when(stopNameResolver.searchStops(eq("UNION"), eq(3))).thenReturn(List.of());

        mockMvc.perform(get("/api/v1/stops/search").param("q", "union").param("limit", "3"))
                .andExpect(status().isOk());

        verify(stopNameResolver).searchStops("UNION", 3);
    }
}
