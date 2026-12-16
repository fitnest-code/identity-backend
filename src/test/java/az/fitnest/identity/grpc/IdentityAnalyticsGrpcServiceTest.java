package az.fitnest.identity.grpc;

import az.fitnest.identity.repository.UserAnalyticsRepository;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class IdentityAnalyticsGrpcServiceTest {

    @Mock
    private UserAnalyticsRepository repository;
    @Mock
    private StreamObserver<CustomerGrowthResponse> observer;
    @InjectMocks
    private IdentityAnalyticsGrpcService service;

    @Test
    void aRangeCoversWholeBakuDays() {
        service.getCustomerGrowth(request("2026-12-14", "2026-12-15"), observer);

        verify(repository).getDailyCustomerGrowth(
                LocalDateTime.of(2026, 12, 13, 20, 0), LocalDateTime.of(2026, 12, 15, 20, 0));
        verify(observer).onCompleted();
    }

    @Test
    void aMalformedRangeIsRejected() {
        service.getCustomerGrowth(request("14.12.2026", "2026-12-15"), observer);

        verify(observer).onError(any());
        verifyNoInteractions(repository);
    }

    @Test
    void withoutARangeThePeriodStillDecides() {
        service.getCustomerGrowth(GetCustomerGrowthRequest.newBuilder().setPeriod("WEEKLY").build(), observer);

        verify(repository).getWeeklyCustomerGrowth();
    }

    @Test
    void noUsersMeansNoPlatformQuery(@Mock StreamObserver<GetPlatformsResponse> platforms) {
        service.getPlatforms(GetPlatformsRequest.getDefaultInstance(), platforms);

        verify(platforms).onNext(GetPlatformsResponse.getDefaultInstance());
        verifyNoInteractions(repository);
    }

    private static GetCustomerGrowthRequest request(String from, String to) {
        return GetCustomerGrowthRequest.newBuilder().setDateFrom(from).setDateTo(to).build();
    }
}
