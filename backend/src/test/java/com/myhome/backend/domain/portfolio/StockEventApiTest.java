package com.myhome.backend.domain.portfolio;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.myhome.backend.domain.portfolio.client.GeminiReportClient;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url="
		+ "jdbc:h2:mem:portfolio_stock_event_api_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1")
@WithMockUser(roles = "OWNER")
class StockEventApiTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private GeminiReportClient geminiClient;

	@Test
	void pastedNotesAreCheckedFirstThenSavedEditedAndDeleted() throws Exception {
		String created = send(post("/api/portfolio/watchlist/quick-add"), """
				{"symbol":"NVDA","name":"엔비디아","market":"NASDAQ","instrumentType":"STOCK"}""")
				.andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString();
		int id = JsonPath.read(created, "$.instrumentId");
		LocalDate day = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(9);

		// The owner's notes may only go to the paid key (third argument).
		when(geminiClient.writeForEvents(anyString(), anyString(), eq(true))).thenReturn("""
				{"events":[
				 {"title":"집단소송 신청 마감","dateFrom":"%s","dateTo":null,"confirmed":true,"checklist":["대표 원고 신청","  "]},
				 {"title":"재무 점검","dateFrom":"미정","dateTo":"2027-01-01","confirmed":true,"checklist":["DSO 75일 초과"]},
				 {"title":"","dateFrom":null}]}""".formatted(day));
		send(post("/api/portfolio/instruments/%d/events/parse".formatted(id)), "{\"text\":\"메모\"}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.length()").value(2))
				.andExpect(jsonPath("$[0].checklist").value("대표 원고 신청"))
				.andExpect(jsonPath("$[1].dateFrom").doesNotExist())
				.andExpect(jsonPath("$[1].confirmed").value(false));
		stock(id).andExpect(jsonPath("$.tracked").value(true)).andExpect(jsonPath("$.events.length()").value(0));

		send(post("/api/portfolio/instruments/%d/events".formatted(id)), """
				{"events":[{"title":"집단소송 신청 마감","dateFrom":"%s","confirmed":true,"checklist":"대표 원고 신청","muted":false,"done":false},
				 {"title":"재무 점검","confirmed":false,"muted":false,"done":false}]}""".formatted(day)).andExpect(status().isNoContent());
		int eventId = JsonPath.read(stock(id).andExpect(jsonPath("$.events.length()").value(2))
				.andExpect(jsonPath("$.events[0].status").value("CONFIRMED"))
				.andReturn().getResponse().getContentAsString(), "$.events[0].id");
		mockMvc.perform(get("/api/portfolio/stock-events")).andExpect(status().isOk())
				.andExpect(jsonPath("$.events.length()").value(1))
				.andExpect(jsonPath("$.stocks[0].sources[0].state").value("WAITING"));

		send(put("/api/portfolio/stock-events/" + eventId), """
				{"title":"마감","dateFrom":"2027-01-08","dateTo":"2027-01-01","confirmed":true,"muted":false,"done":false}""").andExpect(status().isBadRequest());
		send(put("/api/portfolio/stock-events/" + eventId), """
				{"title":"마감","dateFrom":"2027-01-08","checklist":"[x] 대표 원고 신청","confirmed":true,"muted":false,"done":true}""").andExpect(status().isNoContent());
		stock(id).andExpect(jsonPath("$.events[0].status").value("DONE")).andExpect(jsonPath("$.events[0].title").value("마감"));
		mockMvc.perform(delete("/api/portfolio/stock-events/" + eventId).with(csrf())).andExpect(status().isNoContent());
		stock(id).andExpect(jsonPath("$.events.length()").value(1));

		send(put("/api/portfolio/instruments/%d/event-settings".formatted(id)),
				"{\"alertsEnabled\":true,\"remindWeek\":false,\"remindDay\":true}").andExpect(status().isNoContent());
		stock(id).andExpect(jsonPath("$.settings.remindWeek").value(false));

		when(geminiClient.writeForEvents(anyString(), anyString(), eq(true))).thenThrow(new IllegalStateException("이번 달 한도"));
		send(post("/api/portfolio/instruments/%d/events/parse".formatted(id)), "{\"text\":\"메모\"}")
				.andExpect(status().isBadGateway());
	}

	private ResultActions stock(int id) throws Exception {
		return mockMvc.perform(get("/api/portfolio/instruments/%d/events".formatted(id))).andExpect(status().isOk());
	}

	private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
		return mockMvc.perform(request.with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body));
	}
}
