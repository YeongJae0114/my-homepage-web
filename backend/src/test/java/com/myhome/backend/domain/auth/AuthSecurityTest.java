package com.myhome.backend.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthSecurityTest {

	private static final String VALID_LOGIN = """
			{"username":"owner","password":"test-password"}""";
	private static final String WRONG_LOGIN = """
			{"username":"owner","password":"wrong"}""";

	@Autowired
	private MockMvc mockMvc;

	/** The cookie and header a browser sends. Spring's csrf() swaps the shared token repository, which hides the cookie from later tests. */
	private static RequestPostProcessor csrf() {
		return request -> {
			Cookie[] sent = request.getCookies() == null ? new Cookie[0] : request.getCookies();
			Cookie[] cookies = Arrays.copyOf(sent, sent.length + 1);
			cookies[sent.length] = new Cookie("XSRF-TOKEN", "page-token");
			request.setCookies(cookies);
			request.addHeader("X-XSRF-TOKEN", "page-token");
			return request;
		};
	}

	@Test
	void ownerApiRejectsAnonymousRequests() throws Exception {
		mockMvc.perform(get("/api/portfolio/dashboard"))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void existingPublicApiStaysOpen() throws Exception {
		mockMvc.perform(get("/api/monitoring"))
				.andExpect(status().isOk());
	}

	@Test
	void meReportsAnonymousAndIssuesCsrfCookie() throws Exception {
		mockMvc.perform(get("/api/auth/me"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.owner").value(false))
				.andExpect(cookie().exists("XSRF-TOKEN"));
	}

	@Test
	void loginRequiresCsrfToken() throws Exception {
		mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(VALID_LOGIN))
				.andExpect(status().isForbidden());
	}

	@Test
	void loginGrantsOwnerAccessUntilLogout() throws Exception {
		MockHttpSession session = (MockHttpSession) mockMvc.perform(post("/api/auth/login").with(csrf())
						.contentType(MediaType.APPLICATION_JSON).content(VALID_LOGIN))
				.andExpect(status().isNoContent())
				.andReturn().getRequest().getSession(false);

		mockMvc.perform(get("/api/auth/me").session(session))
				.andExpect(jsonPath("$.owner").value(true));
		mockMvc.perform(get("/api/portfolio/dashboard").session(session))
				.andExpect(status().isOk());

		mockMvc.perform(post("/api/auth/logout").with(csrf()).session(session))
				.andExpect(status().isNoContent());
		mockMvc.perform(get("/api/portfolio/dashboard").session(session))
				.andExpect(status().isUnauthorized());
	}

	@Test
	void rememberMeSignsInWithoutASessionUntilLogout() throws Exception {
		assertThat(mockMvc.perform(post("/api/auth/login").with(csrf())
						.contentType(MediaType.APPLICATION_JSON).content(VALID_LOGIN))
				.andReturn().getResponse().getCookie("remember-me")).isNull();

		Cookie remembered = mockMvc.perform(post("/api/auth/login").with(csrf())
						.contentType(MediaType.APPLICATION_JSON).content("""
								{"username":"owner","password":"test-password","rememberMe":true}"""))
				.andExpect(status().isNoContent())
				.andReturn().getResponse().getCookie("remember-me");
		assertThat(remembered.getMaxAge()).isEqualTo(30 * 24 * 60 * 60);
		assertThat(remembered.isHttpOnly()).isTrue();
		assertThat(remembered.getSecure()).isTrue();
		assertThat(remembered.getAttribute("SameSite")).isEqualTo("Strict");

		// No session, as after a deploy. The page's CSRF cookie must survive, or its next save fails.
		mockMvc.perform(get("/api/portfolio/dashboard").cookie(remembered, new Cookie("XSRF-TOKEN", "page-token")))
				.andExpect(status().isOk())
				.andExpect(cookie().doesNotExist("XSRF-TOKEN"));
		mockMvc.perform(get("/api/auth/me").cookie(remembered))
				.andExpect(jsonPath("$.owner").value(true));
		mockMvc.perform(get("/api/portfolio/dashboard").cookie(new Cookie("remember-me", remembered.getValue() + "x")))
				.andExpect(status().isUnauthorized());

		mockMvc.perform(post("/api/auth/logout").with(csrf()).cookie(remembered))
				.andExpect(status().isNoContent())
				.andExpect(cookie().maxAge("remember-me", 0));
	}

	@Test
	@DirtiesContext
	void repeatedFailuresLockLoginEvenForCorrectPassword() throws Exception {
		for (int attempt = 0; attempt < 5; attempt++) {
			mockMvc.perform(post("/api/auth/login").with(csrf())
							.contentType(MediaType.APPLICATION_JSON).content(WRONG_LOGIN))
					.andExpect(status().isUnauthorized());
		}

		mockMvc.perform(post("/api/auth/login").with(csrf())
						.contentType(MediaType.APPLICATION_JSON).content(VALID_LOGIN))
				.andExpect(status().isTooManyRequests());
	}
}
