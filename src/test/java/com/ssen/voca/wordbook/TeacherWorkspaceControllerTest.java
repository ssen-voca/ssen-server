package com.ssen.voca.wordbook;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class TeacherWorkspaceControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    private static final String ROOT = "/api/teacher/workspace/classrooms";

    private long teacher() {
        String name = UUID.randomUUID().toString();
        return db.queryForObject("INSERT INTO app_user(name,name_key,secret_hash,role,email) VALUES(?,?,?,'TEACHER',?) RETURNING id", Long.class, name, name, "unused-test-hash", name + "@example.com");
    }
    private long classroom(long owner) {
        return db.queryForObject("INSERT INTO classroom(teacher_id,name,code) VALUES(?,'관리자 테스트',?) RETURNING id", Long.class, owner, UUID.randomUUID().toString().substring(0, 6));
    }
    private JsonNode word(String id, String value) throws Exception {
        return json.readTree(json.writeValueAsString(Map.of("id", id, "word", value, "chapter", "Week 1", "meanings", List.of("뜻"), "synonyms", List.of(""), "details", Map.of("example", "", "exampleKo", "", "exampleMeaning", ""))));
    }
    private ResultActions save(long staff, long classroom, JsonNode base, JsonNode next) throws Exception {
        return mvc.perform(put(ROOT + "/{id}/words", classroom).with(user("" + staff).roles("TEACHER"))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("baseWords", base, "words", next))));
    }
    private JsonNode body(ResultActions result) throws Exception { return json.readTree(result.andReturn().getResponse().getContentAsString()); }
    private JsonNode array(JsonNode... nodes) { return json.valueToTree(List.of(nodes)); }

    @Test void allTeachersCanReadAndEditOtherTeachersClassesWithoutJoining() throws Exception {
        long owner = teacher(), assistant = teacher(), c = classroom(owner);
        mvc.perform(get(ROOT).with(user("" + assistant).roles("TEACHER"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].id").isNumber());
        JsonNode saved = body(save(assistant, c, array(), array(word("draft-1", "study"))).andExpect(status().isOk()));
        mvc.perform(get(ROOT + "/{id}/words", c).with(user("" + owner).roles("TEACHER"))).andExpect(status().isOk()).andExpect(jsonPath("$[0].word").value("study"));
        assertEquals(1, saved.size());
        assertNull(db.queryForObject("SELECT classroom_id FROM app_user WHERE id=?", Long.class, assistant));
    }
    @Test void editingAndMovingWeeksPreservesIdsAndBookmarksAndSupportsDeletion() throws Exception {
        long t = teacher(), c = classroom(t);
        JsonNode base = body(save(t, c, array(), array(word("draft", "study"))).andExpect(status().isOk()));
        String id = base.get(0).path("id").asText();
        db.update("INSERT INTO bookmark(user_id,word_id) VALUES(?,?)", t, id);
        JsonNode changed = base.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) changed.get(0)).put("word", "learn").put("chapter", "Week 2");
        JsonNode updated = body(save(t, c, base, changed).andExpect(status().isOk()));
        assertEquals(id, updated.get(0).path("id").asText());
        assertEquals(1, db.queryForObject("SELECT count(*) FROM bookmark WHERE user_id=? AND word_id=?", Integer.class, t, id));
        assertEquals("Week 2", db.queryForObject("SELECT l.chapter FROM lesson l JOIN lesson_word lw ON lw.lesson_id=l.id WHERE lw.word_id=?", String.class, id));
        save(t, c, updated, array()).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM bookmark WHERE word_id=?", Integer.class, id));
    }
    @Test void staleSnapshotAndInvalidDraftNeverOverwritePublishedContent() throws Exception {
        long t = teacher(), c = classroom(t);
        JsonNode base = body(save(t, c, array(), array(word("draft", "study"))).andExpect(status().isOk()));
        save(t, c, array(), array(word("other", "overwrite"))).andExpect(status().isConflict());
        save(t, c, base, array(word("valid", "good"), word("invalid", ""))).andExpect(status().isBadRequest());
        mvc.perform(get(ROOT + "/{id}/words", c).with(user("" + t).roles("TEACHER"))).andExpect(jsonPath("$[0].word").value("study")).andExpect(jsonPath("$.length()").value(1));
    }
    @Test void usingAnotherClassesWordIdCreatesAnIndependentWord() throws Exception {
        long t = teacher(), a = classroom(t), b = classroom(t);
        JsonNode first = body(save(t, a, array(), array(word("draft", "original"))).andExpect(status().isOk()));
        JsonNode second = body(save(t, b, array(), first).andExpect(status().isOk()));
        assertNotEquals(first.get(0).path("id"), second.get(0).path("id"));
    }
    @Test void studentsAndAnonymousUsersCannotUseAnyWorkspaceEndpoint() throws Exception {
        mvc.perform(get(ROOT)).andExpect(status().isUnauthorized());
        mvc.perform(get(ROOT).with(user("1").roles("STUDENT"))).andExpect(status().isForbidden());
        mvc.perform(get(ROOT + "/1/words").with(user("1").roles("STUDENT"))).andExpect(status().isForbidden());
        mvc.perform(put(ROOT + "/1/words").with(user("1").roles("STUDENT")).contentType(MediaType.APPLICATION_JSON).content("{\"baseWords\":[],\"words\":[]}")).andExpect(status().isForbidden());
        mvc.perform(get(ROOT + "/1/students").with(user("1").roles("STUDENT"))).andExpect(status().isForbidden());
        mvc.perform(delete(ROOT + "/1/students/2").with(user("1").roles("STUDENT"))).andExpect(status().isForbidden());
        mvc.perform(put(ROOT + "/1/students/2/classroom").with(user("1").roles("STUDENT")).contentType(MediaType.APPLICATION_JSON).content("{\"classroomId\":2}")).andExpect(status().isForbidden());
    }

    private long student(long classroom) {
        String name = UUID.randomUUID().toString();
        return db.queryForObject("INSERT INTO app_user(name,name_key,secret_hash,role,school,school_key,classroom_id) VALUES(?,?,?,'STUDENT','테스트고','테스트고',?) RETURNING id", Long.class, name, name, "unused-test-pin", classroom);
    }

    @Test void staffCanListAndMoveStudentsWithoutExposingCredentialsOrDeletingAccounts() throws Exception {
        long owner = teacher(), assistant = teacher(), a = classroom(owner), b = classroom(owner), s = student(a);
        mvc.perform(get(ROOT + "/{id}/students", a).with(user("" + assistant).roles("TEACHER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(s)).andExpect(jsonPath("$[0].school").value("테스트고"))
                .andExpect(jsonPath("$[0].secret_hash").doesNotExist()).andExpect(jsonPath("$[0].phoneLast4").doesNotExist());
        mvc.perform(put(ROOT + "/{id}/students/{studentId}/classroom", a, s).with(user("" + assistant).roles("TEACHER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"classroomId\":" + b + "}")).andExpect(status().isNoContent());
        assertEquals(b, db.queryForObject("SELECT classroom_id FROM app_user WHERE id=?", Long.class, s));
        mvc.perform(delete(ROOT + "/{id}/students/{studentId}", a, s).with(user("" + owner).roles("TEACHER"))).andExpect(status().isConflict());
        mvc.perform(delete(ROOT + "/{id}/students/{studentId}", b, s).with(user("" + owner).roles("TEACHER"))).andExpect(status().isNoContent());
        assertNull(db.queryForObject("SELECT classroom_id FROM app_user WHERE id=?", Long.class, s));
        assertEquals(1, db.queryForObject("SELECT count(*) FROM app_user WHERE id=?", Integer.class, s));
    }

    @Test void studentManagementCannotChangeTeachersOrMoveToMissingClasses() throws Exception {
        long t = teacher(), a = classroom(t), s = student(a);
        mvc.perform(put(ROOT + "/{id}/students/{studentId}/classroom", a, s).with(user("" + t).roles("TEACHER"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"classroomId\":9223372036854775807}")).andExpect(status().isNotFound());
        mvc.perform(delete(ROOT + "/{id}/students/{studentId}", a, t).with(user("" + t).roles("TEACHER"))).andExpect(status().isConflict());
        assertEquals(a, db.queryForObject("SELECT classroom_id FROM app_user WHERE id=?", Long.class, s));
    }
    @Test void disabledTeacherCannotUseTheSharedWorkspace() throws Exception {
        long t = teacher();
        db.update("UPDATE app_user SET disabled=TRUE WHERE id=?", t);
        mvc.perform(get(ROOT).with(user("" + t).roles("TEACHER"))).andExpect(status().isUnauthorized());
    }


    @Test void daySurvivesWorkspaceEditsAndIsReturnedToStudents() throws Exception {
        long t = teacher(), c = classroom(t), student = student(c);
        var w = (com.fasterxml.jackson.databind.node.ObjectNode) word("draft-day", "study");
        w.put("day", "Day 2").put("number", 58);
        JsonNode base = body(save(t, c, array(), array(w)).andExpect(status().isOk()));
        assertEquals("Day 2", base.get(0).path("day").asText());
        var changed = base.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) changed.get(0)).put("day", "Day 3");
        JsonNode updated = body(save(t, c, base, changed).andExpect(status().isOk()));
        assertEquals(base.get(0).path("id"), updated.get(0).path("id"));
        mvc.perform(get("/api/me/words").with(user("" + student).roles("STUDENT")))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].day").value("Day 3"))
            .andExpect(jsonPath("$[0].number").value(58));
        ((com.fasterxml.jackson.databind.node.ObjectNode) changed.get(0)).remove("day");
        save(t, c, updated, changed).andExpect(status().isOk()).andExpect(jsonPath("$[0].day").doesNotExist());
    }
    @Test void malformedDayCannotOverwriteWorkspace() throws Exception {
        long t = teacher(), c = classroom(t);
        for (JsonNode bad : List.of(json.readTree("2"), json.readTree("null"), json.valueToTree("a".repeat(101)))) {
            var w = (com.fasterxml.jackson.databind.node.ObjectNode) word("draft-day", "study");
            w.set("day", bad);
            save(t, c, array(), array(w)).andExpect(status().isBadRequest());
        }
        mvc.perform(get(ROOT + "/{id}/words", c).with(user("" + t).roles("TEACHER")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    }
}
