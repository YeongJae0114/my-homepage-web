package com.myhome.backend.domain.alex;

import com.myhome.backend.config.AlexProperties;
import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/** Alex's voice, from Google Cloud Text-to-Speech. Whenever it is missing the phone speaks with its own. */
@Slf4j
@Service
public class AlexVoiceService {

	/** Google gives a million characters of this kind of voice a month for free; stop well before. */
	static final int MONTHLY_CHARACTERS = 900_000;
	private static final String VOICE = "ko-KR-Chirp3-HD-Kore";
	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private record Speech(String audioContent) {
	}

	private final AlexProperties properties;
	private final AlexCounter counter;
	private final RestClient restClient;

	@Autowired
	public AlexVoiceService(AlexProperties properties, AlexCounter counter) {
		this(properties, counter, RestClient.builder().requestFactory(requestFactory()).baseUrl("https://texttospeech.googleapis.com").build());
	}

	AlexVoiceService(AlexProperties properties, AlexCounter counter, RestClient restClient) {
		this.properties = properties;
		this.counter = counter;
		this.restClient = restClient;
	}

	private static SimpleClientHttpRequestFactory requestFactory() {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(TIMEOUT);
		factory.setReadTimeout(TIMEOUT);
		return factory;
	}

	/** MP3, or empty when there is no key, the month is used up or Google does not answer. */
	public Optional<byte[]> speak(String text) {
		if (!StringUtils.hasText(properties.ttsApiKey())
				|| !counter.take("speech:" + YearMonth.now(ZoneId.of("Asia/Seoul")), text.length(), MONTHLY_CHARACTERS)) {
			return Optional.empty();
		}
		try {
			Speech speech = restClient.post().uri("/v1/text:synthesize")
					.header("X-Goog-Api-Key", properties.ttsApiKey().trim())
					.body(Map.of(
							"input", Map.of("text", text),
							"voice", Map.of("languageCode", "ko-KR", "name", VOICE),
							"audioConfig", Map.of("audioEncoding", "MP3")))
					.retrieve().body(Speech.class);
			return Optional.ofNullable(speech).map(Speech::audioContent).map(Base64.getDecoder()::decode);
		} catch (RuntimeException exception) {
			log.warn("Google did not speak for Alex: {}", exception.getMessage());
			return Optional.empty();
		}
	}
}
