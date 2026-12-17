package com.zhengshen;

import com.zhengshen.common.enums.DefectCode;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class MysqlFlywayMigrationSmokeTest {

    private static final String DB_NAME = "zhengshen_smoke";
    private static final String ROOT_PASS = "zhengshen_smoke_mysql_2026";

    @Container
    static final GenericContainer<?> MYSQL = new GenericContainer<>(DockerImageName.parse("mysql:8.4"))
            .withExposedPorts(3306)
            .withEnv("MYSQL_ROOT_PASSWORD", ROOT_PASS)
            .withEnv("MYSQL_DATABASE", DB_NAME)
            .withEnv("TZ", "Asia/Shanghai")
            .withCommand(
                    "--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_unicode_ci",
                    "--default-time-zone=+08:00"
            )
            .waitingFor(Wait.forLogMessage(".*port: 3306.*MySQL Community Server.*", 1)
                    .withStartupTimeout(Duration.ofSeconds(120)));

    @Test
    void flywayV1ThroughV5MigrateCleanlyAndEnforceConstraintsOnMysql84() throws Exception {
        String jdbcUrl = "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/" + DB_NAME
                + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false";

        waitForJdbcReady(jdbcUrl);

        Flyway.configure()
                .dataSource(jdbcUrl, "root", ROOT_PASS)
                .locations("classpath:db/migration")
                .target("4")
                .load()
                .migrate();

        try (Connection conn = DriverManager.getConnection(jdbcUrl, "root", ROOT_PASS);
             Statement st = conn.createStatement()) {
            st.executeUpdate(
                    "INSERT INTO sys_user (id, username, password_hash, real_name, badge_no, role, status) "
                            + "VALUES (9001, 'null_badge_a', 'hash', '市民A', NULL, 'ROLE_CITIZEN', 'ACTIVE')"
            );
            st.executeUpdate(
                    "INSERT INTO sys_user (id, username, password_hash, real_name, badge_no, role, status) "
                            + "VALUES (9002, 'null_badge_b', 'hash', '市民B', NULL, 'ROLE_CITIZEN', 'ACTIVE')"
            );
            assertThatThrownBy(() -> st.executeUpdate(
                    "INSERT INTO sys_user (id, username, password_hash, real_name, badge_no, role, status) "
                            + "VALUES (9003, 'dup_badge', 'hash', '民警B', 'JC10001', 'ROLE_OFFICER', 'ACTIVE')"
            )).isInstanceOf(SQLException.class);

            st.executeUpdate(
                    "INSERT INTO evidence_package (id, package_no, reporter_id, reported_plate, detected_plate, location_text, status, is_duplicate, ai_degraded, version) "
                            + "VALUES (9101, 'ZS20261206MYSQLV5', 1, '京a·t 9988', '沪b-12345', 'MySQL8.4迁移测试路段', 'QUEUED', 0, 0, 0)"
            );
            st.executeUpdate(
                    "INSERT INTO evidence_media (id, package_id, media_type, original_filename, storage_key, mime_type, file_size, sha256_hash) "
                            + "VALUES (9201, 9101, 'PHOTO', 'a.jpg', 'mysql/unique-key.jpg', 'image/jpeg', 128, '" + "a".repeat(64) + "')"
            );
            assertThatThrownBy(() -> st.executeUpdate(
                    "INSERT INTO evidence_media (id, package_id, media_type, original_filename, storage_key, mime_type, file_size, sha256_hash) "
                            + "VALUES (9202, 9101, 'PHOTO', 'b.jpg', 'mysql/unique-key.jpg', 'image/jpeg', 128, '" + "b".repeat(64) + "')"
            )).isInstanceOf(SQLException.class);
        }

        Flyway.configure()
                .dataSource(jdbcUrl, "root", ROOT_PASS)
                .locations("classpath:db/migration")
                .load()
                .migrate();

        try (Connection conn = DriverManager.getConnection(jdbcUrl, "root", ROOT_PASS)) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT normalized_plate, normalized_detected_plate FROM evidence_package WHERE id = 9101");
                 ResultSet rs = ps.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString(1)).isEqualTo("京AT9988");
                assertThat(rs.getString(2)).isEqualTo("沪B12345");
            }

            Set<String> indexes = new HashSet<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT DISTINCT index_name FROM information_schema.statistics WHERE table_schema = ?")) {
                ps.setString(1, DB_NAME);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        indexes.add(rs.getString(1).toLowerCase());
                    }
                }
            }
            assertThat(indexes).contains(
                    "uk_sys_user_badge_no",
                    "uk_evidence_media_storage_key",
                    "idx_pkg_normalized_plate",
                    "idx_pkg_normalized_detected_plate"
            );

            Set<String> coveredCodes = new HashSet<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT defect_code_ref FROM norm_knowledge_clause WHERE enabled = 1 AND defect_code_ref IS NOT NULL");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    coveredCodes.add(rs.getString(1));
                }
            }
            for (DefectCode code : DefectCode.values()) {
                assertThat(coveredCodes).contains(code.name());
            }
        }
    }

    private static void waitForJdbcReady(String jdbcUrl) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000L;
        SQLException last = null;
        while (System.currentTimeMillis() < deadline) {
            try (Connection ignored = DriverManager.getConnection(jdbcUrl, "root", ROOT_PASS)) {
                return;
            } catch (SQLException ex) {
                last = ex;
                Thread.sleep(500L);
            }
        }
        throw new IllegalStateException("MySQL 8.4 container JDBC did not become ready", last);
    }
}
