# Звіт до Лабораторної роботи № 1
## Payment Platform: від монолітної архітектури до модульного моноліту

**Дисципліна:** Архітектури та шаблони проєктування розподілених програмних систем  
**Рівень:** магістерський, спеціальність F2 «Інженерія програмного забезпечення»  
**Технологічний стек:** Java 21 (LTS), Spring Boot `3.4.5`, Spring Modulith `1.3.5`, ArchUnit `1.4.1`, PostgreSQL `16-alpine`, Flyway, Testcontainers `1.21.4`, Awaitility, Docker / Docker Compose, Grafana `k6`  
**Етапи еволюції в Git-історії:** шаровий моноліт (Етап 0 / Частина A) → модульний моноліт (Частина B / Частина C)

---

## Зміст

1. [Мета та завдання роботи](#1-мета-та-завдання-роботи)
2. [Етап 0. Реалізація платіжного моноліту (`package-by-layer`)](#2-етап-0-реалізація-платіжного-моноліту-package-by-layer)
3. [Частина A. Експерименти з шаровим монолітом (A1–A3)](#3-частина-a-експерименти-з-шаровим-монолітом-a1a3)
4. [Частина B. Рефакторинг у модульний моноліт (B1–B7)](#4-частина-b-рефакторинг-у-модульний-моноліт-b1b7)
5. [Частина C. Порівняння та архітектурні рішення (C1–C3)](#5-частина-c-порівняння-та-архітектурні-рішення-c1c3)
6. [Загальні висновки](#6-загальні-висновки)

---

## 1. Мета та завдання роботи

**Мета:** на прикладі навчальної платіжної платформи (*Payment Platform*) практично порівняти класичну шарову монолітну та модульно-монолітну архітектури, навчитися визначати межі bounded context-ів, автоматично захищати їх архітектурними тестами та обґрунтовувати кожну межу конкретною бізнес- або нефункціональною вимогою.

**Виконані завдання:**
1. Реалізовано платіжний моноліт зі структурою `package-by-layer`, єдиною схемою БД `public` і повним набором чорно-скринькових інтеграційних тестів (`PaymentFlowIT`).
2. Проведено експерименти Частини A: перевірено атомарність локальної ACID-транзакції (`AtomicityIT`), виміряно міждоменну зв'язність (`X_A = 5`, `Y_A = 6`) та поведінку під навантаженням за повільного зовнішнього PSP (`k6`, підтверджено закон Літтла).
3. Визначено 6 бізнес-модулів (`payments`, `fraud`, `provider`, `ledger`, `notifications`, `reporting`) та мінімальне спільне ядро (`shared`), обґрунтовано межі й володіння даними.
4. Виконано рефакторинг у модульний моноліт (`package-by-module`) із 5 ізольованими схемами PostgreSQL без міжсхемних `FOREIGN KEY`/`JOIN`, публічними `*Api` контрактами та асинхронними подіями `PaymentCompleted` / `PaymentRefunded` (`@ApplicationModuleListener`) при збереженні повної зворотної сумісності REST API.
5. Закріплено архітектурні межі автоматичними тестами Spring Modulith (`ModularityTests`) та ArchUnit (`ArchitectureRules`), згенеровано PlantUML-діаграми та зафіксовано падіння тестів при навмисному порушенні межі.
6. Повторено вимірювання зв'язності (`X_B = 0`, `Y_B = 4` із 0 змінами за межами `ledger`) і навантажувальний тест, оформлено `ADR-001`..`ADR-003` та обрано першого кандидата на виділення в мікросервіс (`reporting`).

---

## 2. Етап 0. Реалізація платіжного моноліту (`package-by-layer`)

На початковому етапі створено класичний «шаровий» Spring Boot-моноліт: один процес, один JAR-артефакт, один екземпляр PostgreSQL 16 (`docker-compose.yml`), усі 5 таблиць у спільній схемі `public` (міграція `V1__init.sql`).

### 2.1. Структура пакетів моноліту

| Пакет | Компоненти | Відповідальність |
|---|---|---|
| `com.acme.pay.controller` | `PaymentController`, `MerchantController`, `ReportController`, `GlobalExceptionHandler` | Прийом HTTP-запитів, валідація DTO, мапінг кодів відповідей (`201`, `200`, `400`, `404`, `409`, `5xx`). |
| `com.acme.pay.service` | `PaymentService`, `FraudService`, `LedgerService`, `NotificationService`, `ReportService` | Бізнес-логіка та межі `@Transactional`; навмисно без обмежень імпорту між доменами. |
| `com.acme.pay.provider` | `MockProviderClient` | Імітація зовнішнього PSP за токеном картки (`tok_ok`, `tok_decline`, `tok_slow`, `tok_error`). |
| `com.acme.pay.repository` | `PaymentRepository`, `FraudDecisionRepository`, `LedgerEntryRepository`, `NotificationLogRepository`, `DailyMerchantStatsRepository` | Spring Data JPA репозиторії для 5 таблиць схеми `public`. |
| `com.acme.pay.entity` | `PaymentEntity`, `FraudDecisionEntity`, `LedgerEntryEntity`, `NotificationLogEntity`, `DailyMerchantStatsEntity` | JPA-сутності з `@ManyToOne` та зовнішніми ключами `REFERENCES payments(id)`. |

### 2.2. Предметна область, стани платежу та REST API

```mermaid
stateDiagram-v2
    [*] --> NEW : POST /api/payments
    NEW --> FRAUD_REJECTED : Fraud REJECT (AMOUNT_LIMIT / VELOCITY)
    NEW --> DECLINED : PSP decline (tok_decline)
    NEW --> COMPLETED : PSP ok + Ledger capture
    COMPLETED --> REFUNDED : POST /api/payments/{id}/refund
```

- **Гроші та інваріант подвійного запису:** суми зберігаються в мінорних одиницях (`BIGINT` / `long`) разом із 3-літерним кодом валюти (`VARCHAR(3)`). Для кожного `payment_id` сума проводок `DEBIT` дорівнює сумі проводок `CREDIT` між рахунками `PLATFORM_CLEARING` і `MERCHANT`.
- **Правила антифроду (`FraudService`):**
  1. `amount_minor > 1_000_000` (10 000.00) → `REJECT (AMOUNT_LIMIT)`.
  2. Більше 5 платежів з одного `card_token` за останню хвилину → `REJECT (VELOCITY)`.
- **Поведінка mock-провайдера (`MockProviderClient`):** `tok_ok` → авторизація успішна; `tok_decline` → відмова; `tok_slow*` → успіх із затримкою `provider.latency-ms` (200 мс за замовчуванням); `tok_error` → `ProviderUnavailableException` (HTTP 502/5xx, відкат транзакції).
- **REST API (незмінний контракт для всіх етапів):**

| Метод і шлях | Опис | Успішна відповідь / помилки |
|---|---|---|
| `POST /api/payments` | Створити та обробити платіж | `201 Created` / `400` / `5xx` |
| `GET /api/payments/{id}` | Отримати платіж за UUID | `200 OK` / `404 Not Found` |
| `POST /api/payments/{id}/refund` | Повернення коштів (лише зі стану `COMPLETED`) | `200 OK` / `404` / `409 Conflict` |
| `GET /api/merchants/{id}/balance` | Поточний баланс мерчанта за `ledger` | `200 OK` |
| `GET /api/reports/daily?merchantId=&date=` | Денна статистика мерчанта | `200 OK` |

Чорно-скриньковий інтеграційний тест `PaymentFlowIT` (Testcontainers + `postgres:16-alpine`) перевіряє всі перелічені сценарії виключно через HTTP і залишається «зеленим» на всіх етапах еволюції архітектури.

---

## 3. Частина A. Експерименти з шаровим монолітом (A1–A3)

Усі експерименти Частини A виконано на базовому шаровому моноліті до введення модульних меж.

### 3.1. Крок A1. Експеримент «ACID безкоштовна»

У тесті [`AtomicityIT`](src/test/java/com/acme/pay/AtomicityIT.java) (`@MockitoSpyBean` на клієнті провайдера та сервісі обліку — `MockProviderClient`/`LedgerService` у шаровому моноліті, `ProviderApi`/`LedgerApi` у модульному моноліті) змодельовано збій запису проводок: `recordCapture(...)` кидає `IllegalStateException("Simulated ledger failure after PSP authorization")` **після** збереження платежу (`NEW`), проходження антифроду й успішної авторизації в `MockProviderClient`.

**Результати:**
1. Клієнт отримав **HTTP 500**, а не `201 Created`.
2. Порядок викликів `authorize(...) → recordCapture(...)` підтверджено (`Mockito.inOrder`); `MockProviderClient.authorize(...)` реально виконався й повернув `approved = true` з валідним `providerRef`.
3. Після відкату локальної `@Transactional` у PostgreSQL залишилося **0 рядків** у всіх 5 таблицях (`payments`, `fraud_decisions`, `ledger_entries`, `notification_log`, `daily_merchant_stats`).

**Висновок A1:** у моноліті з однією БД внутрішня узгодженість забезпечується однією анотацією `@Transactional`. Однак локальна транзакція БД **не контролює зовнішнього учасника (PSP)**: провайдер уже заблокував кошти й видав `providerRef`, тоді як наша БД відкотила платіж («фантомна авторизація»). У реальних розподілених системах цю проблему вирішують ідемпотентністю, компенсаційними запитами (void/reversal), outbox та регулярною звіркою (reconciliation).

---

### 3.2. Крок A2. Експеримент «Вартість зв'язності» (`X_A` та `Y_A`)

#### 1) Статичний аналіз залежностей (`X_A = 5`)

| Сервіс (`com.acme.pay.service`) | Власні `entity` / `repository` | Чужі `entity` / `repository` | Входить у `X_A`? |
|---|---|---|---|
| `PaymentService` | `PaymentEntity`, `PaymentStatus`, `PaymentRepository` | `FraudDecisionEntity`, `FraudDecisionType`, `LedgerEntryEntity`, `LedgerDirection`, `LedgerEntryRepository` | **Так (1)** |
| `FraudService` | `FraudDecisionEntity`, `FraudDecisionType`, `FraudDecisionRepository` | `PaymentEntity`, `PaymentRepository` | **Так (2)** |
| `LedgerService` | `LedgerEntryEntity`, `LedgerAccount`, `LedgerDirection`, `LedgerEntryRepository` | `PaymentEntity` | **Так (3)** |
| `NotificationService` | `NotificationLogEntity`, `NotificationLogRepository` | `PaymentEntity` | **Так (4)** |
| `ReportService` | `DailyMerchantStatsEntity`, `DailyMerchantStatsRepository` | `PaymentEntity` | **Так (5)** |

- **`X_A = 5` (100% сервісів):** усі 5 сервісів напряму залежать від JPA-сутностей або репозиторіїв чужого домену. Зокрема, `PaymentEntity` протікає в усі суміжні області та контролери, а `LedgerEntryRepository` виконує JPQL `JOIN e.payment p`.

**Аналіз залежностей шарового моноліту (IntelliJ IDEA — Analyze Dependencies):**

![Аналіз залежностей сервісів шарового моноліту](docs/screenshots/a2-monolith-dependency-matrix.png)

![Аналіз залежностей контролерів шарового моноліту](docs/screenshots/a2-monolith-controller-dependencies.png)

#### 2) Зміна вимоги: `ledger_entries.amount_minor BIGINT` → `amount NUMERIC(19,4)` (`Y_A = 6`)

Після зміни типу суми лише в `V1__init.sql` та `LedgerEntryEntity` компіляція впала не лише в `LedgerService`, а й у чужому домені — **`PaymentService.java`**:

```text
[ERROR] .../service/PaymentService.java:[130,28] invalid method reference
  cannot find symbol: method getAmountMinor(T) in class com.acme.pay.entity.LedgerEntryEntity
```

Зафіксований `git diff --stat` (збережено у [`docs/measurements/a2-ledger-numeric-diffstat.txt`](docs/measurements/a2-ledger-numeric-diffstat.txt) та [`docs/measurements/a2-ledger-numeric.patch`](docs/measurements/a2-ledger-numeric.patch)):

```text
 src/main/java/com/acme/pay/entity/LedgerEntryEntity.java         | 17 +++++++++--------
 src/main/java/com/acme/pay/repository/LedgerEntryRepository.java |  7 ++++---
 src/main/java/com/acme/pay/service/LedgerService.java            | 18 +++++++++++++-----
 src/main/java/com/acme/pay/service/PaymentService.java           | 15 ++++++++-------
 src/main/resources/db/migration/V1__init.sql                     | 14 +++++++-------
 src/test/java/com/acme/pay/PaymentPlatformApplicationTests.java  |  5 +++--
 6 files changed, 44 insertions(+), 32 deletions(-)
```

- **`Y_A = 6`** (5 production-файлів + 1 тест). Внутрішня зміна схеми `ledger` «протекла» в `PaymentService`, спільну міграцію `V1__init.sql` і тест.

---

### 3.3. Крок A3. Експеримент «Зовнішній виклик усередині транзакції»

**Конфігурація:** `spring.datasource.hikari.maximum-pool-size=10`, `provider.latency-ms=2000`, сценарій [`scripts/create-payment-slow.js`](scripts/create-payment-slow.js) (`k6 run --vus 50 --duration 60s`, унікальні `tok_slow_${__VU}_${__ITER}` для обходу fraud `VELOCITY`).

| Метрика | Прогін 1 (`timeout=30s`, default) | Прогін 2 (`timeout=5s`) | Теоретичне очікування (закон Літтла) |
|---|---:|---:|---:|
| Успішні платежі `201 COMPLETED` (goodput) | **340 (4.96 req/s)** | **323 (4.85 req/s)** | $\lambda_{\max} = \frac{10}{2.0\,\text{s}} = \mathbf{5.00\,\text{req/s}}$ |
| Помилки `HTTP 500` (`HikariPool-1` timeout) | `0` (`0.00%`) | **240 (`42.62%`)** | Черга очікування $\approx 8\,\text{s} > 5\,\text{s}$ |
| `http_req_duration` med / avg | `10.05 s` / `9.48 s` | `6.01 s` / `5.54 s` | $W = \frac{50}{5.0} = \mathbf{10.0\,\text{s}}$ (Прогін 1) |
| **`http_req_duration` p(95)** | **10.19 s** | **6.89 s** (`6.95 s` для `201`) | $\approx 10.0\,\text{s}$ (Прогін 1) |

Фрагмент логу сервера у Прогоні 2 (240 випадків вичерпання пулу):
```text
ERROR ... SqlExceptionHelper : HikariPool-1 - Connection is not available, request timed out after 5000ms (total=10, active=10, idle=0, waiting=36)
```

<details>
<summary>Сирий вивід консолі <code>k6</code> для шарового моноліту (Прогін 1 та Прогін 2)</summary>

**Прогін 1 (`maximum-pool-size=10`, `provider.latency-ms=2000`, `connection-timeout=30000ms`):**
```text
  █ TOTAL RESULTS

    checks_total.......: 680     9.923999/s
    checks_succeeded...: 100.00% 680 out of 680
    checks_failed......: 0.00%   0 out of 680

    ✓ status is 201
    ✓ payment status is COMPLETED

    CUSTOM
    payments_created_201...........: 340    4.962/s

    HTTP
    http_req_duration..............: avg=9.48s min=2s med=10.05s max=18.11s p(90)=10.07s p(95)=10.19s
      { expected_response:true }...: avg=9.48s min=2s med=10.05s max=18.11s p(90)=10.07s p(95)=10.19s
    http_req_failed................: 0.00%  0 out of 340
    http_reqs......................: 340    4.962/s

    EXECUTION
    iteration_duration.............: avg=9.48s min=2s med=10.05s max=18.11s p(90)=10.07s p(95)=10.19s
    iterations.....................: 340    4.962/s
    vus............................: 10     min=10       max=50
    vus_max........................: 50     min=50       max=50
```

**Прогін 2 (`maximum-pool-size=10`, `provider.latency-ms=2000`, `connection-timeout=5000ms`):**
```text
  █ TOTAL RESULTS

    checks_total.......: 1126   16.923227/s
    checks_succeeded...: 57.37% 646 out of 1126
    checks_failed......: 42.62% 480 out of 1126

    ✗ status is 201
      ↳  57% — ✓ 323 / ✗ 240
    ✗ payment status is COMPLETED
      ↳  57% — ✓ 323 / ✗ 240

    CUSTOM
    payments_created_201...........: 323    4.854531/s
    payments_errors_5xx............: 240    3.607082/s

    HTTP
    http_req_duration..............: avg=5.54s min=2s med=6.01s max=7.02s p(90)=6.24s p(95)=6.89s
      { expected_response:true }...: avg=5.93s min=2s med=6.09s max=7.02s p(90)=6.89s p(95)=6.95s
    http_req_failed................: 42.62% 240 out of 563
    http_reqs......................: 563    8.461613/s

    EXECUTION
    iteration_duration.............: avg=5.54s min=2s med=6.01s max=7.02s p(90)=6.24s p(95)=6.89s
    iterations.....................: 563    8.461613/s
    vus............................: 3      min=3          max=50
    vus_max........................: 50     min=50         max=50
```

</details>

**Аналіз механізму та способи пом'якшення:**
- `@Transactional` на `PaymentService.createPayment(...)` захоплює JDBC-з'єднання на початку методу й **утримує його в стані `idle in transaction` протягом усіх 2000 мс очікування PSP**.
- Це жорстко обмежує пропускну здатність за законом Літтла до $\lambda_{\max} = P / S = 10 / 2 = 5.0\,\text{req/s}$, збільшує час відповіді у 5 разів ($W = 50 / 5 = 10.0\,\text{s}$) і створює ефект **«галасливого сусіда»**: повністю паралізуються навіть швидкі read-ендпоінти (`GET /balance`, `GET /reports/daily`), бо вони ділять той самий вичерпаний `HikariPool-1`.
- **Типові способи пом'якшення:** (1) винесення `ProviderClient.authorize(...)` за межі `@Transactional` (дві короткі транзакції `TX1`/`TX2` по ~5 мс); (2) жорсткі таймаути та Circuit Breaker на зовнішній PSP; (3) ізоляція ресурсів (Bulkhead — окремі пули потоків/з'єднань).

---

## 4. Частина B. Рефакторинг у модульний моноліт (B1–B7)

### 4.1. Крок B1. Визначення меж модулів та відповіді на контрольні питання

| Модуль | Бізнес-можливість | Володіє даними | Публічний API (операції) | Подає події | Споживає події | Чому окремий модуль (обґрунтування вимогою) |
|---|---|---|---|---|---|---|
| **`payments`** | Оркестрація життєвого циклу платежу та інваріанти переходів станів (`NEW` → `COMPLETED` → `REFUNDED`). | `payments.payments` | `createPayment(CreatePaymentCommand)`<br>`getPayment(PaymentId)`<br>`refundPayment(PaymentId)` | `PaymentCompleted`<br>`PaymentRefunded` | — | Core orchestration: керує скінченним автоматом станів платежу й зовнішнім API, не знаючи деталей антифроду, протоколу PSP чи подвійного обліку. |
| **`fraud`** | Оцінка ризику (`AMOUNT_LIMIT`, `VELOCITY`) та аудит рішень. | `fraud.fraud_decisions` | `check(FraudCheckRequest)` → `FraudDecision` | — | — | Правила фрод-моніторингу змінюються значно частіше за ядро платежів і мають окремі вимоги комплаєнсу та аудиту. |
| **`provider`** | Інтеграція із зовнішнім PSP (авторизація, повернення, трансляція помилок). | — *(stateless)* | `authorize(ProviderAuthorizationRequest)`<br>`refund(ProviderRefundRequest)` | — | — | Anti-Corruption Layer: ізолює протокол, токени, коди відмов і латентність конкретного PSP; заміна або додавання другого PSP не зачіпає домен. |
| **`ledger`** | Бухгалтерський облік за подвійним записом (`DEBIT == CREDIT`) та баланс мерчантів. | `ledger.ledger_entries` | `recordCapture(PaymentId, MerchantId, Money)`<br>`recordRefund(PaymentId, MerchantId, Money)`<br>`balance(MerchantId, currency)` | — | — | Single Source of Truth про гроші: найвищі вимоги до фінансової узгодженості, append-only аудиту та захисту внутрішньої схеми даних. |
| **`notifications`** | Інформування мерчантів про фінансові події (журнал / майбутні webhook, email, SMS). | `notifications.notification_log` | — *(публічного синхронного API немає)* | — | `PaymentCompleted`<br>`PaymentRefunded` | Інший профіль надійності: збій або затримка доставки сповіщення не повинні блокувати або відкочувати прийом платежу (eventual consistency). |
| **`reporting`** | Агрегація та денна статистика по мерчантах. | `reporting.daily_merchant_stats` | `dailyReport(MerchantId, LocalDate)` → `DailyReportView` | — | `PaymentCompleted`<br>`PaymentRefunded` | Інший профіль навантаження (read-heavy аналітика) та допустима затримка оновлення (eventual consistency) без конкуренції з критичним шляхом оплати. |

#### Відповіді на контрольні питання B1

1. **Чому `shared` (`Money`, `PaymentId`, `MerchantId`) має бути мінімальним? Що станеться, якщо в `shared` потрапить `PaymentEntity`?**
   - `shared` має максимальний fan-in (від нього залежать усі 6 модулів), тому там припустимі лише стабільні незмінні Value Objects без бізнес-логіки та інфраструктурних залежностей.
   - Якщо в `shared` потрапить `PaymentEntity`, зруйнується інкапсуляція даних: будь-який модуль отримає доступ до JPA-сутності `payments.payments`, її полів і dirty checking Hibernate. Будь-яка зміна таблиці `payments` ламатиме весь моноліт (`Y` знову зросте), а виділення модулів у сервіси стане неможливим без переписування доменної логіки.

2. **Чи можна об'єднати `fraud` і `provider` в один модуль? Аргументи «за» і «проти»:**
   - *За:* обидва викликаються послідовно й синхронно під час `createPayment`; деякі реальні PSP (Stripe Radar, Adyen) надають вбудований скоринг; менше перетворень DTO на рівні MVP.
   - *Проти (чому розділено):* різні осі змін (ризик-правила vs інтеграція/протокол PSP); різний стан (`fraud` — stateful із таблицею аудиту `fraud.fraud_decisions`, `provider` — stateless адаптер); захист від vendor lock-in при підключенні другого PSP; різні профілі відмов (локальна БД за мс vs повільний мережевий виклик 200–2000 мс із `5xx`/таймаутами).

---

### 4.2. Кроки B2–B4. Каркас `package-by-module`, ізоляція схем БД та публічні API

- **Структура пакетів (`com.acme.pay`):**
  - `shared/` — `Money`, `PaymentId`, `MerchantId` (незмінні Java `record`, без JPA).
  - У корені кожного бізнес-модуля (`payments/`, `fraud/`, `provider/`, `ledger/`, `reporting/`) — лише `package-info.java`, публічні інтерфейси `*Api`, DTO (`record`) і доменні події (`PaymentCompleted`, `PaymentRefunded`). У `notifications/` публічного API немає.
  - Усі `@Entity`, `Repository`, `Service` та `Controller` перенесено в `*.internal.*`.
- **Ізоляція даних (Крок B3):**
  - Замість єдиної `public` створено 5 схем PostgreSQL (`payments`, `fraud`, `ledger`, `reporting`, `notifications`) і 5 окремих Flyway-міграцій (`db/migration/{module}/V1_1..V1_5__*_init.sql`), кожна з яких починається з `CREATE SCHEMA IF NOT EXISTS <module>;`.
  - Усунено всі міжсхемні `FOREIGN KEY` та `JOIN` (залишено посилання за значенням `payment_id UUID NOT NULL` та контрольовану денормалізацію `merchant_id` у `ledger.ledger_entries` і `card_token` у `fraud.fraud_decisions`).
  - Кожна `@Entity` анотована `@Table(name = "...", schema = "<module>")`.

---

### 4.3. Крок B5. Доменні події, Eventual Consistency та межі транзакцій

#### Цільовий потік «Створити платіж» у модульному моноліті

```mermaid
sequenceDiagram
    actor Client
    participant P as payments<br/>(PaymentService @Transactional)
    participant F as fraud<br/>(FraudApi)
    participant PSP as provider<br/>(ProviderApi)
    participant L as ledger<br/>(LedgerApi)
    participant N as notifications<br/>(@ApplicationModuleListener)
    participant R as reporting<br/>(@ApplicationModuleListener)

    Client->>P: POST /api/payments
    P->>P: save Payment (NEW)
    P->>F: check(FraudCheckRequest) [sync, same TX]
    F-->>P: ACCEPT
    P->>PSP: authorize(ProviderAuthorizationRequest) [sync]
    PSP-->>P: approved + providerRef
    P->>L: recordCapture(paymentId, merchantId, money) [sync, same TX]
    L-->>P: ok (DEBIT == CREDIT)
    P->>P: status = COMPLETED, publish PaymentCompleted
    Note over P: COMMIT локальної ACID-транзакції
    P-->>Client: 201 Created (COMPLETED)
    par AFTER_COMMIT + @Async + REQUIRES_NEW
        P--)N: PaymentCompleted → INSERT notification_log
        P--)R: PaymentCompleted → UPSERT daily_merchant_stats
    end
```

#### Матриця взаємодії між модулями

| Напрямок | Механізм | Транзакція | Обґрунтування |
|---|---|---|---|
| `payments` → `fraud` | Синхронний `FraudApi` | Та сама | Рішення потрібне до звернення до PSP. |
| `payments` → `provider` | Синхронний `ProviderApi` | Зовнішній виклик у потоці | Статус авторизації й `providerRef` потрібні у відповіді клієнту. |
| `payments` → `ledger` | Синхронний `LedgerApi` | Та сама ACID-транзакція | Strong consistency: `COMPLETED`/`REFUNDED` ⇔ проводки в `ledger`. |
| `payments` → `notifications` | Асинхронні події (`PaymentCompleted`, `PaymentRefunded`) | Окрема (`AFTER_COMMIT`, `@Async`, `REQUIRES_NEW`) | Побічний ефект; відмова не повинна блокувати оплату. |
| `payments` → `reporting` | Асинхронні події (`PaymentCompleted`, `PaymentRefunded`) | Окрема (`AFTER_COMMIT`, `@Async`, `REQUIRES_NEW`) | CQRS read-модель; eventual consistency прийнятна. |

#### Перевірені наслідки Eventual Consistency
1. **Адаптація тестів через `Awaitility`:** у `PaymentFlowIT` перевірка `GET /api/merchants/{id}/balance` залишилася негайною (strong consistency), а перевірка `GET /api/reports/daily` обгорнута в `await().atMost(5s).pollInterval(50ms)...`, оскільки `StatsProjector` оновлює `reporting.daily_merchant_stats` асинхронно після `COMMIT`.
2. **Виняток у слухачі `reporting` (`ReportingListenerFailureIT`):** при викиданні `IllegalStateException` у `StatsProjector.on(PaymentCompleted)` клієнт усе одно отримує `201 Created`, платіж і проводки `ledger` залишаються закоміченими, `notifications` успішно записує лог, а транзакція `reporting` відкочується. У поточній in-memory конфігурації клієнт цього не помітить — виняток потрапить лише в `ERROR`-лог (`SimpleAsyncUncaughtExceptionHandler`). У production це вирішується через **Spring Modulith Event Publication Registry (`spring-modulith-starter-jdbc`, Transactional Outbox)**, метрики/алерти та DLQ/reconciliation.
3. **Інваріанти `ledger` на спільній транзакції та що зміниться з появою мережі:** наразі спільна ACID-транзакція гарантує атомарність статусу платежу й парних проводок, відсутність дублювання при збоях і `read-your-writes` для балансу. При винесенні `ledger` у мережевий сервіс з'являться мережеві таймаути та часткові відмови (partial failure), що вимагатиме ключа ідемпотентності `(payment_id, operation_type)`, Transactional Outbox або Saga та переходу балансу мерчанта на eventual consistency.

---

### 4.4. Кроки B6–B7. Автоматична перевірка меж, діаграми та доказ падіння тесту

#### Архітектурні фітнес-функції
- **Spring Modulith (`ModularityTests`):** перевіряє відсутність циклів, інкапсуляцію `..internal..` і відповідність оголошеним `@ApplicationModule(allowedDependencies = ...)` у `package-info.java`:
  - `payments` → `{"fraud", "provider", "ledger", "shared"}`
  - `fraud`, `provider`, `ledger` → `{"shared"}`
  - `notifications`, `reporting` → `{"payments", "shared"}`
- **ArchUnit (`ArchitectureRules`):** 4 автоматичні правила:
  1. `entities_stay_internal` — усі `@Entity` перебувають у `..internal..`;
  2. `api_does_not_leak_entities` — публічні класи модулів (інтерфейси `*Api`, DTO, події) не залежать від `@Entity`;
  3. `no_cross_module_repositories` — `payments` не звертається до внутрішніх пакетів `..internal..` інших модулів;
  4. `entity_table_schema_matches_module` *(власне `ArchCondition`)* — кожна `@Entity` має `@Table(schema = "<module>")`, що збігається з назвою її модуля.
- **Перевірка БД (`PaymentPlatformApplicationTests.noCrossSchemaForeignKeysExist()`):** гарантує `0` міжсхемних `FOREIGN KEY` у `information_schema`.

#### Граф залежностей модулів (Mermaid + Spring Modulith PlantUML)

```mermaid
flowchart TD
    payments["payments<br/>(schema: payments)"]
    fraud["fraud<br/>(schema: fraud)"]
    provider["provider<br/>(stateless)"]
    ledger["ledger<br/>(schema: ledger)"]
    notifications["notifications<br/>(schema: notifications)"]
    reporting["reporting<br/>(schema: reporting)"]
    shared["shared<br/>(Money, PaymentId, MerchantId)"]

    payments -->|uses FraudApi| fraud
    payments -->|uses ProviderApi| provider
    payments -->|uses LedgerApi| ledger
    notifications -.->|listens to PaymentCompleted / PaymentRefunded| payments
    reporting -.->|listens to PaymentCompleted / PaymentRefunded| payments

    payments --> shared
    fraud --> shared
    provider --> shared
    ledger --> shared
    notifications --> shared
    reporting --> shared
```

*Згенеровані `Documenter` (Spring Modulith) PlantUML-діаграми збережено в репозиторії:* [`docs/diagrams/components.puml`](docs/diagrams/components.puml) та індивідуальні діаграми модулів (`docs/diagrams/module-{payments,fraud,provider,ledger,notifications,reporting,shared}.puml`).

<details>
<summary>Повний код згенерованої діаграми Spring Modulith (<code>docs/diagrams/components.puml</code>)</summary>

```plantuml
@startuml
set separator none
title PaymentPlatformApplication

top to bottom direction

!include <C4/C4>
!include <C4/C4_Context>
!include <C4/C4_Component>

Container_Boundary("PaymentPlatformApplication.PaymentPlatformApplication_boundary", "PaymentPlatformApplication", $tags="") {
  Component(PaymentPlatformApplication.PaymentPlatformApplication.Fraud, "Fraud", $techn="Module", $descr="", $tags="", $link="")
  Component(PaymentPlatformApplication.PaymentPlatformApplication.Ledger, "Ledger", $techn="Module", $descr="", $tags="", $link="")
  Component(PaymentPlatformApplication.PaymentPlatformApplication.Notifications, "Notifications", $techn="Module", $descr="", $tags="", $link="")
  Component(PaymentPlatformApplication.PaymentPlatformApplication.Payments, "Payments", $techn="Module", $descr="", $tags="", $link="")
  Component(PaymentPlatformApplication.PaymentPlatformApplication.Provider, "Provider", $techn="Module", $descr="", $tags="", $link="")
  Component(PaymentPlatformApplication.PaymentPlatformApplication.Reporting, "Reporting", $techn="Module", $descr="", $tags="", $link="")
  Component(PaymentPlatformApplication.PaymentPlatformApplication.Shared, "Shared", $techn="Module", $descr="", $tags="", $link="")
}

Rel(PaymentPlatformApplication.PaymentPlatformApplication.Notifications, PaymentPlatformApplication.PaymentPlatformApplication.Payments, "listens to", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Notifications, PaymentPlatformApplication.PaymentPlatformApplication.Shared, "depends on", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Provider, PaymentPlatformApplication.PaymentPlatformApplication.Shared, "depends on", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Fraud, PaymentPlatformApplication.PaymentPlatformApplication.Shared, "depends on", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Reporting, PaymentPlatformApplication.PaymentPlatformApplication.Payments, "listens to", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Reporting, PaymentPlatformApplication.PaymentPlatformApplication.Shared, "depends on", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Payments, PaymentPlatformApplication.PaymentPlatformApplication.Shared, "depends on", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Payments, PaymentPlatformApplication.PaymentPlatformApplication.Fraud, "uses", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Payments, PaymentPlatformApplication.PaymentPlatformApplication.Provider, "uses", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Payments, PaymentPlatformApplication.PaymentPlatformApplication.Ledger, "uses", $techn="", $tags="", $link="")
Rel(PaymentPlatformApplication.PaymentPlatformApplication.Ledger, PaymentPlatformApplication.PaymentPlatformApplication.Shared, "depends on", $techn="", $tags="", $link="")

SHOW_LEGEND(true)
@enduml
```

</details>

#### Доказ падіння тестів при навмисному порушенні межі

При додаванні поля `LedgerEntryRepository forbiddenLedgerRepository` у `PaymentService` обидва архітектурні тести негайно впали (повний лог у [`docs/measurements/b6-boundary-violation.txt`](docs/measurements/b6-boundary-violation.txt)):

```text
[ERROR] com.acme.pay.ModularityTests.verifiesModularStructure <<< ERROR!
org.springframework.modulith.core.Violations: - Module 'payments' depends on module 'ledger' via
  com.acme.pay.payments.internal.PaymentService -> com.acme.pay.ledger.internal.LedgerEntryRepository.
  Allowed targets: fraud, provider, ledger, shared.

[ERROR] ArchitectureRules.no_cross_module_repositories <<< FAILURE!
java.lang.AssertionError:
Architecture Violation [Priority: MEDIUM] - Rule 'no classes that reside in a package '..payments..'
  should depend on classes that reside in any package ['..ledger.internal..', '..fraud.internal..',
  '..provider.internal..', '..notifications.internal..', '..reporting.internal..']'
  was violated (1 times):
Field <com.acme.pay.payments.internal.PaymentService.forbiddenLedgerRepository> has type
  <com.acme.pay.ledger.internal.LedgerEntryRepository> in (PaymentService.java:0)
[ERROR] BUILD FAILURE
```

Після прибирання порушення всі 19 тестів (`ModularityTests`, `ArchitectureRules`, `PaymentPlatformApplicationTests`, `AtomicityIT`, `ReportingListenerFailureIT`, `PaymentFlowIT`) пройшли успішно (`BUILD SUCCESS`).

---

## 5. Частина C. Порівняння та архітектурні рішення (C1–C3)

### 5.1. Крок C1. Порівняння «До / Після» (Моноліт A vs Модульний моноліт B)

| Показник | Моноліт (A) | Модульний моноліт (B) | Висновок |
|---|---:|---:|---|
| **Залежності між «доменами» (`X`)** | **`X_A = 5`** *(5 із 5 сервісів — 100%)* | **`X_B = 0`** *(0 із 6 модулів)* | Перехресну зв'язність через чужі `entity`/`repository` повністю усунуто й захищено `ModularityTests` + `ArchitectureRules`. |
| **Файлів змінено при зміні типу суми (`Y`)** | **`Y_A = 6`** *(включно з `PaymentService.java`, `V1__init.sql` і тестом)* | **`Y_B = 4`** *(лише `ledger/internal/*` і `V1_3__ledger_init.sql`; **0 файлів за межами `ledger`**)* | Амплітуда змін зменшилася на **33%**, а вибуховий радіус (blast radius) для інших модулів і публічного `LedgerApi` став нульовим. |
| **Пропускна здатність (`pool=10`, `latency=2000ms`, `timeout=30s`)** | **4.96 req/s** *(340/340 `201`, 0% помилок)* | **4.95 req/s** *(340/340 `201`, 0% помилок)* | **Без змін** (`-0.2%`): обидва варіанти обмежені стелею закону Літтла $10 / 2\,\text{s} = 5.00\,\text{req/s}$. |
| **p95 латентність (`timeout=30s`)** | **10.19 s** *(med `10.05 s`)* | **10.14 s** *(med `10.06 s`)* | **Ідентична** ($\approx 10.0\,\text{s}$ за законом Літтла $W = 50 / 5$). |
| **Goodput (`pool=10`, `latency=2000ms`, `timeout=5s`)** | **4.85 req/s** *(323 `201`, 240 `500` — 42.62%)* | **4.96 req/s** *(320 `201`, 243 `500` — 43.16%)* | **Ідентична деградація** спільного `HikariPool-1` (~43% відмов). |
| **p95 латентність (`timeout=5s`)** | **6.89 s** | **6.17 s** | Статистично подібна поведінка в межах стохастичної варіативності черги при відсіканні запитів таймаутом 5000 ms — головне вузьке місце (2000 мс у `@Transactional` на спільному пулі) не змінилося. |

<details>
<summary>Сирий вивід консолі <code>k6</code> та стан таблиць БД для модульного моноліту (Прогін 1 та Прогін 2)</summary>

**Прогін 1 (`maximum-pool-size=10`, `provider.latency-ms=2000`, `connection-timeout=30000ms`):**
```text
  █ TOTAL RESULTS

    checks_total.......: 680     9.901011/s
    checks_succeeded...: 100.00% 680 out of 680
    checks_failed......: 0.00%   0 out of 680

    ✓ status is 201
    ✓ payment status is COMPLETED

    CUSTOM
    payments_created_201...........: 340    4.950506/s

    HTTP
    http_req_duration..............: avg=9.5s min=2.01s med=10.06s max=18.25s p(90)=10.14s p(95)=10.14s
      { expected_response:true }...: avg=9.5s min=2.01s med=10.06s max=18.25s p(90)=10.14s p(95)=10.14s
    http_req_failed................: 0.00%  0 out of 340
    http_reqs......................: 340    4.950506/s

    EXECUTION
    iteration_duration.............: avg=9.5s min=2.01s med=10.06s max=18.25s p(90)=10.14s p(95)=10.14s
    iterations.....................: 340    4.950506/s
    vus............................: 10     min=10       max=50
    vus_max........................: 50     min=50       max=50
```
- **Стан БД (Прогін 1):** `payments.payments (COMPLETED)` = `340`, `fraud.fraud_decisions` = `340`, `ledger.ledger_entries` = `680`, `notifications.notification_log` = `340`, `reporting.daily_merchant_stats (payments_count)` = `340`.

**Прогін 2 (`maximum-pool-size=10`, `provider.latency-ms=2000`, `connection-timeout=5000ms`):**
```text
  █ TOTAL RESULTS

    checks_total.......: 1126   17.440869/s
    checks_succeeded...: 56.83% 640 out of 1126
    checks_failed......: 43.16% 486 out of 1126

    ✗ status is 201
      ↳  56% — ✓ 320 / ✗ 243
    ✗ payment status is COMPLETED
      ↳  56% — ✓ 320 / ✗ 243

    CUSTOM
    payments_created_201...........: 320    4.956553/s
    payments_errors_5xx............: 243    3.763882/s

    HTTP
    http_req_duration..............: avg=5.48s min=2s med=6.02s max=6.25s p(90)=6.11s p(95)=6.17s
      { expected_response:true }...: avg=5.85s min=2s med=6.03s max=6.25s p(90)=6.17s p(95)=6.2s
    http_req_failed................: 43.16% 243 out of 563
    http_reqs......................: 563    8.720435/s
```
- **Стан БД (Прогін 2, 456 таймаутів `HikariPool-1` у логах):** `payments.payments (COMPLETED)` = `320`, `fraud.fraud_decisions` = `320`, `ledger.ledger_entries` = `640`, `notifications.notification_log` = `290` *(втрачено 30 подій)*, `reporting.daily_merchant_stats (payments_count)` = `279` *(втрачено 41 подію)*.

</details>

**Аналіз залежностей модульного моноліту (IntelliJ IDEA — Analyze Dependencies: `PaymentService` залежить лише від публічних API та `shared`):**

![Аналіз залежностей модульного моноліту](docs/screenshots/c1-modular-dependency-matrix.png)

**Локалізація змін при переході `BIGINT` → `NUMERIC(19,4)` у модульному моноліті (`Y_B = 4`, патч [`docs/measurements/c1-ledger-numeric.patch`](docs/measurements/c1-ledger-numeric.patch)):**

```text
 src/main/java/com/acme/pay/ledger/internal/LedgerEntryEntity.java     | 13 +++++----
 src/main/java/com/acme/pay/ledger/internal/LedgerEntryRepository.java |  7 +++--
 src/main/java/com/acme/pay/ledger/internal/LedgerService.java         | 33 +++++++++++++---------
 src/main/resources/db/migration/ledger/V1_3__ledger_init.sql          | 16 +++++------
 4 files changed, 39 insertions(+), 30 deletions(-)
```

**Чому пропускна здатність не змінилася (логічна межа vs фізична межа):**
Модульний моноліт вводить **логічні межі** (ізоляція коду, схем БД і змін), але не змінює **фізичної межі виконання**: усі 6 модулів працюють в одній JVM і ділять той самий пул `HikariPool-1 (size=10)`, а `ProviderApi.authorize(...)` досі тримає JDBC-з'єднання всередині `@Transactional` протягом 2000 мс. Ба більше, у Прогоні 2 (`timeout=5s`) дефіцит спільного пулу зачепив асинхронні слухачі `REQUIRES_NEW`: транзакційне ядро лишилося на 100% узгодженим (`320` платежів / `640` проводок), але `30` сповіщень і `41` оновлення статистики були втрачені через таймаут пулу в in-memory режимі без Outbox. Це наочно демонструє, що для зростання пропускної здатності та надійності доставки потрібні зміни **фізичних меж** (винесення PSP за межі транзакції, персистентний Outbox, ізоляція пулів / виділення сервісу).

---

### 5.2. Крок C2. Architecture Decision Records (ADR-1..3)

Нижче наведено стислий виклад усіх трьох ADR (повні документи збережено в [`docs/adr/`](docs/adr/)).

---

#### ADR-001: Виділення `ledger` в окремий модуль із синхронним API

- **Статус:** Прийнято
- **Контекст:** У платіжній платформі облік руху грошей реалізується за принципом подвійного запису (`DEBIT == CREDIT` між `PLATFORM_CLEARING` і `MERCHANT`) та визначає баланс мерчанта (`GET /api/merchants/{id}/balance`). У базовому моноліті `PaymentService` напряму залежав від `LedgerEntryRepository` і `LedgerEntryEntity`, що призвело до високої амплітуди змін (`Y_A = 6`, включно з правкою `PaymentService.java`) та розмитої відповідальності за фінансовий інваріант. Водночас діє жорстка вимога сильної узгодженості: не допускається платіж `COMPLETED` без проводок або застарілий баланс після `201 Created` / `200 OK`.
- **Рішення:**
  1. Виділити `ledger` у самостійний модуль (`com.acme.pay.ledger`) із власною схемою `ledger.ledger_entries`, інкапсульованими `ledger.internal.*` і перевіркою подвійного запису всередині `LedgerService`.
  2. Взаємодіяти з `payments` через синхронний публічний контракт `LedgerApi` (`recordCapture`, `recordRefund`, `balance`), що приймає лише Value Objects із `shared` (`PaymentId`, `MerchantId`, `Money`).
  3. Виконувати `recordCapture`/`recordRefund` у межах тієї самої локальної ACID-транзакції БД (`Propagation.REQUIRED`).
- **Альтернативи:**
  - *Залишити облік усередині `payments`:* змішує дві різні осі змін (оркестрація платежу vs бухгалтерський облік та аудит) і ускладнює захист append-only таблиці.
  - *Перевести `payments → ledger` на асинхронні події:* руйнує атомарність статусу платежу й проводок, порушує `read-your-writes` балансу і вимагає Outbox + ідемпотентності + Saga в одному процесі без нагальної потреби.
  - *Виділити окремий мікросервіс `ledger` одразу:* додає мережеву латентність, часткові відмови й розподілені транзакції в критичний шлях оплати.
- **Наслідки (Trade-offs):**
  - *Плюси:* повна ізоляція внутрішньої моделі даних (`Y: 6 → 4`, 0 змін поза `ledger`), «безкоштовна» локальна ACID-узгодженість (`AtomicityIT`), strong consistency балансу, `X_B = 0`.
  - *Мінуси:* синхронна зв'язаність часу виконання (збій `ledger` дає `5xx` на оплаті) та висока складність майбутнього виділення в окремий сервіс (`5/5` — знадобляться Outbox/Saga та ідемпотентність).

---

#### ADR-002: Асинхронні доменні події для модулів `notifications` та `reporting`

- **Статус:** Прийнято
- **Контекст:** Після переходу платежу в `COMPLETED` або `REFUNDED` потрібно зафіксувати сповіщення (`notifications.notification_log`) і оновити денну статистику (`reporting.daily_merchant_stats`). Синхронні виклики цих сервісів із `PaymentService` у базовому моноліті створювали неправильний напрямок залежностей (ядро залежало від побічних модулів), зв'язаність відмов (помилка звітності відкочувала авторизований платіж) та зайві блокування рядків `daily_merchant_stats` у критичному шляху.
- **Рішення:**
  1. Інвертувати залежність через незмінні доменні події `PaymentCompleted` і `PaymentRefunded` у корені `payments`, які `PaymentService` публікує через `ApplicationEventPublisher` (прибравши будь-які залежності `payments` від `notifications` і `reporting`).
  2. Споживати події в `notifications.internal.PaymentNotificationListener` (без публічного API модуля) та `reporting.internal.StatsProjector` через `@ApplicationModuleListener` (`AFTER_COMMIT` + `@Async` + `REQUIRES_NEW`) із `@EnableAsync`.
- **Альтернативи:**
  - *Синхронні `*Api` у тій самій транзакції:* зберігають failure coupling і залежність ядра від побічних модулів.
  - *Синхронні `@TransactionalEventListener(AFTER_COMMIT)` без `@Async`:* захищають коміт, але все одно затримують HTTP-відповідь клієнту.
  - *Одразу впровадити Kafka/RabbitMQ + `spring-modulith-starter-jdbc`:* надлишкова інфраструктура для ЛР №1; обраний контракт подій дозволяє прозоро підключити Outbox або зовнішній брокер пізніше без зміни бізнес-логіки.
- **Наслідки (Trade-offs):**
  - *Плюси:* ізоляція відмов (`ReportingListenerFailureIT`), інверсія залежностей (Open/Closed), відсутність «фантомних» подій при rollback (`AFTER_COMMIT`), `0` вхідних залежностей у `notifications` і `reporting`.
  - *Мінуси:* eventual consistency звітності (тести використовують `Awaitility`), ризик втрати подій в in-memory режимі без Outbox (підтверджено Прогоном 2 кроку C1), конкуренція слухачів за спільний `HikariPool-1`.

---

#### ADR-003: Одна схема PostgreSQL на модуль у межах одного екземпляра БД

- **Статус:** Прийнято
- **Контекст:** У базовому моноліті всі 5 таблиць лежали в одній схемі `public` (єдина міграція `V1__init.sql`) і були зв'язані зовнішніми ключами `REFERENCES payments(id)`, що провокувало міждоменні `JOIN` і блокувало незалежну еволюцію схем. Потрібна сувора ізоляція володіння даними без передчасної експлуатації 5 окремих кластерів PostgreSQL.
- **Рішення:**
  1. Виділити окрему схему PostgreSQL на кожен stateful-модуль в одній БД `paydb`: `payments`, `fraud`, `ledger`, `reporting`, `notifications` (`provider` є stateless).
  2. Розбити Flyway-міграції по директоріях модулів (`db/migration/{module}/V1_1..V1_5__*_init.sql`) із `CREATE SCHEMA IF NOT EXISTS`.
  3. Заборонити міжсхемні `FOREIGN KEY` та `JOIN` (посилання лише за `payment_id UUID`), закріпивши контроль правилом ArchUnit `entity_table_schema_matches_module` і тестом `noCrossSchemaForeignKeysExist()`.
- **Альтернативи:**
  - *Усі таблиці в `public` лише на домовленостях:* немає фізичного простору імен, неможливо розмежувати ролі БД (`GRANT USAGE ON SCHEMA`), високий ризик повернення `JOIN`/`FK`.
  - *5 окремих екземплярів PostgreSQL (Database-per-Service) уже зараз:* ламає локальний ACID для `payments + ledger` і в 5 разів підвищує операційні та CI-витрати.
- **Наслідки (Trade-offs):**
  - *Що дає зараз:* автономна еволюція схем (`V1_3__ledger_init.sql`), збереження локальних ACID-транзакцій, мінімальні операційні витрати, готовність до окремих DB-ролей.
  - *Що дозволить у майбутньому:* безболісну фізичну екстракцію даних модуля (`pg_dump -n reporting` + перемикання `DataSource`) без переписування SQL.
  - *Мінуси:* відсутність міжмодульної референційної цілісності на рівні СУБД, спільні фізичні ресурси БД/пулу (noisy neighbor), контрольована денормалізація (`merchant_id` у `ledger`, `card_token` у `fraud`).

---

### 5.3. Крок C3. Вибір кандидата на виділення в перший мікросервіс

| Модуль | Вхідних залежностей | Власні дані ізольовані? | Потрібне різне масштабування? | Частота змін | Складність виділення (1–5) | Оцінка |
|---|---:|---|---|---|---|---|
| **`reporting`** | **0** *(лише споживає події та обслуговує `ReportController`)* | **Так** (`reporting.daily_merchant_stats`, 0 FK/JOIN) | **Так** *(read-heavy аналітика, експорт, BI; простій не блокує оплату)* | **Висока** *(нові метрики, періоди, формати звітів)* | **1** | **Найкращий перший кандидат:** 0 вхідних залежностей, ізольовані дані, інший профіль навантаження та нульовий ризик для грошей. |
| **`notifications`** | **0** *(немає публічного API; лише слухає події)* | **Так** (`notifications.notification_log`, 0 FK/JOIN) | **Так** *(I/O-bound доставка webhook/email/SMS із ретраями)* | **Середня / Висока** *(нові канали, шаблони, retry)* | **2** | **Сильний другий кандидат:** також 0 вхідних залежностей і низький ризик, але потребує інфраструктури надійної доставки (retry/DLQ) при реальних каналах. |
| **`fraud`** | **1** *(`payments` синхронно викликає `FraudApi.check`)* | **Так** (`fraud.fraud_decisions`, 0 FK/JOIN) | **Помірно / Так** *(у перспективі — ML-інференс)* | **Висока** *(часті зміни антифрод-правил)* | **3** | **Середньостроковий кандидат:** синхронний виклик у критичному шляху вимагає таймаутів, circuit breaker і політики fail-open/fail-closed. |
| **`provider`** | **1** *(`payments` синхронно викликає `ProviderApi`)* | **Так** *(stateless адаптер)* | **Так** *(повільний мережевий I/O 200–2000 мс)* | **Середня** *(нові PSP, маршрутизація)* | **3–4** | **Передчасно як окремий сервіс:** проблему пулу БД (A3/C1) дешевше вирішити всередині моноліту винесенням виклику за межі `@Transactional` + bulkhead. |
| **`ledger`** | **1** *(`payments` синхронно викликає `LedgerApi` у спільній TX)* | **Так** (`ledger.ledger_entries`, 0 FK/JOIN) | **Ні / Помірно** *(корелює 1-до-1 з `payments`)* | **Низька** *(стабільна модель подвійного запису)* | **5** | **Категорично передчасно:** спирається на спільну ACID-транзакцію; виділення вимагає Outbox/Saga, ідемпотентності й eventual consistency балансу. |

#### Обґрунтування вибору першого сервісу: **`reporting`**
1. **Нуль синхронних вхідних залежностей (`0`):** не потрібно переписувати жодного виклику в ядрі `payments` на HTTP/gRPC.
2. **Готовність даних і подійного контракту:** схема `reporting` вже ізольована без FK/JOIN (`pg_dump -n reporting`), а оновлення працює через `PaymentCompleted` / `PaymentRefunded` (eventual consistency).
3. **Інший профіль навантаження (OLAP vs OLTP):** виділення `reporting` в окремий сервіс і БД (або read-replica/ClickHouse) захищає транзакційне ядро від важких аналітичних запитів і дозволяє масштабувати та релізити звіти незалежно.
4. **Мінімальний бізнес-ризик:** тимчасовий збій або consumer lag `reporting-service` не впливає на прийом платежів і баланс мерчантів, а проєкцію можна безпечно перебудувати (replay подій).

**Рекомендована дорожня карта (Strangler Fig):**
- *Хвиля 0 (у моноліті):* винести `ProviderApi.authorize(...)` за межі `@Transactional` + увімкнути `spring-modulith-starter-jdbc` (Event Publication Registry / Outbox).
- *Хвиля 1:* виділити **`reporting`** як перший незалежний сервіс.
- *Хвиля 2:* виділити **`notifications`** при підключенні зовнішніх webhook/email/SMS каналів.
- *Хвиля 3:* виділити **`fraud`** за появи ML-скорингу або окремої risk-команди; **`ledger`** залишати в моноліті до появи вагомого бізнес-драйвера.

---

## 6. Загальні висновки

1. **Моноліт не є антипатерном, але відсутність меж дорого коштує:** у шаровому моноліті (`package-by-layer`) локальний ACID безкоштовно гарантує внутрішню узгодженість (`AtomicityIT`), проте 100% сервісів переплелися через чужі сутності та репозиторії (`X_A = 5`), а локальна зміна колонки в `ledger` зачепила чужий домен `PaymentService` (`Y_A = 6`).
2. **Модульний моноліт радикально знижує зв'язність без вартості розподіленої системи:** рефакторинг у 6 модулів + `shared`, 5 схем PostgreSQL без міжсхемних FK/JOIN, публічні `*Api` та асинхронні події знизив `X` з `5` до `0` і повністю локалізував зміни `ledger` (`Y_B = 4`, 0 файлів поза модулем), зберігши незмінний зовнішній HTTP-контракт (`PaymentFlowIT`) і автоматичний контроль меж (`ModularityTests`, `ArchitectureRules`).
3. **Логічні межі ≠ фізичні межі:** повторний навантажувальний тест `k6` підтвердив ідентичну стелю пропускної здатності (`4.96` vs `4.95 req/s`, p95 `10.19` vs `10.14 s`), оскільки обидва варіанти обмежені спільним `HikariPool-1 (size=10)` і 2-секундним викликом PSP усередині `@Transactional`.
4. **Еволюційний шлях до мікросервісів:** найкращим першим кандидатом на виділення є **`reporting`** (0 вхідних залежностей, ізольована схема, read-heavy профіль, складність `1/5`), тоді як передчасне виділення **`ledger`** (`5/5`) створило б антипатерн розподіленого моноліту.
