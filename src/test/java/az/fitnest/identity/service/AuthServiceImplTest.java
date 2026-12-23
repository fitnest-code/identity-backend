package az.fitnest.identity.service;

import az.fitnest.identity.dto.request.RefreshRequest;
import az.fitnest.identity.dto.response.LoginResponse;
import az.fitnest.identity.dto.response.RefreshResponse;
import az.fitnest.identity.dto.response.UserResponse;
import az.fitnest.identity.exception.UnauthorizedException;
import az.fitnest.identity.model.entity.AuthToken;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.model.enums.SessionStatus;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.AuthTokenRepository;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.identity.security.JwtService;
import az.fitnest.identity.security.RedisTokenService;
import az.fitnest.identity.service.impl.AuthServiceImpl;
import az.fitnest.identity.service.impl.TestUserHelper;
import az.fitnest.identity.util.TokenHasher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class AuthServiceImplTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordService passwordService;
    @Mock
    private JwtService jwtService;
    @Mock
    private AuthTokenRepository authTokenRepository;
    @Mock
    private RedisTokenService redisTokenService;
    @Mock
    private TokenIssuanceService tokenIssuanceService;
    @Mock
    private OtpService otpService;
    @Mock
    private TokenHasher tokenHasher;
    @Mock
    private MessageSource messageSource;
    @Mock
    private DeviceService deviceService;
    @Mock
    private TestUserHelper testUserHelper;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;

    private AuthServiceImpl authService;

    @BeforeEach
    void setUp() {
        authService = new AuthServiceImpl(
                userRepository,
                passwordService,
                jwtService,
                authTokenRepository,
                redisTokenService,
                tokenIssuanceService,
                otpService,
                tokenHasher,
                messageSource,
                deviceService,
                testUserHelper,
                kafkaTemplate
        );
    }

    @Test
    void refresh_shouldUseDeviceTypeFromRequest_whenProvided() {
        String refreshToken = "valid-refresh-token";
        String hashedToken = "hashed-refresh-token";
        Long userId = 100L;
        Instant futureExpiry = Instant.now().plusSeconds(3600);

        RefreshRequest request = new RefreshRequest(refreshToken, "iOS");

        User user = User.builder()
                .status(UserStatus.ACTIVE)
                .sessionStatus(SessionStatus.HAVE_SESSIONS)
                .build();
        user.setId(userId);

        UserResponse userResp = mock(UserResponse.class);
        LoginResponse issuedTokens = new LoginResponse("new-access-token", "new-refresh-token", userResp);

        when(jwtService.parseUserId(refreshToken, "refresh")).thenReturn(userId);
        when(jwtService.parseExpiration(refreshToken)).thenReturn(futureExpiry);
        when(tokenHasher.hash(refreshToken)).thenReturn(hashedToken);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(authTokenRepository.consumeRefreshToken(eq(userId), eq(hashedToken), any(Instant.class))).thenReturn(1);
        when(tokenIssuanceService.issueTokens(user, "iOS")).thenReturn(issuedTokens);

        RefreshResponse response = authService.refresh(request, null);

        assertNotNull(response);
        assertEquals("new-access-token", response.accessToken());
        assertEquals("new-refresh-token", response.refreshToken());
        verify(tokenIssuanceService).issueTokens(user, "iOS");
    }

    @Test
    void refresh_shouldFallbackToUserAgent_whenDeviceTypeNotInRequestOrDb() {
        String refreshToken = "valid-refresh-token";
        String hashedToken = "hashed-refresh-token";
        Long userId = 101L;
        Instant futureExpiry = Instant.now().plusSeconds(3600);

        RefreshRequest request = new RefreshRequest(refreshToken, null);
        String userAgent = "Fitnest/1.0 (iPhone; iOS 16.5)";

        User user = User.builder()
                .status(UserStatus.ACTIVE)
                .sessionStatus(SessionStatus.HAVE_SESSIONS)
                .build();
        user.setId(userId);

        UserResponse userResp = mock(UserResponse.class);
        LoginResponse issuedTokens = new LoginResponse("new-access-token-2", "new-refresh-token-2", userResp);

        when(jwtService.parseUserId(refreshToken, "refresh")).thenReturn(userId);
        when(jwtService.parseExpiration(refreshToken)).thenReturn(futureExpiry);
        when(tokenHasher.hash(refreshToken)).thenReturn(hashedToken);
        when(authTokenRepository.findByRefreshTokenHash(hashedToken)).thenReturn(null);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(authTokenRepository.consumeRefreshToken(eq(userId), eq(hashedToken), any(Instant.class))).thenReturn(1);
        when(tokenIssuanceService.issueTokens(user, "iOS")).thenReturn(issuedTokens);

        RefreshResponse response = authService.refresh(request, userAgent);

        assertNotNull(response);
        assertEquals("new-access-token-2", response.accessToken());
        verify(tokenIssuanceService).issueTokens(user, "iOS");
    }

    @Test
    void refresh_shouldDetectAndroidFromUserAgent() {
        String refreshToken = "valid-android-refresh-token";
        String hashedToken = "hashed-android-refresh-token";
        Long userId = 103L;
        Instant futureExpiry = Instant.now().plusSeconds(3600);

        RefreshRequest request = new RefreshRequest(refreshToken, null);
        String userAgent = "okhttp/4.9.0 (Android 12; Pixel 6)";

        User user = User.builder()
                .status(UserStatus.ACTIVE)
                .sessionStatus(SessionStatus.HAVE_SESSIONS)
                .build();
        user.setId(userId);

        UserResponse userResp = mock(UserResponse.class);
        LoginResponse issuedTokens = new LoginResponse("new-access-token-3", "new-refresh-token-3", userResp);

        when(jwtService.parseUserId(refreshToken, "refresh")).thenReturn(userId);
        when(jwtService.parseExpiration(refreshToken)).thenReturn(futureExpiry);
        when(tokenHasher.hash(refreshToken)).thenReturn(hashedToken);
        when(authTokenRepository.findByRefreshTokenHash(hashedToken)).thenReturn(null);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(authTokenRepository.consumeRefreshToken(eq(userId), eq(hashedToken), any(Instant.class))).thenReturn(1);
        when(tokenIssuanceService.issueTokens(user, "Android")).thenReturn(issuedTokens);

        RefreshResponse response = authService.refresh(request, userAgent, null, null);

        assertNotNull(response);
        assertEquals("new-access-token-3", response.accessToken());
        verify(tokenIssuanceService).issueTokens(user, "Android");
    }

    @Test
    void refresh_shouldUseXPlatformHeader_whenProvided() {
        String refreshToken = "valid-platform-refresh-token";
        String hashedToken = "hashed-platform-refresh-token";
        Long userId = 104L;
        Instant futureExpiry = Instant.now().plusSeconds(3600);

        RefreshRequest request = new RefreshRequest(refreshToken, null);

        User user = User.builder()
                .status(UserStatus.ACTIVE)
                .sessionStatus(SessionStatus.HAVE_SESSIONS)
                .build();
        user.setId(userId);

        UserResponse userResp = mock(UserResponse.class);
        LoginResponse issuedTokens = new LoginResponse("new-access-token-4", "new-refresh-token-4", userResp);

        when(jwtService.parseUserId(refreshToken, "refresh")).thenReturn(userId);
        when(jwtService.parseExpiration(refreshToken)).thenReturn(futureExpiry);
        when(tokenHasher.hash(refreshToken)).thenReturn(hashedToken);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(authTokenRepository.consumeRefreshToken(eq(userId), eq(hashedToken), any(Instant.class))).thenReturn(1);
        when(tokenIssuanceService.issueTokens(user, "Android")).thenReturn(issuedTokens);

        RefreshResponse response = authService.refresh(request, null, null, "ANDROID");

        assertNotNull(response);
        assertEquals("new-access-token-4", response.accessToken());
        verify(tokenIssuanceService).issueTokens(user, "Android");
    }

    @Test
    void login_web_shouldDeleteAllWebRowsAndRevokeActiveJtiBeforeIssuing_onEveryLogin() {
        Long userId = 200L;
        User user = User.builder()
                .status(UserStatus.ACTIVE)
                .sessionStatus(SessionStatus.HAVE_SESSIONS)
                .passwordHash("hash")
                .build();
        user.setId(userId);

        LoginResponse issued = new LoginResponse("a", "r", mock(UserResponse.class));
        when(userRepository.findFirstByMobile(anyString())).thenReturn(Optional.of(user));
        when(passwordService.verifyPassword(any(), any()))
                .thenReturn(new az.fitnest.identity.dto.response.PasswordVerificationResultResponse(true, false));
        when(redisTokenService.getActiveSession(userId, "Web")).thenReturn("old-jti");
        when(tokenIssuanceService.issueTokens(user, "Web")).thenReturn(issued);

        var request = new az.fitnest.identity.dto.request.LoginRequest("0501234567", "SecurePass123!");
        authService.login(request);
        authService.login(request);

        // Each Web login wipes the whole Web device category, so only the freshly issued row survives.
        var order = inOrder(authTokenRepository, tokenIssuanceService);
        order.verify(authTokenRepository).deleteByUserIdAndDeviceType(userId, "Web");
        order.verify(tokenIssuanceService).issueTokens(user, "Web");
        order.verify(authTokenRepository).deleteByUserIdAndDeviceType(userId, "Web");
        order.verify(tokenIssuanceService).issueTokens(user, "Web");
        verify(redisTokenService, times(2)).revokeAccessToken("old-jti");
        // Mobile rows must never be touched by a Web login.
        verify(authTokenRepository, never()).deleteByUserIdAndDeviceType(anyLong(), eq("iOS"));
        verify(authTokenRepository, never()).deleteByUserIdAndDeviceType(anyLong(), eq("Android"));
    }

    @Test
    void refresh_shouldThrowUnauthorizedException_whenTokenIsExpired() {
        String refreshToken = "expired-refresh-token";
        Long userId = 102L;
        Instant pastExpiry = Instant.now().minusSeconds(3600);

        RefreshRequest request = new RefreshRequest(refreshToken, "Android");

        when(jwtService.parseUserId(refreshToken, "refresh")).thenReturn(userId);
        when(jwtService.parseExpiration(refreshToken)).thenReturn(pastExpiry);

        assertThrows(UnauthorizedException.class, () -> authService.refresh(request, null));
    }

    private void usedRefreshToken(Long userId) {
        when(jwtService.parseUserId("used", "refresh")).thenReturn(userId);
        when(jwtService.parseExpiration("used")).thenReturn(Instant.now().plusSeconds(3600));
        when(tokenHasher.hash("used")).thenReturn("used-hash");
        User user = new User();
        user.setId(userId);
        user.setStatus(UserStatus.ACTIVE);
        user.setSessionStatus(SessionStatus.HAVE_SESSIONS);
        when(userRepository.findById(userId)).thenReturn(java.util.Optional.of(user));
    }

    @Test
    void refresh_web_retryAfterLostReply_replacesTheLostSession() {
        usedRefreshToken(103L);
        when(redisTokenService.claimRotation("used-hash")).thenReturn(new RedisTokenService.Rotation("lost-jti", java.time.Duration.ofMinutes(5)));
        when(authTokenRepository.findByJti("lost-jti")).thenReturn(AuthToken.builder().deviceType("Web").build());
        when(authTokenRepository.deleteByJti("lost-jti")).thenReturn(1L);
        when(tokenIssuanceService.issueTokens(any(), eq("Web"))).thenReturn(new LoginResponse("a", "r", null));

        assertEquals("r", authService.refresh(new RefreshRequest("used", null), "node").refreshToken());
        verify(redisTokenService).revokeAccessToken("lost-jti");
        verify(redisTokenService).removeSessionMember(103L, "Web", "lost-jti");
        verify(redisTokenService, never()).rememberRotation(any(), any());
    }

    @Test
    void refresh_web_retryIsRefused_afterLoginOnAnotherComputer() {
        usedRefreshToken(104L);
        when(redisTokenService.claimRotation("used-hash")).thenReturn(new RedisTokenService.Rotation("lost-jti", java.time.Duration.ofMinutes(5)));
        when(authTokenRepository.findByJti("lost-jti")).thenReturn(AuthToken.builder().deviceType("Web").build());
        when(authTokenRepository.deleteByJti("lost-jti")).thenReturn(0L);

        assertThrows(UnauthorizedException.class, () -> authService.refresh(new RefreshRequest("used", null), "node"));
        verifyNoInteractions(tokenIssuanceService);
    }

    @Test
    void refresh_mobile_staysMobile_evenWhenClientClaimsWeb() {
        usedRefreshToken(105L);
        AuthToken stored = AuthToken.builder().deviceType("iOS").build();
        when(authTokenRepository.findByRefreshTokenHash("used-hash")).thenReturn(stored);
        when(authTokenRepository.consumeRefreshToken(eq(105L), eq("used-hash"), any())).thenReturn(1);
        when(tokenIssuanceService.issueTokens(any(), eq("iOS"))).thenReturn(new LoginResponse("a", "r", null));
        when(jwtService.parseJti("a")).thenReturn("next-jti");

        authService.refresh(new RefreshRequest("used", "Web"), "Mozilla/5.0", "Web", "Web");
        verify(tokenIssuanceService).issueTokens(any(), eq("iOS"));
        verify(redisTokenService).rememberRotation("used-hash", "next-jti", "iOS");
    }

    @Test
    void refresh_mobile_retryAfterLostReply_works_andMayBeLostAgain() {
        usedRefreshToken(107L);
        when(redisTokenService.claimRotation("used-hash")).thenReturn(new RedisTokenService.Rotation("lost-jti", java.time.Duration.ofMinutes(5)));
        when(authTokenRepository.findByJti("lost-jti")).thenReturn(AuthToken.builder().deviceType("Android").build());
        when(authTokenRepository.deleteByJti("lost-jti")).thenReturn(1L);
        when(tokenIssuanceService.issueTokens(any(), eq("Android"))).thenReturn(new LoginResponse("a", "r", null));
        when(jwtService.parseJti("a")).thenReturn("next-jti");

        assertEquals("r", authService.refresh(new RefreshRequest("used", null), "okhttp").refreshToken());
        verify(redisTokenService).revokeAccessToken("lost-jti");
        verify(redisTokenService).removeSessionMember(107L, "Android", "lost-jti");
        // The deadline is the one set at first use, not a new day.
        verify(redisTokenService).rememberRotation("used-hash", new RedisTokenService.Rotation("next-jti", java.time.Duration.ofMinutes(5)));
    }

    @Test
    void refresh_mobile_retryIsRefused_onceTheNewSessionWasUsedOrEnded() {
        usedRefreshToken(108L);
        when(redisTokenService.claimRotation("used-hash")).thenReturn(new RedisTokenService.Rotation("lost-jti", java.time.Duration.ofMinutes(5)));

        assertThrows(UnauthorizedException.class, () -> authService.refresh(new RefreshRequest("used", null), "okhttp"));
        verifyNoInteractions(tokenIssuanceService);
    }

    @Test
    void refresh_web_remembersTheRotation() {
        usedRefreshToken(106L);
        AuthToken stored = AuthToken.builder().deviceType("Web").build();
        when(authTokenRepository.findByRefreshTokenHash("used-hash")).thenReturn(stored);
        when(authTokenRepository.consumeRefreshToken(eq(106L), eq("used-hash"), any())).thenReturn(1);
        when(tokenIssuanceService.issueTokens(any(), eq("Web"))).thenReturn(new LoginResponse("a", "r", null));
        when(jwtService.parseJti("a")).thenReturn("next-jti");

        authService.refresh(new RefreshRequest("used", null), "node");
        verify(redisTokenService).rememberRotation("used-hash", "next-jti", "Web");
    }

    @Test
    void logoutFromHeader_runsInATransaction_soTheSessionRowIsReallyDeleted() throws Exception {
        assertTrue(AuthServiceImpl.class.getMethod("logoutFromHeader", String.class)
                .isAnnotationPresent(org.springframework.transaction.annotation.Transactional.class));
    }
}
