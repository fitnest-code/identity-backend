package az.fitnest.identity.service;

import az.fitnest.identity.dto.request.AddNumberOtpVerifyRequest;
import az.fitnest.identity.exception.ForbiddenException;
import az.fitnest.identity.model.entity.OtpVerificationResult;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.model.enums.OtpPurpose;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.identity.service.impl.SocialAuthServiceImpl;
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
