package az.fitnest.identity.landing;

import java.time.LocalDateTime;

public record LandingLegalDocument(String version, String content, LocalDateTime updatedAt) {
}
