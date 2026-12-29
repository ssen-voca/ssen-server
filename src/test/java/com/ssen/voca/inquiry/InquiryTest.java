package com.ssen.voca.inquiry;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// 학생 문의(#57): 학생은 자기 문의만, 선생님·조교는 전체를 본다. 이름은 매번 새로 만들어 시도 제한·데이터가 겹치지 않게 한다.
@SpringBootTest
@AutoConfigureMockMvc
class InquiryTest {

	private static final String PIN = "4826";
	private static final String CONTENT = "Day 3의 abandon 뜻이 틀린 것 같아요.";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private ObjectMapper json;

	private static String unique(String prefix) {
		return prefix + UUID.randomUUID().toString().substring(0, 8);
	}

	private JsonNode body(ResultActions result) throws Exception {
		return json.readTree(result.andReturn().getResponse().getContentAsString());
	}

	private ResultActions send(MockHttpServletRequestBuilder request, String token, Object payload) throws Exception {
		request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
		if (payload != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload));
		}
		return mvc.perform(request);
	}

	private String student() throws Exception {
		return body(mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("school", unique("문의고"), "name", unique("학생"), "phoneLast4", PIN)))))
				.get("accessToken").asText();
	}

	private String teacher() throws Exception {
		String name = unique("문의쌤");
		mvc.perform(post("/api/auth/admin-signup").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", name, "phoneLast4", PIN)))).andExpect(status().isCreated());
		return body(mvc.perform(post("/api/auth/admin-login").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", name, "phoneLast4", PIN, "adminPassword", "local-admin-pass")))))
				.get("accessToken").asText();
	}

	private long ask(String token) throws Exception {
		return body(send(post("/api/me/inquiries"), token, Map.of("category", "WORD", "content", CONTENT))
				.andExpect(status().isCreated())).get("id").asLong();
	}

	private ResultActions unread(String token) throws Exception {
		return send(get("/api/me/inquiries/unread-count"), token, null).andExpect(status().isOk());
	}

	private ResultActions answer(String token, long id, String text) throws Exception {
		return send(put("/api/teacher/inquiries/" + id + "/answer"), token, Map.of("answer", text));
	}

	@Test
	void studentSendsAndListsOwnInquiries() throws Exception {
		String me = student();
		send(post("/api/me/inquiries"), me, Map.of("category", "WORD", "content", "  " + CONTENT + "  "))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.category").value("WORD"))
				.andExpect(jsonPath("$.content").value(CONTENT))
				.andExpect(jsonPath("$.status").value("NEW"))
				.andExpect(jsonPath("$.answer").isEmpty())
				.andExpect(jsonPath("$.answerRead").value(true));
		send(get("/api/me/inquiries"), me, null).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
		send(get("/api/me/inquiries"), student(), null).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
	}

	@Test
	void rejectsShortBlankOrUnknownCategory() throws Exception {
		String me = student();
		send(post("/api/me/inquiries"), me, Map.of("category", "APP", "content", "   짧음   ")).andExpect(status().isBadRequest());
		send(post("/api/me/inquiries"), me, Map.of("category", "APP", "content", " ".repeat(20))).andExpect(status().isBadRequest());
		send(post("/api/me/inquiries"), me, Map.of("category", "X", "content", CONTENT)).andExpect(status().isBadRequest());
		send(post("/api/me/inquiries"), me, Map.of("category", "APP", "content", "가".repeat(1001))).andExpect(status().isBadRequest());
	}

	@Test
	void answerMakesUnreadAndReadClearsIt() throws Exception {
		String me = student();
		String staff = teacher();
		long id = ask(me);
		unread(me).andExpect(jsonPath("$.count").value(0));

		answer(staff, id, "확인해서 고쳤어요.").andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("ANSWERED"))
				.andExpect(jsonPath("$.answeredBy").isNotEmpty());
		unread(me).andExpect(jsonPath("$.count").value(1));
		send(get("/api/me/inquiries"), me, null)
				.andExpect(jsonPath("$[0].status").value("ANSWERED"))
				.andExpect(jsonPath("$[0].answer").value("확인해서 고쳤어요."))
				.andExpect(jsonPath("$[0].answerRead").value(false));

		send(post("/api/me/inquiries/" + id + "/read"), me, null).andExpect(status().isNoContent());
		unread(me).andExpect(jsonPath("$.count").value(0));

		answer(staff, id, "한 번 더 확인했어요.").andExpect(status().isOk());
		unread(me).andExpect(jsonPath("$.count").value(1));
	}

	@Test
	void cannotReadOthersInquiry() throws Exception {
		long id = ask(student());
		send(post("/api/me/inquiries/" + id + "/read"), student(), null).andExpect(status().isNotFound());
	}

	@Test
	void rolesAreSeparated() throws Exception {
		send(get("/api/teacher/inquiries"), student(), null).andExpect(status().isForbidden());
		send(get("/api/me/inquiries"), teacher(), null).andExpect(status().isForbidden());
	}

	@Test
	void teacherListShowsStudentAndStatusChanges() throws Exception {
		String staff = teacher();
		long id = ask(student());

		JsonNode list = body(send(get("/api/teacher/inquiries"), staff, null).andExpect(status().isOk()));
		JsonNode mine = null;
		for (JsonNode item : list) {
			if (item.get("id").asLong() == id) mine = item;
		}
		org.assertj.core.api.Assertions.assertThat(mine).isNotNull();
		org.assertj.core.api.Assertions.assertThat(mine.at("/student/name").asText()).startsWith("학생");
		org.assertj.core.api.Assertions.assertThat(mine.at("/student/school").asText()).startsWith("문의고");
		org.assertj.core.api.Assertions.assertThat(mine.at("/student/classroom").isNull()).isTrue();

		send(put("/api/teacher/inquiries/" + id + "/status"), staff, Map.of("status", "CHECKING"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CHECKING"));
		send(put("/api/teacher/inquiries/" + id + "/status"), staff, Map.of("status", "ANSWERED")).andExpect(status().isBadRequest());
		send(put("/api/teacher/inquiries/999999999/status"), staff, Map.of("status", "ON_HOLD")).andExpect(status().isNotFound());
		answer(staff, id, "   ").andExpect(status().isBadRequest());
		answer(staff, 999999999L, "답변").andExpect(status().isNotFound());
	}

	@Test
	void dailyLimit() throws Exception {
		String me = student();
		for (int i = 0; i < 20; i++) {
			ask(me);
		}
		send(post("/api/me/inquiries"), me, Map.of("category", "OTHER", "content", CONTENT)).andExpect(status().isTooManyRequests());
	}

	@Test
	void withdrawalDeletesInquiries() throws Exception {
		String me = student();
		long id = ask(me);
		send(post("/api/me/withdraw"), me, Map.of("phoneLast4", PIN)).andExpect(status().isNoContent());
		send(put("/api/teacher/inquiries/" + id + "/status"), teacher(), Map.of("status", "CHECKING")).andExpect(status().isNotFound());
	}
}
