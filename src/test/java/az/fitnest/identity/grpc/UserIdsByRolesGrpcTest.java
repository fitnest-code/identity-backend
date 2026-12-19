package az.fitnest.identity.grpc;

import az.fitnest.identity.controller.UserGrpcService;
import az.fitnest.identity.model.enums.UserStatus;
import az.fitnest.identity.repository.UserRepository;
import az.fitnest.user.grpc.GetUserIdsByRolesRequest;
import az.fitnest.user.grpc.GetUserIdsByRolesResponse;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserIdsByRolesGrpcTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private StreamObserver<GetUserIdsByRolesResponse> observer;
    @InjectMocks
    private UserGrpcService service;

    @Test
    void statusesKeepOnlyUsersInThoseStatuses() {
        when(userRepository.findUserIdsByRoleNames(List.of("ROLE_ADMIN"))).thenReturn(List.of(1L, 2L, 3L));
        when(userRepository.findUserIdsByStatusIn(List.of(UserStatus.PENDING_REGISTRATION))).thenReturn(List.of(2L, 9L));

        service.getUserIdsByRoles(GetUserIdsByRolesRequest.newBuilder()
                .addRoleNames("ROLE_ADMIN").addStatuses("PENDING_REGISTRATION").build(), observer);

        verify(observer).onNext(GetUserIdsByRolesResponse.newBuilder().addUserIds(2L).build());
    }

    @Test
    void withoutStatusesEveryStatusCounts() {
        when(userRepository.findUserIdsByRoleNames(List.of("ROLE_ADMIN"))).thenReturn(List.of(1L, 2L));

        service.getUserIdsByRoles(GetUserIdsByRolesRequest.newBuilder().addRoleNames("ROLE_ADMIN").build(), observer);

        verify(observer).onNext(GetUserIdsByRolesResponse.newBuilder().addUserIds(1L).addUserIds(2L).build());
        verify(userRepository, never()).findUserIdsByStatusIn(anyList());
    }

    @Test
    void anUnknownStatusIsRejected() {
        service.getUserIdsByRoles(GetUserIdsByRolesRequest.newBuilder()
                .addRoleNames("ROLE_ADMIN").addStatuses("NOPE").build(), observer);

        verify(observer).onError(any());
        verify(observer, never()).onNext(any());
    }
}
