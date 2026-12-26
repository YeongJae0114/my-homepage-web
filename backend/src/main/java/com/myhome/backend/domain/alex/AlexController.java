package com.myhome.backend.domain.alex;

import com.myhome.backend.domain.alex.AlexAskService.AskRequest;
import com.myhome.backend.domain.alex.AlexAskService.AskResponse;
import com.myhome.backend.domain.alex.AlexBriefingService.BriefingResponse;
import com.myhome.backend.domain.alex.AlexMarketService.MarketResponse;
import com.myhome.backend.domain.alex.AlexVoiceService.UpdateVoiceSettingsRequest;
import com.myhome.backend.domain.alex.AlexVoiceService.VoiceSettingsResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** For the bedside phone only, see SecurityConfig. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/alex")
public class AlexController {

	private final AlexMarketService marketService;

	private final AlexBriefingService briefingService;

	private final AlexWeatherService weatherService;

	/** The first call of a day may take a minute when the briefing has not been prepared yet. */
	@GetMapping("/briefing")
	public BriefingResponse briefing(@RequestParam(defaultValue = "false") boolean refresh) {
		return briefingService.today(refresh);
	}

	private final AlexAskService askService;

	private final AlexVoiceService voiceService;

	@PostMapping("/ask")
	public AskResponse ask(@Valid @RequestBody AskRequest request) {
		return askService.ask(request);
	}

	public record SpeechRequest(@NotBlank @Size(max = 1200) String text) {
	}

	/** WAV (Gemini TTS) or MP3 (Cloud TTS), or 204 when disabled / no key so the phone uses its own voice. */
	@PostMapping("/speech")
	public ResponseEntity<byte[]> speech(@Valid @RequestBody SpeechRequest request) {
		return voiceService.synthesize(request.text())
				.map(audio -> ResponseEntity.ok().contentType(MediaType.parseMediaType(audio.contentType())).body(audio.bytes()))
				.orElseGet(() -> ResponseEntity.noContent().build());
	}

	@GetMapping("/voice-settings")
	public VoiceSettingsResponse voiceSettings() {
		return voiceService.getSettings();
	}

	@PutMapping("/voice-settings")
	public VoiceSettingsResponse updateVoiceSettings(@Valid @RequestBody UpdateVoiceSettingsRequest request) {
		return voiceService.updateSettings(request);
	}

	@GetMapping("/market")
	public MarketResponse market() {
		MarketResponse market = marketService.market();
		return new MarketResponse(market.session(), market.quotes(), weatherService.brief().orElse(null));
	}
}
