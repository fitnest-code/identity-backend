package az.fitnest.identity.service;

import az.fitnest.identity.exception.ConflictException;
import az.fitnest.identity.model.entity.SocialAuth;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.model.enums.SocialProvider;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.SocialAuthRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

/**
 * Rules for linking Apple/Google sign-in to an existing mobile-registered account.
 */
@Service
@RequiredArgsConstructor
public class SocialPhoneLinkService {

    private final SocialAuthRepository socialAuthRepository;

    /**
     * OTP on the mobile proves ownership. Merge is allowed when the existing account is active,
     * and does not have the same provider yet: one Google and one Apple login per account.
     */
    public boolean canMergeSocialIntoExistingPhoneUser(User existingUser, Long socialUserId) {
        if (existingUser == null) {
            return false;
        }
        UserStatus status = existingUser.getStatus();
        if (status == UserStatus.INACTIVE
                || status == UserStatus.DELETED
                || status == UserStatus.BLOCKED) {
            return false;
        }
        return Collections.disjoint(providersOf(existingUser.getId()), providersOf(socialUserId));
    }

    private List<SocialProvider> providersOf(Long userId) {
        return socialAuthRepository.findByUserId(userId).stream().map(SocialAuth::getProvider).toList();
    }

    public void assertCanMergeSocialIntoExistingPhoneUser(User existingUser, Long socialUserId) {
        if (!canMergeSocialIntoExistingPhoneUser(existingUser, socialUserId)) {
            throw new ConflictException("error.service.mobile_already_in_use");
        }
    }
}
