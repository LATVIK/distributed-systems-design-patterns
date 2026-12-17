# Payment Platform — Від модульного моноліту до сервісів (ЛР № 1 – ЛР № 2)

Навчальна платіжна платформа на **Java 21**, **Spring Boot 3.4.5**, **Spring Modulith 1.3.5**, **ArchUnit 1.4.1**, **PostgreSQL 16**, **Flyway** та **Testcontainers 1.21.4**.

- Повний звіт ЛР № 1 (шаровий моноліт → модульний моноліт): [`REPORT.md`](REPORT.md)
- Повний звіт ЛР № 2 (декомпозиція, Strangler Fig, Branch by Abstraction, C4, ADR-4..7): [`REPORT_LR2.md`](REPORT_LR2.md)
- Опис архітектури за **ISO/IEC/IEEE 42010:2022**: [`docs/architecture/AD.md`](docs/architecture/AD.md)

## Структура проєкту

```text
.
├── pom.xml                       # Батьківський Maven POM (без спільного shared-domain.jar)
├── docker-compose.yml            # postgres (3 БД) + payments-app + reporting-service + ledger-service
├── infra/postgres/init.sql       # БД payments_db, reporting_db, ledger_db + REVOKE CONNECT FROM PUBLIC
├── contracts/payment-events/     # Published Language (v1-payment-completed.json, v1-payment-refunded.json)
├── payments-app/                 # :8080 — payments, fraud, provider ACL, notifications, facade, HttpLedgerClient
├── reporting-service/            # :8081 — опитування event feed, daily_merchant_stats, consumer_offset, processed_events
├── ledger-service/               # :8082 — подвійний запис (DEBIT == CREDIT), ідемпотентність (ux_ledger_idem), баланси
├── system-tests/                 # SystemIT — чорно-скринькові тести проти docker-compose на localhost:8080
└── docs/
    ├── architecture/AD.md        # Architecture Description (ISO/IEC/IEEE 42010:2022)
    ├── c4/workspace.dsl          # Єдина модель C4 (L1, L2, Dynamic, Deployment) + export/*.svg
    ├── adr/                      # ADR-001..ADR-007
    └── diagrams/                 # Spring Modulith, Context Map (lab2-context-map.puml) та 2-річна схема
```

## Вимоги

- **JDK 21+**
- **Docker + Docker Compose** (для PostgreSQL 16, Testcontainers `1.21.4`, `SystemIT` та Structurizr)

> **Примітка для Rootless Docker (Linux):** якщо Docker-демон працює у rootless-режимі, перед Maven-командами вказуйте `export DOCKER_HOST="unix:///run/user/$(id -u)/docker.sock"`.

## 1. Запуск усіх тестів (`./mvnw clean verify`)

Команда збирає всі 3 сервіси (`payments-app`, `reporting-service`, `ledger-service`), запускає модульні, архітектурні (`ModularityTests`, `ArchitectureRules`), інтеграційні й контрактні тести, а також піднімає повний стек у `SystemIT` (54 тести):

```bash
# Режим за замовчуванням: ledger.mode=remote (HttpLedgerClient -> ledger-service:8082)
./mvnw clean verify

# Перевірка миттєвого відкату за шаблоном Branch by Abstraction (ledger.mode=local)
LEDGER_MODE=local ./mvnw verify
```

## 2. Запуск системи через Docker Compose

```bash
# 1. Зібрати JAR-артефакти сервісів
./mvnw -q package -DskipTests

# 2. Підняти PostgreSQL (3 ізольовані БД) та всі 3 сервіси
docker compose up -d --build
```

Швидка перевірка зовнішнього API на `:8080` (усі клієнти працюють виключно з `payments-app`):

```bash
# Створити платіж
curl -s -X POST http://localhost:8080/api/payments \
  -H 'Content-Type: application/json' \
  -d '{"merchantId":"m-1","amountMinor":2500,"currency":"UAH","cardToken":"tok_ok"}'

# Перевірити баланс мерчанта (sync через ledger-service)
curl -s "http://localhost:8080/api/merchants/m-1/balance?currency=UAH"

# Перевірити денну статистику (async через event feed з ~2s lag + фасад Strangler Fig)
curl -s "http://localhost:8080/api/reports/daily?merchantId=m-1&date=$(date -u +%F)"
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
docker compose down -v
```

## 3. Перегляд та валідація C4-моделі (`Structurizr`)

Єдина модель C4 знаходиться у [`docs/c4/workspace.dsl`](docs/c4/workspace.dsl), а готові векторні діаграми — у [`docs/c4/export/`](docs/c4/export/).

```bash
# Інтерактивний перегляд у браузері на http://localhost:8089
docker run --rm -p 8089:8080 -v "$PWD/docs/c4:/usr/local/structurizr" structurizr/lite

# Валідація моделі через Structurizr CLI
docker run --rm -v "$PWD/docs/c4:/usr/local/structurizr" structurizr/structurizr validate -w /usr/local/structurizr/workspace.dsl
```

## Ключові артефакти документації

- [`REPORT_LR2.md`](REPORT_LR2.md) — фінальний звіт ЛР № 2 з експериментами B5, C3, C4 та відповідями на всі 13 контрольних питань
- [`docs/architecture/AD.md`](docs/architecture/AD.md) — Architecture Description за стандартом ISO/IEC/IEEE 42010:2022
- [`docs/c4/workspace.dsl`](docs/c4/workspace.dsl) та [`docs/c4/export/`](docs/c4/export/) — єдина модель C4 (`L1`, `L2`, `Dynamic`, `Deployment`) і SVG-діаграми
- [`docs/adr/`](docs/adr/) — `ADR-001`..`ADR-007` (включно з `ADR-004..007` для ЛР № 2)
- [`docs/diagrams/`](docs/diagrams/) — `lab2-context-map.puml`, `lab2-target-2years.puml` та діаграми модулів Spring Modulith
- [`REPORT.md`](REPORT.md) — звіт ЛР № 1
