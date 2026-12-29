package com.myhome.backend.domain.portfolio.client;

import com.myhome.backend.domain.portfolio.config.PortfolioProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/** Korean company filings from OpenDART. The key is part of every address, so addresses never go into messages. */
@Component
public class DartClient {

	private static final Duration CORP_CODE_TTL = Duration.ofDays(1);
	private static final int MAX_TEXT = 14_000;
	private static final int MAX_DOCUMENT_BYTES = 4_000_000;
	private static final Pattern MESSAGE = Pattern.compile("<message>([^<]*)</message>");

	private final RestClient restClient;
	private final String baseUrl;
	private final String key;
	private Map<String, String> corpCodes = Map.of();
	private Instant corpCodesLoadedAt = Instant.EPOCH;

	@Autowired
	public DartClient(PortfolioProperties properties, @Value("${portfolio.opendart-key:}") String key) {
		this(RestClient.builder().requestFactory(timeouts(properties.effectiveRequestTimeout().multipliedBy(3))).build(),
				"https://opendart.fss.or.kr/api", key);
	}

	DartClient(RestClient restClient, String baseUrl, String key) {
		this.restClient = restClient;
		this.baseUrl = baseUrl;
		this.key = key.trim();
	}

	/** corrected: a later filing replaces this one. DART gives the day of a filing, not the time. */
	public record DartFiling(String receiptNo, String name, LocalDate filedOn, boolean corrected) {

		public String pageUrl() {
			return "https://dart.fss.or.kr/dsaf001/main.do?rcpNo=" + receiptNo;
		}
	}

	public boolean isConfigured() {
		return !key.isEmpty();
	}

	/** DART's own eight-digit company number, or null when it does not list the stock. */
	public synchronized String findCorpCode(String stockCode) {
		if (corpCodes.isEmpty() || corpCodesLoadedAt.isBefore(Instant.now().minus(CORP_CODE_TTL))) {
			Map<String, String> loaded = readCorpCodes(get("/corpCode.xml?crtfc_key={key}", byte[].class, key));
			if (loaded.isEmpty()) {
				throw new IllegalStateException("DART 회사 목록이 비어 있습니다");
			}
			corpCodes = loaded;
			corpCodesLoadedAt = Instant.now();
		}
		String found = corpCodes.get(stockCode);
		// Preferred shares are not listed; the common share has the same code ending in 0.
		return found != null || stockCode.length() != 6 ? found : corpCodes.get(stockCode.substring(0, 5) + "0");
	}

	/** Newest first. type is DART's own group (A periodic reports, I exchange notices), or null for everything. */
	public List<DartFiling> fetchFilings(String corpCode, LocalDate from, String type) {
		List<DartFiling> filings = new ArrayList<>();
		int pages = 1;
		for (int page = 1; page <= pages; page++) {
			JsonNode body = get("/list.json?crtfc_key={key}&corp_code={corp}&bgn_de={from}&page_no={page}&page_count=100"
					+ (type == null ? "" : "&pblntf_ty=" + type), JsonNode.class,
					key, corpCode, from.format(DateTimeFormatter.BASIC_ISO_DATE), page);
			String status = body.path("status").asString("");
			if ("013".equals(status)) {
				return filings;
			}
			if (!"000".equals(status)) {
				throw new IllegalStateException("DART: " + body.path("message").asString("알 수 없는 응답"));
			}
			pages = body.path("total_page").asInt(1);
			for (JsonNode row : body.path("list")) {
				filings.add(new DartFiling(row.path("rcept_no").asString(),
						row.path("report_nm").asString("").replaceAll("\\s+", " ").trim(),
						LocalDate.parse(row.path("rcept_dt").asString(), DateTimeFormatter.BASIC_ISO_DATE),
						row.path("rm").asString("").contains("정")));
			}
		}
		return filings;
	}

	/** Plain text of a filing, shortened. */
	public String fetchText(String receiptNo) {
		byte[] body = get("/document.xml?crtfc_key={key}&rcept_no={no}", byte[].class, key, receiptNo);
		StringBuilder text = new StringBuilder();
		try (ZipInputStream zip = open(body)) {
			while (text.length() < MAX_TEXT && zip.getNextEntry() != null) {
				text.append(SecClient.plainText(decode(zip.readNBytes(MAX_DOCUMENT_BYTES)))).append("\n\n");
			}
		} catch (IOException exception) {
			throw new IllegalStateException("DART 원문을 읽지 못했습니다");
		}
		return text.substring(0, Math.min(MAX_TEXT, text.length()));
	}

	private static Map<String, String> readCorpCodes(byte[] body) {
		Map<String, String> codes = new HashMap<>();
		XMLInputFactory factory = XMLInputFactory.newFactory();
		factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
		factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
		try (ZipInputStream zip = open(body)) {
			zip.getNextEntry();
			XMLStreamReader reader = factory.createXMLStreamReader(zip);
			String corpCode = null;
			while (reader.hasNext()) {
				if (reader.next() != XMLStreamConstants.START_ELEMENT) {
					continue;
				}
				if ("corp_code".equals(reader.getLocalName())) {
					corpCode = reader.getElementText().trim();
				} else if ("stock_code".equals(reader.getLocalName())) {
					String stockCode = reader.getElementText().trim();
					// Most of the list is unlisted companies, with a blank stock code.
					if (!stockCode.isEmpty()) {
						codes.put(stockCode, corpCode);
					}
				}
			}
			return codes;
		} catch (IOException | XMLStreamException exception) {
			throw new IllegalStateException("DART 회사 목록을 읽지 못했습니다");
		}
	}

	/** DART answers a problem with a short XML message where the zip file should be. */
	private static ZipInputStream open(byte[] body) {
		if (body.length < 2 || body[0] != 'P' || body[1] != 'K') {
			Matcher message = MESSAGE.matcher(new String(body, StandardCharsets.UTF_8));
			throw new IllegalStateException("DART: " + (message.find() ? message.group(1) : "파일을 받지 못했습니다"));
		}
		return new ZipInputStream(new ByteArrayInputStream(body));
	}

	/** Older and exchange documents are not UTF-8. The very end may be a letter cut in half. */
	private static String decode(byte[] bytes) {
		String text = new String(bytes, StandardCharsets.UTF_8);
		int broken = text.indexOf('\uFFFD');
		return broken < 0 || broken >= text.length() - 3 ? text : new String(bytes, Charset.forName("MS949"));
	}

	private <T> T get(String path, Class<T> type, Object... values) {
		T body = restClient.get().uri(baseUrl + path, values).retrieve().body(type);
		if (body == null) {
			throw new IllegalStateException("DART 응답이 비어 있습니다");
		}
		return body;
	}

	private static SimpleClientHttpRequestFactory timeouts(Duration timeout) {
		SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
		factory.setConnectTimeout(timeout);
		factory.setReadTimeout(timeout);
		return factory;
	}
}
