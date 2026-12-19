package az.fitnest.identity.landing;

import az.fitnest.identity.exception.ResourceNotFoundException;
import az.fitnest.identity.model.entity.LegalDocument;
import az.fitnest.identity.model.entity.Translation;
import az.fitnest.identity.model.enums.LegalDocumentType;
import az.fitnest.identity.repository.LegalDocumentRepository;
import az.fitnest.identity.repository.TranslationRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

@RestController
@RequestMapping("/landing/v1/legal")
@RequiredArgsConstructor
@Tag(name = "Landing v1", description = "Legal texts of the website. lang = az | en | ru.")
class LandingController {

    private static final CacheControl ONE_MINUTE =
            CacheControl.maxAge(Duration.ofMinutes(1)).cachePublic().staleWhileRevalidate(Duration.ofMinutes(1));

    private final LandingCache cache;
    private final LegalDocumentRepository documents;
    private final TranslationRepository translations;

    @GetMapping("/privacy-policy")
    @Operation(summary = "The privacy policy in force")
    ResponseEntity<LandingLegalDocument> privacyPolicy(@RequestParam(defaultValue = "az") String lang) {
        return document(LegalDocumentType.PRIVACY_POLICY, LandingLanguage.from(lang));
    }

    @GetMapping("/terms-of-use")
    @Operation(summary = "The terms of use in force")
    ResponseEntity<LandingLegalDocument> termsOfUse(@RequestParam(defaultValue = "az") String lang) {
        return document(LegalDocumentType.TERMS_OF_USE, LandingLanguage.from(lang));
    }

    private ResponseEntity<LandingLegalDocument> document(LegalDocumentType type, LandingLanguage language) {
        return ResponseEntity.ok().cacheControl(ONE_MINUTE)
                .body(cache.get(type + "-" + language, () -> load(type, language)));
    }

    private LandingLegalDocument load(LegalDocumentType type, LandingLanguage language) {
        LegalDocument document = documents.findTopByTypeAndIsActiveTrueOrderByPublishedAtDesc(type)
                .orElseThrow(() -> new ResourceNotFoundException("Sənəd tapılmadı"));
        // The document itself is always Azerbaijani, whatever its language column says.
        String content = language == LandingLanguage.AZ
                ? document.getContent()
                : translations.findByEntityTypeAndEntityIdAndLanguageCodeAndFieldName(
                                "LEGAL_DOCUMENT", document.getId().toString(), language.name(), "content")
                        .map(Translation::getFieldValue).filter(text -> !text.isBlank())
                        .orElse(document.getContent());
        return new LandingLegalDocument(document.getVersion(), content, document.getLastModifiedDate());
    }
}
