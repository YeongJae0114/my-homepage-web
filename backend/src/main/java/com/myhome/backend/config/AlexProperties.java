package com.myhome.backend.config;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * The phone's token is random and long, so a plain SHA-256 is enough to store it.
 * Replacing the hash locks a lost phone out.
 *
 * @param ttsApiKey Google Cloud key that may only use Text-to-Speech; without it the phone speaks with its own voice
 * @param weatherPlace "name,latitude,longitude"; without it Alex leaves the weather out
 */
@ConfigurationProperties(prefix = "alex")
public record AlexProperties(String deviceTokenHash, String ttsApiKey, String weatherPlace) {

	private static final String BEARER = "Bearer ";

	public boolean accepts(String authorization) {
		if (!StringUtils.hasText(deviceTokenHash) || authorization == null || !authorization.startsWith(BEARER)) {
			return false;
		}
		byte[] expected = deviceTokenHash.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8);
		byte[] actual = sha256(authorization.substring(BEARER.length()).trim()).getBytes(StandardCharsets.UTF_8);
		return MessageDigest.isEqual(expected, actual);
	}

	private static String sha256(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException("SHA-256 unavailable", exception);
		}
	}
}
