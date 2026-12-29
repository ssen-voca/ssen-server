package com.ssen.voca.wordbook;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Shared staff workspace. /api/teacher/** is restricted to TEACHER by SecurityConfig. */
@RestController
@RequestMapping("/api/teacher/workspace/classrooms")
public class TeacherWorkspaceController {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public TeacherWorkspaceController(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    private void staff(Authentication auth) {
        if (!db.queryForObject("SELECT EXISTS(SELECT 1 FROM app_user WHERE id=? AND role='TEACHER' AND NOT disabled)",
                Boolean.class, Long.parseLong(auth.getName()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "교사 계정이 필요해요.");
        }
    }

    @GetMapping
    public List<Map<String, Object>> classrooms(Authentication auth) {
        staff(auth);
        return db.query("SELECT c.id,c.name,c.code,c.created_at,c.joinable,(SELECT count(*) FROM app_user u WHERE u.classroom_id=c.id AND u.role='STUDENT') AS student_count FROM classroom c ORDER BY c.id DESC", (rs, n) ->
                Map.of("id", rs.getLong("id"), "name", rs.getString("name"), "code", rs.getString("code"),
                        "createdAt", rs.getTimestamp("created_at").toInstant().toString(), "joinable", rs.getBoolean("joinable"), "studentCount", rs.getInt("student_count")));
    }

    private void classroom(long id, boolean lock) {
        if (db.queryForList("SELECT id FROM classroom WHERE id=?" + (lock ? " FOR UPDATE" : ""), Long.class, id).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "클래스를 찾을 수 없어요.");
        }
    }

    private List<JsonNode> catalog(long id) {
        return db.query("SELECT w.payload::text FROM word w JOIN lesson_word lw ON lw.word_id=w.id " +
                "JOIN lesson l ON l.id=lw.lesson_id WHERE l.classroom_id=? ORDER BY " +
                "CASE WHEN l.chapter ~ '^Week [0-9]+$' THEN substring(l.chapter from '[0-9]+')::numeric END, l.chapter," +
                "CASE WHEN w.payload->>'number' ~ '^[0-9]+$' THEN (w.payload->>'number')::numeric END, w.created_at,w.id", (rs, n) -> {
                    try { return json.readTree(rs.getString(1)); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                }, id);
    }

    @GetMapping("/{id}/words")
    @Transactional(readOnly = true)
    public List<JsonNode> words(Authentication auth, @PathVariable long id) {
        staff(auth);
        classroom(id, false);
        return catalog(id);
    }

    public record StudentResponse(long id, String name, String school) {}

    @GetMapping("/{id}/students")
    @Transactional(readOnly = true)
    public List<StudentResponse> students(Authentication auth, @PathVariable long id) {
        staff(auth);
        classroom(id, false);
        return db.query("SELECT id,name,school FROM app_user WHERE classroom_id=? AND role='STUDENT' ORDER BY name,id",
                (rs, n) -> new StudentResponse(rs.getLong("id"), rs.getString("name"), rs.getString("school")), id);
    }

    public record MoveStudentRequest(Long classroomId) {}

    @PutMapping("/{id}/students/{studentId}/classroom")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void moveStudent(Authentication auth, @PathVariable long id, @PathVariable long studentId, @RequestBody MoveStudentRequest request) {
        staff(auth);
        if (request == null || request.classroomId() == null || request.classroomId() == id) invalid("이동할 다른 클래스를 선택해 주세요.");
        classroom(id, false);
        classroom(request.classroomId(), false);
        int updated = db.update("UPDATE app_user SET classroom_id=? WHERE id=? AND classroom_id=? AND role='STUDENT'", request.classroomId(), studentId, id);
        if (updated == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "학생의 클래스가 변경됐어요. 목록을 다시 불러와 주세요.");
    }

    @DeleteMapping("/{id}/students/{studentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void removeStudent(Authentication auth, @PathVariable long id, @PathVariable long studentId) {
        staff(auth);
        classroom(id, false);
        int updated = db.update("UPDATE app_user SET classroom_id=NULL WHERE id=? AND classroom_id=? AND role='STUDENT'", studentId, id);
        if (updated == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "학생의 클래스가 변경됐어요. 목록을 다시 불러와 주세요.");
    }

    public record UpdateRequest(List<JsonNode> baseWords, List<JsonNode> words) {}

    private Map<String, JsonNode> byId(List<JsonNode> words, boolean validateDraft) {
        Map<String, JsonNode> map = new HashMap<>();
        for (JsonNode w : words) {
            if (validateDraft) validate(w);
            if (w == null || !w.isObject() || !w.path("id").isTextual()) invalid("단어 ID를 확인해 주세요.");
            if (map.put(w.path("id").asText(), w) != null) invalid("중복된 단어 ID예요.");
        }
        return map;
    }

    private void invalid(String reason) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private boolean text(JsonNode w, String key) { return w.path(key).isTextual(); }

    private void validate(JsonNode w) {
        if (w == null || !w.isObject() || !text(w, "id") || w.path("id").asText().isBlank() ||
                w.path("id").asText().length() > 180 || !text(w, "word") || w.path("word").asText().isBlank() ||
                !text(w, "chapter") || w.path("chapter").asText().isBlank() || w.path("chapter").asText().length() > 100 ||
                !w.path("meanings").isArray() || w.path("meanings").isEmpty() || !w.path("synonyms").isArray() ||
                w.path("meanings").size() != w.path("synonyms").size() || w.toString().length() > 50000) {
            invalid("단어·Week·뜻·동의어 형식을 확인해 주세요.");
        }
        for (JsonNode m : w.path("meanings")) if (!m.isTextual() || m.asText().isBlank()) invalid("뜻을 채워 주세요.");
        for (JsonNode s : w.path("synonyms")) if (!s.isTextual()) invalid("동의어를 확인해 주세요.");
        if (w.has("day") && (!w.path("day").isTextual() || w.path("day").asText().length() > 100))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Day는 100자 이내의 문자열이어야 해요.");
        if (w.has("number") && !w.path("number").isIntegralNumber()) invalid("번호는 정수여야 해요.");
        if (w.has("partsOfSpeech")) {
            if (!w.path("partsOfSpeech").isArray() || w.path("partsOfSpeech").size() != w.path("meanings").size()) invalid("품사 줄 수를 맞춰 주세요.");
            for (JsonNode p : w.path("partsOfSpeech")) if (!p.isTextual()) invalid("품사를 확인해 주세요.");
        }
        JsonNode d = w.path("details");
        if (!d.isObject() || !text(d, "example") || !text(d, "exampleKo") || !text(d, "exampleMeaning") ||
                (d.has("exampleForm") && !text(d, "exampleForm"))) invalid("예문 형식을 확인해 주세요.");
        if (d.path("example").asText().isBlank() != d.path("exampleKo").asText().isBlank()) invalid("예문과 해석을 함께 적어 주세요.");
        if (!d.path("exampleKo").asText().contains(d.path("exampleMeaning").asText())) invalid("강조 표현이 해석 안에 있어야 해요.");
        if (d.has("exampleForm") && !d.path("example").asText().toLowerCase(java.util.Locale.ROOT).contains(d.path("exampleForm").asText().toLowerCase(java.util.Locale.ROOT))) invalid("활용형이 예문 안에 있어야 해요.");
    }

    @PutMapping("/{id}/words")
    @Transactional
    public List<JsonNode> update(Authentication auth, @PathVariable long id, @RequestBody UpdateRequest request) {
        staff(auth);
        if (request == null || request.words() == null || request.baseWords() == null ||
                request.words().size() > 2000 || request.baseWords().size() > 2000) invalid("한 클래스는 2000개까지 편집할 수 있어요.");
        classroom(id, true);
        Map<String, JsonNode> current = byId(catalog(id), false);
        if (!current.equals(byId(request.baseWords(), false))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 쌤이 먼저 수정했어요. 현재 초안은 유지돼요. 내용을 복사해 둔 뒤 다시 불러와 주세요.");
        }
        byId(request.words(), true); // Validate the entire draft before any write.
        var retained = new HashSet<String>();
        for (JsonNode raw : request.words()) {
            ObjectNode w = raw.deepCopy();
            String wordId = current.containsKey(w.path("id").asText()) ? w.path("id").asText() : UUID.randomUUID().toString();
            retained.add(wordId);
            w.put("id", wordId);
            db.update("INSERT INTO lesson(classroom_id,chapter) VALUES(?,?) ON CONFLICT DO NOTHING", id, w.path("chapter").asText());
            Long lesson = db.queryForObject("SELECT id FROM lesson WHERE classroom_id=? AND chapter=?", Long.class, id, w.path("chapter").asText());
            db.update("INSERT INTO word(id,payload,created_at) VALUES(?,CAST(? AS jsonb),clock_timestamp()) ON CONFLICT(id) DO UPDATE SET payload=EXCLUDED.payload", wordId, w.toString());
            db.update("INSERT INTO lesson_word(lesson_id,word_id) VALUES(?,?) ON CONFLICT(word_id) DO UPDATE SET lesson_id=EXCLUDED.lesson_id", lesson, wordId);
        }
        for (String removed : current.keySet()) if (!retained.contains(removed)) db.update("DELETE FROM word WHERE id=?", removed);
        return catalog(id);
    }
}
