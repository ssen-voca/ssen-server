-- 학생 문의와 관리자 답변(#57). 학생이 탈퇴하면 문의도 함께 지운다.
-- answer_read: 답변을 저장·수정하면 FALSE(학생에게 새 답변), 학생이 열면 TRUE. 답변 전에는 알릴 것이 없어 TRUE.
CREATE TABLE inquiry (
    id BIGSERIAL PRIMARY KEY,
    student_id BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    category VARCHAR(20) NOT NULL CHECK (category IN ('APP', 'WORD', 'CLASS', 'OTHER')),
    content VARCHAR(1000) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'NEW' CHECK (status IN ('NEW', 'CHECKING', 'ON_HOLD', 'ANSWERED')),
    answer VARCHAR(2000),
    answered_by BIGINT REFERENCES app_user(id) ON DELETE SET NULL,
    answered_at TIMESTAMPTZ,
    answer_read BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_inquiry_student ON inquiry(student_id, created_at DESC);
