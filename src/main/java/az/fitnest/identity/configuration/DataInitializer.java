package az.fitnest.identity.configuration;

import az.fitnest.identity.model.enums.LegalDocumentType;
import az.fitnest.identity.model.entity.*;
import az.fitnest.identity.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDateTime;

@Configuration
@RequiredArgsConstructor
public class DataInitializer {

    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final LegalDocumentRepository legalDocumentRepository;
    private final UserConsentRepository userConsentRepository;

    @Bean
    public CommandLineRunner initData() {
        return args -> {
            initRoles();
            initLegalDocuments();
            initUserConsents();
        };
    }

    private void initRoles() {
        createRoleIfNotFound("ROLE_USER");
        createRoleIfNotFound("ROLE_ADMIN");
        createRoleIfNotFound("ROLE_PARTNER");
    }

    private void createRoleIfNotFound(String roleName) {
        if (roleRepository.findByName(roleName).isEmpty()) {
            Role role = new Role();
            role.setName(roleName);
            roleRepository.save(role);
        }
    }

    private void initLegalDocuments() {
        if (legalDocumentRepository.count() == 0) {
            legalDocumentRepository.save(LegalDocument.builder()
                    .type(LegalDocumentType.PRIVACY_POLICY)
                    .version("1.0")
                    .language("EN")
                    .content("<h1>Privacy Policy</h1><p>Your privacy is important to us...</p>")
                    .isActive(true)
                    .publishedAt(LocalDateTime.now())
                    .build());

            legalDocumentRepository.save(LegalDocument.builder()
                    .type(LegalDocumentType.TERMS_OF_USE)
                    .version("1.0")
                    .language("EN")
                    .content("<h1>Terms of Use</h1><p>By using this app, you agree to...</p>")
                    .isActive(true)
                    .publishedAt(LocalDateTime.now())
                    .build());

            legalDocumentRepository.save(LegalDocument.builder()
                    .type(LegalDocumentType.PRIVACY_POLICY)
                    .version("1.0")
                    .language("AZ")
                    .content("<h1>Məxfilik Siyasəti</h1><p>Sizin məxfiliyiniz bizim üçün vacibdir...</p>")
                    .isActive(true)
                    .publishedAt(LocalDateTime.now())
                    .build());
        }
    }

    private void initUserConsents() {
        if (userConsentRepository.count() == 0) {
            userRepository.findAll().forEach(user -> {
                userConsentRepository.save(UserConsent.builder()
                        .userId(user.getId())
                        .privacyPolicyVersion("1.0")
                        .termsOfUseVersion("1.0")
                        .acceptedAt(LocalDateTime.now())
                        .platform("WEB")
                        .build());
            });
        }
    }
}
