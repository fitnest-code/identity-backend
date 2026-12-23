package az.fitnest.identity.service;

import az.fitnest.identity.model.entity.SocialAuth;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.model.enums.SocialProvider;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.SocialAuthRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** An account may hold one Google and one Apple login, never two of the same. */
class SocialPhoneLinkServiceTest {

    @Test
    void otherProviderJoinsSameProviderDoesNot() {
        SocialAuthRepository links = mock(SocialAuthRepository.class);
        when(links.findByUserId(1L)).thenReturn(List.of(link(SocialProvider.APPLE)));
        when(links.findByUserId(2L)).thenReturn(List.of(link(SocialProvider.GOOGLE)));
        when(links.findByUserId(3L)).thenReturn(List.of(link(SocialProvider.APPLE)));
        SocialPhoneLinkService service = new SocialPhoneLinkService(links);

        assertTrue(service.canMergeSocialIntoExistingPhoneUser(active(2L), 1L));
        assertFalse(service.canMergeSocialIntoExistingPhoneUser(active(3L), 1L));
        assertTrue(service.canMergeSocialIntoExistingPhoneUser(active(4L), 1L));
    }

    private static SocialAuth link(SocialProvider provider) {
        return SocialAuth.builder().provider(provider).build();
    }

    private static User active(Long id) {
        User user = new User();
        user.setId(id);
        user.setStatus(UserStatus.ACTIVE);
        return user;
    }
}
