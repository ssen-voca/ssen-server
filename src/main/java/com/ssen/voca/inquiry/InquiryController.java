package com.ssen.voca.inquiry;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 학생 문의(#57). /api/me/inquiries/**는 학생만, /api/teacher/**는 교사만 SecurityConfig가 들여보낸다.
 * 학생은 자기 문의만 보고, 선생님·조교는 관리자 화면처럼 전체를 본다.
 */
@RestController
public class InquiryController {

	private static final Set<String> CATEGORIES = Set.of("APP", "WORD", "CLASS", "OTHER");
	// 답변 완료(ANSWERED)는 답변을 저장할 때만 된다.
	private static final Set<String> MANUAL_STATUSES = Set.of("NEW", "CHECKING", "ON_HOLD");
	private static final int DAILY_LIMIT = 20;
	private static final String COLUMNS = "i.id, i.category, i.content, i.status, i.answer, i.answered_at, i.answer_read, i.created_at";
	private static final String STAFF_QUERY = "SELECT " + COLUMNS
			+ ", s.id AS student_id, s.name AS student_name, s.school AS student_school, c.name AS classroom_name, t.name AS answered_by"
			+ " FROM inquiry i JOIN app_user s ON s.id = i.student_id"
			+ " LEFT JOIN classroom c ON c.id = s.classroom_id LEFT JOIN app_user t ON t.id = i.answered_by";

	private final JdbcTemplate db;

	public InquiryController(JdbcTemplate db) {
		this.db = db;
	}

	public record AskRequest(String category, String content) {
	}

	public record StatusRequest(String status) {
	}

	public record AnswerRequest(String answer) {
	}

	private static long me(Authentication auth) {
		return Long.parseLong(auth.getName());
	}

	private static String iso(Timestamp time) {
		return time == null ? null : time.toInstant().toString();
	}

	private static Map<String, Object> inquiry(ResultSet rs) throws SQLException {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("id", rs.getLong("id"));
		row.put("category", rs.getString("category"));
		row.put("content", rs.getString("content"));
		row.put("status", rs.getString("status"));
		row.put("answer", rs.getString("answer"));
		row.put("answeredAt", iso(rs.getTimestamp("answered_at")));
		row.put("answerRead", rs.getBoolean("answer_read"));
		row.put("createdAt", iso(rs.getTimestamp("created_at")));
		return row;
	}

	private static Map<String, Object> staffInquiry(ResultSet rs) throws SQLException {
		Map<String, Object> row = inquiry(rs);
		Map<String, Object> student = new LinkedHashMap<>();
		student.put("id", rs.getLong("student_id"));
		student.put("name", rs.getString("student_name"));
		student.put("school", rs.getString("student_school"));
		student.put("classroom", rs.getString("classroom_name"));
		row.put("student", student);
		row.put("answeredBy", rs.getString("answered_by"));
		return row;
	}

	private static ResponseStatusException invalid(String message) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
	}

	private static ResponseStatusException notFound() {
		return new ResponseStatusException(HttpStatus.NOT_FOUND, "문의를 찾을 수 없어요.");
	}

	// ── 학생 ──

	@PostMapping("/api/me/inquiries")
	@ResponseStatus(HttpStatus.CREATED)
	@Transactional
	public Map<String, Object> ask(Authentication auth, @RequestBody AskRequest request) {
		if (request == null || request.category() == null || !CATEGORIES.contains(request.category())) {
			throw invalid("문의 유형을 선택해 주세요.");
		}
		String content = request.content() == null ? "" : request.content().strip();
		if (content.length() < 10 || content.length() > 1000) {
			throw invalid("문의 내용은 10자 이상 1000자 이하로 입력해 주세요.");
		}
		long student = me(auth);
		// 같은 학생의 동시 요청이 하루 제한을 함께 넘지 않도록 학생 행을 잠근다.
		db.queryForObject("SELECT id FROM app_user WHERE id = ? FOR UPDATE", Long.class, student);
		Integer recent = db.queryForObject(
				"SELECT count(*) FROM inquiry WHERE student_id = ? AND created_at > now() - interval '1 day'", Integer.class, student);
		if (recent != null && recent >= DAILY_LIMIT) {
			throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "문의는 하루에 " + DAILY_LIMIT + "건까지 보낼 수 있어요.");
		}
		Long id = db.queryForObject("INSERT INTO inquiry (student_id, category, content) VALUES (?, ?, ?) RETURNING id",
				Long.class, student, request.category(), content);
		return db.queryForObject("SELECT " + COLUMNS + " FROM inquiry i WHERE i.id = ?", (rs, n) -> inquiry(rs), id);
	}

	@GetMapping("/api/me/inquiries")
	public List<Map<String, Object>> mine(Authentication auth) {
		return db.query("SELECT " + COLUMNS + " FROM inquiry i WHERE i.student_id = ? ORDER BY i.created_at DESC, i.id DESC",
				(rs, n) -> inquiry(rs), me(auth));
	}

	@GetMapping("/api/me/inquiries/unread-count")
	public Map<String, Integer> unreadCount(Authentication auth) {
		return Map.of("count", db.queryForObject(
				"SELECT count(*) FROM inquiry WHERE student_id = ? AND NOT answer_read", Integer.class, me(auth)));
	}

	@PostMapping("/api/me/inquiries/{id}/read")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void read(Authentication auth, @PathVariable long id) {
		if (db.update("UPDATE inquiry SET answer_read = TRUE WHERE id = ? AND student_id = ?", id, me(auth)) == 0) {
			throw notFound();
		}
	}

	// ── 선생님·조교 ──

	// ponytail: 한 학원 규모(수백 건)라 전부 내려준다. 수천 건이 넘으면 상태별 페이지 나누기로 바꾼다.
	@GetMapping("/api/teacher/inquiries")
	public List<Map<String, Object>> all() {
		return db.query(STAFF_QUERY + " ORDER BY i.created_at DESC, i.id DESC", (rs, n) -> staffInquiry(rs));
	}

	@PutMapping("/api/teacher/inquiries/{id}/status")
	@Transactional
	public Map<String, Object> changeStatus(@PathVariable long id, @RequestBody StatusRequest request) {
		if (request == null || request.status() == null || !MANUAL_STATUSES.contains(request.status())) {
			throw invalid("새 문의, 확인 중, 보류 중에서 골라 주세요.");
		}
		if (db.update("UPDATE inquiry SET status = ? WHERE id = ?", request.status(), id) == 0) {
			throw notFound();
		}
		return staffOne(id);
	}

	@PutMapping("/api/teacher/inquiries/{id}/answer")
	@Transactional
	public Map<String, Object> answer(Authentication auth, @PathVariable long id, @RequestBody AnswerRequest request) {
		String answer = request == null || request.answer() == null ? "" : request.answer().strip();
		if (answer.isEmpty() || answer.length() > 2000) {
			throw invalid("답변은 1자 이상 2000자 이하로 입력해 주세요.");
		}
		int updated = db.update("UPDATE inquiry SET answer = ?, status = 'ANSWERED', answered_by = ?, answered_at = now(),"
				+ " answer_read = FALSE WHERE id = ?", answer, me(auth), id);
		if (updated == 0) {
			throw notFound();
		}
		return staffOne(id);
	}

	private Map<String, Object> staffOne(long id) {
		return db.queryForObject(STAFF_QUERY + " WHERE i.id = ?", (rs, n) -> staffInquiry(rs), id);
	}
}
