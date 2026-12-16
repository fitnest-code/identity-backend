package az.fitnest.identity.grpc;

import az.fitnest.identity.repository.UserAnalyticsRepository;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import net.devh.boot.grpc.server.service.GrpcService;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * @author: nijataghayev
 */

@GrpcService
@RequiredArgsConstructor
public class IdentityAnalyticsGrpcService
        extends IdentityAnalyticsServiceGrpc.IdentityAnalyticsServiceImplBase {

    private final UserAnalyticsRepository userAnalyticsRepository;

    // ── GetActiveUsersKpi ─────────────────────────────────────────────────────
    @Override
    public void getActiveUsersKpi(
            GetActiveUsersKpiRequest request,
            StreamObserver<ActiveUsersKpiResponse> responseObserver
    ) {
        // Prefer SQL over Redis KEYS (O(N), blocks, and under-counts vs auth_tokens).
        var kpi = userAnalyticsRepository.getActiveUsersKpi();
        long currentTotal = kpi != null && kpi.getCurrentTotal() != null ? kpi.getCurrentTotal() : 0L;
        double pct = kpi != null && kpi.getPercentageChange() != null ? kpi.getPercentageChange() : 0.0;

        responseObserver.onNext(
                ActiveUsersKpiResponse.newBuilder()
                        .setCurrentTotal(currentTotal)
                        .setPercentageChange(pct)
                        .build()
        );
        responseObserver.onCompleted();
    }

    // ── GetCustomerGrowth ─────────────────────────────────────────────────────
    @Override
    public void getCustomerGrowth(
            GetCustomerGrowthRequest request,
            StreamObserver<CustomerGrowthResponse> responseObserver
    ) {
        List<UserAnalyticsRepository.GrowthProjection> rawData;
        if (!request.getDateFrom().isEmpty() && !request.getDateTo().isEmpty()) {
            try {
                rawData = userAnalyticsRepository.getDailyCustomerGrowth(
                        startOfDayUtc(LocalDate.parse(request.getDateFrom())),
                        startOfDayUtc(LocalDate.parse(request.getDateTo()).plusDays(1)));
            } catch (DateTimeParseException e) {
                responseObserver.onError(Status.INVALID_ARGUMENT
                        .withDescription("date_from and date_to must be ISO dates").asRuntimeException());
                return;
            }
        } else if ("WEEKLY".equalsIgnoreCase(request.getPeriod())) {
            rawData = userAnalyticsRepository.getWeeklyCustomerGrowth();
        } else {
            rawData = userAnalyticsRepository.getMonthlyCustomerGrowth();
        }

        List<GrowthPoint> points = rawData.stream()
                .map(p -> GrowthPoint.newBuilder()
                        .setPeriodLabel(p.getPeriodLabel())
                        .setNewCustomers(p.getNewCustomers())
                        .setActiveCustomers(p.getActiveCustomers())
                        .build())
                .toList();

        responseObserver.onNext(
                CustomerGrowthResponse.newBuilder()
                        .addAllDataPoints(points)
                        .setOverallGrowthPct(calculateOverallGrowth(rawData))
                        .build()
        );
        responseObserver.onCompleted();
    }

    @Override
    public void getRegistrations(
            GetRegistrationsRequest request,
            StreamObserver<GetRegistrationsResponse> responseObserver
    ) {
        LocalDateTime start;
        LocalDateTime end;
        try {
            start = startOfDayUtc(LocalDate.parse(request.getDateFrom()));
            end = startOfDayUtc(LocalDate.parse(request.getDateTo()).plusDays(1));
        } catch (DateTimeParseException e) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("date_from and date_to must be ISO dates").asRuntimeException());
            return;
        }
        responseObserver.onNext(GetRegistrationsResponse.newBuilder()
                .addAllRegistrations(userAnalyticsRepository.getRegistrations(start, end).stream()
                        .map(r -> Registration.newBuilder().setUserId(r.getUserId()).setDay(r.getDay()).build())
                        .toList())
                .build());
        responseObserver.onCompleted();
    }

    @Override
    public void getPlatforms(GetPlatformsRequest request, StreamObserver<GetPlatformsResponse> responseObserver) {
        GetPlatformsResponse.Builder response = GetPlatformsResponse.newBuilder();
        if (request.getUserIdsCount() > 0) {
            userAnalyticsRepository.getPlatforms(request.getUserIdsList()).forEach(p -> response.addPlatforms(
                    UserPlatform.newBuilder().setUserId(p.getUserId()).setPlatform(p.getPlatform())));
        }
        responseObserver.onNext(response.build());
        responseObserver.onCompleted();
    }

    private static LocalDateTime startOfDayUtc(LocalDate bakuDay) {
        return bakuDay.atStartOfDay(ZoneId.of("Asia/Baku")).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    // ── Köməkçi: Ümumi artım faizi ───────────────────────────────────────────
    private double calculateOverallGrowth(List<UserAnalyticsRepository.GrowthProjection> data) {
        if (data.size() < 2) return 0.0;
        long first = data.getFirst().getNewCustomers();
        long last  = data.getLast().getNewCustomers();
        if (first == 0) return 0.0;
        return Math.round(((double) (last - first) / first) * 10000.0) / 100.0;
    }
}
