package com.airhive.backend;

import com.airhive.backend.provision.Provisioning;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BackendApplication {

    public static void main(String[] args) {
        if (args.length > 0 && "provision".equals(args[0])) {
            if (args.length != 1) {
                System.err.println("Use only provision and supply configuration through the environment");
                System.exit(2);
            }
            var app = new SpringApplication(BackendApplication.class);
            app.setAdditionalProfiles("provision");
            try (var context = app.run("--logging.level.root=OFF", "--spring.main.banner-mode=off",
                    "--server.port=-1", "--management.server.port=-1", "--spring.main.lazy-initialization=false",
                    "--spring.jpa.hibernate.ddl-auto=validate", "--spring.flyway.enabled=true",
                    "--spring.sql.init.mode=never", "--spring.jpa.show-sql=false")) {
                context.getBean(Provisioning.class).run();
            } catch (Provisioning.Rejected invalid) {
                System.err.println(invalid.getMessage());
                System.exit(2);
            } catch (Exception failure) {
                System.err.println("Provisioning failed: " + failure.getClass().getSimpleName()
                        + ". Verify target, migration history, locks and service validation before retry.");
                System.exit(1);
            }
            return;
        }
        SpringApplication.run(BackendApplication.class, args);
    }
}
