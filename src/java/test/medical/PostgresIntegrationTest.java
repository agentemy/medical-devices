package medical;

import medical.db.JdbcProductionStore;
import medical.model.Batch;
import medical.service.MaterialCheck;
import medical.service.Requirement;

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

/** Создаёт отдельную временную схему; данные существующих схем не меняет. */
public final class PostgresIntegrationTest {
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    private static void rejects(Runnable action) { try { action.run(); throw new AssertionError("Ожидался отказ"); } catch (IllegalArgumentException expected) { } }
    private static void rejectsInStore(JdbcProductionStore store, JdbcProductionStore.Operation<?> action) throws SQLException {
        try { store.execute(action); throw new AssertionError("Ожидался отказ операции"); }
        catch (IllegalArgumentException expected) { }
    }
    private static long count(Connection c, String table) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT count(*) FROM " + table)) { r.next(); return r.getLong(1); }
    }
    public static void main(String[] args) throws Exception {
        String url=System.getenv("MEDICAL_DB_URL"), user=System.getenv("MEDICAL_DB_USER"), password=System.getenv("MEDICAL_DB_PASSWORD");
        if (url == null || user == null || password == null) throw new IllegalArgumentException("Укажите MEDICAL_DB_URL, MEDICAL_DB_USER и MEDICAL_DB_PASSWORD");
        String schema="kt4_test_" + Long.toHexString(System.nanoTime());
        String scopedUrl=url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        try (Connection admin=DriverManager.getConnection(url,user,password); Statement s=admin.createStatement()) {
            s.execute("CREATE SCHEMA " + schema);
        }
        try {
            try (Connection c=DriverManager.getConnection(scopedUrl,user,password); Statement s=c.createStatement()) {
                s.execute(new String(Files.readAllBytes(Paths.get("db/schema.sql")), StandardCharsets.UTF_8));
                s.execute(new String(Files.readAllBytes(Paths.get("db/seed.sql")), StandardCharsets.UTF_8));
                check(count(c,"product")==2 && count(c,"material")==3 && count(c,"batch")==1, "Загрузка начальных данных");
            }
            JdbcProductionStore store=new JdbcProductionStore(scopedUrl,user,password);
            rejects(() -> { try { store.execute(s -> s.registerBatch(1,0,"2026-11-03",1)); } catch (SQLException e) { throw new RuntimeException(e); } });
            int batchId=store.execute(s -> s.registerBatch(1,1,"2026-11-03",1).getId());
            check(batchId==2, "Регистрация партии");
            List<Requirement> requirements=store.execute(s -> s.calculateRequirements(s.findBatch(batchId)));
            check(requirements.size()==3 && requirements.get(0).getAmount()==2 && requirements.get(1).getAmount()==1, "Алгоритм расчёта на границе: 1 изделие");
            try (Connection c=DriverManager.getConnection(scopedUrl,user,password); Statement s=c.createStatement()) { s.execute("UPDATE material SET available=2 WHERE id=1"); }
            MaterialCheck exact=store.execute(s -> s.checkMaterials(s.calculateRequirements(s.findBatch(batchId))));
            check(exact.isReady() && exact.getItems().get(0).getDeficit()==0, "Остаток равен потребности");
            check(store.execute(s -> s.selectEquipment(Arrays.asList("Литьё","Сборка"),batchId).getSelected()).equals(Arrays.asList(1,2)), "Алгоритм подбора оборудования");
            check(!store.execute(s -> s.selectEquipment(Arrays.asList("Литьё","Литьё"),batchId).isReady()), "Одну единицу нельзя подобрать дважды");
            rejectsInStore(store, s -> s.findBatch(9999));
            rejectsInStore(store, s -> s.checkMaterials(Collections.<Requirement>emptyList()));
            rejectsInStore(store, s -> s.selectEquipment(Collections.<String>emptyList(),batchId));
            rejectsInStore(store, s -> { s.assignEquipment(batchId,Arrays.asList(1,1)); return null; });
            check(store.execute(s -> s.assignmentsFor(batchId).isEmpty()), "Дублирующее назначение не сохранилось");
            rejectsInStore(store, s -> { s.addControlProtocol(batchId,3,"2026-11-03T09:30","ошибка",""); return null; });
            rejectsInStore(store, s -> { s.recordBatchLaunch(batchId,"2026-11-03T10:00"); return null; });
            rejectsInStore(store, s -> { s.recordDelay(batchId,3,"2026-11-03T10:00","Причина","2026-11-03"); return null; });
            check(store.execute(s -> s.findBatch(batchId).getStatus()).equals("Подготовка"), "Ошибочные операции не изменили партию");
            store.execute(s -> { s.assignEquipment(batchId,Arrays.asList(1,2)); return null; });
            store.execute(s -> { s.addControlProtocol(batchId,3,"2026-11-03T09:30:00","Соответствует",""); return null; });
            store.execute(s -> { s.addControlProtocol(batchId,3,"2026-11-03T09:30","Не соответствует",""); return null; });
            rejects(() -> { try { store.execute(s -> {s.recordBatchLaunch(batchId,"2026-11-03T10:00:00"); return null;}); } catch (SQLException e) {throw new RuntimeException(e);} });
            check(store.execute(s -> s.findBatch(batchId).getStatus()).equals("Подготовка"), "Отрицательный последний протокол блокирует запуск");
            store.execute(s -> { s.recordDelay(batchId,3,"2026-11-03T10:00:00","Контроль не пройден","2026-11-04"); return null; });
            check(store.execute(s -> s.findBatch(batchId).getStatus()).equals("Перенесена"), "Перенос сохранён");
            check(store.execute(s -> s.assignmentsFor(batchId).isEmpty()), "При переносе назначения удалены");
            int ready=store.execute(s -> s.registerBatch(1,1,"2026-11-03",1).getId());
            store.execute(s -> { s.assignEquipment(ready,Arrays.asList(1,2)); s.addControlProtocol(ready,3,"2026-11-03T09:30","Соответствует",""); s.recordBatchLaunch(ready,"2026-11-03T10:00"); return null; });
            JdbcProductionStore restarted=new JdbcProductionStore(scopedUrl,user,password);
            check(restarted.execute(s -> s.findBatch(ready).getStatus()).equals("Запущена"), "Статус сохранился после нового подключения");
            long before;
            try (Connection c=DriverManager.getConnection(scopedUrl,user,password)) { before=count(c,"batch"); }
            try {
                store.execute(s -> { s.registerBatch(1,1,"2026-11-03",1); Batch invalid=s.registerBatch(1,1,"2026-11-03",1); invalid.setStatus("недопустимый статус"); return null; });
                throw new AssertionError("Ожидалась ошибка ограничения БД");
            } catch (SQLException expected) { check("23514".equals(expected.getSQLState()), "Ожидался CHECK"); }
            try (Connection c=DriverManager.getConnection(scopedUrl,user,password)) { check(count(c,"batch")==before, "Откат всех изменений при ошибке БД"); }
            System.out.println("PASS: схема и данные, границы, оба алгоритма, ошибки, контроль, запуск, перенос и откат транзакции");
        } finally {
            try (Connection admin=DriverManager.getConnection(url,user,password); Statement s=admin.createStatement()) { s.execute("DROP SCHEMA " + schema + " CASCADE"); }
        }
    }
}
