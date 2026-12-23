package az.fitnest.identity.service.impl;

import az.fitnest.identity.dto.request.AppleSocialRequest;
import az.fitnest.identity.dto.request.GoogleSocialRequest;
import az.fitnest.identity.dto.response.LoginResponse;
import az.fitnest.identity.exception.InvalidCredentialsException;
import az.fitnest.identity.exception.ForbiddenException;
import az.fitnest.identity.exception.UnauthorizedException;
import az.fitnest.identity.model.entity.SocialAuth;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.model.enums.SocialProvider;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.RoleRepository;
import az.fitnest.identity.repository.SocialAuthRepository;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.identity.repository.AuthTokenRepository;
import az.fitnest.identity.security.RedisTokenService;
import az.fitnest.identity.service.AppleTokenVerifier;
import az.fitnest.identity.service.GoogleTokenVerifier;
import az.fitnest.identity.service.LegalService;
import az.fitnest.identity.service.SocialAuthService;
import az.fitnest.identity.service.SocialPhoneLinkService;
import az.fitnest.identity.service.TokenIssuanceService;
import az.fitnest.identity.service.UserProfileGrpcClient;
import az.fitnest.identity.service.DeviceService;
import az.fitnest.identity.service.UserService;
import az.fitnest.identity.service.WelcomeBonusService;
import az.fitnest.identity.repository.UserConsentRepository;
import az.fitnest.identity.model.entity.UserConsent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class SocialAuthServiceImpl implements SocialAuthService {

    private final UserRepository userRepository;
    private final SocialAuthRepository socialAuthRepository;
    private final GoogleTokenVerifier googleTokenVerifier;
    private final AppleTokenVerifier appleTokenVerifier;
    private final TokenIssuanceService tokenIssuanceService;
    private final RoleRepository roleRepository;
    private final UserProfileGrpcClient userProfileGrpcClient;
    private final LegalService legalService;
    private final RedisTokenService redisTokenService;
    private final AuthTokenRepository authTokenRepository;
    private final DeviceService deviceService;
    private final az.fitnest.identity.service.OtpService otpService;
    private final UserService userService;
    private final UserConsentRepository userConsentRepository;
    private final WelcomeBonusService welcomeBonusService;
    private final SocialPhoneLinkService socialPhoneLinkService;
    private final az.fitnest.identity.service.PhoneVerifiedEventPublisher phoneVerifiedEventPublisher;

    @Autowired
    @Lazy
    private SocialAuthServiceImpl self;

    @Override
    @Transactional
    public LoginResponse socialLoginGoogle(GoogleSocialRequest request) {
        log.info("Starting Google social login process");
        GoogleTokenVerifier.GoogleTokenClaims claims = googleTokenVerifier.verify(request.idToken());
        log.info("Google token verified successfully for email: {}", claims.email());

        // Prefer JWT claims; fall back to client body (parity with Apple) when Google omits names.
        String firstName = firstNonBlank(claims.givenName(), request.firstName());
        String lastName = firstNonBlank(claims.familyName(), request.lastName());
        String fullName = firstNonBlank(claims.name(), request.fullName());
        if (firstName == null && lastName == null && fullName == null) {
            log.warn("Google social login with no name fields from token or client (email={})", claims.email());
        }

        return processSocialLogin(
                SocialProvider.GOOGLE,
                claims.userId(),
                claims.email(),
                firstName,
                lastName,
                fullName,
                claims.picture(),
                null,
                null
        );
    }

    @Override
    @Transactional
    public LoginResponse socialLoginGoogleV2(az.fitnest.identity.dto.request.GoogleSocialRequestV2 request) {
        log.info("Starting Google V2 social login process");
        GoogleTokenVerifier.GoogleTokenClaims claims = googleTokenVerifier.verify(request.idToken());
        log.info("Google token verified successfully for email: {}", claims.email());

        String firstName = firstNonBlank(claims.givenName(), request.firstName());
        String lastName = firstNonBlank(claims.familyName(), request.lastName());
        String fullName = firstNonBlank(claims.name(), request.fullName());
        if (firstName == null && lastName == null && fullName == null) {
            log.warn("Google V2 social login with no name fields from token or client (email={})", claims.email());
        }

        return processSocialLogin(
                SocialProvider.GOOGLE,
                claims.userId(),
                claims.email(),
                firstName,
                lastName,
                fullName,
                claims.picture(),
                request.deviceId(),
                request.deviceType()
        );
    }

    @Override
    @Transactional
    public LoginResponse socialLoginApple(AppleSocialRequest request) {
        AppleTokenVerifier.AppleTokenClaims claims = appleTokenVerifier.verify(request.identityToken());

        String firstName = firstNonBlank(claims.firstName(), request.firstName());
        String lastName = firstNonBlank(claims.lastName(), request.lastName());
        String fullName = firstNonBlank(request.fullName(), null);
        // Never request.email(): anyone can type it, and the e-mail decides which account is opened.
        String email = normalizeBlank(claims.email());

        return processSocialLogin(
                SocialProvider.APPLE,
                claims.userId(),
                email,
                firstName,
                lastName,
                fullName,
                null,
                null,
                null
        );
    }

    @Override
    @Transactional
    public LoginResponse socialLoginAppleV2(az.fitnest.identity.dto.request.AppleSocialRequestV2 request) {
        AppleTokenVerifier.AppleTokenClaims claims = appleTokenVerifier.verify(request.identityToken());

        String firstName = firstNonBlank(claims.firstName(), request.firstName());
        String lastName = firstNonBlank(claims.lastName(), request.lastName());
        String fullName = firstNonBlank(request.fullName(), null);
        // Never request.email(): anyone can type it, and the e-mail decides which account is opened.
        String email = normalizeBlank(claims.email());

        return processSocialLogin(
                SocialProvider.APPLE,
                claims.userId(),
                email,
                firstName,
                lastName,
                fullName,
                null,
                request.deviceId(),
                request.deviceType()
        );
    }

    private String cleanPreviousSessionAndGetDeviceType(Long userId, String deviceType) {
        String activeJti = redisTokenService.getActiveSession(userId, deviceType);
        if (activeJti != null) {
            redisTokenService.revokeAccessToken(activeJti);
        }
        // Delete all rows for the device category (not just the active JTI) so orphaned refresh rows
        // cannot outlive the new session; see AuthTokenRepository#deleteByUserIdAndDeviceType.
        if (deviceType != null && !deviceType.isBlank()) {
            authTokenRepository.deleteByUserIdAndDeviceType(userId, deviceType);
        }
        return deviceType;
    }

    private LoginResponse processSocialLogin(SocialProvider provider, String providerId, String email,
                                             String firstName, String lastName, String fullName, String pictureUrl,
                                             String deviceId, String deviceType) {
        log.info("Processing social login for provider: {}, providerId: {}, email: {}, hasFirst={}, hasLast={}, hasFull={}",
                provider, providerId, email,
                firstName != null, lastName != null, fullName != null);

        // Apple JWT never carries names — only the client body on first authorization (and iOS Keychain cache later).
        if (provider == SocialProvider.APPLE
                && firstName == null && lastName == null && fullName == null) {
            log.warn("Apple social login with no name fields from client (providerId={}). "
                    + "If this is first authorization, profile names will stay empty until backfill or manual edit.",
                    providerId);
        }

        Optional<SocialAuth> existingSocialAuth = socialAuthRepository.findByProviderAndProviderId(provider, providerId);

        if (existingSocialAuth.isPresent()) {
            SocialAuth socialAuth = existingSocialAuth.get();
            log.info("Found existing social auth record for user ID: {}", socialAuth.getUserId());
            Optional<User> userOpt = userRepository.findById(socialAuth.getUserId());
            if (userOpt.isPresent()) {
                User user = self.findAndReactivateUser(socialAuth.getUserId());

                // Same rule as the phone-number login: the Google/Apple account is proven, so one new phone is allowed.
                user = deviceId == null || deviceId.isBlank()
                        ? deviceService.validateAndBindDeviceForLogin(user, deviceId, deviceType, false)
                        : deviceService.validateAndBindDeviceForVerification(user, deviceId, deviceType);

                var profile = userProfileGrpcClient.getUserProfileDetails(user.getId());
                if (profile == null || profile.getProfileImageUrl() == null || profile.getProfileImageUrl().isBlank()) {
                    log.info("Updating profile image for existing user: {}", user.getId());
                    userProfileGrpcClient.updateProfileImage(user.getId(), pictureUrl);
                }
                tryBackfillProfile(user.getId(), profile, firstName, lastName, fullName, email);
                log.info("Issuing tokens for existing user: {}", user.getId());
                return tokenIssuanceService.issueTokens(user, cleanPreviousSessionAndGetDeviceType(user.getId(), deviceType));
            } else {
                log.warn("Orphaned SocialAuth record found for user ID: {}, deleting stale social auth", socialAuth.getUserId());
                socialAuthRepository.delete(socialAuth);
            }
        }

        if (email != null && !email.isEmpty()) {
            log.info("No social auth record found, checking if user exists by email in user-backend: {}", email);
            var userByEmail = userProfileGrpcClient.getUserByEmail(email);
            if (userByEmail != null) {
                Long userId = userByEmail.userId();
                Optional<User> userOpt = userRepository.findById(userId);
                if (userOpt.isPresent()) {
                    log.info("Found existing user by email in user-backend: {}. UserId: {}. Linking {} account.", email, userId, provider);
                    User user = self.findAndReactivateUser(userId);

                    user = deviceService.validateAndBindDeviceForLogin(user, deviceId, deviceType, false);

                    var profile = userProfileGrpcClient.getUserProfileDetails(user.getId());
                    if (profile == null || profile.getProfileImageUrl() == null || profile.getProfileImageUrl().isBlank()) {
                        log.info("Updating profile image for existing user (by email): {}", user.getId());
                        userProfileGrpcClient.updateProfileImage(user.getId(), pictureUrl);
                    }
                    tryBackfillProfile(user.getId(), profile, firstName, lastName, fullName, email);
                    self.linkSocialAccount(user.getId(), provider, providerId);
                    return tokenIssuanceService.issueTokens(user, cleanPreviousSessionAndGetDeviceType(user.getId(), deviceType));
                } else {
                    log.warn("User backend returned user by email {} with userId {}, but user does not exist in identity-backend.", email, userId);
                }
            }
        }

        log.info("No existing user found. Creating new user for social login.");
        User newUser = self.createIdentityUser(deviceId);
        // Before the profile: of two simultaneous first logins the second stops here, and a profile
        // written to user-backend would stay behind with the same e-mail.
        self.linkSocialAccount(newUser.getId(), provider, providerId);
        NameParts nameParts = resolveNameParts(firstName, lastName, fullName);
        log.info("Creating user profile in user-backend for user ID: {} firstNamePresent={} lastNamePresent={}",
                newUser.getId(), nameParts.firstName() != null, nameParts.lastName() != null);
        userProfileGrpcClient.createUserProfile(newUser.getId(), nameParts.firstName(), nameParts.lastName(), email);

        // Verify write landed; retry via backfill if client sent names but profile still empty (gRPC partial / race).
        var createdProfile = userProfileGrpcClient.getUserProfileDetails(newUser.getId());
        tryBackfillProfile(newUser.getId(), createdProfile, firstName, lastName, fullName, email);

        if (pictureUrl != null && !pictureUrl.isBlank()) {
            userProfileGrpcClient.updateProfileImage(newUser.getId(), pictureUrl);
        }

        log.info("Issuing tokens for new user: {}", newUser.getId());
        legalService.autoAcceptLatestConsents(newUser.getId());
        welcomeBonusService.tryPublishWelcomeBonusEligible(newUser, email);
        return tokenIssuanceService.issueTokens(newUser, cleanPreviousSessionAndGetDeviceType(newUser.getId(), deviceType));
    }

    /**
     * Persist missing name/email from the social request. When the client sent names and backfill
     * fails, rethrow so the login can retry (iOS still has AppleProfileCache values). Soft-fail
     * only when there was nothing useful to write.
     */
    private void tryBackfillProfile(Long userId,
                                    az.fitnest.user.grpc.UserProfileDetailsResponse profile,
                                    String firstName,
                                    String lastName,
                                    String fullName,
                                    String email) {
        NameParts incoming = resolveNameParts(firstName, lastName, fullName);
        boolean clientSentName = incoming.firstName() != null || incoming.lastName() != null;
        try {
            backfillProfileIfMissing(userId, profile, firstName, lastName, fullName, email);
        } catch (Exception e) {
            if (clientSentName) {
                log.error("Failed to backfill social profile names for user {} (client sent names): {}",
                        userId, e.getMessage(), e);
                throw e instanceof RuntimeException re ? re : new IllegalStateException(e);
            }
            log.warn("Failed to backfill profile for social user {} (no client names to write): {}",
                    userId, e.getMessage());
        }
    }

    @Transactional
    public User findAndReactivateUser(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> {
                    log.error("User ID {} not found in users table", userId);
                    return new InvalidCredentialsException("error.auth.invalid_credentials");
                });
        handleUserStatus(user);
        return user;
    }

    @Transactional
    public User createIdentityUser(String deviceId) {
        User user = User.builder()
                .mobile(null)
                .passwordHash(null)
                .hasAccount(true)
                .setupRequired(true)
                .failedLoginAttempts(0)
                .status(UserStatus.PENDING_REGISTRATION)
                .hasLocalPassword(false)
                .deviceId(deviceId != null ? deviceId.trim() : null)
                .role(roleRepository.findByName("ROLE_USER")
                        .orElseThrow(() -> new IllegalStateException("System error: Default role ROLE_USER not found")))
                .build();

        User savedUser = userRepository.save(user);
        if (deviceId != null && !deviceId.isBlank()) {
            deviceService.registerDevice(savedUser, deviceId);
        }
        return savedUser;
    }

    private void handleUserStatus(User user) {
        switch (user.getStatus()) {
            case ACTIVE, PENDING_REGISTRATION -> {
            }
            case INACTIVE -> {
                log.info("Reactivating INACTIVE user: {}", user.getId());
                user.setStatus(UserStatus.ACTIVE);
                user.setInactiveAt(null);
                userRepository.save(user);
            }
            case LOCKED -> throw new UnauthorizedException("error.auth.account_locked");
            case DELETED -> throw new UnauthorizedException("error.auth.account_deleted");
            default -> throw new UnauthorizedException("error.auth.invalid_status");
        }
    }

    @Transactional
    public void linkSocialAccount(Long userId, SocialProvider provider, String providerId) {
        try {
            SocialAuth socialAuth = SocialAuth.builder()
                    .userId(userId)
                    .provider(provider)
                    .providerId(providerId)
                    .build();
            socialAuthRepository.save(socialAuth);
            userService.notifyUserUpdated(userId);
        } catch (Exception e) {
            log.warn("Potential race condition during social account linking for user {}: {}", userId, e.getMessage());
            Optional<SocialAuth> existing = socialAuthRepository.findByProviderAndProviderId(provider, providerId);
            if (existing.isEmpty()) {
                throw new IllegalStateException("Failed to link social account and no existing link found", e);
            }
        }
    }

    private void backfillProfileIfMissing(Long userId,
                                          az.fitnest.user.grpc.UserProfileDetailsResponse profile,
                                          String firstName,
                                          String lastName,
                                          String fullName,
                                          String email) {
        NameParts incoming = resolveNameParts(firstName, lastName, fullName);
        boolean missingFirst = profile == null || isMissingName(profile.getFirstName());
        boolean missingLast = profile == null || isMissingName(profile.getLastName());
        boolean missingEmail = profile == null || profile.getEmail() == null || profile.getEmail().isBlank();

        String fillFirst = missingFirst ? incoming.firstName() : null;
        String fillLast = missingLast ? incoming.lastName() : null;
        String fillEmail = missingEmail ? firstNonBlank(email, null) : null;

        if (fillFirst == null && fillLast == null && fillEmail == null) {
            return;
        }

        log.info("Backfilling missing Apple/Google profile fields for user {}: firstName={}, lastName={}, email={}",
                userId, fillFirst != null, fillLast != null, fillEmail != null);
        userProfileGrpcClient.createUserProfile(userId, fillFirst, fillLast, fillEmail);
        userService.notifyUserUpdated(userId);
    }

    private static boolean isMissingName(String value) {
        if (value == null) {
            return true;
        }
        String v = value.trim();
        return v.isEmpty() || "User".equalsIgnoreCase(v);
    }

    private static String firstNonBlank(String primary, String fallback) {
        String a = normalizeBlank(primary);
        if (a != null) {
            return a;
        }
        return normalizeBlank(fallback);
    }

    private static String normalizeBlank(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return v.isEmpty() ? null : v;
    }

    private NameParts resolveNameParts(String firstName, String lastName, String fullName) {
        String fn = normalizeNamePart(firstName);
        String ln = normalizeNamePart(lastName);

        if (fn != null || ln != null) {
            return new NameParts(fn, ln);
        }

        return splitFullName(fullName);
    }

    private String normalizeNamePart(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return v.isEmpty() ? null : v;
    }

    private NameParts splitFullName(String fullName) {
        if (fullName == null) {
            return new NameParts(null, null);
        }
        String v = fullName.trim();
        if (v.isEmpty()) {
            return new NameParts(null, null);
        }
        String[] parts = v.split("\\s+");
        if (parts.length == 1) {
            return new NameParts(parts[0], null);
        }
        String first = parts[0];
        String last = String.join(" ", java.util.Arrays.asList(parts).subList(1, parts.length));
        return new NameParts(first, last);
    }

    @Override
    @Transactional
    public az.fitnest.identity.dto.response.OtpSendResponse requestAddNumberOtpGoogle(Long userId, az.fitnest.identity.dto.request.AddNumberOtpRequest request) {
        return requestAddNumberOtp(userId, request, SocialProvider.GOOGLE);
    }

    @Override
    @Transactional
    public az.fitnest.identity.dto.response.OtpSendResponse requestAddNumberOtpApple(Long userId, az.fitnest.identity.dto.request.AddNumberOtpRequest request) {
        return requestAddNumberOtp(userId, request, SocialProvider.APPLE);
    }

    private az.fitnest.identity.dto.response.OtpSendResponse requestAddNumberOtp(Long userId, az.fitnest.identity.dto.request.AddNumberOtpRequest request, SocialProvider provider) {
        if (userId == null) {
            throw new az.fitnest.identity.exception.UnauthorizedException("error.auth.unauthorized");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new az.fitnest.identity.exception.ResourceNotFoundException("error.auth.user_not_found"));
        
        if (user.getMobile() != null && !user.getMobile().trim().isEmpty()) {
            throw new az.fitnest.identity.exception.BadRequestException("error.service.invalid_operation_context");
        }

        String normalizedMobile = az.fitnest.identity.util.MobileNumberUtils.normalize(request.mobile());
        if (normalizedMobile == null || normalizedMobile.isBlank()) {
            throw new az.fitnest.identity.exception.ValidationException("error.validation", "INVALID_MOBILE");
        }

        Optional<User> existingUserOpt = userRepository.findFirstByMobile(normalizedMobile);
        if (existingUserOpt.isPresent()) {
            socialPhoneLinkService.assertCanMergeSocialIntoExistingPhoneUser(existingUserOpt.get(), userId);
        }

        // We fetch profile image or email if needed by flow
        String email = null;
        try {
            var profile = userProfileGrpcClient.getUserProfileDetails(userId);
            if (profile != null) {
                email = profile.getEmail();
            }
        } catch (Exception ignored) {}

        az.fitnest.identity.dto.request.OtpSendRequest otpSendRequest = az.fitnest.identity.dto.request.OtpSendRequest.builder()
                .purpose(provider == SocialProvider.GOOGLE ? az.fitnest.identity.model.enums.OtpPurpose.ADD_NUMBER_GOOGLE : az.fitnest.identity.model.enums.OtpPurpose.ADD_NUMBER_APPLE)
                .mobile(normalizedMobile)
                .email(email)
                .build();
        return otpService.sendOtpByUserId(user.getId(), otpSendRequest);
    }

    @Override
    @Transactional
    public LoginResponse verifyAddNumberOtpGoogle(Long userId, az.fitnest.identity.dto.request.AddNumberOtpVerifyRequest request) {
        return verifyAddNumberOtp(userId, request, az.fitnest.identity.model.enums.OtpPurpose.ADD_NUMBER_GOOGLE);
    }

    @Override
    @Transactional
    public LoginResponse verifyAddNumberOtpApple(Long userId, az.fitnest.identity.dto.request.AddNumberOtpVerifyRequest request) {
        return verifyAddNumberOtp(userId, request, az.fitnest.identity.model.enums.OtpPurpose.ADD_NUMBER_APPLE);
    }

    private LoginResponse verifyAddNumberOtp(Long userId, az.fitnest.identity.dto.request.AddNumberOtpVerifyRequest request, az.fitnest.identity.model.enums.OtpPurpose purpose) {
        if (userId == null) {
            throw new az.fitnest.identity.exception.UnauthorizedException("error.auth.unauthorized");
        }
        var verificationResult = otpService.verifyOtp(request.otpSessionId(), request.otpCode());
        if (verificationResult.purpose() != purpose) {
            throw new az.fitnest.identity.exception.InvalidCredentialsException("error.service.invalid_operation_context");
        }

        if (!userId.equals(verificationResult.userId())) {
            throw new az.fitnest.identity.exception.InvalidCredentialsException("error.service.invalid_operation_context");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new az.fitnest.identity.exception.ResourceNotFoundException("error.auth.user_not_found"));

        if (user.getMobile() != null && !user.getMobile().trim().isEmpty()) {
            throw new az.fitnest.identity.exception.BadRequestException("error.service.invalid_operation_context");
        }

        String normalizedMobile = verificationResult.mobile();
        Optional<User> existingUserOpt = userRepository.findFirstByMobile(normalizedMobile);
        User finalUser;
        if (existingUserOpt.isPresent()) {
            User existingUser = self.findAndReactivateUser(existingUserOpt.get().getId());
            socialPhoneLinkService.assertCanMergeSocialIntoExistingPhoneUser(existingUser, userId);
            // Before the merge: it writes to user-backend, which a refusal cannot undo. Same rule as the
            // phone-number login, because the same SMS code was just checked.
            existingUser = deviceService.validateAndBindDeviceForVerification(existingUser, request.deviceId(), request.deviceType());

            // Merge details
            String socialEmail = null;
            String socialFirstName = null;
            String socialLastName = null;
            String socialProfileImageUrl = null;
            try {
                var profile = userProfileGrpcClient.getUserProfileDetails(userId);
                if (profile != null) {
                    socialEmail = profile.getEmail();
                    socialFirstName = profile.getFirstName();
                    socialLastName = profile.getLastName();
                    socialProfileImageUrl = profile.getProfileImageUrl();
                }
            } catch (Exception ignored) {}

            // Update SocialAuth records
            List<SocialAuth> socialAuths = socialAuthRepository.findByUserId(userId);
            for (SocialAuth sa : socialAuths) {
                sa.setUserId(existingUser.getId());
                socialAuthRepository.save(sa);
            }

            // Only the e-mail is replaced; the customer's own name and photo stay, and gaps are filled.
            var ownProfile = userProfileGrpcClient.getUserProfileDetails(existingUser.getId());
            userProfileGrpcClient.createUserProfile(existingUser.getId(),
                    ownProfile == null || isMissingName(ownProfile.getFirstName()) ? socialFirstName : null,
                    ownProfile == null || isMissingName(ownProfile.getLastName()) ? socialLastName : null,
                    socialEmail);
            if (socialProfileImageUrl != null && !socialProfileImageUrl.isBlank()
                    && (ownProfile == null || ownProfile.getProfileImageUrl().isBlank())) {
                userProfileGrpcClient.updateProfileImage(existingUser.getId(), socialProfileImageUrl);
            }

            // Auto accept latest consents for existingUser
            legalService.autoAcceptLatestConsents(existingUser.getId());

            // Delete consents of socialUser
            List<UserConsent> consents = userConsentRepository.findAllByUserId(userId);
            if (!consents.isEmpty()) {
                userConsentRepository.deleteAll(consents);
            }

            // Hard delete the temporary social user
            userService.hardDeleteUser(userId);

            finalUser = existingUser;
        } else {
            user.setMobile(normalizedMobile);
            if (user.getStatus() == UserStatus.PENDING_REGISTRATION) {
                user.setStatus(UserStatus.ACTIVE);
            }
            user = userRepository.save(user);
            finalUser = deviceService.validateAndBindDeviceForLogin(user, request.deviceId(), request.deviceType(), false);
        }

        welcomeBonusService.tryPublishWelcomeBonusEligible(finalUser);

        phoneVerifiedEventPublisher.publishPhoneVerified(finalUser.getId(), normalizedMobile);
        userService.notifyUserUpdated(finalUser.getId());

        return tokenIssuanceService.issueTokens(finalUser, cleanPreviousSessionAndGetDeviceType(finalUser.getId(), request.deviceType()));
    }

    private record NameParts(String firstName, String lastName) {
    }
}
