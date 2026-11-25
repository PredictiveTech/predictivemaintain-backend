package pe.edu.upc.predictivemaintain.support;

import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import pe.edu.upc.predictivemaintain.iam.domain.model.valueobjects.RoleName;
import pe.edu.upc.predictivemaintain.iam.interfaces.acl.AuthenticatedUser;
import pe.edu.upc.predictivemaintain.shared.interfaces.rest.GlobalExceptionHandler;

import java.util.Set;
import java.util.UUID;

/**
 * Builds a MockMvc around a single controller, the way controller tests in this project work: no Spring
 * context and no database. It wires the real GlobalExceptionHandler (so 404/409 bodies are the real RFC 7807
 * ones) and the {@code @AuthenticationPrincipal} resolver. Method security ({@code @PreAuthorize}) is not part
 * of this setup; the role checks are not what these tests are about.
 */
public final class MockMvcSupport {

    private MockMvcSupport() {
    }

    /** The project's real message bundles (messages.properties = English, messages_es.properties = Spanish). */
    public static ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        // Without this, a request in English would fall back to the JVM's language when no messages_en exists.
        messages.setFallbackToSystemLocale(false);
        return messages;
    }

    public static MockMvc standalone(Object... controllers) {
        return MockMvcBuilders.standaloneSetup(controllers)
                .setControllerAdvice(new GlobalExceptionHandler(messageSource()))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
    }

    /** Authenticates the current thread as a user with the given role. MockMvc runs in the same thread. */
    public static AuthenticatedUser signIn(UUID tenantId, RoleName role) {
        return signIn(UUID.randomUUID(), tenantId, role);
    }

    public static AuthenticatedUser signIn(UUID userId, UUID tenantId, RoleName role) {
        AuthenticatedUser user = new AuthenticatedUser(userId, tenantId, Set.of(role));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                user, null, Set.of(new SimpleGrantedAuthority("ROLE_" + role.name()))));
        return user;
    }

    public static void signOut() {
        SecurityContextHolder.clearContext();
    }
}
