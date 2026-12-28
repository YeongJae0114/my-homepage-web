package com.myhome.backend.domain.alex;

import com.myhome.backend.config.AlexProperties;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Alex's voice synthesis with app-configurable settings (stored in alex_voice_settings):
 * - GEMINI_TTS (default): Google AI Studio Gemini TTS (gemini-2.5-flash-preview-tts), returns WAV
 * - CLOUD_TTS: Google Cloud Text-to-Speech (Chirp 3 HD), returns MP3
 * Whenever disabled, unconfigured, over monthly cap, or Google fails, returns empty so the phone uses its own voice.
 */
@Slf4j
@Service
public class AlexVoiceService {

	/** Google gives a million characters / generous budget a month; stop well before. */
	static final int MONTHLY_CHARACTERS = 900_000;
	static final String UNIFIED_VOICE = "Kore";
	static final String DEFAULT_VOICE = UNIFIED_VOICE;
	static final String DEFAULT_STYLE_PROMPT = "항상 동일한 차분하고 정중한 한국어 여성 비서 목소리와 일정한 속도로 아래 문장만 그대로 읽어 주세요.";
	static final BigDecimal DEFAULT_SPEAKING_RATE = new BigDecimal("1.00");

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final String GEMINI_TTS_MODEL = "gemini-2.5-flash-preview-tts";
	private static final Duration TIMEOUT = Duration.ofSeconds(18);
	private static final int DEFAULT_PCM_SAMPLE_RATE = 24_000;
	/** Pre-roll silence prevents Samsung/Android audio amp ramp-in from making the first words start quiet. */
	static final int WAV_LEAD_SILENCE_MS = 350;
	static final int WAV_TRAIL_SILENCE_MS = 150;
	private static final long RETRY_DELAY_MS = 800L;
	private static final int MAX_GEMINI_ATTEMPTS = 2;
	private static final int MAX_CLOUD_ATTEMPTS = 2;
	private static final int MAX_CACHE_ENTRIES = 64;
	private static final double GEMINI_TTS_TEMPERATURE = 0.5;
	private static final Pattern RATE_PATTERN = Pattern.compile("rate=(\\d+)");
	private static final JsonMapper JSON = JsonMapper.builder().build();

	public enum TtsProvider {
		GEMINI_TTS,
		CLOUD_TTS
	}

	public record VoiceOption(String name, String label) {
	}

	public static final List<VoiceOption> AVAILABLE_VOICES = List.of(
			new VoiceOption(UNIFIED_VOICE, "Kore (통일 비서 음성 · 차분한 여성)"));

	public record SynthesizedAudio(byte[] bytes, String contentType) {
	}

	public record VoiceSettingsResponse(
			boolean enabled,
			TtsProvider provider,
			String voiceName,
			String stylePrompt,
			BigDecimal speakingRate,
			boolean keyConfigured,
			int monthlyUsedChars,
			int monthlyLimitChars,
			List<VoiceOption> availableVoices
	) {
	}

	public record UpdateVoiceSettingsRequest(
			@NotNull Boolean enabled,
			@NotNull TtsProvider provider,
			@Size(max = 60) String voiceName,
			@Size(max = 200) String stylePrompt,
			@DecimalMin("0.75") @DecimalMax("1.35") BigDecimal speakingRate
	) {
	}

	private record StoredSettings(
			boolean enabled,
			TtsProvider provider,
			String voiceName,
			String stylePrompt,
			BigDecimal speakingRate
	) {
		static StoredSettings defaults() {
			return new StoredSettings(true, TtsProvider.GEMINI_TTS, DEFAULT_VOICE, DEFAULT_STYLE_PROMPT, DEFAULT_SPEAKING_RATE);
		}
	}

	private record CloudSpeech(String audioContent) {
	}

	private final AlexProperties properties;
	private final AlexCounter counter;
	private final JdbcClient jdbcClient;
	private final RestClient geminiRestClient;
	private final RestClient cloudRestClient;
	private final TtsProvider defaultProvider;
	private final long retryDelayMs;
	private final Object geminiSynthesisLock = new Object();
	private final Map<String, SynthesizedAudio> audioCache = new ConcurrentHashMap<>();
	private final AtomicBoolean prewarming = new AtomicBoolean(false);
	private final AtomicInteger activeLiveRequests = new AtomicInteger(0);
	private volatile LocalDate cacheDate = LocalDate.now(SEOUL);

	@Autowired
	public AlexVoiceService(AlexProperties properties, AlexCounter counter, JdbcClient jdbcClient) {
		this(properties, counter, jdbcClient,
				RestClient.builder().requestFactory(requestFactory()).baseUrl("https://generativelanguage.googleapis.com").build(),
				RestClient.builder().requestFactory(requestFactory()).baseUrl("https://texttospeech.googleapis.com").build(),
				TtsProvider.GEMINI_TTS, RETRY_DELAY_MS);
	}

	/** Backwards-compatible package-private constructor for legacy Cloud TTS unit tests. */
	AlexVoiceService(AlexProperties properties, AlexCounter counter, RestClient cloudRestClient) {
		this(properties, counter, null, cloudRestClient, cloudRestClient, TtsProvider.CLOUD_TTS, 0L);
	}

	AlexVoiceService(
			AlexProperties properties,
			AlexCounter counter,
			JdbcClient jdbcClient,
			RestClient geminiRestClient,
			RestClient cloudRestClient
	) {
		this(properties, counter, jdbcClient, geminiRestClient, cloudRestClient, TtsProvider.GEMINI_TTS, 0L);
	}

	private AlexVoiceService(
			AlexProperties properties,
			AlexCounter counter,
			JdbcClient jdbcClient,
			RestClient geminiRestClient,
			RestClient cloudRestClient,
			TtsProvider defaultProvider,
			long retryDelayMs
	) {
		this.properties = properties;
		this.counter = counter;
		this.jdbcClient = jdbcClient;
		this.geminiRestClient = geminiRestClient;
		this.cloudRestClient = cloudRestClient;
		this.defaultProvider = defaultProvider;
		this.retryDelayMs = retryDelayMs;
	}

	private static SimpleClientHttpRequestFactory requestFactory() {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(TIMEOUT);
		factory.setReadTimeout(TIMEOUT);
		return factory;
	}

	public VoiceSettingsResponse getSettings() {
		StoredSettings stored = loadSettings();
		return toResponse(stored);
	}

	public VoiceSettingsResponse updateSettings(UpdateVoiceSettingsRequest request) {
		boolean enabled = Boolean.TRUE.equals(request.enabled());
		TtsProvider provider = request.provider() == null ? TtsProvider.GEMINI_TTS : request.provider();
		// Always keep Alex on one unified voice so every part sounds like the exact same secretary.
		String voiceName = UNIFIED_VOICE;
		String stylePrompt = StringUtils.hasText(request.stylePrompt()) ? request.stylePrompt().trim() : null;
		BigDecimal speakingRate = request.speakingRate() == null ? DEFAULT_SPEAKING_RATE : request.speakingRate();

		OffsetDateTime now = OffsetDateTime.now(SEOUL);
		int updated = jdbcClient.sql("""
				update alex_voice_settings
				set enabled = ?, provider = ?, voice_name = ?, style_prompt = ?, speaking_rate = ?, updated_at = ?
				where id = 1
				""")
				.params(enabled, provider.name(), voiceName, stylePrompt, speakingRate, now)
				.update();
		if (updated == 0) {
			jdbcClient.sql("""
					insert into alex_voice_settings (id, enabled, provider, voice_name, style_prompt, speaking_rate, updated_at)
					values (1, ?, ?, ?, ?, ?, ?)
					""")
					.params(enabled, provider.name(), voiceName, stylePrompt, speakingRate, now)
					.update();
		}
		audioCache.clear();
		return toResponse(new StoredSettings(enabled, provider, voiceName, stylePrompt, speakingRate));
	}

	/** Convenience wrapper returning raw audio bytes. */
	public Optional<byte[]> speak(String text) {
		return synthesize(text).map(SynthesizedAudio::bytes);
	}

	/** Best-effort background pre-warming (scheduled 06:15 job only) that immediately yields to any live request. */
	public void prewarmAsync(List<String> texts) {
		if (!StringUtils.hasText(properties.ttsApiKey()) || texts == null || texts.isEmpty()) {
			return;
		}
		List<String> copy = texts.stream().filter(StringUtils::hasText).toList();
		if (copy.isEmpty() || !prewarming.compareAndSet(false, true)) {
			return;
		}
		Thread thread = new Thread(() -> {
			try {
				for (String text : copy) {
					if (activeLiveRequests.get() > 0) {
						log.debug("TTS prewarm yielding to live speech request");
						break;
					}
					try {
						synthesizeInternal(text);
					} catch (RuntimeException exception) {
						log.debug("TTS prewarm skipped: {}", exception.getMessage());
					}
				}
			} finally {
				prewarming.set(false);
			}
		}, "alex-tts-prewarm");
		thread.setDaemon(true);
		thread.start();
	}

	/** Audio bytes + MIME type, or empty when disabled, unconfigured, over monthly cap, or Google fails. */
	public Optional<SynthesizedAudio> synthesize(String text) {
		activeLiveRequests.incrementAndGet();
		try {
			return synthesizeInternal(text);
		} finally {
			activeLiveRequests.decrementAndGet();
		}
	}

	private Optional<SynthesizedAudio> synthesizeInternal(String text) {
		if (!StringUtils.hasText(text) || !StringUtils.hasText(properties.ttsApiKey())) {
			return Optional.empty();
		}
		StoredSettings settings = loadSettings();
		if (!settings.enabled()) {
			return Optional.empty();
		}
		LocalDate today = LocalDate.now(SEOUL);
		if (!today.equals(cacheDate)) {
			audioCache.clear();
			cacheDate = today;
		}
		String key = cacheKey(settings, text);
		SynthesizedAudio cached = audioCache.get(key);
		if (cached != null) {
			return Optional.of(cached);
		}
		if (!counter.take(monthlyCounterKey(), text.length(), MONTHLY_CHARACTERS)) {
			return Optional.empty();
		}
		Optional<SynthesizedAudio> result = switch (settings.provider()) {
			case GEMINI_TTS -> synthesizeWithGemini(text, settings);
			case CLOUD_TTS -> synthesizeWithCloudTts(text, settings);
		};
		result.ifPresent(audio -> {
			if (audioCache.size() >= MAX_CACHE_ENTRIES) {
				audioCache.clear();
			}
			audioCache.put(key, audio);
		});
		return result;
	}

	private static String cacheKey(StoredSettings settings, String text) {
		return settings.provider() + "|" + settings.voiceName() + "|"
				+ Objects.toString(settings.stylePrompt(), "") + "|"
				+ settings.speakingRate() + "|" + text.trim();
	}

	private Optional<SynthesizedAudio> synthesizeWithGemini(String text, StoredSettings settings) {
		String style = StringUtils.hasText(settings.stylePrompt()) ? settings.stylePrompt() : DEFAULT_STYLE_PROMPT;
		String prompt = style + "\n\n" + text;
		Map<String, Object> body = Map.of(
				"contents", List.of(Map.of(
						"role", "user",
						"parts", List.of(Map.of("text", prompt)))),
				"generationConfig", Map.of(
						"responseModalities", List.of("AUDIO"),
						"temperature", GEMINI_TTS_TEMPERATURE,
						"speechConfig", Map.of(
								"voiceConfig", Map.of(
										"prebuiltVoiceConfig", Map.of("voiceName", UNIFIED_VOICE)))));

		// Serialize calls from the bedside phone (e.g., greeting + prefetched weather) so concurrent requests
		// do not trigger Gemini TTS rate-limit 429s that would cause weather to fall back to phone TTS.
		synchronized (geminiSynthesisLock) {
			for (int attempt = 1; attempt <= MAX_GEMINI_ATTEMPTS; attempt++) {
				try {
					String raw = geminiRestClient.post()
							.uri("/v1beta/models/" + GEMINI_TTS_MODEL + ":generateContent")
							.header("x-goog-api-key", properties.ttsApiKey().trim())
							.contentType(MediaType.APPLICATION_JSON)
							.accept(MediaType.APPLICATION_JSON)
							.body(body)
							.retrieve()
							.body(String.class);

					Optional<SynthesizedAudio> audio = extractGeminiAudio(raw);
					if (audio.isPresent()) {
						return audio;
					}
					log.warn("Gemini TTS returned no inline audio data for Alex (attempt {}/{}).", attempt, MAX_GEMINI_ATTEMPTS);
				} catch (RestClientResponseException exception) {
					int status = exception.getStatusCode().value();
					boolean retryable = status == HttpStatus.TOO_MANY_REQUESTS.value()
							|| status == HttpStatus.SERVICE_UNAVAILABLE.value()
							|| status == HttpStatus.BAD_GATEWAY.value();
					log.warn("Gemini TTS HTTP {} for Alex (attempt {}/{}): {}", status, attempt, MAX_GEMINI_ATTEMPTS, exception.getMessage());
					if (!retryable) {
						return Optional.empty();
					}
				} catch (RuntimeException exception) {
					log.warn("Gemini TTS did not speak for Alex (attempt {}/{}): {}", attempt, MAX_GEMINI_ATTEMPTS, exception.getMessage());
				}
				if (attempt < MAX_GEMINI_ATTEMPTS && retryDelayMs > 0) {
					try {
						Thread.sleep(retryDelayMs * attempt);
					} catch (InterruptedException ie) {
						Thread.currentThread().interrupt();
						return Optional.empty();
					}
				}
			}
			return Optional.empty();
		}
	}

	private static Optional<SynthesizedAudio> extractGeminiAudio(String raw) {
		JsonNode root = JSON.readTree(raw == null ? "{}" : raw);
		JsonNode parts = root.path("candidates").path(0).path("content").path("parts");
		for (JsonNode part : parts) {
			JsonNode inline = part.path("inlineData");
			String base64 = inline.path("data").asString("");
			if (!StringUtils.hasText(base64)) {
				continue;
			}
			String mimeType = inline.path("mimeType").asString("audio/L16;rate=24000");
			byte[] decoded = Base64.getDecoder().decode(base64);
			String lowerMime = mimeType.toLowerCase(Locale.ROOT);
			if (lowerMime.startsWith("audio/l16") || lowerMime.startsWith("audio/pcm")) {
				int sampleRate = parseSampleRate(mimeType);
				return Optional.of(new SynthesizedAudio(wrapPcmAsWav(decoded, sampleRate), "audio/wav"));
			}
			return Optional.of(new SynthesizedAudio(decoded, mimeType));
		}
		return Optional.empty();
	}

	private Optional<SynthesizedAudio> synthesizeWithCloudTts(String text, StoredSettings settings) {
		String cloudVoice = "ko-KR-Chirp3-HD-" + UNIFIED_VOICE;
		Map<String, Object> audioConfig = new LinkedHashMap<>();
		audioConfig.put("audioEncoding", "MP3");
		if (settings.speakingRate() != null) {
			audioConfig.put("speakingRate", settings.speakingRate().doubleValue());
		}
		Map<String, Object> body = Map.of(
				"input", Map.of("text", text),
				"voice", Map.of("languageCode", "ko-KR", "name", cloudVoice),
				"audioConfig", audioConfig);

		for (int attempt = 1; attempt <= MAX_CLOUD_ATTEMPTS; attempt++) {
			try {
				CloudSpeech speech = cloudRestClient.post()
						.uri("/v1/text:synthesize")
						.header("X-Goog-Api-Key", properties.ttsApiKey().trim())
						.body(body)
						.retrieve()
						.body(CloudSpeech.class);
				Optional<SynthesizedAudio> audio = Optional.ofNullable(speech)
						.map(CloudSpeech::audioContent)
						.map(Base64.getDecoder()::decode)
						.map(bytes -> new SynthesizedAudio(bytes, "audio/mpeg"));
				if (audio.isPresent()) {
					return audio;
				}
			} catch (RestClientResponseException exception) {
				int status = exception.getStatusCode().value();
				boolean retryable = status == HttpStatus.TOO_MANY_REQUESTS.value()
						|| status == HttpStatus.SERVICE_UNAVAILABLE.value()
						|| status == HttpStatus.BAD_GATEWAY.value();
				log.warn("Google Cloud TTS HTTP {} for Alex (attempt {}/{}): {}", status, attempt, MAX_CLOUD_ATTEMPTS, exception.getMessage());
				if (!retryable) {
					return Optional.empty();
				}
			} catch (RuntimeException exception) {
				log.warn("Google Cloud TTS did not speak for Alex (attempt {}/{}): {}", attempt, MAX_CLOUD_ATTEMPTS, exception.getMessage());
			}
			if (attempt < MAX_CLOUD_ATTEMPTS && retryDelayMs > 0) {
				try {
					Thread.sleep(retryDelayMs);
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					return Optional.empty();
				}
			}
		}
		return Optional.empty();
	}

	private StoredSettings loadSettings() {
		if (jdbcClient == null) {
			return new StoredSettings(true, defaultProvider, UNIFIED_VOICE, DEFAULT_STYLE_PROMPT, DEFAULT_SPEAKING_RATE);
		}
		return jdbcClient.sql("select enabled, provider, voice_name, style_prompt, speaking_rate from alex_voice_settings where id = 1")
				.query((rs, rowNum) -> {
					TtsProvider provider;
					try {
						provider = TtsProvider.valueOf(rs.getString("provider"));
					} catch (IllegalArgumentException ignored) {
						provider = TtsProvider.GEMINI_TTS;
					}
					BigDecimal rate = rs.getBigDecimal("speaking_rate");
					return new StoredSettings(
							rs.getBoolean("enabled"),
							provider,
							UNIFIED_VOICE,
							rs.getString("style_prompt"),
							rate == null ? DEFAULT_SPEAKING_RATE : rate);
				})
				.optional()
				.orElseGet(StoredSettings::defaults);
	}

	private VoiceSettingsResponse toResponse(StoredSettings stored) {
		return new VoiceSettingsResponse(
				stored.enabled(),
				stored.provider(),
				stored.voiceName(),
				stored.stylePrompt(),
				stored.speakingRate(),
				StringUtils.hasText(properties.ttsApiKey()),
				counter.current(monthlyCounterKey()),
				MONTHLY_CHARACTERS,
				AVAILABLE_VOICES);
	}

	private static String monthlyCounterKey() {
		return "speech:" + YearMonth.now(SEOUL);
	}

	static int parseSampleRate(String mimeType) {
		if (!StringUtils.hasText(mimeType)) {
			return DEFAULT_PCM_SAMPLE_RATE;
		}
		Matcher matcher = RATE_PATTERN.matcher(mimeType);
		if (matcher.find()) {
			try {
				int rate = Integer.parseInt(matcher.group(1));
				if (rate >= 8_000 && rate <= 96_000) {
					return rate;
				}
			} catch (NumberFormatException ignored) {
			}
		}
		return DEFAULT_PCM_SAMPLE_RATE;
	}

	/**
	 * Wraps raw 16-bit signed little-endian mono PCM into a standard 44-byte RIFF/WAVE container,
	 * padded with a short lead-in/trail silence so Android speaker ramp-in finishes before the first syllable.
	 */
	static byte[] wrapPcmAsWav(byte[] pcmData, int sampleRate) {
		int numChannels = 1;
		int bitsPerSample = 16;
		int bytesPerSample = numChannels * bitsPerSample / 8;
		int byteRate = sampleRate * bytesPerSample;
		int leadSilenceBytes = (sampleRate * WAV_LEAD_SILENCE_MS / 1000) * bytesPerSample;
		int trailSilenceBytes = (sampleRate * WAV_TRAIL_SILENCE_MS / 1000) * bytesPerSample;
		int dataSize = leadSilenceBytes + pcmData.length + trailSilenceBytes;
		int chunkSize = 36 + dataSize;

		ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
		header.put("RIFF".getBytes(StandardCharsets.US_ASCII));
		header.putInt(chunkSize);
		header.put("WAVE".getBytes(StandardCharsets.US_ASCII));
		header.put("fmt ".getBytes(StandardCharsets.US_ASCII));
		header.putInt(16); // PCM subchunk size
		header.putShort((short) 1); // PCM format
		header.putShort((short) numChannels);
		header.putInt(sampleRate);
		header.putInt(byteRate);
		header.putShort((short) bytesPerSample);
		header.putShort((short) bitsPerSample);
		header.put("data".getBytes(StandardCharsets.US_ASCII));
		header.putInt(dataSize);

		ByteArrayOutputStream out = new ByteArrayOutputStream(44 + dataSize);
		out.writeBytes(header.array());
		out.writeBytes(new byte[leadSilenceBytes]);
		out.writeBytes(pcmData);
		out.writeBytes(new byte[trailSilenceBytes]);
		return out.toByteArray();
	}
}
