package com.myhome.backend.domain.alex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.myhome.backend.config.AlexProperties;
import com.myhome.backend.domain.alex.AlexMarketService.MarketResponse;
import com.myhome.backend.domain.alex.AlexMarketService.QuoteResponse;
import com.myhome.backend.domain.alex.AlexMarketService.Session;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AlexSecurityTest {

	private static final String TOKEN = "Bearer test-device-token";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JsonMapper jsonMapper;

	@Test
	void onlyTheDeviceTokenOpensAlex() throws Exception {
		mockMvc.perform(get("/api/alex/market")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/alex/briefing")).andExpect(status().isUnauthorized());
		mockMvc.perform(post("/api/alex/ask")).andExpect(status().isUnauthorized());
		mockMvc.perform(post("/api/alex/speech")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/alex/voice-settings")).andExpect(status().isUnauthorized());
		mockMvc.perform(put("/api/alex/voice-settings")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/alex/voice-settings").header("Authorization", TOKEN))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.enabled").value(true))
				.andExpect(jsonPath("$.provider").value("GEMINI_TTS"))
				.andExpect(jsonPath("$.voiceName").value("Kore"));
		mockMvc.perform(put("/api/alex/voice-settings").header("Authorization", TOKEN)
						.contentType("application/json")
						.content("{\"enabled\":false,\"provider\":\"CLOUD_TTS\",\"voiceName\":\"Charon\",\"speakingRate\":1.05}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.enabled").value(false))
				.andExpect(jsonPath("$.provider").value("CLOUD_TTS"))
				.andExpect(jsonPath("$.voiceName").value("Charon"));
		// Without a Google key the phone is told to use its own voice; without a question there is nothing to answer.
		mockMvc.perform(post("/api/alex/speech").header("Authorization", TOKEN).contentType("application/json").content("{\"text\":\"안녕\"}"))
				.andExpect(status().isNoContent());
		mockMvc.perform(post("/api/alex/ask").header("Authorization", TOKEN).contentType("application/json").content("{\"question\":\" \"}"))
				.andExpect(status().isBadRequest());
		mockMvc.perform(get("/api/alex/market").header("Authorization", "Bearer wrong")).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/alex/market").header("Authorization", TOKEN))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.quotes.length()").value(4))
				// No KIS key in tests: no numbers, rather than made-up ones.
				.andExpect(jsonPath("$.quotes[0].name").value("KOSPI"))
				.andExpect(jsonPath("$.quotes[0].price").value((Object) null));
	}

	@Test
	void theDeviceTokenDoesNotOpenThePortfolio() throws Exception {
		mockMvc.perform(get("/api/portfolio/dashboard").header("Authorization", TOKEN)).andExpect(status().isUnauthorized());
		mockMvc.perform(get("/api/portfolio/dashboard").with(user("owner").roles("OWNER"))).andExpect(status().isOk());
	}

	/** The app reads the time as ISO text and the price as a number. */
	@Test
	void sendsPricesInTheFormTheAppReads() {
		String json = jsonMapper.writeValueAsString(new MarketResponse(Session.KR_OPEN, List.of(
				new QuoteResponse("KOSPI", null, new BigDecimal("4120.35"), new BigDecimal("0.80"), Instant.parse("2026-12-23T01:05:00Z")))));
		assertThat(json).contains("\"session\":\"KR_OPEN\"", "\"price\":4120.35", "\"asOf\":\"2026-12-23T01:05:00Z\"");
	}

	@Test
	void withoutAHashNothingIsAccepted() {
		assertThat(new AlexProperties("", null, null).accepts("Bearer ")).isFalse();
		assertThat(new AlexProperties(null, null, null).accepts(TOKEN)).isFalse();
	}
}
