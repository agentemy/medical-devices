# Производство одноразовых медицинских шприцев

Версия КТ4 использует PostgreSQL для постоянного хранения. Сохранена прежняя реализация КТ3 с JSON (`medical.Main`); операции КТ4 доступны через `medical.DatabaseMain`.

## Требования

- JDK 8 или новее (проверено: OpenJDK 21, компилятор Eclipse ECJ 3.37.0).
- PostgreSQL 18 (проверено на 18.6).
- Maven 3.8 или новее. В корневом `pom.xml` указаны Gson 2.11.0, PostgreSQL JDBC 42.7.7, JUnit Jupiter 5.11.4 и Maven Surefire 3.5.6.
- Все команды выполняются из **корня репозитория**. Кодировка файлов и консоли — UTF-8.

## Создание базы и настройка подключения

Создайте отдельную пустую базу `medical_devices` и пользователя с правом создавать в ней таблицы. Например, средствами PostgreSQL:

```bash
createdb -U postgres medical_devices
psql -U postgres -d medical_devices -v ON_ERROR_STOP=1 -f db/schema.sql
psql -U postgres -d medical_devices -v ON_ERROR_STOP=1 -f db/seed.sql
```

При использовании DBeaver подключитесь к пустой базе и выполните `db/schema.sql`, затем `db/seed.sql`. Скрипт структуры рассчитан на пустую базу, а `seed.sql` — на пустые таблицы. Для повторного прогона создайте новую тестовую базу: скрипты не удаляют существующие данные.

Укажите параметры подключения через переменные окружения, подставив свои значения. Не помещайте пароль в файлы репозитория.

Linux/macOS:

```bash
export MEDICAL_DB_URL='jdbc:postgresql://localhost:5432/medical_devices'
export MEDICAL_DB_USER='postgres'
read -rs -p 'Пароль PostgreSQL: ' MEDICAL_DB_PASSWORD; echo
export MEDICAL_DB_PASSWORD
```

Windows PowerShell:

```powershell
$env:MEDICAL_DB_URL = 'jdbc:postgresql://localhost:5432/medical_devices'
$env:MEDICAL_DB_USER = 'postgres'
$env:MEDICAL_DB_PASSWORD = Read-Host 'Пароль PostgreSQL'
```

Если сервер настроен на локальный доступ без пароля, переменную `MEDICAL_DB_PASSWORD` можно задать пустой строкой. Значения по умолчанию для URL и пользователя — как в примере; переменная пароля должна быть задана явно.

## Сборка и запуск

```bash
mvn -q compile
```

Запуск выполняет одну операцию, сохраняет результат и завершает процесс. Пример для только что загруженных демонстрационных данных; каждую команду выполняйте из корня проекта:

```bash
mvn -q exec:java -Dexec.mainClass=medical.DatabaseMain -Dexec.args="--op register --product 1 --quantity 1000 --date 2026-11-03 --employee 1"
mvn -q exec:java -Dexec.mainClass=medical.DatabaseMain -Dexec.args="--op materials --batch 2"
mvn -q exec:java -Dexec.mainClass=medical.DatabaseMain -Dexec.args="--op equipment --batch 2 --types Литьё,Сборка"
mvn -q exec:java -Dexec.mainClass=medical.DatabaseMain -Dexec.args="--op assign --batch 2 --equipment 1,2"
mvn -q exec:java -Dexec.mainClass=medical.DatabaseMain -Dexec.args="--op protocol --batch 2 --employee 3 --at 2026-11-03T09:30:00 --result Соответствует"
mvn -q exec:java -Dexec.mainClass=medical.DatabaseMain -Dexec.args="--op launch --batch 2 --at 2026-11-03T10:00:00"
mvn -q exec:java -Dexec.mainClass=medical.DatabaseMain -Dexec.args="--op show --batch 2"
```

Ожидаемый результат последней команды: партия `П-0002`, 1000 изделий, статус `Запущена`. При расчёте для полипропилена требуется 2000 г, доступно 5000 г; подбирается оборудование `[1, 2]`. После завершения и повторного запуска программы состояние сохраняется в БД. Номера ID в примере относятся к первоначальному `seed.sql`.

Перенос партии с датой позже плановой:

```bash
mvn -q exec:java -Dexec.mainClass=medical.DatabaseMain -Dexec.args="--op delay --batch 2 --employee 3 --at 2026-11-03T10:00:00 --reason Нехватка --new-date 2026-11-04"
```

Перенос уже запущенной партии запрещён. При `--op protocol` допустимы результаты `Соответствует` и `Не соответствует`; значения с пробелами при передаче через `exec.args` заключайте во внутренние кавычки. Для проверки таблиц выполните `db/queries.sql`, например `psql -U postgres -d medical_devices -f db/queries.sql`.

### Поведение КТ3 с JSON

```bash
mvn -q exec:java -Dexec.mainClass=medical.Main -Dexec.args="--scenario ready"
```

Сценарии `ready`, `shortage`, `busy`, `quality_rejected` используют `src/demo_data.json`. Запись через `--save` требует отдельного пути, чтобы не перезаписать входной файл.

## Тестирование

Модульные тесты [ProductionServiceTest](test/medical/ProductionServiceTest.java) заново загружают `src/demo_data.json` перед каждым сценарием. Запуск без PostgreSQL:

```bash
mvn -Dtest=ProductionServiceTest test
```

Для полного прогона задайте `MEDICAL_DB_URL`, `MEDICAL_DB_USER` и `MEDICAL_DB_PASSWORD` по инструкции выше. Пользователю нужны права `CREATE` в указанной базе. Тесты [PostgresIntegrationTest](test/medical/PostgresIntegrationTest.java) перед каждым сценарием создают отдельную схему `kt4_test_<id>`, загружают `db/schema.sql` и `db/seed.sql`, а после сценария удаляют эту схему. Скрипты вручную для тестов запускать не требуется.

```bash
mvn test
```

Ожидаемый результат полного прогона — 21 тест, 0 ошибок, 0 падений, 0 пропусков. Без параметров подключения Maven выполняет 8 модульных тестов и помечает 13 интеграционных как пропущенные. Отчёты Surefire сохраняются в `target/surefire-reports/`. Исходные данные и результаты проверок приведены в [протоколе тестирования](../../tests/test_cases.md).

## Устройство и ограничения

`medical.DatabaseMain` обрабатывает аргументы, `medical.service.ProductionService` выполняет бизнес-правила КТ3, `medical.db.JdbcProductionStore` читает записи через JDBC и сохраняет изменения. Ввод не включается в SQL как текст: изменяющие запросы параметризованы. Операция работает в транзакции; при ошибке выполняется откат. Для сохранения поведения КТ3 на время операции таблицы блокируются, а справочники и партии загружаются в память. Это простой учебный вариант, подходящий для небольшого объёма данных, но не для высокой параллельной нагрузки. Неизменные справочники не записываются обратно. Материалы не резервируются и не списываются, как и в КТ3.

Физическая модель — `models/er_physical.drawio` и `models/er_physical.png`; SQL является источником истины для `CHECK`, индексов и правил удаления. `batch_equipment` и `specification` разрешают связи M:N; связанные с партиями назначения удаляются каскадно, история контроля и переносов защищена `RESTRICT`.
