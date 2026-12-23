package az.fitnest.identity.service;

import az.fitnest.identity.exception.ForbiddenException;
import az.fitnest.identity.exception.InvalidCredentialsException;
import az.fitnest.identity.model.entity.Role;
import az.fitnest.identity.model.entity.User;
import az.fitnest.identity.repository.AuthTokenRepository;
import az.fitnest.identity.repository.UserDeviceRepository;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.identity.security.RedisTokenService;
import az.fitnest.identity.service.impl.TestUserHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.kafka.core.KafkaTemplate;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DeviceServiceTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private UserDeviceRepository userDeviceRepository;
    @Mock
    private RedisTokenService redisTokenService;
    @Mock
    private AuthTokenRepository authTokenRepository;
    @Mock
    private TestUserHelper testUserHelper;
    @Mock
    private KafkaTemplate<String, Object> kafkaTemplate;
    @InjectMocks
    private DeviceService service;

    private final User user = new User();

    @BeforeEach
    void setUp() {
        user.setId(7L);
        user.setDeviceId("old-phone");
        user.setDeviceChangeCount(0);
        when(userRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        when(kafkaTemplate.send(any(), any(), any())).thenReturn(new CompletableFuture<>());
    }

    @Test
    void aNewPhoneIsAnnounced() {
        service.validateAndBindDeviceForVerification(user, "new-phone", "iOS");

        verifyAnnounced();
    }

    @Test
    void goingBackToAKnownPhoneIsAnnounced() {
        when(userDeviceRepository.existsByUserIdAndDeviceId(7L, "known-phone")).thenReturn(true);

        service.validateAndBindDeviceForLogin(user, "known-phone", "Android", true);

        verifyAnnounced();
    }

    @Test
    void theSamePhoneIsNot() {
        when(userDeviceRepository.existsByUserIdAndDeviceId(7L, "old-phone")).thenReturn(true);

        service.validateAndBindDeviceForLogin(user, "old-phone", "Android", true);

        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void aBrokenBrokerDoesNotStopTheLogin() {
        when(kafkaTemplate.send(any(), any(), any())).thenThrow(new IllegalStateException("no broker"));

        assertEquals("new-phone", service.validateAndBindDeviceForVerification(user, "new-phone", "iOS").getDeviceId());
    }

    @Test
    void aCustomerCannotSkipTheLimitByClaimingToBeAWebBrowser() {
        user.setRole(role("ROLE_USER"));

        for (String type : new String[] {"Web", null}) {
            assertThrows(InvalidCredentialsException.class,
                    () -> service.validateAndBindDeviceForVerification(user, "third-phone", type));
            assertThrows(InvalidCredentialsException.class,
                    () -> service.validateAndBindDeviceForLogin(user, null, type, false));
        }
    }

    @Test
    void staffStillUseTheAdminPanel() {
        user.setRole(role("ROLE_GYM_SUPER_ADMIN"));

        assertEquals("old-phone", service.validateAndBindDeviceForLogin(user, null, "Web", true).getDeviceId());
    }

    @Test
    void twoPhonesAreAllowedAndTheThirdIsRefused() {
        service.validateAndBindDeviceForVerification(user, "second-phone", "iOS");

        assertThrows(ForbiddenException.class,
                () -> service.validateAndBindDeviceForVerification(user, "third-phone", "iOS"));
    }

    private static Role role(String name) {
        Role role = new Role();
        role.setName(name);
        return role;
    }

    private void verifyAnnounced() {
        verify(kafkaTemplate).send(eq("user-events"), eq("7"), argThat((Object event) ->
                event instanceof Map<?, ?> map && "USER_DEVICE_CHANGED".equals(map.get("eventType"))));
    }
}
