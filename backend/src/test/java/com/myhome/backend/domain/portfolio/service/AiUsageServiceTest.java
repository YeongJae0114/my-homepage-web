package com.myhome.backend.domain.portfolio.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.myhome.backend.domain.portfolio.client.DiscordNotificationSender;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class AiUsageServiceTest {

	private final DiscordNotificationSender discord = mock(DiscordNotificationSender.class);
	private JdbcClient jdbc;
	private AiUsageService service;

	@BeforeEach
	void setUp() {
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:ai_usage_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		new ResourceDatabasePopulator(new ClassPathResource("db/migration/V21__create_portfolio_ai_usage.sql")).execute(dataSource);
		jdbc = JdbcClient.create(dataSource);
		service = new AiUsageService(jdbc, discord, new BigDecimal("2"), new BigDecimal("0.65"));
	}

	@Test
	void pricesCachedInputSeparatelyAndChargesUnknownModelsAtTheDearestRate() {
		assertThat(AiUsageService.cost("gpt-6.2-sol", 10_000, 0, 5_000)).isEqualByComparingTo("0.07");
		assertThat(AiUsageService.cost("gpt-6.2-sol", 10_000, 10_000, 0)).isEqualByComparingTo("0.001");
		assertThat(AiUsageService.cost("gemini-3.5-flash-lite", 1_000_000, 0, 0)).isEqualByComparingTo("0.30");
		assertThat(AiUsageService.cost("gpt-9-new", 1_000_000, 0, 0)).isEqualByComparingTo("8");
	}

	@Test
	void eachProviderHasItsOwnBudgetAndFreeOrOldCallsCostNothing() {
		service.record("GEMINI", "gemini-3.8-flash", 2_000_000, 0, 0);
		jdbc.sql("update portfolio_ai_usage set called_at = ?").param(OffsetDateTime.now().minusDays(40)).update();
		clearInvocations(discord);
		service.record(AiUsageService.GEMINI_FREE, "gemini-3.8-flash", 2_000_000, 0, 0);
		assertThat(service.isNearLimit("GEMINI")).isFalse();
		verifyNoInteractions(discord);

		service.record("GEMINI", "gemini-3.8-flash", 1_100_000, 0, 0);
		assertThat(service.isNearLimit("GEMINI")).isTrue();
		assertThat(service.isExhausted("GEMINI")).isFalse();
		assertThat(service.isNearLimit("OPENAI")).isFalse();

		service.record("GEMINI", "gemini-3.8-flash", 1_000, 0, 0);
		verify(discord, times(1)).send(argThat(message -> message.title().contains("Gemini 사용량이 곧 부족")), eq(true));

		service.record("OPENAI", "gpt-6.2-sol", 0, 0, 65_000);
		verify(discord).send(argThat(message -> message.title().contains("GPT 이번 달 예산을 모두")), eq(true));
		assertThatThrownBy(() -> service.requireBudget("OPENAI")).hasMessageContaining("GPT").hasMessageContaining("$0.65");
		service.requireBudget("GEMINI");

		// Alex's $2.00 is its own: spending it stops only Alex.
		service.record(AiUsageService.ALEX, "gemini-3.5-flash-lite", 0, 0, 800_000);
		assertThat(service.isExhausted(AiUsageService.ALEX)).isTrue();
		service.requireBudget("GEMINI");
	}
}
