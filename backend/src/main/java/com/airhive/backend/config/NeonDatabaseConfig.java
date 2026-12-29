package com.airhive.backend.config;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@Profile("neon")
class NeonDatabaseConfig {
    private final Endpoint runtime;
    private final Endpoint migrations;

    NeonDatabaseConfig(Environment env) {
        if (env.matchesProfiles("dev")) {
            throw new IllegalStateException("The neon and dev profiles cannot be combined");
        }
        runtime = parse(env.getProperty("DATABASE_URL"), true);
        migrations = parse(env.getProperty("DATABASE_URL_UNPOOLED"), false);
        if (!runtime.host.replace("-pooler.", ".").equals(migrations.host)
                || !runtime.database.equals(migrations.database)) {
            throw new IllegalArgumentException("Neon endpoints must target the same branch and database");
        }
    }

    @Bean
    JdbcConnectionDetails neonRuntime() {
        return runtime;
    }

    @Bean
    FlywayConnectionDetails neonMigrations() {
        return new FlywayConnectionDetails() {
            public String getJdbcUrl() { return migrations.getJdbcUrl(); }
            public String getUsername() { return migrations.getUsername(); }
            public String getPassword() { return migrations.getPassword(); }
        };
    }

    private static Endpoint parse(String value, boolean pooled) {
        try {
            return new Endpoint(URI.create(value), pooled);
        } catch (IllegalArgumentException | NullPointerException ex) {
            // URI syntax exceptions can include the entire input, including credentials.
            throw new IllegalArgumentException("Missing or invalid Neon "
                    + (pooled ? "DATABASE_URL" : "DATABASE_URL_UNPOOLED"));
        }
    }

    private static String decode(String raw) {
        return URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    private static final class Endpoint implements JdbcConnectionDetails {
        private final String host;
        private final String database;
        private final String username;
        private final String password;
        private final String jdbcUrl;

        Endpoint(URI uri, boolean pooled) {
            host = uri.getHost();
            String[] credentials = uri.getRawUserInfo().split(":", 2);
            if (!Set.of("postgres", "postgresql").contains(uri.getScheme())
                    || !host.endsWith(".neon.tech") || host.contains("-pooler.") != pooled
                    || uri.getFragment() != null || credentials.length != 2
                    || uri.getPort() == 0 || uri.getPort() > 65535
                    || !uri.getPath().matches("/[A-Za-z0-9_.-]+")) {
                throw new IllegalArgumentException();
            }
            database = uri.getPath().substring(1);
            username = decode(credentials[0]);
            password = decode(credentials[1]);
            if (username.isBlank() || password.isBlank()) {
                throw new IllegalArgumentException();
            }
            String binding = "prefer";
            var seen = new HashSet<String>();
            if (uri.getRawQuery() != null) {
                for (String part : uri.getRawQuery().split("&")) {
                    String[] pair = part.split("=", 2);
                    if (pair.length != 2 || !seen.add(pair[0])) {
                        throw new IllegalArgumentException();
                    }
                    String option = decode(pair[1]);
                    switch (pair[0]) {
                        case "sslmode" -> {
                            if (!Set.of("require", "verify-ca", "verify-full").contains(option)) {
                                throw new IllegalArgumentException();
                            }
                        }
                        case "channel_binding" -> {
                            if (!Set.of("prefer", "require").contains(option)) {
                                throw new IllegalArgumentException();
                            }
                            binding = option;
                        }
                        default -> throw new IllegalArgumentException();
                    }
                }
            }
            jdbcUrl = "jdbc:postgresql://" + host + (uri.getPort() < 0 ? "" : ":" + uri.getPort())
                    + "/" + database + "?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory"
                    + "&channelBinding=" + binding;
        }

        public String getJdbcUrl() { return jdbcUrl; }
        public String getUsername() { return username; }
        public String getPassword() { return password; }
    }
}
