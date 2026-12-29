-- 관리자 가입(#55)으로 만든 교사는 학교 없이 이름·번호로 식별한다(관리자 로그인은 학교를 받지 않는다).
ALTER TABLE app_user DROP CONSTRAINT ck_app_user_teacher_identity;
