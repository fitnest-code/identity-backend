package az.fitnest.identity.service.impl;

import az.fitnest.identity.dto.request.LoginCheckRequestV3;
import az.fitnest.identity.dto.request.LoginRequest;
import az.fitnest.identity.dto.response.LoginEligibilityResponse;
import az.fitnest.identity.dto.response.LoginResponse;
import az.fitnest.identity.dto.response.LoginResult;
import az.fitnest.identity.dto.response.OtpSendResponse;
import az.fitnest.identity.dto.response.PasswordVerificationResultResponse;
import az.fitnest.identity.dto.response.RefreshResponse;
import az.fitnest.identity.exception.ForbiddenException;
import az.fitnest.identity.exception.InvalidCredentialsException;
import az.fitnest.identity.exception.UnauthorizedException;
import az.fitnest.identity.model.entity.AuthToken;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.model.enums.SessionStatus;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.AuthTokenRepository;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.identity.security.JwtService;
import az.fitnest.identity.security.RedisTokenService;
import az.fitnest.identity.service.AuthService;
import az.fitnest.identity.service.DeviceService;
import az.fitnest.identity.service.OtpService;
import az.fitnest.identity.service.PasswordService;
import az.fitnest.identity.service.TokenIssuanceService;
import az.fitnest.identity.util.MobileNumberUtils;
import az.fitnest.identity.util.TokenHasher;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {
    private static final Logger log = LoggerFactory.getLogger(AuthServiceImpl.class);

    private static final String WEB = "Web";

    private final UserRepository userRepository;
    private final PasswordService passwordService;
    private final JwtService jwtService;
    private final AuthTokenRepository authTokenRepository;
    private final RedisTokenService redisTokenService;
    private final TokenIssuanceService tokenIssuanceService;
    private final OtpService otpService;
    private final TokenHasher tokenHasher;
    private final MessageSource messageSource;
    private final DeviceService deviceService;
    private final TestUserHelper testUserHelper;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Value("${auth.account-lock.max-failed-attempts:5}")
    private int maxFailedLoginAttempts;

    @Value("${auth.account-lock.lock-duration-minutes:30}")
    private int accountLockDurationMinutes;

    @Value("${auth.reactivation.window-days:30}")
    private int reactivationWindowDays;

    @Override
    @Transactional
    public LoginResult login(LoginRequest request) {
        String mobile = az.fitnest.identity.util.MobileNumberUtils.normalize(request.mobile());
        AuthenticationResult result = authenticate(mobile, request.password());

        if (result.status() == AuthenticationStatus.REACTIVATION_REQUIRED) {
            az.fitnest.identity.dto.request.OtpSendRequest otpRequest = new az.fitnest.identity.dto.request.OtpSendRequest(
                    az.fitnest.identity.model.enums.OtpPurpose.REACTIVATION,
                    result.user().getMobile(),
                    null,
                    null
            );
            // Fire OTP asynchronously
            otpService.sendOtpAsync(otpRequest);

            OtpSendResponse reactivationResponse = new OtpSendResponse(
                    null, // Session ID will be in the async context or handled by callback if needed, but here we return success message
                    null,
                    null,
                    getMessage("success.otp.reactivation_sent")
            );
            return LoginResult.reactivationRequired(reactivationResponse);
        }

        String deviceType = "Web";
        deviceService.validateAndBindDeviceForLogin(result.user(), null, deviceType, false);
        revokeDeviceSessions(result.user().getId(), deviceType);

        User user = result.user();
        if (user.getSessionStatus() != SessionStatus.HAVE_SESSIONS) {
            user.setSessionStatus(SessionStatus.HAVE_SESSIONS);
            userRepository.save(user);
        }

        LoginResponse tokens = tokenIssuanceService.issueTokens(user, deviceType);
        return LoginResult.success(tokens);
    }

    @Override
    @Transactional
    public LoginResult loginV2(az.fitnest.identity.dto.request.LoginRequestV2 request) {
        String mobile = az.fitnest.identity.util.MobileNumberUtils.normalize(request.mobile());
        AuthenticationResult result = authenticate(mobile, request.password());

        if (result.status() == AuthenticationStatus.REACTIVATION_REQUIRED) {
            az.fitnest.identity.dto.request.OtpSendRequest otpRequest = new az.fitnest.identity.dto.request.OtpSendRequest(
                    az.fitnest.identity.model.enums.OtpPurpose.REACTIVATION,
                    result.user().getMobile(),
                    null,
                    null
            );
            otpService.sendOtpAsync(otpRequest);

            OtpSendResponse reactivationResponse = new OtpSendResponse(
                    null,
                    null,
                    null,
                    getMessage("success.otp.reactivation_sent")
            );
            return LoginResult.reactivationRequired(reactivationResponse);
        }

        User user = result.user();
        String deviceType = request.deviceType();

        user = deviceService.validateAndBindDeviceForLogin(user, request.deviceId(), request.deviceType(), true);

        revokeDeviceSessions(user.getId(), deviceType);

        if (user.getSessionStatus() != SessionStatus.HAVE_SESSIONS) {
            user.setSessionStatus(SessionStatus.HAVE_SESSIONS);
            user = userRepository.save(user);
        }

        LoginResponse tokens = tokenIssuanceService.issueTokens(user, deviceType);
        return LoginResult.success(tokens);
    }

    /**
     * Called right before issuing a fresh login session for a device category. Deletes ALL auth_tokens
     * rows for user+deviceType (not just the Redis-tracked JTI) so orphaned refresh rows cannot survive
     * next to the new session, and revokes the currently active access JTI. The old JTI is not removed
     * from the session ZSET here: RedisTokenService.setActiveSession demotes it to a short grace window
     * so in-flight requests from the replaced session do not fail mid-call.
     * Scoped to the exact deviceType, so a Web login never wipes iOS/Android rows.
     */
    private void revokeDeviceSessions(Long userId, String deviceType) {
        if (deviceType == null || deviceType.isBlank()) {
            return;
        }
        String activeJti = redisTokenService.getActiveSession(userId, deviceType);
        if (activeJti != null) {
            redisTokenService.revokeAccessToken(activeJti);
        }
        authTokenRepository.deleteByUserIdAndDeviceType(userId, deviceType);
    }

    @Transactional
    public AuthenticationResult authenticate(String mobile, String password) {
        User user = userRepository.findFirstByMobile(mobile)
                .orElseThrow(() -> new InvalidCredentialsException("error.auth.invalid_credentials"));

        validateUserStatus(user);

        PasswordVerificationResultResponse verification = passwordService.verifyPassword(password, user.getPasswordHash());
        if (!verification.matches()) {
            handleFailedLogin(user);
            throw new InvalidCredentialsException("error.auth.invalid_credentials");
        }

        if (user.getStatus() == UserStatus.INACTIVE) {
            return new AuthenticationResult(user, AuthenticationStatus.REACTIVATION_REQUIRED);
        }

        checkPasswordAndUpgrade(user, password, verification);
        resetLockout(user);

        return new AuthenticationResult(user, AuthenticationStatus.SUCCESS);
    }

    private void validateUserStatus(User user) {
        if (testUserHelper.isTestUser(user)) {
            return;
        }
        Instant now = Instant.now();
        if (user.getStatus() == UserStatus.DELETED) {
            throw new ForbiddenException("error.auth.account_deleted", "error.auth.account_deleted");
        }

        if (user.getStatus() == UserStatus.BLOCKED) {
            throw new ForbiddenException("error.auth.account_blocked", "error.auth.account_blocked");
        }

        if (user.getStatus() == UserStatus.LOCKED && user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) {
            throw new ForbiddenException("error.auth.account_locked", "error.auth.account_locked");
        }

        if (user.getStatus() == UserStatus.INACTIVE && user.getInactiveAt() != null) {
            if (user.getInactiveAt().plus(java.time.Duration.ofDays(reactivationWindowDays)).isBefore(now)) {
                throw new ForbiddenException("error.auth.account_deleted", "error.auth.account_deleted");
            }
        }
    }

    private void handleFailedLogin(User user) {
        if (testUserHelper.isTestUser(user)) {
            return;
        }
        Integer attempts = userRepository.incrementFailedLoginAttemptsAndReturn(user.getId());
        if (attempts != null && attempts >= maxFailedLoginAttempts) {
            userRepository.updateLockStatus(
                    user.getId(),
                    attempts,
                    Instant.now().plus(java.time.Duration.ofMinutes(accountLockDurationMinutes)),
                    UserStatus.LOCKED
            );
        }
    }

    private void checkPasswordAndUpgrade(User user, String password, PasswordVerificationResultResponse verification) {
        boolean updated = false;
        if (verification.upgradeRecommended()) {
            user.setPasswordHash(passwordService.hashPassword(password));
            updated = true;
        }

        if (user.getSessionStatus() == SessionStatus.NO_SESSIONS) {
            user.setSessionStatus(SessionStatus.HAVE_SESSIONS);
            updated = true;
        }

        if (updated) {
            userRepository.save(user);
        }
    }

    private void resetLockout(User user) {
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setStatus(UserStatus.ACTIVE);
        userRepository.save(user);
    }

    @Override
    @Transactional
    public RefreshResponse refresh(String refreshToken) {
        return refresh(new az.fitnest.identity.dto.request.RefreshRequest(refreshToken, null), null, null, null);
    }

    @Override
    @Transactional
    public RefreshResponse refresh(az.fitnest.identity.dto.request.RefreshRequest request, String userAgent) {
        return refresh(request, userAgent, null, null);
    }

    @Override
    @Transactional
    public RefreshResponse refresh(az.fitnest.identity.dto.request.RefreshRequest request, String userAgent, String xDeviceType, String xPlatform) {
        String refreshToken = request != null ? request.refreshToken() : null;
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new UnauthorizedException("error.auth.invalid_credentials");
        }

        Long userId;
        Instant expiration;
        try {
            userId = jwtService.parseUserId(refreshToken, "refresh");
            expiration = jwtService.parseExpiration(refreshToken);
        } catch (JwtException | IllegalArgumentException e) {
            throw new UnauthorizedException("error.auth.invalid_credentials");
        }

        if (expiration.isBefore(Instant.now())) {
            throw new UnauthorizedException("error.auth.invalid_credentials");
        }

        String refreshTokenHash = tokenHasher.hash(refreshToken);
        AuthToken token = authTokenRepository.findByRefreshTokenHash(refreshTokenHash);

        String deviceType = resolveDeviceType(request, token, userAgent, xDeviceType, xPlatform, userId);

        User user = findRefreshableUser(userId);
        boolean consumed = authTokenRepository.consumeRefreshToken(userId, refreshTokenHash, Instant.now()) > 0;
        RedisTokenService.Rotation lost = null;
        if (!consumed) {
            lost = redisTokenService.claimRotation(refreshTokenHash);
            deviceType = lost == null ? null : endLostSession(userId, lost.jti());
            if (deviceType == null) {
                log.info("Refresh refused for userId={}: token already used, or its session has ended", userId);
                throw new UnauthorizedException("error.auth.invalid_credentials");
            }
        }

        LoginResponse tokens = tokenIssuanceService.issueTokens(user, deviceType);
        if (consumed && token != null) {
            redisTokenService.rememberRotation(refreshTokenHash, jwtService.parseJti(tokens.accessToken()), deviceType);
        } else if (lost != null && !WEB.equalsIgnoreCase(deviceType)) {
            // A phone may lose the retry's reply too; a web retry works once.
            redisTokenService.rememberRotation(refreshTokenHash,
                    new RedisTokenService.Rotation(jwtService.parseJti(tokens.accessToken()), lost.retryableFor()));
        }

        if (user.getSessionStatus() != SessionStatus.HAVE_SESSIONS) {
            user.setSessionStatus(SessionStatus.HAVE_SESSIONS);
            userRepository.save(user);
        }

        return new RefreshResponse(tokens.accessToken(), tokens.refreshToken());
    }

    private String resolveDeviceType(az.fitnest.identity.dto.request.RefreshRequest request, AuthToken token, String userAgent, String xDeviceType, String xPlatform, Long userId) {
        // The type recorded at login wins: a client cannot turn a mobile session into a web one, or back.
        if (token != null && token.getDeviceType() != null && !token.getDeviceType().isBlank()) {
            return token.getDeviceType();
        }
        if (request != null && request.deviceType() != null && !request.deviceType().isBlank()) {
            return request.deviceType();
        }
        if (xDeviceType != null && !xDeviceType.isBlank()) {
            return xDeviceType;
        }
        if (xPlatform != null && !xPlatform.isBlank()) {
            if ("IOS".equalsIgnoreCase(xPlatform)) return "iOS";
            if ("ANDROID".equalsIgnoreCase(xPlatform)) return "Android";
            return xPlatform;
        }
        if (userAgent != null && !userAgent.isBlank()) {
            String ua = userAgent.toLowerCase();
            if (ua.contains("android") || ua.contains("dalvik") || ua.contains("okhttp") || ua.contains("kotlin")) {
                return "Android";
            }
            if (ua.contains("iphone") || ua.contains("ipad") || ua.contains("ipod")
                    || ua.contains("ios") || ua.contains("cfnetwork") || ua.contains("darwin")
                    || ua.contains("swift") || ua.contains("alamofire")) {
                return "iOS";
            }
        }
        String mobileJti = redisTokenService.getActiveSession(userId, "iOS");
        if (mobileJti != null && !mobileJti.isBlank()) {
            return "iOS";
        }
        return "Web";
    }

    /**
     * The token was used before, but its reply may never have reached the client (weak signal, reload, app
     * closed). Ends the session the lost reply carried, so there is still one, and returns its device type.
     * Null (refused) if that session is gone: login on another device, logout, or already refreshed.
     */
    private String endLostSession(Long userId, String lostJti) {
        AuthToken lost = authTokenRepository.findByJti(lostJti);
        if (lost == null || authTokenRepository.deleteByJti(lostJti) == 0) {
            return null;
        }
        redisTokenService.revokeAccessToken(lostJti);
        redisTokenService.removeSessionMember(userId, lost.getDeviceType(), lostJti);
        return lost.getDeviceType();
    }

    private User findRefreshableUser(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new UnauthorizedException("error.auth.invalid_credentials"));

        Instant now = Instant.now();
        if (!testUserHelper.isTestUser(user) && (user.getStatus() == UserStatus.INACTIVE || user.getStatus() == UserStatus.BLOCKED || (user.getStatus() == UserStatus.LOCKED && user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)))) {
            String errorCode = user.getStatus() == UserStatus.BLOCKED ? "error.auth.account_blocked" : "error.auth.invalid_credentials";
            throw new UnauthorizedException(errorCode);
        }

        return user;
    }

    @Override
    @Transactional
    public void logout(String accessToken) {
        try {
            Long userId = jwtService.parseUserId(accessToken);
            String jti = jwtService.parseJti(accessToken);

            redisTokenService.revokeAccessToken(jti);

            AuthToken token = authTokenRepository.findByJti(jti);
            String deviceType = (token != null) ? token.getDeviceType() : "UNKNOWN";

            String activeJti = redisTokenService.getActiveSession(userId, deviceType);
            if (jti.equals(activeJti)) {
                // Logging out the newest session also drops any rotation-grace members.
                redisTokenService.removeActiveSession(userId, deviceType);
            } else {
                redisTokenService.removeSessionMember(userId, deviceType, jti);
            }

            // Revoke ONLY the current session/JTI instead of all user tokens
            authTokenRepository.deleteByJti(jti);
            userRepository.markNoSessionsIfNone(userId, SessionStatus.NO_SESSIONS);

            // Drop push eligibility of the device that logged out, so it is excluded from broadcasts
            publishUserEvent("USER_LOGGED_OUT", userId, deviceType);
        } catch (JwtException e) {
            // Only catch JWT related issues, let others bubble up or handle specifically
            throw new UnauthorizedException("error.auth.invalid_token");
        } catch (Exception e) {
            // Best effort, but never silent: the session may still be alive.
            log.error("Logout did not complete", e);
        }
    }

    private void publishUserEvent(String eventType, Long userId, String deviceType) {
        UserEvent event = new UserEvent(eventType, userId, deviceType, System.currentTimeMillis());
        kafkaTemplate.send("user-events", userId.toString(), event)
                .whenComplete((result, ex) -> {
                    if (ex != null) {
                        log.error("Failed to publish {} for userId={}", eventType, userId, ex);
                    }
                });
    }

    private record UserEvent(String eventType, Long userId, String deviceType, long timestamp) {
    }

    // Calls logout() on this object, which skips that method's own @Transactional: without this nothing is deleted.
    @Override
    @Transactional
    public void logoutFromHeader(String authHeader) {
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            throw new UnauthorizedException("error.auth.invalid_header");
        }
        String token = authHeader.substring(7);
        logout(token);
    }

    private String getMessage(String code) {
        return messageSource.getMessage(code, null, LocaleContextHolder.getLocale());
    }

    private enum AuthenticationStatus {SUCCESS, REACTIVATION_REQUIRED}

    private record AuthenticationResult(User user, AuthenticationStatus status) {
    }

    @Override
    @Transactional
    public OtpSendResponse startLoginV3(az.fitnest.identity.dto.request.LoginRequestV3 request) {
        String mobile = az.fitnest.identity.util.MobileNumberUtils.normalize(request.mobile());

        User user = userRepository.findFirstByMobile(mobile)
                .orElseThrow(() -> new InvalidCredentialsException("error.auth.invalid_credentials"));

        validateUserStatus(user);

        az.fitnest.identity.dto.request.OtpSendRequest otpRequest = new az.fitnest.identity.dto.request.OtpSendRequest(
                az.fitnest.identity.model.enums.OtpPurpose.LOGIN,
                mobile,
                null,
                null
        );

        return otpService.sendOtpByUserId(user.getId(), otpRequest);
    }

    @Override
    @Transactional
    public LoginResponse verifyLoginV3(az.fitnest.identity.dto.request.LoginVerifyRequestV3 request) {
        az.fitnest.identity.model.entity.OtpVerificationResult verificationResult =
                otpService.verifyOtp(request.otpSessionId(), request.otpCode());

        if (verificationResult.purpose() != az.fitnest.identity.model.enums.OtpPurpose.LOGIN) {
            throw new InvalidCredentialsException("error.service.invalid_operation_context");
        }

        String mobile = verificationResult.mobile();
        User user = userRepository.findFirstByMobile(mobile)
                .orElseThrow(() -> new InvalidCredentialsException("error.auth.invalid_credentials"));

        validateUserStatus(user);

        // Handle reactivation for INACTIVE users within window
        if (user.getStatus() == UserStatus.INACTIVE) {
            user.setStatus(UserStatus.ACTIVE);
            user.setInactiveAt(null);
        }

        String deviceType = request.deviceType();
        user = deviceService.validateAndBindDeviceForVerification(user, request.deviceId(), deviceType);

        // Clean previous session for this device type
        revokeDeviceSessions(user.getId(), deviceType);

        if (user.getSessionStatus() != SessionStatus.HAVE_SESSIONS) {
            user.setSessionStatus(SessionStatus.HAVE_SESSIONS);
        }

        // Reset lockout state & persist all changes in a single DB round-trip
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user = userRepository.save(user);

        return tokenIssuanceService.issueTokens(user, deviceType);
    }

    @Override
    @Transactional(readOnly = true)
    public LoginEligibilityResponse checkLoginEligibility(LoginCheckRequestV3 request) {
        String mobile = MobileNumberUtils.normalize(request.mobile());

        User user = userRepository.findFirstByMobile(mobile)
                .orElseThrow(() -> new InvalidCredentialsException("error.auth.invalid_credentials"));

        validateUserStatus(user);

        String deviceType = request.deviceType();
        String deviceId = request.deviceId();
        boolean isMobile = "iOS".equalsIgnoreCase(deviceType) || "Android".equalsIgnoreCase(deviceType);

        if (isMobile && (deviceId == null || deviceId.isBlank())) {
            throw new InvalidCredentialsException("error.auth.device_id_required", "error.auth.device_id_required");
        }

        if (isMobile && deviceId != null && !deviceId.isBlank()) {
            String reqDeviceId = deviceId.trim();
            boolean deviceKnown = deviceService.isDeviceKnown(user.getId(), reqDeviceId);

            if (!deviceKnown && user.getDeviceChangeCount() >= 1) {
                return new LoginEligibilityResponse(false, true);
            }

            boolean isNewDevice = deviceService.isNewDevice(user.getId(), reqDeviceId);
            return new LoginEligibilityResponse(true, isNewDevice);
        }

        return new LoginEligibilityResponse(true, false);
    }
}
