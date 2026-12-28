package com.airhive.backend.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Exercises the V1 -> latest upgrade path with representative pre-existing data.
 * Existing records remain intact and unassigned until an explicit ownership
 * reconciliation is performed.
 */
@Testcontainers
class PassengerOwnershipMigrationTest {

    private static final String LEGACY_USERNAME = "legacy-viewer-migration-test";

    @Container
    static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:18.6");

    static {
        POSTGRES.start();

        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .target(MigrationVersion.fromVersion("1"))
                .load()
                .migrate();

        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO app_users (enabled, password, role, username)
                    VALUES (TRUE, 'test-hash', 'VIEWER', 'legacy-viewer-migration-test')
                    """);
            statement.executeUpdate("""
                    INSERT INTO bookings
                    (amount, cabin, flight, passenger, pnr, route, seat, status, travel_date)
                    VALUES (1499.50, 'ECONOMY', 'AH101', 'Legacy Passenger',
                            'LEGACY-MIGRATION-PNR', 'DEL-BOM', '12A', 'CONFIRMED', DATE '2026-11-15')
                    """);
            statement.executeUpdate("""
                    INSERT INTO passengers
                    (bags, checked_in, flight, name, passenger_code, route, seat, tier)
                    VALUES (1, FALSE, 'AH101', 'Legacy Passenger', 'LEGACY-MIGRATION-PAX',
                            'DEL-BOM', '12A', 'SILVER')
                    """);
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }

        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    @Test
    void migrationReclassifiesLegacyViewerAndPreservesUnassignedRecords() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT role FROM app_users WHERE username = ?")) {
                statement.setString(1, LEGACY_USERNAME);
                try (ResultSet result = statement.executeQuery()) {
                    result.next();
                    assertEquals("PASSENGER", result.getString("role"));
                }
            }

            try (Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery("""
                            SELECT b.user_id, b.flight_id, b.travel_date, b.seat,
                                   (SELECT COUNT(*) FROM bookings WHERE pnr = 'LEGACY-MIGRATION-PNR') AS booking_count,
                                   (SELECT COUNT(*) FROM passengers WHERE passenger_code = 'LEGACY-MIGRATION-PAX') AS passenger_count
                            FROM bookings b
                            WHERE b.pnr = 'LEGACY-MIGRATION-PNR'
                            """)) {
                result.next();
                assertNull(result.getObject("user_id"));
                assertNull(result.getObject("flight_id"));
                assertEquals("2026-11-15", result.getString("travel_date"));
                assertEquals("12A", result.getString("seat"));
                assertEquals(1, result.getInt("booking_count"));
                assertEquals(1, result.getInt("passenger_count"));
            }
        }
    }

    @Test
    void mappingPreservesLinksAndReportsUnmatchedRows() throws Exception {
        String query = new ClassPathResource("phase16-mapping.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        try (Connection db = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                Statement statement = db.createStatement()) {
            db.setAutoCommit(false);
            statement.execute("""
                    INSERT INTO airports VALUES
                      (1,'Delhi','India','DEL','VIDP','Delhi','ACTIVE',1),
                      (2,'Mumbai','India','BOM','VABB','Mumbai','ACTIVE',1);
                    INSERT INTO routes VALUES (1,1100,120,'ACTIVE',2,1);
                    INSERT INTO aircraft_types VALUES (1,5,'Demo','Demo',80,'TEST');
                    INSERT INTO aircraft VALUES (1,'DEMO','ACTIVE',1);
                    INSERT INTO flight VALUES
                      (1,'AH101','2026-11-15 12:00','2026-11-15 10:00','SCHEDULED',1,2,1,1),
                      (2,'AH102','2026-11-16 12:00','2026-11-16 10:00','SCHEDULED',1,2,1,1);
                    INSERT INTO bookings
                      (amount,cabin,flight,passenger,pnr,route,seat,status,travel_date,user_id,flight_id)
                    VALUES
                      (10,'ECONOMY','AH101','Demo','TEST1','DEL-BOM','12A','CONFIRMED','2026-11-15',1,1),
                      (10,'ECONOMY','AH101','Demo','TEST2','DEL-BOM','12a','CONFIRMED','2026-11-16',1,1);
                    """);
            for (int run = 0; run < 2; run++) {
                try (ResultSet rows = statement.executeQuery(query)) {
                    var report = new java.util.ArrayList<String>();
                    while (rows.next()) {
                        report.add(rows.getString("leg_id") + "/" + rows.getString("candidate_date")
                                + "/" + rows.getString("booking_id") + "/" + rows.getString("user_id")
                                + "/" + rows.getString("review_reasons"));
                    }
                    assertEquals(java.util.List.of(
                            "1/2026-11-15/2/1/{verify_time_basis,verify_seat_label,duplicate_seat}",
                            "1/2026-11-15/3/1/{verify_time_basis,date_mismatch,verify_seat_label,duplicate_seat}",
                            "2/2026-11-16/null/null/{verify_time_basis}",
                            "null/null/1/null/{unknown_owner,missing_link,verify_seat_label}"), report);
                }
            }
            db.rollback();
        }
    }
}
