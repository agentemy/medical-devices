package medical;

import medical.db.JdbcProductionStore;
import medical.model.Batch;
import medical.service.EquipmentSelection;
import medical.service.MaterialCheck;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Консольные операции с постоянным хранением в PostgreSQL. */
public final class DatabaseMain {
    private DatabaseMain() {}
    public static void main(String[] args) {
        try {
            Map<String,String> opts = options(args);
            String op = required(opts,"op");
            String url = env("MEDICAL_DB_URL", "jdbc:postgresql://localhost:5432/medical_devices");
            String user = env("MEDICAL_DB_USER", "postgres");
            String password = System.getenv("MEDICAL_DB_PASSWORD");
            if (password == null) throw new IllegalArgumentException("Задайте переменную MEDICAL_DB_PASSWORD (допускается пустой пароль)");
            JdbcProductionStore store = new JdbcProductionStore(url, user, password);
            String output = store.execute(service -> {
                switch (op) {
                    case "register": {
                        Batch batch = service.registerBatch(integer(opts,"product"), integer(opts,"quantity"), required(opts,"date"), integer(opts,"employee"));
                        return "Создана партия: " + batch.getNumber() + " (id=" + batch.getId() + "), статус: " + batch.getStatus();
                    }
                    case "show": {
                        Batch batch = service.findBatch(integer(opts,"batch"));
                        return "Партия " + batch.getNumber() + ": " + batch.getQuantity() + " изделий, статус: " + batch.getStatus()
                                + ", план: " + batch.getPlannedDate() + ", запуск: " + batch.getLaunchDate();
                    }
                    case "materials": {
                        MaterialCheck check = service.checkMaterials(service.calculateRequirements(service.findBatch(integer(opts,"batch"))));
                        StringBuilder text = new StringBuilder();
                        for (MaterialCheck.Item item : check.getItems()) {
                            text.append(item.getName()).append(": нужно ").append(item.getRequired()).append(", доступно ")
                                    .append(item.getAvailable()).append(", дефицит ").append(item.getDeficit()).append(" ").append(item.getUnit()).append('\n');
                        }
                        return text.append("Материалы: ").append(check.isReady() ? "достаточно" : "недостаточно").toString();
                    }
                    case "equipment": {
                        EquipmentSelection selection = service.selectEquipment(split(required(opts,"types")), integer(opts,"batch"));
                        return "Подобрано оборудование: " + selection.getSelected() + "; не найдено: " + selection.getMissing();
                    }
                    case "assign": {
                        List<Integer> ids = new ArrayList<Integer>();
                        for (String id : split(required(opts,"equipment"))) ids.add(Integer.valueOf(id));
                        service.assignEquipment(integer(opts,"batch"), ids);
                        return "Оборудование назначено: " + ids;
                    }
                    case "protocol":
                        service.addControlProtocol(integer(opts,"batch"), integer(opts,"employee"), required(opts,"at"), required(opts,"result"), opts.getOrDefault("remarks", ""));
                        return "Протокол контроля сохранён";
                    case "launch":
                        service.recordBatchLaunch(integer(opts,"batch"), required(opts,"at"));
                        return "Партия запущена";
                    case "delay":
                        service.recordDelay(integer(opts,"batch"), integer(opts,"employee"), required(opts,"at"), required(opts,"reason"), opts.get("new-date"));
                        return "Перенос партии сохранён";
                    default: throw new IllegalArgumentException("Неизвестная операция: " + op);
                }
            });
            System.out.println(output);
        } catch (Exception e) {
            System.err.println("Ошибка: " + e.getMessage());
            System.exit(1);
        }
    }
    private static String env(String name, String fallback) { String value=System.getenv(name); return value == null ? fallback : value; }
    private static String required(Map<String,String> values, String name) {
        String value=values.get(name);
        if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException("Укажите --" + name);
        return value;
    }
    private static int integer(Map<String,String> values, String name) { return Integer.parseInt(required(values,name)); }
    private static List<String> split(String value) {
        List<String> parts = new ArrayList<String>();
        for (String part : value.split(",", -1)) {
            if (part.trim().isEmpty()) throw new IllegalArgumentException("Пустое значение в списке");
            parts.add(part.trim());
        }
        return parts;
    }
    private static Map<String,String> options(String[] args) {
        Map<String,String> values=new LinkedHashMap<String,String>();
        for (int i=0; i<args.length; i+=2) {
            if (!args[i].startsWith("--") || i+1>=args.length || args[i+1].startsWith("--")) throw new IllegalArgumentException("Ожидается пара --параметр значение");
            String key=args[i].substring(2);
            if (!Arrays.asList("op","product","quantity","date","employee","batch","types","equipment","at","result","remarks","reason","new-date").contains(key)) throw new IllegalArgumentException("Неизвестный параметр: --" + key);
            if (values.put(key,args[i+1]) != null) throw new IllegalArgumentException("Параметр указан повторно: --" + key);
        }
        return values;
    }
}
