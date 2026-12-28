package com.airhive.backend.config;

import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

import com.airhive.backend.service.UserManagementService;

@Configuration
@Profile("pilot")
public class PilotAdminBootstrap {

    @Bean
    ApplicationRunner provisionPilotAdmin(Environment environment, UserManagementService users,
            @Value("${airhive.bootstrap.username:}") String username,
            @Value("${airhive.bootstrap.password-file:}") String passwordFile) {
        if (environment.matchesProfiles("dev")) {
            throw new IllegalStateException("Pilot and dev profiles cannot be combined.");
        }
        return args -> {
            if (username.isBlank() && passwordFile.isBlank()) {
                return;
            }
            if (username.isBlank() || passwordFile.isBlank()) {
                throw new IllegalStateException("Bootstrap requires both username and password file.");
            }
            users.bootstrapAdmin(username, Files.readString(Path.of(passwordFile)).stripTrailing());
        };
    }
}
