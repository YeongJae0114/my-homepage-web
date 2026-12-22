package com.myhome.backend.domain.alex;

import com.myhome.backend.domain.alex.AlexAskService.AskRequest;
import com.myhome.backend.domain.alex.AlexAskService.AskResponse;
import com.myhome.backend.domain.alex.AlexBriefingService.BriefingResponse;
import com.myhome.backend.domain.alex.AlexMarketService.MarketResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** For the bedside phone only, see SecurityConfig. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/alex")
public class AlexController {

	private final AlexMarketService marketService;

	private final AlexBriefingService briefingService;

	/** The first call of a day may take a minute when the briefing has not been prepared yet. */
	@GetMapping("/briefing")
	public BriefingResponse briefing() {
		return briefingService.today();
	}

	private final AlexAskService askService;

	private final AlexVoiceService voiceService;

	@PostMapping("/ask")
	public AskResponse ask(@Valid @RequestBody AskRequest request) {
		return askService.ask(request);
	}

	public record SpeechRequest(@NotBlank @Size(max = 600) String text) {
	}

	/** MP3, or 204 when the phone has to use its own voice. */
	@PostMapping("/speech")
	public ResponseEntity<byte[]> speech(@Valid @RequestBody SpeechRequest request) {
		return voiceService.speak(request.text())
				.map(audio -> ResponseEntity.ok().contentType(MediaType.valueOf("audio/mpeg")).body(audio))
				.orElseGet(() -> ResponseEntity.noContent().build());
	}

	@GetMapping("/market")
	public MarketResponse market() {
		return marketService.market();
	}
}
