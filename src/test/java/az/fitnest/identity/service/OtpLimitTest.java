package az.fitnest.identity.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import az.fitnest.identity.dto.request.OtpSendRequest;
import az.fitnest.identity.exception.OtpRateLimitedException;
import az.fitnest.identity.exception.OtpVerificationException;
import az.fitnest.identity.model.entity.OtpSessionPayload;
import az.fitnest.identity.model.enums.OtpPurpose;
import az.fitnest.identity.service.impl.OtpRateLimiter;
import az.fitnest.identity.service.impl.OtpRateLimiterFacade;
import az.fitnest.identity.service.impl.OtpServiceImpl;
import az.fitnest.identity.service.impl.OtpStore;
import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.BeanUtils;

/** A login code is only 4 digits: neither sending nor guessing may be unlimited. */
class OtpLimitTest {

    private static final String PHONE = "+994555000093";

    private final Object[] deps = Arrays.stream(OtpServiceImpl.class.getDeclaredConstructors()[0].getParameterTypes())
            .map(Mockito::mock).toArray();
    private final OtpServiceImpl service = (OtpServiceImpl) BeanUtils
            .instantiateClass(OtpServiceImpl.class.getDeclaredConstructors()[0], deps);
    private OtpStore store;

    @BeforeEach
    void setUp() {
        store = dep(OtpStore.class);
        when(store.getSessionForVerification("s")).thenReturn(Optional.of(OtpSessionPayload.builder()
                .purpose(OtpPurpose.LOGIN).mobile(PHONE).userId(5L).otpHash("other").locked(false).build()));
    }

    @Test
    void loginCodeIsRateLimitedLikeEveryOtherCode() {
        when(dep(OtpRateLimiterFacade.class).checkRateLimit(eq(OtpPurpose.LOGIN), anyString()))
                .thenReturn(new OtpRateLimiter.RateLimitResult(false, 42));

        OtpRateLimitedException error = assertThrows(OtpRateLimitedException.class,
                () -> service.sendOtpByUserId(5L, new OtpSendRequest(OtpPurpose.LOGIN, PHONE, null, null)));

        assertEquals(42, error.getWaitTimeSeconds());
        verify(dep(SmsService.class), never()).sendSms(any(), any());
    }

    @Test
    void afterTheDailyWrongCodesNoNewCodeIsSentAndNoCodeIsChecked() {
        when(store.wrongCodeWaitSeconds(eq(OtpPurpose.LOGIN), anyString(), anyInt())).thenReturn(3600L);

        assertThrows(OtpRateLimitedException.class,
                () -> service.sendOtpByUserId(5L, new OtpSendRequest(OtpPurpose.LOGIN, PHONE, null, null)));
        OtpVerificationException error = assertThrows(OtpVerificationException.class, () -> service.verifyOtp("s", "1234"));

        assertEquals("error.otp.locked", error.getErrorCode());
        verify(store, never()).verifyOtpAndUpdate(anyString(), anyInt(), anyBoolean());
    }

    private <T> T dep(Class<T> type) {
        return Arrays.stream(deps).filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }
}
