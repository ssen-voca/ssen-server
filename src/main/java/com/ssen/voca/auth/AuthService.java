package com.ssen.voca.auth;

import com.ssen.voca.auth.dto.AccessTokenResponse;
import com.ssen.voca.auth.dto.AdminLoginRequest;
import com.ssen.voca.auth.dto.AdminSignupRequest;
import com.ssen.voca.auth.dto.LoginRequest;
import com.ssen.voca.auth.dto.RefreshRequest;
import com.ssen.voca.auth.dto.SignupRequest;
import com.ssen.voca.auth.dto.TokenResponse;
import com.ssen.voca.user.AppUser;
import com.ssen.voca.user.AppUserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {

	// ponytail: dummy BCrypt hash so an unknown school / name still pays the encoder cost,
	// keeping login timing similar regardless of account existence.
	private static final String DUMMY_PIN_HASH = "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";
	// 학생·교사가 같은 로그인을 쓰므로 제한 키도 같다.
	// 제한은 두 겹이다: (학교, 이름, 접속 IP)당 max-attempts, 그리고 (학교, 이름)당 더 느슨한 account-max-attempts.
	// 학생이 교사 이름으로 틀려도 다른 IP의 교사는 잠기지 않고, 여러 IP로 번호를 대입하는 것도 계정 상한이 막는다.
	private static final String THROTTLE_PREFIX = "student:";
	private static final String IP_THROTTLE_PREFIX = "ip:";
	// 관리자 로그인은 학교가 없어 이름만으로 센다. 일반 로그인 키와 섞이지 않게 접두어를 따로 둔다.
	private static final String ADMIN_THROTTLE_PREFIX = "admin:";
	private static final String ADMIN_IP_THROTTLE_PREFIX = "admin-ip:";
	private static final int ADMIN_PASSWORD_MIN_LENGTH = 8;
	private static final String ADMIN_CREDENTIALS_MESSAGE = "이름, 휴대폰 번호 또는 관리자 비밀번호가 올바르지 않아요.";

	private final AppUserRepository appUserRepository;
	private final PasswordEncoder passwordEncoder;
	private final JwtService jwtService;
	private final LoginAttemptLimiter attemptLimiter;
	private final int accountMaxAttempts;
	// 관리자 공통 비밀번호의 SHA-256. 설정이 비어 있으면 null이고 관리자 로그인을 받지 않는다.
	private final byte[] adminPasswordDigest;

	public AuthService(
			AppUserRepository appUserRepository,
			PasswordEncoder passwordEncoder,
			JwtService jwtService,
			LoginAttemptLimiter attemptLimiter,
			@Value("${app.auth.account-max-attempts:100}") int accountMaxAttempts,
			@Value("${app.auth.admin-password:}") String adminPassword) {
		this.appUserRepository = appUserRepository;
		this.passwordEncoder = passwordEncoder;
		this.jwtService = jwtService;
		this.attemptLimiter = attemptLimiter;
		this.accountMaxAttempts = accountMaxAttempts;
		if (adminPassword != null && !adminPassword.isBlank() && adminPassword.length() < ADMIN_PASSWORD_MIN_LENGTH) {
			throw new IllegalStateException("관리자 비밀번호(ADMIN_PASSWORD)는 " + ADMIN_PASSWORD_MIN_LENGTH + "자 이상이어야 해요.");
		}
		this.adminPasswordDigest = adminPassword == null || adminPassword.isBlank() ? null : sha256(adminPassword);
	}

	@Transactional
	public TokenResponse signup(SignupRequest request, String clientIp) {
		String schoolKey = Schools.key(request.school());
		String nameKey = Names.key(request.name());
		// 가입 호출은 성공 여부와 무관하게 시도 1회로 센다 (PIN 탐색용으로 쓰일 수 있으므로).
		acquireAttempt(schoolKey, nameKey, clientIp);
		// DB 유니크 제약은 해시된 PIN에 걸 수 없어서 같은 학교·같은 이름의 계정(교사 포함)을 모두 BCrypt 비교한다.
		// 교사 번호와 같으면 409이고, 번호가 다르면 별개의 학생 계정이라 교사 권한은 얻지 못한다.
		// ponytail: 동시에 같은 (학교, 이름, PIN)으로 가입하면 중복이 생길 수 있는 경합은 허용 — 필요하면 advisory lock.
		List<AppUser> sameName = findCandidates(schoolKey, nameKey);
		if (findMatch(sameName, request.phoneLast4()) != null) {
			throw new StudentAlreadyExistsException();
		}
		AppUser user = new AppUser(
				Names.display(request.name()),
				nameKey,
				passwordEncoder.encode(request.phoneLast4()),
				Schools.display(request.school()),
				schoolKey);
		appUserRepository.save(user);
		return issueTokens(user);
	}

	public TokenResponse login(LoginRequest request, String clientIp) {
		String schoolKey = Schools.key(request.school());
		String nameKey = Names.key(request.name());
		// 선차감: 병렬 요청도 창당 한도를 넘지 못한다. 실패한 로그인은 차감을 그대로 두고, 성공하면 1회만 돌려준다.
		acquireAttempt(schoolKey, nameKey, clientIp);
		// 비활성 교사는 없는 계정과 똑같이 다룬다 (같은 401, 같은 BCrypt 비용).
		List<AppUser> candidates = findCandidates(schoolKey, nameKey).stream()
				.filter(candidate -> !candidate.isDisabled())
				.toList();
		if (candidates.isEmpty()) {
			// 학교·이름이 있는지 드러내지 않도록 같은 401과 비슷한 처리 시간을 쓴다.
			passwordEncoder.matches(request.phoneLast4(), DUMMY_PIN_HASH);
		}
		AppUser user = findMatch(candidates, request.phoneLast4());
		if (user == null) {
			throw new InvalidCredentialsException();
		}
		// 교사 권한은 관리자 비밀번호까지 확인하는 관리자 로그인으로만 얻는다. 시도 차감은 돌려주지 않는다.
		if (AppUser.TEACHER.equals(user.getRole())) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, "선생님·조교는 관리자 로그인으로 들어와 주세요.");
		}
		releaseAttempt(schoolKey, nameKey, clientIp);
		return issueTokens(user);
	}

	/**
	 * 선생님·조교가 이름·번호로 직접 가입한다. 학교 없이 교사(표시는 선생님)로 만들고 토큰은 주지 않는다.
	 * 로그인은 관리자 로그인에서 공통 비밀번호까지 넣어야 하므로, 가입만으로는 아무 권한도 얻지 못한다.
	 * 번호 탐색에 쓰일 수 있어 관리자 로그인과 같은 시도 제한을 성공 여부와 무관하게 1회 차감한다.
	 */
	@Transactional
	public void adminSignup(AdminSignupRequest request, String clientIp) {
		String nameKey = Names.key(request.name());
		acquire(adminIpThrottleKey(nameKey, clientIp), ADMIN_THROTTLE_PREFIX + nameKey);
		// 관리자 로그인은 이름·번호로만 찾으므로 학교와 상관없이 같은 이름·번호의 교사가 둘이면 안 된다.
		// ponytail: 같은 이름·번호로 동시에 가입하면 중복이 생길 수 있는 경합은 학생 가입처럼 허용 — 필요하면 advisory lock.
		if (findMatch(appUserRepository.findAllByNameKeyAndRole(nameKey, AppUser.TEACHER), request.phoneLast4()) != null) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 가입된 관리자예요. 로그인해 주세요.");
		}
		appUserRepository.save(AppUser.teacher(
				Names.display(request.name()), nameKey, passwordEncoder.encode(request.phoneLast4()), null, null));
	}

	/** 이름·번호(사람마다)와 관리자 공통 비밀번호가 모두 맞는 교사 계정에 토큰을 준다. 무엇이 틀렸는지는 드러내지 않는다. */
	public TokenResponse adminLogin(AdminLoginRequest request, String clientIp) {
		if (adminPasswordDigest == null) {
			throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "관리자 로그인이 아직 설정되지 않았어요.");
		}
		String nameKey = Names.key(request.name());
		String ipKey = adminIpThrottleKey(nameKey, clientIp);
		String accountKey = ADMIN_THROTTLE_PREFIX + nameKey;
		acquire(ipKey, accountKey);
		List<AppUser> candidates = appUserRepository.findAllByNameKeyAndRole(nameKey, AppUser.TEACHER).stream()
				.filter(candidate -> !candidate.isDisabled())
				.toList();
		if (candidates.isEmpty()) {
			passwordEncoder.matches(request.phoneLast4(), DUMMY_PIN_HASH);
		}
		AppUser user = findMatch(candidates, request.phoneLast4());
		boolean passwordOk = MessageDigest.isEqual(adminPasswordDigest, sha256(request.adminPassword()));
		if (user == null || !passwordOk) {
			throw new InvalidCredentialsException(ADMIN_CREDENTIALS_MESSAGE);
		}
		attemptLimiter.release(ipKey);
		attemptLimiter.release(accountKey);
		return issueTokens(user);
	}

	private static String adminIpThrottleKey(String nameKey, String clientIp) {
		return ADMIN_IP_THROTTLE_PREFIX + nameKey.length() + ":" + nameKey + ":" + clientIp;
	}

	public AccessTokenResponse refresh(RefreshRequest request) {
		Long userId = Long.valueOf(jwtService.parseRefreshToken(request.refreshToken()).getSubject());
		AppUser user = appUserRepository.findById(userId)
				.orElseThrow(() -> new InvalidTokenException("존재하지 않는 사용자입니다."));
		if (user.isDisabled()) {
			throw new InvalidTokenException("사용할 수 없는 계정입니다.");
		}
		return new AccessTokenResponse(jwtService.generateAccessToken(user.getId(), user.getName(), user.getRole()));
	}

	/** 계정+IP 키를 먼저 차감하고(초과면 429, 아무것도 안 셈), 이어서 계정 전체 키를 차감한다(초과면 앞의 차감을 되돌리고 429). */
	private void acquireAttempt(String schoolKey, String nameKey, String clientIp) {
		acquire(ipThrottleKey(schoolKey, nameKey, clientIp), throttleKey(schoolKey, nameKey));
	}

	private void acquire(String ipKey, String accountKey) {
		attemptLimiter.tryAcquire(ipKey);
		try {
			attemptLimiter.tryAcquire(accountKey, accountMaxAttempts);
		} catch (TooManyAttemptsException e) {
			attemptLimiter.release(ipKey);
			throw e;
		}
	}

	/** 로그인 성공 시 두 키에서 자기 차감 1회씩만 돌려준다. */
	private void releaseAttempt(String schoolKey, String nameKey, String clientIp) {
		attemptLimiter.release(ipThrottleKey(schoolKey, nameKey, clientIp));
		attemptLimiter.release(throttleKey(schoolKey, nameKey));
	}

	private static String ipThrottleKey(String schoolKey, String nameKey, String clientIp) {
		// 학교·이름 키 길이를 앞에 붙여 필드 경계가 모호하지 않게 한다 (IP가 맨 뒤).
		return IP_THROTTLE_PREFIX + schoolKey.length() + ":" + schoolKey + ":" + nameKey.length() + ":" + nameKey
				+ ":" + clientIp;
	}

	private static String throttleKey(String schoolKey, String nameKey) {
		// 학교 키 길이를 앞에 붙여 ('a:b','c')와 ('a','b:c')가 같은 키가 되지 않게 한다 (이름 키가 맨 뒤라 나머지는 모호하지 않다).
		return THROTTLE_PREFIX + schoolKey.length() + ":" + schoolKey + ":" + nameKey;
	}

	/** 같은 (학교, 이름)의 학생·교사 계정. 교사를 먼저 맞춰 보도록 앞에 둔다. */
	private List<AppUser> findCandidates(String schoolKey, String nameKey) {
		return appUserRepository.findAllBySchoolKeyAndNameKeyAndRoleIn(
						schoolKey, nameKey, List.of(AppUser.STUDENT, AppUser.TEACHER))
				.stream()
				.sorted(Comparator.comparingInt(user -> AppUser.TEACHER.equals(user.getRole()) ? 0 : 1))
				.toList();
	}

	private AppUser findMatch(List<AppUser> candidates, String pin) {
		for (AppUser candidate : candidates) {
			if (passwordEncoder.matches(pin, candidate.getSecretHash())) {
				return candidate;
			}
		}
		return null;
	}

	// 길이가 다른 입력도 같은 길이로 만들어 MessageDigest.isEqual로 일정 시간에 비교한다.
	private static byte[] sha256(String text) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private TokenResponse issueTokens(AppUser user) {
		return new TokenResponse(
				jwtService.generateAccessToken(user.getId(), user.getName(), user.getRole()),
				jwtService.generateRefreshToken(user.getId()));
	}
}
