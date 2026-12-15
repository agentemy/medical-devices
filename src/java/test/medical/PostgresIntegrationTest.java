package medical;

import medical.db.JdbcProductionStore;
import medical.model.Batch;
import medical.service.EquipmentSelection;
import medical.service.MaterialCheck;
import medical.service.Requirement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PostgresIntegrationTest {
    private static final String PLANNED_DATE = "2026-11-03";
    private static final String LAUNCH_TIME = "2026-11-03T10:00:00";

    private String url;
    private String user;
    private String password;
    private String schema;
    private String scopedUrl;
    private JdbcProductionStore store;

    @BeforeEach
    void createSchemaAndLoadSeed() throws SQLException, IOException {
        url = System.getenv("MEDICAL_DB_URL");
        user = System.getenv("MEDICAL_DB_USER");
        password = System.getenv("MEDICAL_DB_PASSWORD");
        assumeTrue(url != null && !url.trim().isEmpty() && user != null && !user.trim().isEmpty() && password != null,
                "Для тестов PostgreSQL задайте MEDICAL_DB_URL, MEDICAL_DB_USER и MEDICAL_DB_PASSWORD");

        String testSchema = "kt4_test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(url, user, password);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + testSchema);
            schema = testSchema;
        }

        scopedUrl = url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        try (Connection connection = DriverManager.getConnection(scopedUrl, user, password);
             Statement statement = connection.createStatement()) {
            statement.execute(readSql("db/schema.sql"));
            statement.execute(readSql("db/seed.sql"));
        }
        store = new JdbcProductionStore(scopedUrl, user, password);
    }

    @AfterEach
    void dropTestSchema() throws SQLException {
        if (schema != null) {
            try (Connection connection = DriverManager.getConnection(url, user, password);
                 Statement statement = connection.createStatement()) {
                statement.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    @Test
    void loadsSchemaAndSeed() throws SQLException {
        assertEquals(2, queryCount("SELECT count(*) FROM product"));
        assertEquals(3, queryCount("SELECT count(*) FROM material"));
        assertEquals(1, queryCount("SELECT count(*) FROM batch"));
    }

    @Test
    void rejectsZeroQuantityWithoutCreatingBatch() throws SQLException {
        assertThrows(IllegalArgumentException.class, () -> registerBatch(0));
        assertEquals(1, queryCount("SELECT count(*) FROM batch"));
        assertEquals(2, registerBatch(1));
    }

    @Test
    void persistsBatchWithMinimumQuantity() throws SQLException {
        int batchId = registerBatch(1);
        Batch saved = store.execute(service -> service.findBatch(batchId));

        assertEquals(2, batchId);
        assertEquals(1, saved.getQuantity());
        assertEquals("Подготовка", saved.getStatus());
    }

    @Test
    void calculatesRequirementsForOneProduct() throws SQLException {
        int batchId = registerBatch(1);
        List<Requirement> requirements = store.execute(service -> service.calculateRequirements(service.findBatch(batchId)));

        assertEquals(3, requirements.size());
        assertEquals(1, requirements.get(0).getMaterialId());
        assertEquals(2.0, requirements.get(0).getAmount());
        assertEquals(2, requirements.get(1).getMaterialId());
        assertEquals(1.0, requirements.get(1).getAmount());
        assertEquals(3, requirements.get(2).getMaterialId());
        assertEquals(1.0, requirements.get(2).getAmount());
    }

    @Test
    void acceptsStockEqualToRequiredAmount() throws SQLException {
        int batchId = registerBatch(1);
        try (Connection connection = DriverManager.getConnection(scopedUrl, user, password);
             Statement statement = connection.createStatement()) {
            assertEquals(1, statement.executeUpdate("UPDATE material SET available = 2 WHERE id = 1"));
        }

        MaterialCheck result = store.execute(service -> service.checkMaterials(service.calculateRequirements(service.findBatch(batchId))));

        assertTrue(result.isReady());
        assertEquals(0.0, result.getItems().get(0).getDeficit());
    }

    @Test
    void selectsEquipmentForBothRequiredTypes() throws SQLException {
        int batchId = registerBatch(1);
        EquipmentSelection result = store.execute(service -> service.selectEquipment(Arrays.asList("Литьё", "Сборка"), batchId));

        assertTrue(result.isReady());
        assertEquals(Arrays.asList(1, 2), result.getSelected());
    }

    @Test
    void doesNotSelectSameMachineTwice() throws SQLException {
        int batchId = registerBatch(1);
        EquipmentSelection result = store.execute(service -> service.selectEquipment(Arrays.asList("Литьё", "Литьё"), batchId));

        assertFalse(result.isReady());
        assertEquals(Collections.singletonList(1), result.getSelected());
    }

    @Test
    void blocksLaunchAfterLatestNegativeProtocol() throws SQLException {
        int batchId = registerBatch(1);
        assignEquipmentAndSaveNegativeControl(batchId);

        assertThrows(IllegalArgumentException.class, () -> store.execute(service -> {
            service.recordBatchLaunch(batchId, LAUNCH_TIME);
            return null;
        }));
        assertEquals("Подготовка", store.execute(service -> service.findBatch(batchId).getStatus()));
    }

    @Test
    void persistsDelayAndReleasesEquipment() throws SQLException {
        int batchId = registerBatch(1);
        assignEquipmentAndSaveNegativeControl(batchId);
        assertEquals(2, queryCount("SELECT count(*) FROM batch_equipment WHERE batch_id = " + batchId));

        store.execute(service -> {
            service.recordDelay(batchId, 3, LAUNCH_TIME, "Контроль не пройден", "2026-11-04");
            return null;
        });

        Batch saved = store.execute(service -> service.findBatch(batchId));
        assertEquals("Перенесена", saved.getStatus());
        assertEquals("2026-11-04", saved.getPlannedDate());
        assertEquals(0, queryCount("SELECT count(*) FROM batch_equipment WHERE batch_id = " + batchId));
        assertEquals(1, queryCount("SELECT count(*) FROM delay WHERE batch_id = " + batchId));
    }

    @Test
    void readsSuccessfulLaunchAfterReconnect() throws SQLException {
        int batchId = registerBatch(1);
        store.execute(service -> {
            service.assignEquipment(batchId, Arrays.asList(1, 2));
            service.addControlProtocol(batchId, 3, "2026-11-03T09:30", "Соответствует", "");
            service.recordBatchLaunch(batchId, LAUNCH_TIME);
            return null;
        });

        JdbcProductionStore reopenedStore = new JdbcProductionStore(scopedUrl, user, password);
        Batch saved = reopenedStore.execute(service -> service.findBatch(batchId));
        assertEquals("Запущена", saved.getStatus());
        assertEquals(1, queryCount("SELECT count(*) FROM batch WHERE launch_date IS NOT NULL AND id = " + batchId));
        assertEquals(1, queryCount("SELECT count(*) FROM control_protocol WHERE batch_id = " + batchId));
    }

    @Test
    void rollsBackBothInsertsWhenDatabaseConstraintFails() throws SQLException {
        long before = queryCount("SELECT count(*) FROM batch");

        SQLException error = assertThrows(SQLException.class, () -> store.execute(service -> {
            service.registerBatch(1, 1, PLANNED_DATE, 1);
            Batch invalid = service.registerBatch(1, 1, PLANNED_DATE, 1);
            invalid.setStatus("недопустимый статус");
            return null;
        }));

        assertEquals("23514", error.getSQLState());
        assertEquals(before, queryCount("SELECT count(*) FROM batch"));
    }

    @Test
    void rejectsUnknownBatchAndEmptyInputs() throws SQLException {
        int batchId = registerBatch(1);

        assertThrows(IllegalArgumentException.class, () -> store.execute(service -> service.findBatch(9999)));
        assertThrows(IllegalArgumentException.class, () -> store.execute(service -> service.checkMaterials(Collections.emptyList())));
        assertThrows(IllegalArgumentException.class, () -> store.execute(service -> service.selectEquipment(Collections.emptyList(), batchId)));
    }

    @Test
    void rejectsInvalidChangesAndPreservesBatchState() throws SQLException {
        int batchId = registerBatch(1);

        assertThrows(IllegalArgumentException.class, () -> store.execute(service -> {
            service.assignEquipment(batchId, Arrays.asList(1, 1));
            return null;
        }));
        assertThrows(IllegalArgumentException.class, () -> store.execute(service -> {
            service.addControlProtocol(batchId, 3, "2026-11-03T09:30", "ошибка", "");
            return null;
        }));
        assertThrows(IllegalArgumentException.class, () -> store.execute(service -> {
            service.recordBatchLaunch(batchId, LAUNCH_TIME);
            return null;
        }));
        assertThrows(IllegalArgumentException.class, () -> store.execute(service -> {
            service.recordDelay(batchId, 3, LAUNCH_TIME, "Причина", PLANNED_DATE);
            return null;
        }));

        assertEquals("Подготовка", store.execute(service -> service.findBatch(batchId).getStatus()));
        assertEquals(0, queryCount("SELECT count(*) FROM batch_equipment WHERE batch_id = " + batchId));
        assertEquals(0, queryCount("SELECT count(*) FROM control_protocol WHERE batch_id = " + batchId));
        assertEquals(0, queryCount("SELECT count(*) FROM delay WHERE batch_id = " + batchId));
    }

    private int registerBatch(int quantity) throws SQLException {
        return store.execute(service -> service.registerBatch(1, quantity, PLANNED_DATE, 1).getId());
    }

    private void assignEquipmentAndSaveNegativeControl(int batchId) throws SQLException {
        store.execute(service -> {
            service.assignEquipment(batchId, Arrays.asList(1, 2));
            service.addControlProtocol(batchId, 3, "2026-11-03T09:30:00", "Соответствует", "");
            service.addControlProtocol(batchId, 3, "2026-11-03T09:30", "Не соответствует", "");
            return null;
        });
    }

    private long queryCount(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(scopedUrl, user, password);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getLong(1);
        }
    }

    private static String readSql(String path) throws IOException {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }
}
