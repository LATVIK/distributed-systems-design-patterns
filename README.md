# Payment Platform — Від модульного моноліту до подієвої сервісної архітектури (ЛР № 1 – ПР № 5)

Навчальна платіжна платформа на **Java 21**, **Spring Boot 3.4.5**, **Spring Modulith 1.3.5**, **ArchUnit 1.4.1**, **PostgreSQL 16**, **Flyway**, **Apache Kafka 4.0.0 (KRaft)**, **Debezium Connect 3.0.0.Final** та **Testcontainers 1.21.4**.

- Звіт ЛР № 1 (шаровий моноліт → модульний моноліт): [`REPORT.md`](REPORT.md)
- Звіт ЛР № 2 (декомпозиція, Strangler Fig, Branch by Abstraction, C4, ADR-4..7): [`REPORT_LR2.md`](REPORT_LR2.md)
- Опис архітектури за **ISO/IEC/IEEE 42010:2022**: [`docs/architecture/AD.md`](docs/architecture/AD.md)
- Оновлені рішення ПР № 5 (Kafka, `paymentId`, Transactional Outbox / CDC): [`ADR-008`](docs/adr/ADR-008-kafka-instead-of-http-event-feed.md), [`ADR-009`](docs/adr/ADR-009-partition-key-payment-id.md), [`ADR-010`](docs/adr/ADR-010-transactional-outbox-with-polling-publisher.md)

## Структура проєкту

```text
.
├── pom.xml                       # Батьківський Maven POM (без спільного shared-domain.jar)
├── docker-compose.yml            # postgres (wal_level=logical), kafka (KRaft), kafka-ui, kafka-connect (profile: cdc),
│                                 # payments-app, reporting-service, ledger-service
├── infra/
│   ├── postgres/init.sql         # БД payments_db, reporting_db, ledger_db + REVOKE CONNECT FROM PUBLIC
│   └── debezium/                 # Бонус ПР № 5 (CDC): outbox-connector.json + register-connector.sh
├── contracts/payment-events/     # Published Language (v1-payment-completed.json, v1-payment-refunded.json)
├── payments-app/                 # :8080 — payments (+ payments.outbox), fraud, provider ACL, notifications,
│                                 # facade (/api/reports/**), HttpLedgerClient, OutboxWriter, OutboxRelay
├── reporting-service/            # :8081 — @KafkaListener (group=reporting, ack-mode=record), DLT,
│                                 # ідемпотентний StatsProjector (processed_events, daily_merchant_stats)
├── ledger-service/               # :8082 — подвійний запис (DEBIT == CREDIT), ідемпотентність (ux_ledger_idem), баланси
├── system-tests/                 # SystemIT — наскрізні тести проти docker-compose на localhost:8080
└── docs/
    ├── architecture/AD.md        # Architecture Description (ISO/IEC/IEEE 42010:2022)
    ├── c4/workspace.dsl          # Єдина модель C4 (L1, L2, Dynamic, Deployment) + export/*.svg (оновлено для ПР № 5)
    ├── adr/                      # ADR-001..ADR-010
    └── diagrams/                 # Spring Modulith, Context Map (lab2-context-map.puml) та 2-річна схема
```

## Вимоги

- **JDK 21+**
- **Docker + Docker Compose** (для PostgreSQL 16, Kafka 4.0.0, Debezium Connect, Testcontainers, `SystemIT` та Structurizr)

> **Примітка для Rootless Docker (Linux):** якщо Docker-демон працює у rootless-режимі, перед Maven-командами вказуйте `export DOCKER_HOST="unix:///run/user/$(id -u)/docker.sock"`. Для сумісності з rootless POSIX ACL контейнерам `kafka`, `kafka-ui` і `kafka-connect` у `docker-compose.yml` задано `user: "0:0"`.

## 1. Запуск усіх тестів (`./mvnw clean verify`)

Команда збирає всі сервіси (`payments-app`, `reporting-service`, `ledger-service`), запускає модульні, архітектурні (`ModularityTests`, `ArchitectureRules`), інтеграційні та контрактні тести (`OutboxAtomicityIT`, `OutboxRelayIT`, `ReportingIdempotencyIT`, `PoisonMessageIT`, `LedgerIdempotencyIT`) і наскрізний стек у `SystemIT` (**67 тестів**: `48 + 6 + 4 + 9`):

```bash
# Режим за замовчуванням: ledger.mode=remote, events.mode=outbox, events.relay=polling
./mvnw clean verify

# Перевірка відкату за шаблоном Branch by Abstraction (ledger.mode=local)
LEDGER_MODE=local ./mvnw verify
```

## 2. Запуск системи через Docker Compose

### Базовий режим (ПР № 5: `Transactional Outbox` + `Polling Publisher`)

```bash
# 1. Зібрати JAR-артефакти сервісів
./mvnw -q package -DskipTests

# 2. Підняти PostgreSQL, Apache Kafka (:9092 / :19092), Kafka UI (:8090) та всі 3 сервіси
docker compose up -d --build
```

### Бонусний режим CDC (Частина F: `Debezium` Transaction Log Tailing)

```bash
# Запустити стек із профілем cdc (вимикає OutboxRelay у payments-app і піднімає kafka-connect :8083)
EVENTS_RELAY=debezium docker compose --profile cdc up -d --build

# Зареєструвати Debezium PostgreSQL Outbox Event Router конектор
./infra/debezium/register-connector.sh
```

Швидка перевірка зовнішнього API на `:8080` (усі клієнти працюють виключно з `payments-app`):

```bash
# Створити платіж
curl -s -X POST http://localhost:8080/api/payments \
  -H 'Content-Type: application/json' \
  -d '{"merchantId":"m-1","amountMinor":2500,"currency":"UAH","cardToken":"tok_ok"}'

# Перевірити баланс мерчанта (sync через ledger-service)
curl -s "http://localhost:8080/api/merchants/m-1/balance?currency=UAH"

# Перевірити денну статистику (async через Kafka payments.events + фасад Strangler Fig)
curl -s "http://localhost:8080/api/reports/daily?merchantId=m-1&date=$(date -u +%F)"
```

Корисні перевірки Kafka (топіки `payments.events` / `payments.events.DLT`, `consumer lag`) та БД:

```bash
# Переглянути топіки та поточний lag групи reporting
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group reporting
docker compose exec kafka /opt/kafka/bin/kafka-get-offsets.sh --bootstrap-server localhost:9092 --topic payments.events

# Kafka UI доступний на http://localhost:8090
```

Перевірка ізоляції **Database-per-Service** на рівні PostgreSQL (`REVOKE CONNECT ... FROM PUBLIC`):

```bash
# Має завершитися помилкою: FATAL: permission denied for database "payments_db"
docker compose exec -T postgres psql -U reporting -d payments_db -c '\dt'
```

Перевірка звірки (reconciliation) між `payments_db` та `ledger_db`:

```bash
docker compose exec -T postgres psql -U payments -d payments_db -Atc \
  "select id from payments.payments where status in ('COMPLETED','REFUNDED') order by 1" > /tmp/p.txt
docker compose exec -T postgres psql -U ledger -d ledger_db -Atc \
  "select distinct payment_id from ledger_entries order by 1" > /tmp/l.txt
comm -3 /tmp/p.txt /tmp/l.txt
```

Зупинка та очищення томів після завершення:

```bash
docker compose --profile cdc down -v
```

## 3. Перегляд та валідація C4-моделі (`Structurizr`)

Єдина модель C4 знаходиться у [`docs/c4/workspace.dsl`](docs/c4/workspace.dsl), а оновлені для ПР № 5 векторні діаграми — у [`docs/c4/export/`](docs/c4/export/).

```bash
# Інтерактивний перегляд у браузері на http://localhost:8089
docker run --rm -p 8089:8080 -v "$PWD/docs/c4:/usr/local/structurizr" structurizr/lite

# Валідація моделі через Structurizr CLI
docker run --rm -v "$PWD/docs/c4:/usr/local/structurizr" structurizr/structurizr validate -w /usr/local/structurizr/workspace.dsl
```

## Ключові артефакти документації

- [`docs/adr/`](docs/adr/) — `ADR-001`..`ADR-010` (`ADR-008..010` для ПР № 5: Kafka, `paymentId`, Transactional Outbox / CDC)
- [`docs/c4/workspace.dsl`](docs/c4/workspace.dsl) та [`docs/c4/export/`](docs/c4/export/) — єдина модель C4 (`L1`, `L2`, `Dynamic`, `Deployment`) і SVG-діаграми після ПР № 5
- [`docs/architecture/AD.md`](docs/architecture/AD.md) — Architecture Description за стандартом ISO/IEC/IEEE 42010:2022 (базовий документ ЛР № 2)
- [`REPORT_LR2.md`](REPORT_LR2.md) — фінальний звіт ЛР № 2 з експериментами B5, C3, C4 та відповідями на 13 контрольних питань
- [`REPORT.md`](REPORT.md) — звіт ЛР № 1
- [`docs/diagrams/`](docs/diagrams/) — `lab2-context-map.puml`, `lab2-target-2years.puml` та діаграми модулів Spring Modulith
