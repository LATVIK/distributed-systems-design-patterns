# Payment Platform — Модульний моноліт (ЛР № 1)

Навчальна платіжна платформа на **Java 21**, **Spring Boot 3.4.5**, **Spring Modulith 1.3.5**, **ArchUnit 1.4.1**, **PostgreSQL 16** і **Flyway**.  
Повний звіт із результатами експериментів, діаграмами, ADR та аналізом виділення мікросервісу див. у [`REPORT.md`](REPORT.md).

## Архітектура модулів (`com.acme.pay`)

- `shared` — мінімальне спільне ядро (`Money`, `PaymentId`, `MerchantId`).
- `payments` — оркестрація життєвого циклу платежів (`payments.payments`), публікує `PaymentCompleted` / `PaymentRefunded`.
- `fraud` — антифрод-перевірки `AMOUNT_LIMIT` і `VELOCITY` (`fraud.fraud_decisions`).
- `provider` — stateless mock-адаптер PSP (`tok_ok`, `tok_decline`, `tok_slow`, `tok_error`).
- `ledger` — бухгалтерський подвійний запис `DEBIT == CREDIT` і баланс мерчанта (`ledger.ledger_entries`).
- `notifications` — асинхронний слухач подій (`notifications.notification_log`, без публічного API).
- `reporting` — асинхронна проєкція денної статистики (`reporting.daily_merchant_stats`).

## Вимоги

- JDK 21+
- Docker + Docker Compose (для PostgreSQL 16, Testcontainers та `grafana/k6`)

## 1. Запуск бази даних та застосунку

```bash
# 1. Запустити PostgreSQL 16
docker compose up -d

# 2. Запустити Spring Boot застосунок (порт 8080)
./mvnw spring-boot:run
```

Швидка перевірка REST API:

```bash
# Створити платіж
curl -s -X POST http://localhost:8080/api/payments \
  -H 'Content-Type: application/json' \
  -d '{"merchantId":"m-1","amountMinor":2500,"currency":"UAH","cardToken":"tok_ok"}'

# Перевірити баланс мерчанта
curl -s http://localhost:8080/api/merchants/m-1/balance?currency=UAH

# Отримати денну статистику (дата у форматі YYYY-MM-DD)
curl -s "http://localhost:8080/api/reports/daily?merchantId=m-1&date=$(date -u +%F)"
```

## 2. Запуск тестів

Усі інтеграційні (`PaymentFlowIT`, `AtomicityIT`, `ReportingListenerFailureIT`, `PaymentPlatformApplicationTests`) та архітектурні (`ModularityTests`, `ArchitectureRules`) тести запускаються однією командою (PostgreSQL піднімається автоматично через Testcontainers):

```bash
./mvnw clean test
```

> **Примітка для Rootless Docker (Linux):** якщо Docker-демон працює у rootless-режимі, вкажіть `DOCKER_HOST`:
> ```bash
> DOCKER_HOST="unix:///run/user/$(id -u)/docker.sock" ./mvnw clean test
> ```

## 3. Навантажувальний сценарій `k6` через Docker (Кроки A3 / C1)

1. Запустіть PostgreSQL і застосунок із параметрами експерименту (`maximum-pool-size=10`, `provider.latency-ms=2000`):

```bash
docker compose up -d

./mvnw spring-boot:run -Dspring-boot.run.arguments="\
  --spring.datasource.hikari.maximum-pool-size=10 \
  --provider.latency-ms=2000"
```

*(Для відтворення масових таймаутів пулу додайте `--spring.datasource.hikari.connection-timeout=5000`.)*

2. В іншому терміналі запустіть `grafana/k6` у Docker (`50` VUs, `60s`):

```bash
docker run --rm -i \
  --add-host=host.docker.internal:host-gateway \
  -e BASE_URL=http://host.docker.internal:8080 \
  -v "$(pwd)/scripts:/scripts:ro" \
  grafana/k6:latest run --vus 50 --duration 60s /scripts/create-payment-slow.js
```

> **Примітка для Linux / Rootless Docker:** якщо `host-gateway` недоступний із контейнера (`connection refused`), передайте IP-адресу хоста в локальній мережі (наприклад, `HOST_IP=$(hostname -I | awk '{print $1}')`) через `--add-host=host.docker.internal:${HOST_IP}` або використайте `--network=host` з `-e BASE_URL=http://localhost:8080`.

## Ключові артефакти репозиторію

- [`REPORT.md`](REPORT.md) — повний підсумковий звіт ЛР № 1
- [`docs/b1-module-boundaries.md`](docs/b1-module-boundaries.md) — таблиця меж модулів та відповіді B1
- [`docs/b5-events-and-consistency.md`](docs/b5-events-and-consistency.md) — події, eventual consistency та інваріанти `ledger`
- [`docs/adr/`](docs/adr/) — `ADR-001`, `ADR-002`, `ADR-003`
- [`docs/c3-service-extraction.md`](docs/c3-service-extraction.md) — вибір кандидата на перший мікросервіс
- [`docs/measurements/`](docs/measurements/) — сирі заміри A1–A3, B6, C1 та патчі `BIGINT → NUMERIC(19,4)`
- [`docs/diagrams/`](docs/diagrams/) — згенеровані Spring Modulith PlantUML-діаграми
- [`docs/screenshots/`](docs/screenshots/) — скріншоти матриць залежностей з IntelliJ IDEA
