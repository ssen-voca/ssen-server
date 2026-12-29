# 학생 문의와 답변 설계

이슈: ssen-voca/ssen-server#57, ssen-voca/ssen-app#90

## 왜

학생이 앱을 쓰면서 겪는 불편이나 단어 오류, 수업 관련 질문을 앱 안에서 바로 보내고, 선생님·조교가 한곳에서 모아 처리 상태를 관리하며 답변하게 한다. 답변이 달리면 학생이 앱 안에서 알아챌 수 있어야 한다.

## 목표

- 학생: 내 정보 메뉴의 "문의하기"에서 유형을 고르고 내용(10~1000자)을 보낸다. 내 문의 목록과 답변을 본다.
- 안 읽은 답변이 있으면 하단 "내 정보" 탭과 "문의하기" 메뉴에 빨간 점이 뜨고, 답변을 열면 사라진다.
- 관리자: 관리자 화면 상단 탭에 "문의"를 더해 전체 문의를 한 목록에서 상태별로 거르고, 누가 보냈는지(이름·학교·클래스) 보고, 상태를 바꾸고, 답변을 저장·수정한다.

## 하지 않는 것

- 사진 첨부(서버에 파일 저장소가 없음).
- 휴대폰 푸시 알림. 앱을 열 때와 내 정보 탭에 들어올 때 서버에 확인한다.
- 여러 번 주고받는 대화. 문의 하나에 답변 하나(수정 가능).
- 학생의 문의 수정·삭제.
- 클래스별로 문의를 나누는 권한. 관리자 화면처럼 선생님·조교가 모두 같은 전체 목록을 본다.

## 실패로 보는 것

- 다른 학생의 문의나 답변이 보이는 것.
- 학생이 교사용 API로 문의 목록·답변에 닿는 것.
- 답변을 읽었는데 빨간 점이 남거나, 새 답변이 있는데 점이 안 뜨는 것.

## 결정된 것

| 항목 | 결정 |
|---|---|
| 알림 | 앱 안 알림(빨간 점). 푸시 없음 |
| 첨부 | 없음 |
| 라벨 | 처리 상태 하나: 새 문의(`NEW`) · 확인 중(`CHECKING`) · 보류(`ON_HOLD`) · 답변 완료(`ANSWERED`) |
| 상태 변화 | 보내면 `NEW`. 확인 중·보류는 관리자가 직접 바꿈. 답변을 저장하면 자동으로 `ANSWERED` |
| 학생에게 보이는 상태 | `ANSWERED`만 "답변 완료", 나머지는 "답변 대기" |
| 문의 유형(제안, 사용자 확인) | 앱 이용(`APP`) · 단어 내용 오류(`WORD`) · 수업 관련(`CLASS`) · 기타(`OTHER`) |
| 관리자 화면 | 상단 탭 끝에 "문의". 왼쪽 목록(상태 필터와 개수), 오른쪽 자세히 보기(문의 전문·상태 드롭다운·답변 칸) |
| 답변 수정 | 가능. 수정해도 학생에게 다시 안 읽은 답변으로 잡힌다 |

## 방법

검토한 방법:

1. **서버에 문의 테이블과 API를 새로 만들고, 앱은 열릴 때 안 읽은 답변 수를 묻는다(선택).** 앱 계정과 문의가 이어지고 답변 알림이 가능하다.
2. 구글폼·노션 같은 외부 서비스로 받기: 앱 계정과 연결되지 않고 답변 알림을 보낼 수 없어 제외.
3. 몇 초마다 서버에 계속 묻기: 답변은 몇 시간 단위로 오가므로 요청만 늘어 제외.

## 서버 (ssen-server)

### 테이블 (마이그레이션 V14)

```sql
CREATE TABLE inquiry (
  id BIGSERIAL PRIMARY KEY,
  student_id BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
  category VARCHAR(20) NOT NULL CHECK (category IN ('APP','WORD','CLASS','OTHER')),
  content VARCHAR(1000) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'NEW' CHECK (status IN ('NEW','CHECKING','ON_HOLD','ANSWERED')),
  answer VARCHAR(2000),
  answered_by BIGINT REFERENCES app_user(id) ON DELETE SET NULL,
  answered_at TIMESTAMPTZ,
  answer_read BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_inquiry_student ON inquiry(student_id, created_at DESC);
```

- 학생이 탈퇴하면 문의도 함께 지운다(CASCADE). 개인 데이터를 남기지 않는다.
- `answer_read`: 답변을 저장·수정하면 FALSE, 학생이 열면 TRUE. 답변 전에는 TRUE(알릴 것 없음).
- 이미 V13까지 있으므로 다음 번호는 V14.

### 학생 API (`/api/me/inquiries`, STUDENT만)

SecurityConfig에 `/api/me/inquiries/**` → `hasRole("STUDENT")`.

| 요청 | 응답 |
|---|---|
| `POST /api/me/inquiries` `{category, content}` | 201 문의 1건. 내용은 앞뒤 공백 제거 후 10~1000자, 유형은 네 값 중 하나. 아니면 400 |
| `GET /api/me/inquiries` | 내 문의 최신순: `{id, category, content, status, answer, answeredAt, answerRead, createdAt}` |
| `POST /api/me/inquiries/{id}/read` | 204. 내 문의가 아니면 404 |
| `GET /api/me/inquiries/unread-count` | `{count}` |

- 학생 응답의 `status`는 그대로 내려주고 "답변 대기/답변 완료" 표시는 앱이 정한다.
- 문의 보내기는 스팸 방지로 학생당 하루 20건까지(초과 429). 시도 제한 클래스가 아니라 `created_at` 개수로 센다.

### 관리자 API (`/api/teacher/inquiries`, TEACHER만, 기존 규칙으로 보호)

| 요청 | 응답 |
|---|---|
| `GET /api/teacher/inquiries` | 전체 최신순: 학생 응답 필드 + `student: {id, name, school, classroom}`(`classroom`은 이름 또는 null) + `answeredBy`(이름 또는 null) |
| `PUT /api/teacher/inquiries/{id}/status` `{status}` | 200 문의 1건. `NEW`·`CHECKING`·`ON_HOLD`만 허용. 이미 답변된 문의를 이 셋으로 바꾸는 것도 허용(답변은 남김) |
| `PUT /api/teacher/inquiries/{id}/answer` `{answer}` | 200 문의 1건. 1~2000자. 상태 `ANSWERED`, `answered_by`·`answered_at` 갱신, `answer_read=FALSE` |

- 없는 id는 404.
- 목록은 한 학원 규모(수백 건)라 페이지 나누기 없이 전부 내려준다. `ponytail:` 주석으로 상한과 개선 방법(페이지 나누기)을 남긴다.
- 기존 코드처럼 JdbcTemplate로 짧게 쓴다(TeacherWorkspaceController와 같은 방식). 비활성 교사는 TeacherActiveFilter가 이미 막는다.

### 테스트

학생 보내기·검증(10자 미만, 잘못된 유형), 다른 학생 문의 읽음 처리 404, 학생이 교사 API 403, 교사가 학생 API 403, 답변 후 unread-count 1 → 읽음 후 0, 답변 수정 시 다시 1, 상태 변경 값 검증, 하루 20건 제한, 탈퇴 시 문의 삭제.

## 앱 (ssen-app)

### 학생

- `src/inquiry/api.ts`: 위 학생 API 호출(`session.call`).
- `src/inquiry/unread.ts`: 안 읽은 답변 수를 담는 작은 저장소(`useSyncExternalStore`). `refreshUnread()`는 학생일 때만 서버에 묻는다. 호출 시점: 로그인 상태가 된 직후, 내 정보 화면에 들어올 때, 답변을 연 뒤.
- `BottomNav`: 내 정보 항목에 빨간 점(안 읽은 수 > 0). 접근성 라벨에 "새 답변 있음"을 붙인다.
- 내 정보 메뉴(학생): 수업 바꾸기/참여하기 → 수업 나가기 → **문의하기**(새 `inquiry` 말풍선 아이콘, 빨간 점). 수업이 없어도 문의는 할 수 있다.
- `/inquiry` 화면(`src/app/(main)/inquiry.tsx`, BottomNav `also`에 추가):
  - 상단 안내 문구, 문의 유형 선택(펼침 목록), 내용 칸(오른쪽 위 글자 수 `n/1000`, 10자 미만이면 보내기 꺼짐), 보내기 버튼(레퍼런스처럼 하단 넓은 버튼).
  - 보내면 칸을 비우고 "문의를 보냈어요" 안내, 아래 목록에 추가.
  - "내 문의" 목록: 유형 · 날짜 · 답변 대기/답변 완료(안 읽은 답변이면 빨간 점). 누르면 펼쳐서 문의 내용과 답변을 보여 주고, 안 읽은 답변이면 읽음 처리 후 `refreshUnread()`.
  - 디자인은 기존 내 정보·가입 화면과 같은 색·모서리·글꼴을 쓴다.

### 관리자 (`AdminScreen.web.tsx`)

- 상단 탭: 단어 관리 · 학생 관리 · 수업 관리 · **문의**. 문의 탭은 클래스 선택과 상관없이 전체를 보여 준다.
- `src/teacher/InquiriesPanel.tsx`(StudentsPanel과 같은 웹 전용 스타일):
  - 상단 필터 칩: 전체 n · 새 문의 n · 확인 중 n · 보류 n · 답변 완료 n.
  - 왼쪽 목록: 상태 배지 · 학생 이름(학교 · 클래스) · 유형 · 내용 첫 줄 · 날짜. 최신순.
  - 오른쪽 자세히: 학생 정보, 유형·보낸 시각, 문의 전문, 상태 드롭다운(새 문의·확인 중·보류; 답변 완료는 답변 저장으로만), 답변 칸과 "답변 저장"(이미 있으면 "답변 수정"), 마지막 답변자·시각.
  - 저장·상태 변경 후 목록의 그 문의만 갈아 끼운다.
- `src/teacher/api.ts`에 관리자 문의 API 추가.

### 테스트

학생 화면(유효성, 보내기, 목록 펼침 시 읽음 처리), 빨간 점 표시, 관리자 패널(필터 개수, 상태 변경, 답변 저장).

## 남겨 둔 것(구현자 판단)

- 날짜 표시 형식, 빈 목록 문구, 오류 문구.
- 관리자 목록 화면이 좁을 때의 배치(목록 위, 자세히 아래로 쌓기).
- 로컬 데모 데이터.

## 배포 순서

서버(V14 마이그레이션 포함) → 앱.
