package uk.gov.hmcts.reform.wataskmanagementapi.config;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.AfterTestClassEvent;
import org.springframework.test.context.event.annotation.AfterTestClass;

import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * Puts back, after each test class, the state that Spring does not reset itself: the IDAM mocks, the caches and the
 * rows that tests commit. Without this the result of a class depends on which classes ran before it.
 */
@TestConfiguration
public class IntegrationSharedContextConfig {

    @Bean
    public SharedContextReset sharedContextReset(IdamMockitoStubber idamMockitoStubber,
                                                 List<CacheManager> cacheManagers,
                                                 DataSource dataSource) {
        return new SharedContextReset(idamMockitoStubber, cacheManagers, new JdbcTemplate(dataSource));
    }

    public record SharedContextReset(IdamMockitoStubber idamMockitoStubber,
                                     List<CacheManager> cacheManagers,
                                     JdbcTemplate jdbcTemplate) {

        @AfterTestClass
        public void reset(AfterTestClassEvent event) {
            idamMockitoStubber.resetToDefaults();
            cacheManagers.forEach(cacheManager -> cacheManager.getCacheNames().stream()
                .map(cacheManager::getCache)
                .filter(Objects::nonNull)
                .forEach(Cache::clear));

            // A @Nested class shares the rows of its outer class, so they stay until the outer class has finished.
            if (!event.getTestContext().getTestClass().isMemberClass()) {
                jdbcTemplate.execute("TRUNCATE cft_task_db.tasks, cft_task_db.sensitive_task_event_logs CASCADE");
            }
        }
    }
}
