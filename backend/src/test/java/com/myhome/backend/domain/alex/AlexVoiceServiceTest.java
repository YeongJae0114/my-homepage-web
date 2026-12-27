package com.myhome.backend.domain.alex;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.myhome.backend.config.AlexProperties;
import com.myhome.backend.domain.alex.AlexVoiceService.SynthesizedAudio;
import com.myhome.backend.domain.alex.AlexVoiceService.TtsProvider;
import com.myhome.backend.domain.alex.AlexVoiceService.UpdateVoiceSettingsRequest;
import com.myhome.backend.domain.alex.AlexVoiceService.VoiceSettingsResponse;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class AlexVoiceServiceTest {

	private JdbcClient jdbcClient;
	private AlexCounter counter;

	@BeforeEach
	void setUp() {
		DriverManagerDataSource dataSource = new DriverManagerDataSource(
				"jdbc:h2:mem:alex_voice_" + System.nanoTime() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
		new ResourceDatabasePopulator(
				new ClassPathResource("db/migration/V22__create_alex_briefings.sql"),
				new ClassPathResource("db/migration/V23__create_alex_voice_settings.sql")
		).execute(dataSource);
		jdbcClient = JdbcClient.create(dataSource);
		counter = new AlexCounter(jdbcClient);
	}

	@Test
	void synthesizesWavWithGeminiTtsAndMp3WithCloudTtsAndRespectsDisableSwitch() {
		RestClient.Builder geminiBuilder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer geminiServer = MockRestServiceServer.bindTo(geminiBuilder).build();
		RestClient.Builder cloudBuilder = RestClient.builder().baseUrl("https://cloudtts.test");
		MockRestServiceServer cloudServer = MockRestServiceServer.bindTo(cloudBuilder).build();

		byte[] fakePcm = new byte[] {1, 2, 3, 4, 5, 6, 7, 8};
		String pcmBase64 = Base64.getEncoder().encodeToString(fakePcm);
		geminiServer.expect(once(), requestTo("https://gemini.test/v1beta/models/gemini-2.5-flash-preview-tts:generateContent"))
				.andExpect(header("x-goog-api-key", "alex-tts-key"))
				.andExpect(content().string(containsString("\"voiceName\":\"Kore\"")))
				.andRespond(withSuccess("""
						{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;rate=24000","data":"%s"}}]}}]}"""
						.formatted(pcmBase64), MediaType.APPLICATION_JSON));

		byte[] fakeMp3 = "ID3-MP3".getBytes(StandardCharsets.US_ASCII);
		cloudServer.expect(once(), requestTo("https://cloudtts.test/v1/text:synthesize"))
				.andExpect(header("X-Goog-Api-Key", "alex-tts-key"))
				.andExpect(content().string(containsString("\"name\":\"ko-KR-Chirp3-HD-Kore\"")))
				.andRespond(withSuccess("""
						{"audioContent":"%s"}""".formatted(Base64.getEncoder().encodeToString(fakeMp3)), MediaType.APPLICATION_JSON));

		AlexVoiceService service = new AlexVoiceService(
				new AlexProperties("hash", "alex-tts-key", null),
				counter, jdbcClient, geminiBuilder.build(), cloudBuilder.build());

		// 1. Default settings use GEMINI_TTS + Kore
		VoiceSettingsResponse initial = service.getSettings();
		assertThat(initial.enabled()).isTrue();
		assertThat(initial.provider()).isEqualTo(TtsProvider.GEMINI_TTS);
		assertThat(initial.voiceName()).isEqualTo("Kore");
		assertThat(initial.keyConfigured()).isTrue();
		assertThat(initial.monthlyUsedChars()).isZero();

		Optional<SynthesizedAudio> wav = service.synthesize("안녕하세요 대표님");
		assertThat(wav).isPresent();
		assertThat(wav.get().contentType()).isEqualTo("audio/wav");
		int expectedSilence = (24_000 * (AlexVoiceService.WAV_LEAD_SILENCE_MS + AlexVoiceService.WAV_TRAIL_SILENCE_MS) / 1000) * 2;
		assertThat(wav.get().bytes().length).isEqualTo(44 + expectedSilence + fakePcm.length);
		assertThat(new String(wav.get().bytes(), 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
		assertThat(new String(wav.get().bytes(), 8, 4, StandardCharsets.US_ASCII)).isEqualTo("WAVE");
		assertThat(service.getSettings().monthlyUsedChars()).isEqualTo("안녕하세요 대표님".length());

		// Second call with the same text hits the same-day in-memory cache without calling Gemini again
		Optional<SynthesizedAudio> cachedWav = service.synthesize("안녕하세요 대표님");
		assertThat(cachedWav).isPresent();
		assertThat(cachedWav.get().bytes()).isEqualTo(wav.get().bytes());
		assertThat(service.getSettings().monthlyUsedChars()).isEqualTo("안녕하세요 대표님".length());

		// 2. Switch to CLOUD_TTS from app settings -> voice stays unified as Kore
		VoiceSettingsResponse updated = service.updateSettings(new UpdateVoiceSettingsRequest(
				true, TtsProvider.CLOUD_TTS, "Charon", null, new BigDecimal("1.10")));
		assertThat(updated.provider()).isEqualTo(TtsProvider.CLOUD_TTS);
		assertThat(updated.voiceName()).isEqualTo("Kore");

		Optional<SynthesizedAudio> mp3 = service.synthesize("테스트");
		assertThat(mp3).isPresent();
		assertThat(mp3.get().contentType()).isEqualTo("audio/mpeg");
		assertThat(mp3.get().bytes()).isEqualTo(fakeMp3);

		// 3. Disable TTS from app settings -> returns empty without calling Google
		service.updateSettings(new UpdateVoiceSettingsRequest(false, TtsProvider.GEMINI_TTS, "Kore", null, new BigDecimal("1.00")));
		assertThat(service.synthesize("꺼졌을 때")).isEmpty();

		geminiServer.verify();
		cloudServer.verify();
	}

	@Test
	void retriesOnceWhenGeminiTtsReturns429SoWeatherStillUsesGoogleVoice() {
		RestClient.Builder geminiBuilder = RestClient.builder().baseUrl("https://gemini.test");
		MockRestServiceServer geminiServer = MockRestServiceServer.bindTo(geminiBuilder).build();

		byte[] fakePcm = new byte[] {10, 20, 30, 40};
		String pcmBase64 = Base64.getEncoder().encodeToString(fakePcm);
		String url = "https://gemini.test/v1beta/models/gemini-2.5-flash-preview-tts:generateContent";
		geminiServer.expect(once(), requestTo(url)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
		geminiServer.expect(once(), requestTo(url)).andRespond(withSuccess("""
				{"candidates":[{"content":{"parts":[{"inlineData":{"mimeType":"audio/L16;rate=24000","data":"%s"}}]}}]}"""
				.formatted(pcmBase64), MediaType.APPLICATION_JSON));

		AlexVoiceService service = new AlexVoiceService(
				new AlexProperties("hash", "alex-tts-key", null),
				counter, jdbcClient, geminiBuilder.build(), RestClient.builder().build());

		Optional<SynthesizedAudio> wav = service.synthesize("오늘 날씨입니다. 지금 기온은 영하 2도입니다.");
		assertThat(wav).isPresent();
		assertThat(wav.get().contentType()).isEqualTo("audio/wav");
		geminiServer.verify();
	}
}
