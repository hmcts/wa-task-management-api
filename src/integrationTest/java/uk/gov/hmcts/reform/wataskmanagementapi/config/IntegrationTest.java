package uk.gov.hmcts.reform.wataskmanagementapi.config;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AliasFor;
import org.springframework.test.context.ActiveProfiles;
import uk.gov.hmcts.reform.wataskmanagementapi.utils.AwaitilityIntegrationTestConfig;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Starts the full application. Classes with the same mocks (type and field name) and properties share one context,
 * so do not add {@code @DirtiesContext}: {@link IntegrationSharedContextConfig} restores the shared state.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@SpringBootTest
@ActiveProfiles("integration")
@AutoConfigureMockMvc(addFilters = false)
@Import({
    IntegrationIdamMockitoConfig.class,
    IntegrationSecurityTestConfig.class,
    IntegrationLaunchDarklyTestConfig.class,
    IntegrationSharedContextConfig.class,
    AwaitilityIntegrationTestConfig.class
})
public @interface IntegrationTest {

    @AliasFor(annotation = SpringBootTest.class, attribute = "classes")
    Class<?>[] classes() default {};

    @AliasFor(annotation = SpringBootTest.class, attribute = "properties")
    String[] properties() default {};

    @AliasFor(annotation = SpringBootTest.class, attribute = "webEnvironment")
    SpringBootTest.WebEnvironment webEnvironment() default SpringBootTest.WebEnvironment.MOCK;
}
