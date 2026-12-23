package az.fitnest.identity.service;

import az.fitnest.identity.dto.request.AddNumberOtpVerifyRequest;
import az.fitnest.identity.exception.ForbiddenException;
import az.fitnest.identity.model.entity.OtpVerificationResult;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.model.enums.OtpPurpose;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.identity.service.impl.SocialAuthServiceImpl;
import az.fitnest.user.grpc.UserProfileDetailsResponse;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A refused phone must leave the existing customer's profile and the Apple account untouched. */
class SocialAddNumberDeviceTest {

    @Test
    void refusedDevice_changesNothing() {
        Object[] deps = java.util.Arrays.stream(SocialAuthServiceImpl.class.getDeclaredConstructors()[0].getParameterTypes())
                .map(org.mockito.Mockito::mock).toArray();
        SocialAuthServiceImpl service = (SocialAuthServiceImpl) org.springframework.beans.BeanUtils
                .instantiateClass(SocialAuthServiceImpl.class.getDeclaredConstructors()[0], deps);
        ReflectionTestUtils.setField(service, "self", service);

        User apple = user(1L, null);
        User phoneOwner = user(2L, "+994501234567");
        UserRepository users = dep(deps, UserRepository.class);
        when(users.findById(1L)).thenReturn(Optional.of(apple));
        when(users.findById(2L)).thenReturn(Optional.of(phoneOwner));
        when(users.findFirstByMobile("+994501234567")).thenReturn(Optional.of(phoneOwner));
        OtpVerificationResult otp = mock(OtpVerificationResult.class);
        when(otp.purpose()).thenReturn(OtpPurpose.ADD_NUMBER_APPLE);
        when(otp.userId()).thenReturn(1L);
        when(otp.mobile()).thenReturn("+994501234567");
        when(dep(deps, OtpService.class).verifyOtp("s", "1234")).thenReturn(otp);
        when(dep(deps, DeviceService.class).validateAndBindDeviceForVerification(phoneOwner, "other-phone", "iOS"))
                .thenThrow(new ForbiddenException("error.auth.device_limit_exceeded", "error.auth.device_limit_exceeded"));

        assertThrows(ForbiddenException.class, () -> service.verifyAddNumberOtpApple(1L,
                new AddNumberOtpVerifyRequest("s", "1234", "other-phone", "iOS")));

        verify(dep(deps, UserService.class), never()).hardDeleteUser(anyLong());
        verify(dep(deps, UserProfileGrpcClient.class), never()).createUserProfile(any(), any(), any(), any());
    }

    /** Joining by phone number replaces the e-mail only; the customer's own name and photo stay. */
    @Test
    void mergeReplacesOnlyTheEmail() {
        Object[] deps = java.util.Arrays.stream(SocialAuthServiceImpl.class.getDeclaredConstructors()[0].getParameterTypes())
                .map(org.mockito.Mockito::mock).toArray();
        SocialAuthServiceImpl service = (SocialAuthServiceImpl) org.springframework.beans.BeanUtils
                .instantiateClass(SocialAuthServiceImpl.class.getDeclaredConstructors()[0], deps);
        ReflectionTestUtils.setField(service, "self", service);
        User social = user(1L, null);
        User phoneOwner = user(2L, "+994501234567");
        UserRepository users = dep(deps, UserRepository.class);
        when(users.findById(1L)).thenReturn(Optional.of(social));
        when(users.findById(2L)).thenReturn(Optional.of(phoneOwner));
        when(users.findFirstByMobile("+994501234567")).thenReturn(Optional.of(phoneOwner));
        OtpVerificationResult otp = mock(OtpVerificationResult.class);
        when(otp.purpose()).thenReturn(OtpPurpose.ADD_NUMBER_GOOGLE);
        when(otp.userId()).thenReturn(1L);
        when(otp.mobile()).thenReturn("+994501234567");
        when(dep(deps, OtpService.class).verifyOtp("s", "1234")).thenReturn(otp);
        when(dep(deps, DeviceService.class).validateAndBindDeviceForVerification(any(), any(), any())).thenReturn(phoneOwner);
        UserProfileGrpcClient profiles = dep(deps, UserProfileGrpcClient.class);
        when(profiles.getUserProfileDetails(1L)).thenReturn(profile("Google", "Name", "new@example.com", "google.png"));
        when(profiles.getUserProfileDetails(2L)).thenReturn(profile("Own", "", "old@example.com", "own.png"));

        service.verifyAddNumberOtpGoogle(1L, new AddNumberOtpVerifyRequest("s", "1234", "phone", "Android"));

        verify(profiles).createUserProfile(2L, null, "Name", "new@example.com");
        verify(profiles, never()).updateProfileImage(any(), any());
        verify(dep(deps, UserService.class)).hardDeleteUser(1L);
    }

    private static UserProfileDetailsResponse profile(String first, String last, String email, String image) {
        return UserProfileDetailsResponse.newBuilder().setFirstName(first).setLastName(last).setEmail(email)
                .setProfileImageUrl(image).build();
    }

    private static User user(Long id, String mobile) {
        User user = new User();
        user.setId(id);
        user.setMobile(mobile);
        user.setStatus(UserStatus.ACTIVE);
        return user;
    }

    private static <T> T dep(Object[] deps, Class<T> type) {
        return java.util.Arrays.stream(deps).filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }
}
