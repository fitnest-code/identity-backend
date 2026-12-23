package az.fitnest.identity.service;

import az.fitnest.identity.exception.ConflictException;
import az.fitnest.identity.exception.ValidationException;
import az.fitnest.identity.model.entity.SocialAuth;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.repository.SocialAuthRepository;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.identity.service.impl.UserServiceImpl;
import az.fitnest.user.grpc.UserProfileDetailsResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The e-mail of an account linked to Google/Apple is fixed; without a link it can be changed. */
class EmailChangeTest {

    private final Object[] deps = Arrays.stream(UserServiceImpl.class.getDeclaredConstructors()[0].getParameterTypes())
            .map(org.mockito.Mockito::mock).toArray();
    private final UserServiceImpl service = (UserServiceImpl) BeanUtils
            .instantiateClass(UserServiceImpl.class.getDeclaredConstructors()[0], deps);

    @BeforeEach
    void setUp() {
        User user = new User();
        user.setId(5L);
        when(dep(UserRepository.class).findById(5L)).thenReturn(Optional.of(user));
        currentEmail("old@example.com");
    }

    @Test
    void linkedAccountIsRefusedAtBothSteps() {
        link();

        assertThrows(ConflictException.class, () -> service.requestEmailChange(5L, "new@example.com"));
        assertThrows(ConflictException.class, () -> service.confirmEmailChange(5L, "s", "1234"));

        verify(dep(OtpService.class), never()).sendOtpByUserId(any(), any());
        verify(dep(OtpService.class), never()).verifyOtp(any(), any());
    }

    @Test
    void linkedAccountWithoutAnEmailMayAddOne() {
        link();
        currentEmail("");

        service.requestEmailChange(5L, "new@example.com");

        verify(dep(OtpService.class)).sendOtpByUserId(eq(5L), any());
    }

    @Test
    void phoneAccountChangesItsEmailButNotToTheSameOne() {
        service.requestEmailChange(5L, "new@example.com");
        verify(dep(OtpService.class)).sendOtpByUserId(eq(5L), any());

        assertThrows(ValidationException.class, () -> service.requestEmailChange(5L, "OLD@example.com"));
    }

    private void link() {
        when(dep(SocialAuthRepository.class).findByUserId(5L)).thenReturn(List.of(SocialAuth.builder().build()));
    }

    private void currentEmail(String email) {
        when(dep(UserProfileGrpcClient.class).getUserProfileDetails(5L))
                .thenReturn(UserProfileDetailsResponse.newBuilder().setEmail(email).build());
    }

    private <T> T dep(Class<T> type) {
        return Arrays.stream(deps).filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }
}
