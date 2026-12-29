# 학생 문의와 답변 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 학생이 앱에서 문의를 보내고, 관리자가 전체 문의의 상태를 관리하고 답변하며, 학생은 안 읽은 답변을 빨간 점으로 알아챈다.

**Architecture:** 서버에 `inquiry` 테이블과 학생(`/api/me/inquiries`)·관리자(`/api/teacher/inquiries`) REST API를 JdbcTemplate로 추가한다. 앱은 학생 문의 화면, 안 읽은 답변 수 저장소(빨간 점), 관리자 화면의 문의 탭을 추가한다.

**Tech Stack:** Spring Boot 3.5 / Java 21 / PostgreSQL 16 / Flyway, Expo SDK 57 / expo-router / react-native-web / TypeScript / jest.

**Spec:** `docs/superpowers/specs/2026-12-29-student-inquiry-design.md` (ssen-server)

## Global Constraints

- 유형: `APP`(앱 이용) · `WORD`(단어 내용 오류) · `CLASS`(수업 관련) · `OTHER`(기타)
- 상태: `NEW`(새 문의) · `CHECKING`(확인 중) · `ON_HOLD`(보류) · `ANSWERED`(답변 완료). 학생 표시: `ANSWERED`만 "답변 완료", 나머지 "답변 대기"
- 내용: 앞뒤 공백 제거 후 10~1000자. 답변: 1~2000자
- 학생당 하루(최근 24시간) 20건, 초과 429
- 커밋·PR에 AI attribution 금지. 커밋 메시지는 사용자가 정한다(제안 후 승인)
- 기존 UI 디자인 유지(색·글꼴·모서리는 기존 화면 재사용)

## Review Focus

- 다른 학생의 문의 id로 읽음 처리 → 404, 목록에도 안 보임 (Task 1 테스트)
- 학생 토큰으로 `/api/teacher/inquiries` → 403, 교사 토큰으로 `/api/me/inquiries` → 403 (Task 1)
- 답변 수정 시 학생 안 읽음이 다시 1 (Task 1)
- 공백만 10자 이상인 내용 → 400 (Task 1)
- 로그아웃/교사 계정에서는 빨간 점 요청을 보내지 않음 (Task 2)

---

### Task 1: 서버 문의 API (ssen-server, `feature/57-student-inquiry`)

**Files:**
- Create: `src/main/resources/db/migration/V14__inquiry.sql` (스펙의 SQL 그대로)
- Create: `src/main/java/com/ssen/voca/inquiry/InquiryController.java` (학생·관리자 엔드포인트 한 파일, JdbcTemplate)
- Modify: `src/main/java/com/ssen/voca/auth/SecurityConfig.java` — `/api/me/inquiries/**` → `hasRole("STUDENT")`
- Modify: `README.md` — API 한 단락
- Test: `src/test/java/com/ssen/voca/inquiry/InquiryTest.java`

**Interfaces (JSON):**
- 학생 문의: `{id:number, category, content, status, answer:string|null, answeredAt:string|null, answerRead:boolean, createdAt:string}`
- 관리자 문의: 학생 문의 + `student:{id, name, school:string|null, classroom:string|null}` + `answeredBy:string|null`
- `GET /api/me/inquiries/unread-count` → `{count:number}`

- [ ] **Step 1: 실패하는 테스트** — `InquiryTest`(SpringBootTest+MockMvc). 학생은 `/api/auth/signup`으로, 교사는 `/api/auth/admin-signup` 후 `/api/auth/admin-login`(`local-admin-pass`)으로 토큰을 얻는다(이름은 UUID로 매번 새로).
  - `studentSendsAndListsOwnInquiries`: POST 201, `status=NEW`, `answerRead=true`; GET 목록에 1건, 다른 학생 목록은 0건
  - `rejectsShortBlankOrUnknownCategory`: `"   짧음   "` 400, `" ".repeat(20)` 400, `category:"X"` 400
  - `answerMakesUnreadAndReadClearsIt`: 교사 answer → 학생 unread-count 1, 목록 `status=ANSWERED`; read 204 → 0; 답변 수정 → 다시 1
  - `cannotReadOthersInquiry`: 다른 학생이 read → 404
  - `rolesAreSeparated`: 학생 → `/api/teacher/inquiries` 403, 교사 → `/api/me/inquiries` 403
  - `teacherListShowsStudentAndStatusChanges`: 목록에 `student.name`·`school`·`classroom`(null), PUT status `CHECKING` 200, `ANSWERED` 400, 없는 id 404, 빈 답변 400
  - `dailyLimit`: 20건 성공 후 21번째 429
  - `withdrawalDeletesInquiries`: 학생 탈퇴(`/api/me/withdraw` 기존 방식) 후 교사 목록에서 사라짐
- [ ] **Step 2:** `./gradlew test --tests 'com.ssen.voca.inquiry.*'` → 컴파일 실패/404
- [ ] **Step 3:** V14 마이그레이션, SecurityConfig, `InquiryController` 구현. 관리자 목록은 페이지 없이 전부(`ponytail:` 주석).
- [ ] **Step 4:** `./gradlew test` 전체 통과
- [ ] **Step 5:** 커밋(메시지는 사용자 승인)

### Task 2: 앱 학생 문의 (ssen-app, `feature/90-student-inquiry`)

**Files:**
- Create: `src/inquiry/api.ts` — `sendInquiry({category, content}): Promise<Inquiry>`, `listMyInquiries(): Promise<Inquiry[]>`, `markRead(id): Promise<void>`, `unreadCount(): Promise<number>`; 타입 `Inquiry`, `InquiryCategory`, `InquiryStatus`, 상수 `CATEGORY_LABELS`
- Create: `src/inquiry/unread.ts` — `useUnread(): number`, `refreshUnread(): Promise<void>`, `clearUnread(): void`
- Create: `src/app/(main)/inquiry.tsx` — 문의하기 화면
- Modify: `src/components/Icon.tsx`(`inquiry` 말풍선), `src/components/BottomNav.tsx`(빨간 점, `also`에 `/inquiry`), `src/app/(main)/account.tsx`(메뉴 항목·빨간 점·화면 진입 시 refresh), `src/auth/AuthContext.tsx` 또는 `_layout`(로그인 직후 refresh, 로그아웃 시 clear)
- Test: `src/inquiry/InquiryScreen.test.js`, `src/inquiry/unread.test.ts`

- [ ] **Step 1: 실패하는 테스트** — 보내기 버튼은 유형 미선택이거나 내용 10자 미만이면 꺼짐; 보내면 `sendInquiry`가 `{category:'WORD', content:'...'}`로 불리고 칸이 비워짐; 목록에서 안 읽은 답변을 펼치면 `markRead(id)`와 `refreshUnread` 호출; `refreshUnread`는 학생이 아닐 때 서버를 부르지 않음
- [ ] **Step 2:** `npx jest src/inquiry` 실패 확인
- [ ] **Step 3:** 구현
- [ ] **Step 4:** `npx tsc --noEmit`, `npx jest` 통과
- [ ] **Step 5:** 커밋(메시지는 사용자 승인)

### Task 3: 앱 관리자 문의 탭

**Files:**
- Create: `src/teacher/InquiriesPanel.tsx`
- Modify: `src/teacher/api.ts` — `listInquiries(): Promise<StaffInquiry[]>`, `setInquiryStatus(id, status)`, `answerInquiry(id, answer)` (각각 갱신된 `StaffInquiry` 반환)
- Modify: `src/teacher/AdminScreen.web.tsx` — 탭 `'inquiries'` 추가(라벨 "문의")
- Test: `src/teacher/InquiriesPanel.test.js`

- [ ] **Step 1: 실패하는 테스트** — 필터 칩 개수(전체·새 문의·확인 중·보류·답변 완료), 칩 누르면 목록이 걸러짐, 한 건 선택 시 학생 이름·학교·클래스와 전문 표시, 상태 드롭다운 변경 시 `setInquiryStatus(id,'CHECKING')`, 답변 저장 시 `answerInquiry(id, text)` 후 목록 배지 "답변 완료"
- [ ] **Step 2:** 실패 확인
- [ ] **Step 3:** 구현(StudentsPanel과 같은 CSS 클래스 체계)
- [ ] **Step 4:** tsc·jest 통과, 웹 데모로 학생 → 관리자 → 학생 흐름 확인
- [ ] **Step 5:** 커밋(메시지는 사용자 승인)
