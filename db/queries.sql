-- Текущее состояние партий и их назначений.
SELECT b.id, b.number, p.name AS product, b.quantity, b.planned_date, b.launch_date, b.status
FROM batch b JOIN product p ON p.id = b.product_id ORDER BY b.id;
SELECT be.batch_id, e.inventory_number, e.name, e.equipment_type
FROM batch_equipment be JOIN equipment e ON e.id = be.equipment_id ORDER BY be.batch_id, e.id;
-- Потребности каждой партии и наличие материалов без изменения остатков.
SELECT b.number, m.name, b.quantity * s.rate AS required, m.available,
       greatest(b.quantity * s.rate - m.available, 0) AS deficit, m.unit
FROM batch b JOIN specification s ON s.product_id = b.product_id
JOIN material m ON m.id = s.material_id ORDER BY b.id, m.id;
-- Последний протокол определяется датой и ID при совпадающем времени.
SELECT DISTINCT ON (batch_id) batch_id, number, checked_at, result
FROM control_protocol ORDER BY batch_id, checked_at DESC, id DESC;
SELECT batch_id, recorded_at, reason, previous_date, new_date FROM delay ORDER BY id;
