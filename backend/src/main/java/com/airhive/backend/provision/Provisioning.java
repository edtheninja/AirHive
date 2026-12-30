package com.airhive.backend.provision;

import com.airhive.backend.entity.AppUser;
import com.airhive.backend.entity.Role;
import com.airhive.backend.repository.AppUserRepository;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@Configuration(proxyBeanMethods = false)
@Profile("provision")
public class Provisioning {
    public static final class Rejected extends RuntimeException {
        Rejected(String message) { super(message); }
    }

    private String required(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new Rejected("invalid=1 Missing " + key);
        return value;
    }

    private final Environment env;
    private final JdbcTemplate db;
    private final AppUserRepository accounts;
    private final PasswordEncoder encoder;
    private final PlatformTransactionManager transactions;
    private final CacheManager cache;
    private final CatalogWriter writer;

    Provisioning(Environment env, JdbcTemplate db, AppUserRepository accounts, PasswordEncoder encoder,
                 PlatformTransactionManager transactions, CacheManager cache, CatalogWriter writer) {
        this.env = env;
        this.db = db;
        this.accounts = accounts;
        this.encoder = encoder;
        this.transactions = transactions;
        this.cache = cache;
        this.writer = writer;
        if (env.matchesProfiles("dev", "pilot")) {
            throw new Rejected("invalid=1 Provisioning cannot run with dev or pilot");
        }
    }

    // Even a preview must never initialize or baseline the target.
    @Bean
    static FlywayMigrationStrategy validateOnly() {
        return flyway -> flyway.validate();
    }

    public void run() throws IOException {
        boolean apply = switch (required("AIRHIVE_IMPORT_MODE")) {
            case "dry-run" -> false;
            case "apply" -> true;
            default -> throw new Rejected("invalid=1 Expected dry-run or apply");
        };
        boolean demo = switch (required("AIRHIVE_IMPORT_DATASET")) {
            case "reference" -> false;
            case "demo" -> true;
            default -> throw new Rejected("invalid=1 Expected reference or demo");
        };
        var network = Network.india();
        var tx = new TransactionTemplate(transactions);
        tx.setReadOnly(!apply);
        if (!apply) tx.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        Plan plan = tx.execute(status -> {
            verifyTarget(demo);
            if (apply) {
                if (!Boolean.TRUE.equals(db.queryForObject(
                        "select pg_try_advisory_xact_lock(167284, 1)", Boolean.class))) {
                    throw new Rejected("invalid=1 Another import is active");
                }
                db.execute("set local lock_timeout = '5s'");
                db.queryForObject("select id from governance_lock where id=1 for update", Long.class);
            }
            var actor = authenticate("ADMIN", Role.ADMIN);
            if (apply) {
                db.execute("lock table airports, aircraft_types, routes in share row exclusive mode");
                if (demo) db.execute("lock table aircraft, flight, crew_members, maintenance, bookings, passengers, notification in share row exclusive mode");
            }
            var p = new Plan(db);
            network.validate(demo ? Network.fleet() : List.of());
            writer.reference(network, p);
            if (demo) {
                ZoneId zone;
                LocalDate first;
                int turn;
                try {
                    zone = ZoneId.of(env.getProperty("AIRHIVE_IMPORT_ZONE", "Asia/Kolkata"));
                    first = LocalDate.parse(env.getProperty("AIRHIVE_IMPORT_START",
                            LocalDate.now(zone).plusDays(1).toString()));
                    turn = Integer.parseInt(env.getProperty("AIRHIVE_IMPORT_TURN_MINUTES", "60"));
                } catch (DateTimeException | NumberFormatException e) {
                    throw new Rejected("invalid=1 Check schedule zone, start date (YYYY-MM-DD) and turnaround minutes");
                }
                Network.require(zone.equals(ZoneId.systemDefault()), "set JVM time zone to the schedule zone");
                Network.require(first.isAfter(LocalDate.now(zone)), "start date must be in the future");
                var a = authenticate("PASSENGER_A", Role.PASSENGER);
                var b = authenticate("PASSENGER_B", Role.PASSENGER);
                Network.require(!a.getId().equals(b.getId()), "two distinct demo passengers required");
                writer.demo(network.schedule(first, turn), turn, actor, List.of(a, b), p);
            }
            if (apply && p.conflicts == 0) p.apply();
            return p;
        });
        plan.report(apply);
        if (plan.conflicts != 0) throw new Rejected("Resolve conflicts before importing");
        if (apply && !plan.actions.isEmpty()) {
            // Evict again after commit to close the service eviction / concurrent read window.
            try {
                for (String name : List.of("airports", "aircraftTypes", "aircraft", "crew", "flights")) {
                    cache.getCache(name).clear();
                }
            } catch (RuntimeException failure) {
                throw new Rejected("Import committed. Cache eviction failed. Check Redis and clear catalog caches.");
            }
        }
    }

    private AppUser authenticate(String key, Role role) {
        String prefix = "AIRHIVE_IMPORT_" + key;
        var user = accounts.findByUsername(required(prefix)).orElse(null);
        if (user == null || !user.isEnabled() || user.getRole() != role ||
                !encoder.matches(required(prefix + "_PASSWORD"), user.getPassword())) {
            throw new Rejected("invalid=1 Verify enabled " + key + " credentials and role");
        }
        return user;
    }

    private void verifyTarget(boolean demo) {
        String expected = required("AIRHIVE_IMPORT_TARGET");
        var row = db.queryForMap("""
                select current_database() db, current_schema() ns, current_setting('neon.branch_id',true) branch,
                    (select count(*) from public.flyway_schema_history where success and version in ('1','2','3','4')) applied,
                    (select count(*) from public.flyway_schema_history) total
                """);
        String database = row.get("db").toString();
        Object branch = row.get("branch");
        boolean neon = env.matchesProfiles("neon");
        if (!"public".equals(row.get("ns")) || !Long.valueOf(4).equals(row.get("applied"))
                || !Long.valueOf(4).equals(row.get("total"))) {
            throw new Rejected("invalid=1 Expected public and Flyway V4");
        }
        if (neon && !demo && branch != null && expected.equals("neon:" + branch + ":" + database)) return;
        if (!neon && branch == null && database.matches("airhive_demo_[a-z0-9_]+")) {
            String url = db.execute((org.springframework.jdbc.core.ConnectionCallback<String>)
                    connection -> connection.getMetaData().getURL());
            if (url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/" + database)
                    && expected.equals("local:" + url.split(":")[3].split("/")[0] + ":" + database)) return;
        }
        throw new Rejected("invalid=1 Target mismatch or demonstration outside isolated local database");
    }
}
