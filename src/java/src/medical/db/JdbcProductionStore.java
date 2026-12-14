package medical.db;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import medical.model.Batch;
import medical.model.BatchEquipment;
import medical.model.ControlProtocol;
import medical.model.Delay;
import medical.service.ProductionData;
import medical.service.ProductionService;

import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

/** JDBC-адаптер к операциям КТ3. Каждая операция выполняется в одной транзакции. */
public final class JdbcProductionStore {
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();
    private final String url;
    private final String user;
    private final String password;

    public JdbcProductionStore(String url, String user, String password) {
        this.url = url;
        this.user = user;
        this.password = password;
    }

    @FunctionalInterface
    public interface Operation<T> { T run(ProductionService service); }

    public <T> T execute(Operation<T> operation) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            connection.setAutoCommit(false);
            try {
                // КТ3 выбирает идентификатор по максимуму и проверяет занятость в памяти.
                // Блокировки сериализуют конкурирующие изменения до завершения транзакции.
                try (Statement statement = connection.createStatement()) {
                    statement.execute("LOCK TABLE product, material, specification, equipment, employee, batch, "
                            + "batch_equipment, delay, control_protocol IN SHARE ROW EXCLUSIVE MODE");
                }
                ProductionData data = load(connection);
                ProductionData before = GSON.fromJson(GSON.toJson(data), ProductionData.class);
                T result = operation.run(new ProductionService(data));
                saveChanges(connection, before, data);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try { connection.rollback(); } catch (SQLException rollbackError) { e.addSuppressed(rollbackError); }
                throw e;
            }
        }
    }

    private static ProductionData load(Connection c) throws SQLException {
        JsonObject json = new JsonObject();
        add(c, json, "products", "product", "id", "'id_изделия',id,'название',name,'объём_шприца',syringe_volume_ml");
        add(c, json, "materials", "material", "id", "'id_материала',id,'название',name,'единица_измерения',unit,'доступное_количество',available");
        add(c, json, "specifications", "specification", "product_id, material_id", "'id_изделия',product_id,'id_материала',material_id,'норма_расхода_на_изделие',rate");
        add(c, json, "equipment", "equipment", "id", "'id_оборудования',id,'инвентарный_номер',inventory_number,'название',name,'тип',equipment_type,'состояние',condition");
        add(c, json, "employees", "employee", "id", "'id_сотрудника',id,'ФИО',full_name,'должность',position,'подразделение',department");
        add(c, json, "batches", "batch", "id", "'id_партии',id,'id_изделия',product_id,'количество_изделий',quantity,'плановая_дата_запуска',planned_date,'фактическая_дата_запуска',launch_date,'номер_партии',number,'статус',status,'id_сотрудника',employee_id");
        add(c, json, "batch_equipment", "batch_equipment", "batch_id, equipment_id", "'id_партии',batch_id,'id_оборудования',equipment_id");
        add(c, json, "delays", "delay", "id", "'id_переноса',id,'id_партии',batch_id,'id_сотрудника',employee_id,'дата_фиксации',recorded_at,'причина',reason,'прежняя_дата_запуска',previous_date,'новая_дата_запуска',new_date");
        add(c, json, "control_protocols", "control_protocol", "id", "'id_протокола',id,'номер_протокола',number,'id_партии',batch_id,'id_сотрудника',employee_id,'дата_проверки',checked_at,'результат',result,'замечания',remarks");
        return GSON.fromJson(json, ProductionData.class);
    }

    private static void add(Connection c, JsonObject result, String key, String table, String order, String fields) throws SQLException {
        // Имена таблиц и полей задаются только константами выше, пользовательский ввод не подставляется.
        String sql = "SELECT COALESCE(jsonb_agg(jsonb_build_object(" + fields + ") ORDER BY " + order + "), '[]'::jsonb) FROM " + table;
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next(); result.add(key, JsonParser.parseString(rs.getString(1)));
        }
    }

    private static void saveChanges(Connection c, ProductionData before, ProductionData after) throws SQLException {
        Set<Integer> oldBatches = new HashSet<Integer>();
        for (Batch b : before.batches()) oldBatches.add(b.getId());
        for (Batch b : after.batches()) {
            if (!oldBatches.contains(b.getId())) {
                try (PreparedStatement p = c.prepareStatement("INSERT INTO batch (id,product_id,quantity,planned_date,launch_date,number,status,employee_id) VALUES (?,?,?,?,?,?,?,?)")) {
                    p.setInt(1,b.getId()); p.setInt(2,b.getProductId()); p.setInt(3,b.getQuantity());
                    p.setDate(4,Date.valueOf(b.getPlannedDate())); p.setTimestamp(5,timestamp(b.getLaunchDate()));
                    p.setString(6,b.getNumber()); p.setString(7,b.getStatus()); p.setInt(8,b.getEmployeeId()); p.executeUpdate();
                }
            } else {
                try (PreparedStatement p = c.prepareStatement("UPDATE batch SET planned_date=?, launch_date=?, status=? WHERE id=? AND (planned_date IS DISTINCT FROM ? OR launch_date IS DISTINCT FROM ? OR status IS DISTINCT FROM ?)") ) {
                    Date date=Date.valueOf(b.getPlannedDate()); Timestamp time=timestamp(b.getLaunchDate());
                    p.setDate(1,date); p.setTimestamp(2,time); p.setString(3,b.getStatus()); p.setInt(4,b.getId());
                    p.setDate(5,date); p.setTimestamp(6,time); p.setString(7,b.getStatus()); p.executeUpdate();
                }
            }
        }
        Set<String> oldAssignments = new HashSet<String>();
        Set<String> newAssignments = new HashSet<String>();
        for (BatchEquipment a : before.assignments()) oldAssignments.add(key(a));
        for (BatchEquipment a : after.assignments()) newAssignments.add(key(a));
        for (BatchEquipment a : before.assignments()) if (!newAssignments.contains(key(a))) {
            try (PreparedStatement p = c.prepareStatement("DELETE FROM batch_equipment WHERE batch_id=? AND equipment_id=?")) {
                p.setInt(1,a.getBatchId()); p.setInt(2,a.getEquipmentId()); p.executeUpdate();
            }
        }
        for (BatchEquipment a : after.assignments()) if (!oldAssignments.contains(key(a))) {
            try (PreparedStatement p = c.prepareStatement("INSERT INTO batch_equipment(batch_id,equipment_id) VALUES (?,?)")) {
                p.setInt(1,a.getBatchId()); p.setInt(2,a.getEquipmentId()); p.executeUpdate();
            }
        }
        Set<Integer> oldProtocols = new HashSet<Integer>();
        for (ControlProtocol p : before.protocols()) oldProtocols.add(p.getId());
        for (ControlProtocol p : after.protocols()) if (!oldProtocols.contains(p.getId())) {
            try (PreparedStatement s = c.prepareStatement("INSERT INTO control_protocol(id,number,batch_id,employee_id,checked_at,result,remarks) VALUES (?,?,?,?,?,?,?)")) {
                s.setInt(1,p.getId()); s.setString(2,p.getNumber()); s.setInt(3,p.getBatchId()); s.setInt(4,p.getEmployeeId());
                s.setTimestamp(5,timestamp(p.getCheckedAt())); s.setString(6,p.getResult()); s.setString(7,p.getRemarks()); s.executeUpdate();
            }
        }
        Set<Integer> oldDelays = new HashSet<Integer>();
        for (Delay d : before.delays()) oldDelays.add(d.getId());
        for (Delay d : after.delays()) if (!oldDelays.contains(d.getId())) {
            try (PreparedStatement p = c.prepareStatement("INSERT INTO delay(id,batch_id,employee_id,recorded_at,reason,previous_date,new_date) VALUES (?,?,?,?,?,?,?)")) {
                p.setInt(1,d.getId()); p.setInt(2,d.getBatchId()); p.setInt(3,d.getEmployeeId()); p.setTimestamp(4,timestamp(d.getRecordedAt()));
                p.setString(5,d.getReason()); p.setDate(6,Date.valueOf(d.getPreviousDate())); p.setDate(7,d.getNewDate() == null ? null : Date.valueOf(d.getNewDate())); p.executeUpdate();
            }
        }
        // Явные идентификаторы КТ3 должны оставаться согласованными с identity-последовательностями.
        syncSequence(c, "batch", oldBatches.size() != after.batches().size());
        syncSequence(c, "control_protocol", oldProtocols.size() != after.protocols().size());
        syncSequence(c, "delay", oldDelays.size() != after.delays().size());
    }
    private static void syncSequence(Connection c, String table, boolean changed) throws SQLException {
        if (!changed) return;
        // table — одна из трёх констант выше; nextval не участвует в откате PostgreSQL.
        try (Statement s = c.createStatement()) {
            s.execute("SELECT setval(pg_get_serial_sequence('" + table + "','id'), GREATEST((SELECT last_value FROM " + table + "_id_seq), (SELECT max(id) FROM " + table + ")), true)");
        }
    }
    private static String key(BatchEquipment a) { return a.getBatchId() + ":" + a.getEquipmentId(); }
    private static Timestamp timestamp(String value) { return value == null ? null : Timestamp.valueOf(LocalDateTime.parse(value)); }
}
