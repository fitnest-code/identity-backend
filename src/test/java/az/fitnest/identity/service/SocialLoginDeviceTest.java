package az.fitnest.identity.service;

import az.fitnest.identity.dto.request.AppleSocialRequestV2;
import az.fitnest.identity.dto.request.GoogleSocialRequestV2;
import az.fitnest.identity.model.entity.Role;
import az.fitnest.identity.model.entity.SocialAuth;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.model.enums.SocialProvider;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.RoleRepository;
import az.fitnest.identity.repository.SocialAuthRepository;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.identity.service.impl.SocialAuthServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A linked Google account may move to a second phone; an account only matched by e-mail may not. */
class SocialLoginDeviceTest {

    private final Object[] deps = Arrays.stream(SocialAuthServiceImpl.class.getDeclaredConstructors()[0].getParameterTypes())
            .map(org.mockito.Mockito::mock).toArray();
    private final SocialAuthServiceImpl service = (SocialAuthServiceImpl) BeanUtils
            .instantiateClass(SocialAuthServiceImpl.class.getDeclaredConstructors()[0], deps);
    private final DeviceService devices = dep(DeviceService.class);
    private final User user = new User();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "self", service);
        user.setId(5L);
        user.setStatus(UserStatus.ACTIVE);
        when(dep(UserRepository.class).findById(5L)).thenReturn(Optional.of(user));
        when(dep(GoogleTokenVerifier.class).verify("token")).thenReturn(
                new GoogleTokenVerifier.GoogleTokenClaims("g-1", "a@example.com", true, null, null, null, null));
        when(devices.validateAndBindDeviceForVerification(any(), any(), any())).thenReturn(user);
        when(devices.validateAndBindDeviceForLogin(any(), any(), any(), anyBoolean())).thenReturn(user);
    }

    @Test
    void linkedAccountUsesTheDeviceChangeRule() {
        SocialAuth link = mock(SocialAuth.class);
        when(link.getUserId()).thenReturn(5L);
        when(dep(SocialAuthRepository.class).findByProviderAndProviderId(SocialProvider.GOOGLE, "g-1"))
                .thenReturn(Optional.of(link));

        service.socialLoginGoogleV2(new GoogleSocialRequestV2("token", null, null, null, "new-phone", "Android"));

        verify(devices).validateAndBindDeviceForVerification(user, "new-phone", "Android");
    }

    @Test
    void accountMatchedOnlyByEmailStaysStrict() {
        when(dep(SocialAuthRepository.class).findByProviderAndProviderId(any(), any())).thenReturn(Optional.empty());
        when(dep(UserProfileGrpcClient.class).getUserByEmail("a@example.com"))
                .thenReturn(new UserProfileGrpcClient.UserByEmailResponse(5L, null, null, "a@example.com"));

        service.socialLoginGoogleV2(new GoogleSocialRequestV2("token", null, null, null, "new-phone", "Android"));

        verify(devices).validateAndBindDeviceForLogin(user, "new-phone", "Android", false);
        verify(devices, never()).validateAndBindDeviceForVerification(any(), any(), any());
    }

    /** The e-mail in the request body is not proven, so it must neither find an account nor be saved. */
    @Test
    void appleEmailFromTheRequestIsIgnored() {
        when(dep(AppleTokenVerifier.class).verify("apple")).thenReturn(
                new AppleTokenVerifier.AppleTokenClaims("a-1", null, true, null, null));
        when(dep(SocialAuthRepository.class).findByProviderAndProviderId(any(), any())).thenReturn(Optional.empty());
        when(dep(RoleRepository.class).findByName("ROLE_USER")).thenReturn(Optional.of(new Role()));
        User created = new User();
        created.setId(9L);
        when(dep(UserRepository.class).save(any())).thenReturn(created);

        service.socialLoginAppleV2(new AppleSocialRequestV2(
                "apple", null, "Eve", "Smith", "admin@example.com", "phone", "iOS"));

        verify(dep(UserProfileGrpcClient.class), never()).getUserByEmail(any());
        verify(dep(UserProfileGrpcClient.class), atLeastOnce()).createUserProfile(9L, "Eve", "Smith", null);
    }

    /** Two simultaneous first logins: the one that cannot link must not leave a profile behind. */
    @Test
    void noProfileIsWrittenWhenTheLoginCannotBeLinked() {
        when(dep(SocialAuthRepository.class).findByProviderAndProviderId(any(), any())).thenReturn(Optional.empty());
        when(dep(SocialAuthRepository.class).save(any())).thenThrow(new IllegalStateException("duplicate"));
        when(dep(RoleRepository.class).findByName("ROLE_USER")).thenReturn(Optional.of(new Role()));
        when(dep(UserRepository.class).save(any())).thenReturn(user);

        assertThrows(IllegalStateException.class, () -> service.socialLoginGoogleV2(
                new GoogleSocialRequestV2("token", null, null, null, "phone", "Android")));

        verify(dep(UserProfileGrpcClient.class), never()).createUserProfile(any(), any(), any(), any());
    }

    private <T> T dep(Class<T> type) {
        return Arrays.stream(deps).filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }
}
