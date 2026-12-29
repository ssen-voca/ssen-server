package com.ssen.voca.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 관리자(선생님·조교) 가입. 공통 비밀번호는 로그인할 때만 받는다. */
public record AdminSignupRequest(
		@NotBlank(message = "이름을 입력해 주세요")
		@Size(max = 50, message = "이름은 50자 이하로 입력해 주세요")
		String name,
		@NotNull(message = "휴대폰 번호 뒤 4자리를 숫자로 입력해 주세요")
		@Pattern(regexp = "\\d{4}", message = "휴대폰 번호 뒤 4자리를 숫자로 입력해 주세요")
		String phoneLast4) {

	/** 번호가 로그에 남지 않게 한다. */
	@Override
	public String toString() {
		return "AdminSignupRequest[name=" + name + ", phoneLast4=****]";
	}
}
