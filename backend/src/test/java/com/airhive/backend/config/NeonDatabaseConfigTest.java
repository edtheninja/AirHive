package com.airhive.backend.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;

class NeonDatabaseConfigTest {
    private static final String DIRECT = "postgres://test%40role:a%3Ab%40c+%25@ep-one.example.neon.tech:5432/app"
            + "?channel_binding=require&sslmode=require";
    private static final String POOL = DIRECT.replace("ep-one.", "ep-one-pooler.");
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(NeonDatabaseConfig.class)
            .withPropertyValues("DATABASE_URL=" + POOL, "DATABASE_URL_UNPOOLED=" + DIRECT,
                    "AIRHIVE_DB_USERNAME=local", "AIRHIVE_DB_URL=local", "AIRHIVE_DB_PASSWORD=local");

    @Test
    void localSettingsUnaffectedEvenWithGeneratedVariables() {
        context.withPropertyValues("spring.profiles.active=dev").run(ctx -> {
            assertThat(ctx).doesNotHaveBean(JdbcConnectionDetails.class);
            assertThat(ctx).doesNotHaveBean(FlywayConnectionDetails.class);
            assertThat(ctx.getEnvironment().getProperty("AIRHIVE_DB_URL")).isEqualTo("local");
        });
    }

    @Test
    void neonOverridesLocalAndDecodesOnceWithoutPuttingCredentialsInJdbcUrl() {
        context.withPropertyValues("spring.profiles.active=neon,pilot").run(ctx -> {
            var jdbc = ctx.getBean(JdbcConnectionDetails.class);
            var flyway = ctx.getBean(FlywayConnectionDetails.class);
            assertThat(jdbc.getUsername()).isEqualTo("test@role");
            assertThat(jdbc.getPassword()).isEqualTo("a:b@c+%");
            assertThat(flyway.getPassword()).isEqualTo(jdbc.getPassword());
            assertThat(jdbc.getJdbcUrl()).contains("-pooler.", "sslmode=verify-full", "channelBinding=require")
                    .doesNotContain("@", "test", "%25");
            assertThat(flyway.getJdbcUrl()).isEqualTo(jdbc.getJdbcUrl().replace("-pooler.", "."));
        });
    }

    @Test
    void missingUrlFailsClosed() {
        assertThatThrownBy(() -> new NeonDatabaseConfig(new MockEnvironment().withProperty("DATABASE_URL", POOL)))
                .hasMessageContaining("DATABASE_URL_UNPOOLED");
    }

    @Test
    void rejectsDevCombination() {
        var env = new MockEnvironment();
        env.setActiveProfiles("neon", "dev");
        assertThatThrownBy(() -> new NeonDatabaseConfig(env)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"sslmode=disable", "sslmode=require&sslmode=require", "sslfactory=other",
            "channel_binding=disable", "password=hidden", "sslmode=%ZZ"})
    void rejectsInvalidParametersWithoutLeakingInput(String query) {
        var env = new MockEnvironment().withProperty("DATABASE_URL", POOL.split("[?]")[0] + "?" + query);
        assertThatThrownBy(() -> new NeonDatabaseConfig(env))
                .hasMessage("Missing or invalid Neon DATABASE_URL").hasNoCause();
    }

    @Test
    void rejectsWrongBranchDatabaseOrPool() {
        for (String other : new String[] { POOL, DIRECT.replace("one", "two"), DIRECT.replace("/app", "/other") }) {
            var env = new MockEnvironment().withProperty("DATABASE_URL", POOL)
                    .withProperty("DATABASE_URL_UNPOOLED", other);
            assertThatThrownBy(() -> new NeonDatabaseConfig(env)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
