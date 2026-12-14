-- Демонстрационные данные из src/demo_data.json. Запускать после schema.sql на пустых таблицах.
BEGIN;
INSERT INTO product (id, name, syringe_volume_ml) VALUES
    (1, 'Шприц одноразовый 5 мл', 5), (2, 'Шприц одноразовый 10 мл', 10);
INSERT INTO material (id, name, unit, available) VALUES
    (1, 'Полипропилен', 'г', 5000), (2, 'Игла', 'шт.', 1500),
    (3, 'Индивидуальная упаковка', 'шт.', 2000);
INSERT INTO specification (product_id, material_id, rate) VALUES
    (1, 1, 2), (1, 2, 1), (1, 3, 1), (2, 1, 3);
INSERT INTO equipment (id, inventory_number, name, equipment_type, condition) VALUES
    (1, 'Л-001', 'Литьевая установка №1', 'Литьё', 'Исправно'),
    (2, 'С-001', 'Сборочная установка №1', 'Сборка', 'Исправно'),
    (3, 'Л-002', 'Литьевая установка №2', 'Литьё', 'На ремонте');
INSERT INTO employee (id, full_name, position, department) VALUES
    (1, 'Иванов Иван Иванович', 'Начальник производства', 'Производство'),
    (2, 'Петров Пётр Петрович', 'Кладовщик', 'Склад'),
    (3, 'Сидорова Анна Сергеевна', 'Контролёр', 'Отдел контроля качества');
INSERT INTO batch (id, product_id, quantity, planned_date, launch_date, number, status, employee_id) VALUES
    (1, 2, 500, '2026-11-01', '2026-11-01 10:00:00', 'П-0001', 'Завершена', 1);
INSERT INTO batch_equipment (batch_id, equipment_id) VALUES (1, 1);
INSERT INTO control_protocol (id, number, batch_id, employee_id, checked_at, result, remarks) VALUES
    (1, 'К-0001', 1, 3, '2026-11-01 09:00:00', 'Соответствует', '');
SELECT setval(pg_get_serial_sequence('product', 'id'), (SELECT max(id) FROM product));
SELECT setval(pg_get_serial_sequence('material', 'id'), (SELECT max(id) FROM material));
SELECT setval(pg_get_serial_sequence('equipment', 'id'), (SELECT max(id) FROM equipment));
SELECT setval(pg_get_serial_sequence('employee', 'id'), (SELECT max(id) FROM employee));
SELECT setval(pg_get_serial_sequence('batch', 'id'), (SELECT max(id) FROM batch));
SELECT setval(pg_get_serial_sequence('control_protocol', 'id'), (SELECT max(id) FROM control_protocol));
COMMIT;
