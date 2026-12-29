package com.ssen.voca.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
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

// 관리자 가입(#55): 이름·번호만으로 가입하고, 로그인은 공통 비밀번호까지 넣어야 한다. 테스트마다 새 이름을 써서 시도 제한 키가 겹치지 않는다.
@SpringBootTest
@AutoConfigureMockMvc
class AdminSignupTest {

	private static final String PIN = "3579";

	@Autowired
	private MockMvc mvc;

	@Autowired
	private ObjectMapper json;

	@Autowired
	private TeacherAccountSeeder seeder;

	private static String newName() {
		return "가입쌤" + UUID.randomUUID().toString().substring(0, 8);
	}

	private ResultActions signup(String name, String pin) throws Exception {
		return mvc.perform(post("/api/auth/admin-signup").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", name, "phoneLast4", pin))));
	}

	private ResultActions adminLogin(String name, String pin) throws Exception {
		return mvc.perform(post("/api/auth/admin-login").contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(Map.of("name", name, "phoneLast4", pin, "adminPassword", "local-admin-pass"))));
	}

	@Test
	void aSignedUpAdminLogsInWithTheSharedPasswordAsATeacherWithoutSchool() throws Exception {
		String name = newName();
		signup(name, PIN).andExpect(status().isCreated()).andExpect(jsonPath("$.accessToken").doesNotExist());

		String token = json.readTree(adminLogin(name, PIN).andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString()).get("accessToken").asText();
		mvc.perform(get("/api/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.name").value(name))
				.andExpect(jsonPath("$.role").value("TEACHER"))
				.andExpect(jsonPath("$.position").value("TEACHER"))
				.andExpect(jsonPath("$.school").isEmpty());
	}

	@Test
	void theSameNameAndNumberCannotSignUpTwiceButAnotherNumberCan() throws Exception {
		String name = newName();
		signup(name, PIN).andExpect(status().isCreated());
		signup(name, PIN).andExpect(status().isConflict())
				.andExpect(jsonPath("$.message").value("이미 가입된 관리자예요. 로그인해 주세요."));
		signup(name, "1111").andExpect(status().isCreated());
	}

	@Test
	void aConfiguredTeacherWithTheSameNameAndNumberBlocksSignup() throws Exception {
		String name = newName();
		seeder.seed(List.of(new TeacherAccounts.Entry("가입학원-" + UUID.randomUUID(), name, PIN)));
		signup(name, PIN).andExpect(status().isConflict());
	}

	@Test
	void syncingTheConfiguredTeachersKeepsSignedUpAdminsEnabled() throws Exception {
		String name = newName();
		signup(name, PIN).andExpect(status().isCreated());
		seeder.seed(List.of(new TeacherAccounts.Entry("다른학원-" + UUID.randomUUID(), "설정쌤", "2468")));
		adminLogin(name, PIN).andExpect(status().isOk());
	}

	@Test
	void signupRejectsABadNumber() throws Exception {
		signup(newName(), "12a4").andExpect(status().isBadRequest());
	}
}
