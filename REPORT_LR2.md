# Звіт до Лабораторної роботи № 2
## Payment Platform: від модульного моноліту до сервісів та документування архітектури (C4, ADR, ISO/IEC/IEEE 42010)

**Дисципліна:** Архітектури та шаблони проєктування розподілених програмних систем  
**Рівень:** магістерський, спеціальність F2 «Інженерія програмного забезпечення»  
**Автор:** Віталій Косолапов  
**Технологічний стек:** Java 21 (LTS), Spring Boot `3.4.5`, Spring Modulith `1.3.5`, ArchUnit `1.4.1`, PostgreSQL `16-alpine`, Flyway, Testcontainers `1.21.4`, Awaitility, Docker / Docker Compose, Structurizr DSL / PlantUML  
**Еволюція проєкту:** `lab1-student-kosolapov` (модульний моноліт) → `lab2-start` (багатомодульний Maven-каркас, 3 ізольовані БД) → Частина A (декомпозиція, Context Map, SLA) → Частина B (`reporting-service`, Strangler Fig, HTTP Event Feed) → Частина C (`ledger-service`, Branch by Abstraction, втрата ACID, ідемпотентність) → Частина D (`AD.md`, C4 `workspace.dsl`, `ADR-004..007`)

---

## Зміст

1. [Мета та огляд еволюції архітектури](#1-мета-та-огляд-еволюції-архітектури)
2. [Стартова структура та принцип Database-per-Service (`lab2-start`)](#2-стартова-структура-та-принцип-database-per-service-lab2-start)
3. [Частина A. Декомпозиція, Context Map та вибір першого сервісу (Кроки A1–A3)](#3-частина-a-декомпозиція-context-map-та-вибір-першого-сервісу-кроки-a1a3)
4. [Частина B. Виділення `reporting-service` за шаблоном Strangler Fig (Кроки B1–B5)](#4-частина-b-виділення-reporting-service-за-шаблоном-strangler-fig-кроки-b1b5)
5. [Частина C. «Поворот»: виділення `ledger-service` та втрата спільної ACID-транзакції (Кроки C1–C4)](#5-частина-c-поворот-виділення-ledger-service-та-втрата-спільної-acid-транзакції-кроки-c1c4)
6. [Частина D. Документування архітектури: ISO/IEC/IEEE 42010, C4 та `ADR-004..007`](#6-частина-d-документування-архітектури-isoiecieee-42010-c4-та-adr-004007)
7. [Відповіді на контрольні питання (Розділ 8 методички)](#7-відповіді-на-контрольні-питання-розділ-8-методички)
8. [Загальні висновки](#8-загальні-висновки)

---

## 1. Мета та огляд еволюції архітектури

**Мета:** на базі платіжної платформи *Payment Platform* із ЛР № 1 ([`REPORT.md`](REPORT.md)) виконати декомпозицію системи за bounded context-ами, обґрунтувати вибір першого сервісу конкретними вимогами до продуктивності та доступності, на практиці дослідити перехід від логічної межі модуля до фізичної межі сервісу (окремий процес, мережа, окрема БД) через шаблони **Strangler Fig** і **Branch by Abstraction**, а також задокументувати архітектуру за стандартом **ISO/IEC/IEEE 42010:2022** у нотації **C4** та через **ADR**.

### Вхідні вимоги та обмеження домену (§5.1, §5.3)

| Можливість / Контекст | Вимога / обмеження (§5.1, §5.3) | Архітектурний вплив |
|---|---|---|
| **Payment processing** (`payments`) | **`1 000 req/s`, `p95 < 200 мс`** | Критичний шлях має бути коротким і захищеним від конкуренції за CPU та БД. |
| **Reporting** (`reporting`) | Важкі аналітичні запити, у години пік з'їдає **до `60 % CPU`** моноліту | Головний «галасливий сусід»; допускає eventual consistency. |
| **Provider integration** (`provider`) | **3 зовнішні PSP**, їхні API часто змінюються | Вимагає Anti-Corruption Layer (ACL); stateless-адаптер на критичному шляху. |
| **Fraud** (`fraud`) | **Зовнішній ML/risk-рушій** | Працює синхронно до авторизації в PSP; на етапі ЛР 1–2 — локальні правила. |
| **Ledger** (`ledger`) | Фінансові записи, **сильна узгодженість**; `COMPLETED` лише після успішного запису в `ledger` (§5.3) | Найвища вартість виділення: втрата локальної ACID-транзакції з `payments`. |
| **Notifications** (`notifications`) | Webhook + email, **тимчасова затримка допустима** | Асинхронний побічний ефект поза критичним шляхом. |

---

## 2. Стартова структура та принцип Database-per-Service (`lab2-start`)

Одномодульний проєкт ЛР № 1 (`lab1-student-kosolapov`) перетворено на багатомодульний Maven-проєкт ([`pom.xml`](pom.xml)) без спільного модуля `shared-domain.jar`:

- [`payments-app/`](payments-app/) (`:8080`) — платіжне ядро (`payments`, `fraud`, `provider`, `notifications`), тимчасовий режим `ledger.mode=local`, фасад Strangler Fig (`facade`) та ACL `HttpLedgerClient`;
- [`reporting-service/`](reporting-service/) (`:8081`) — автономний сервіс денної статистики мерчантів;
- [`ledger-service/`](ledger-service/) (`:8082`) — автономний сервіс головної книги подвійного запису;
- [`system-tests/`](system-tests/) — чорно-скриньковий набір [`SystemIT.java`](system-tests/src/test/java/com/acme/system/SystemIT.java), який підіймає весь стек через Testcontainers `ComposeContainer` і звертається **виключно на `http://localhost:8080`**;
- [`contracts/payment-events/`](contracts/payment-events/v1-payment-completed.json) — версіоновані приклади Published Language (`v1-payment-completed.json`, `v1-payment-refunded.json`);
- [`infra/postgres/init.sql`](infra/postgres/init.sql) + [`docker-compose.yml`](docker-compose.yml) — спільний екземпляр `postgres:16-alpine` із трьома ізольованими базами даних (`payments_db`, `reporting_db`, `ledger_db`), трьома власниками (`payments`, `reporting`, `ledger`) та **`REVOKE CONNECT ON DATABASE ... FROM PUBLIC;`** (СУБД фізично відхиляє міжсервісні підключення).

---

## 3. Частина A. Декомпозиція, Context Map та вибір першого сервісу (Кроки A1–A3)

### 3.1. Крок A1. Карта контекстів (`Context Map`) `[ЗВІТ]`

Джерело діаграми в PlantUML: [`docs/diagrams/lab2-context-map.puml`](docs/diagrams/lab2-context-map.puml).

```mermaid
flowchart LR
    subgraph EXT["Зовнішні системи (External Upstream)"]
        PSP["PSP (3 зовнішні провайдери)\n[U] часті зміни API"]
        ML["ML / Risk Engine\n[U] зовнішній скоринг"]
        GW["Email / SMS / Webhook Gateway\n[U] канали доставки"]
    end

    subgraph CORE["Payment Platform (Внутрішні Bounded Contexts)"]
        PROV["provider\n[D для PSP | U/Supplier для payments]"]
        FRAUD["fraud\n[D для ML | U/Supplier для payments]"]
        LEDGER["ledger\n[U/Supplier для payments]"]
        PAY["payments\n[D/Customer для Supplier | U/OHS для споживачів]"]
        REP["reporting\n[D/Downstream]"]
        NOTIF["notifications\n[D/Downstream]"]
    end

    PSP -->|"U → D: Anti-Corruption Layer (ACL)"| PROV
    ML -->|"U → D: Conformist"| FRAUD
    GW -->|"U → D: Anti-Corruption Layer (ACL)"| NOTIF

    PROV -->|"U → D: Customer / Supplier (sync ProviderApi)"| PAY
    FRAUD -->|"U → D: Customer / Supplier (sync FraudApi)"| PAY
    LEDGER -->|"U → D: Customer / Supplier (sync LedgerApi)"| PAY

    PAY -->|"U → D: OHS + Published Language (v1 JSON events)"| REP
    PAY -->|"U → D: OHS + Published Language (v1 JSON events)"| NOTIF
```

| № | Upstream (`U`) | Downstream (`D`) | DDD-патерн (§4.4) | Взаємодія в runtime |
|---:|---|---|---|---|
| 1 | `PSP` (3 провайдери) | `provider` | **Anti-Corruption Layer (ACL)** | `provider` → `PSP` (`sync` HTTPS) |
| 2 | `ML / Risk Engine` | `fraud` | **Conformist** | `fraud` → `ML / Risk Engine` (`sync` HTTPS) |
| 3 | `Email / SMS / Webhook Gateway` | `notifications` | **Anti-Corruption Layer (ACL)** | `notifications` → `Gateway` (`async`) |
| 4 | `provider` *(Supplier)* | `payments` *(Customer)* | **Customer / Supplier** | `payments` → `provider` (`sync` `ProviderApi`) |
| 5 | `fraud` *(Supplier)* | `payments` *(Customer)* | **Customer / Supplier** | `payments` → `fraud` (`sync` `FraudApi`) |
| 6 | `ledger` *(Supplier)* | `payments` *(Customer)* | **Customer / Supplier** | `payments` → `ledger` (`sync` `LedgerApi`) |
| 7 | `payments` *(Open Host)* | `reporting` *(Consumer)* | **Open Host Service + Published Language** | `reporting` читає `PaymentCompleted` / `PaymentRefunded` (`async` Event Feed) |
| 8 | `payments` *(Open Host)* | `notifications` *(Consumer)* | **Open Host Service + Published Language** | `notifications` споживає події `payments` (`async`) |

**Де модель захищається ACL і чому (`[ЗВІТ]`):**  
Наша модель захищається **Anti-Corruption Layer (ACL)** передусім у контексті **`provider`** на межі з **3 зовнішніми PSP**: їхні API часто змінюються і мають власні статуси, токени та коди помилок (§5.1), тому `provider` транслює зовнішні відповіді у стабільні внутрішні типи (`ProviderAuthorizationResult`, `ProviderRefundResult`, `ProviderUnavailableException`), не пропускаючи чужі контракти в ядро `payments`. Додатковий ACL працює на межі `notifications` ↔ `Email/SMS/Webhook Gateway` та у клієнті `HttpLedgerClient` (між `LedgerApi` і HTTP-протоколом `ledger-service`). Натомість **Conformist** доречний на межі **`fraud` ↔ зовнішній `ML / Risk Engine`**: без окремого шару перекладу `fraud` приймає модель скорингу постачальника як є, заощаджуючи витрати на підтримку мапінгу (ізолюючи при цьому `payments` за `FraudApi`).

---

### 3.2. Крок A2. Цільова архітектура «через 2 роки» та розрахунок доступності `[ЗВІТ]`

Джерело діаграми в PlantUML: [`docs/diagrams/lab2-target-2years.puml`](docs/diagrams/lab2-target-2years.puml).

| Сервіс у гіпотетичній системі | Власна БД | Тип взаємодії | Поведінка при недоступності сервісу |
|---|---|---|---|
| **`payments-service`** | `payments_db` | `sync` вхід + `sync` виклики `fraud`, `provider`, `ledger`; `async` події | Повна відмова прийому й повернень платежів (`5xx`). |
| **`fraud-service`** | `fraud_db` | `sync` (від `payments`, до `ML/Risk Engine`) | За політикою fail-closed блокує створення платежів (`5xx`). |
| **`provider-service`** | Stateless *(або `provider_db`)* | `sync` (від `payments`, до 3 PSP) | Зупиняє авторизацію нових платежів і повернення (`502/503`). |
| **`ledger-service`** | `ledger_db` | `sync` (сильна узгодженість §5.1, §5.3) | Платежі не можуть перейти в `COMPLETED` (`5xx`), недоступні баланси (`503`). |
| **`notifications-service`** | `notifications_db` | **`async`** (події `PaymentCompleted` / `Refunded`) | Оплати проходять (`201 COMPLETED`); сповіщення доставляються із затримкою після рестарту. |
| **`reporting-service`** | `reporting_db` | **`async`** (події) + `sync` read-API | Оплати проходять (`201 COMPLETED`); тимчасово недоступне лише читання звітів (`503`). |

#### Розрахунок доступності критичного шляху ($A = 0.999^n$, $T_{\text{рік}} = 8\,760\text{ год} = 525\,600\text{ хв}$)

| Архітектурний варіант | Сервіси в синхронному ланцюзі `POST /api/payments` | $n$ | Доступність $A = 0.999^n$ | Недоступність ($1 - A$) | Дозволений простій на рік |
|---|---|---:|---:|---:|---|
| **Модульний моноліт (ЛР № 1)** | `payments-app` (1 процес) | **1** | **99.9000%** | 0.1000% | **8.76 год** (8 год 45.6 хв / 525.6 хв) |
| **ЛР № 2 Частина B: лише `reporting-service` (async)** | `payments-app` (`reporting` поза критичним шляхом) | **1** | **99.9000%** | 0.1000% | **8.76 год** (8 год 45.6 хв / 525.6 хв) |
| **ЛР № 2 Частина C: + синхронний `ledger-service`** | `payments-app` + `ledger-service` | **2** | **99.8001%** | 0.1999% | **17.51 год** (17 год 30.7 хв / 1 050.7 хв) |
| **Варіант (б): 6 сервісів, `notifications` і `reporting` async** | `payments` + `fraud` + `provider` + `ledger` | **4** | **99.6006%** | 0.3994% | **34.99 год** (34 год 59.2 хв / 2 099.2 хв) |
| **Варіант (а): наївні 6 синхронних сервісів** | `payments` + `fraud` + `provider` + `ledger` + `notifications` + `reporting` | **6** | **99.4015%** | 0.5985% | **52.43 год** (52 год 25.7 хв / 3 145.7 хв) |

**Що з цього випливає — які контексти НЕ варто виділяти зараз (`[ЗВІТ]`):**  
Категорично не варто виділяти контексти синхронного критичного шляху **`ledger`**, **`fraud`** і **`provider`**:
- **`ledger`** працює 1:1 із платежами та вимагає сильної узгодженості (§5.1, §5.3), тому його виділення подвоює простій оплат (`8.76` → `17.51` год/рік), погіршує `p95 < 200 мс` і руйнує спільну ACID-транзакцію без Saga/Outbox.
- **`fraud`** (поки локальні SQL-правила) та **`provider`** (stateless ACL; проблему пулу `HikariPool-1` із ЛР № 1 дешевше вирішити винесенням PSP-виклику за межі `@Transactional`) додали б мережеві затримки та знизили доступність без виграшу в масштабуванні.
- **`notifications`** безпечний для SLA, але зараз не створює `60 % CPU`-навантаження, тож є кандидатом № 2 після `reporting`.

---

### 3.3. Крок A3. Вибір першого сервісу (`reporting-service`) — 9 питань `[ЗВІТ]`

На базі таблиці кандидатів C3 із ЛР № 1 (`reporting`: `0` вхідних залежностей, складність **`1/5`**) та вимоги §5.1 (**`60 % CPU` моноліту у години пік vs `1 000 req/s, p95 < 200 мс`**) першим виділено **`reporting-service`**:

| № | Питання кроку A3 | Відповідь для `reporting-service` |
|---:|---|---|
| **1** | **Яку можливість виділяємо?** | Аналітику та денну статистику мерчантів (`reporting`) в окремий сервіс **`reporting-service`** (`:8081`). |
| **2** | **Чому саме її? Яка вимога з §5.1 це виправдовує?** | Важкі аналітичні запити споживають **до `60 % CPU` моноліту** у години пік і загрожують SLA платежів **`1 000 req/s, p95 < 200 мс`**; за таблицею C3 ЛР № 1 має `0` вхідних залежностей, ізольовані дані, допускає eventual consistency і має складність `1/5`. |
| **3** | **Якими даними вона володіє?** | Власна БД **`reporting_db`** (користувач `reporting`, `REVOKE CONNECT` для інших): `daily_merchant_stats`, `consumer_offset`, `processed_events`. |
| **4** | **Який інтерфейс вона надає?** | Read-only REST API `GET /api/reports/daily?merchantId=&date=` (`DailyReportResponse`), доступне зовнішнім клієнтам через фасад Strangler Fig на `payments-app:8080`. |
| **5** | **Sync чи async взаємодія?** | **Оновлення даних — `async`** (опитування `GET /internal/feed/payment-events` кожні `500 ms`); **читання звіту клієнтом — `sync`** HTTP через фасад `:8080`. |
| **6** | **Що станеться, коли вона недоступна?** | Прийом та повернення платежів працюють на 100% (`201 COMPLETED`, $A = 99.90\%$), події накопичуються в `payments.payment_events`; читання звітів через фасад повертає **`503 Service Unavailable`** (`REPORTING_UNAVAILABLE`). Після рестарту сервіс дочитує пропущене за `consumer_offset`. |
| **7** | **Чи можна розгортати її незалежно?** | **Так:** окремий Maven-модуль, контейнер (`:8081`), власна БД `reporting_db`, відсутність `shared-domain.jar` (власний `PaymentEventDto` з tolerant reader і контракти `contracts/payment-events/v1-*.json`). |
| **8** | **Що ми виграли?** | Ізоляція `60 % CPU`-навантаження (Bulkhead), ізоляція збоїв (падіння звітів не блокує гроші), автономний вибір індексів/моделі читання, збережена локальна ACID-транзакція ядра. |
| **9** | **Які нові проблеми ми створили?** | Затримка даних (`2s` lag + `500ms` polling → `Awaitility` в тестах), ризик прогалин `BIGSERIAL`, необхідність at-least-once ідемпотентності (`processed_events` + `consumer_offset`), одноразова міграція даних, контрактне тестування й обробка `503` на фасаді. |

---

## 4. Частина B. Виділення `reporting-service` за шаблоном Strangler Fig (Кроки B1–B5)

### 4.1. Стрічка подій (`V2_1__payment_events.sql`), споживач і пастка `BIGSERIAL` `[ЗВІТ]`

1. **Постачальник (`payments-app`):**
   - Міграція [`V2_1__payment_events.sql`](payments-app/src/main/resources/db/migration/payments/V2_1__payment_events.sql) створює `payments.payment_events` (`id BIGSERIAL`, `event_id UUID UNIQUE`, `event_type`, `payment_id`, `merchant_id`, `amount_minor`, `currency`, `occurred_at`, `schema_version`).
   - [`PaymentEventJournal`](payments-app/src/main/java/com/acme/pay/payments/internal/PaymentEventJournal.java) використовує **синхронний `@EventListener`** (а не `@ApplicationModuleListener`), тому подія записується у `payments.payment_events` у **тій самій транзакції БД**, що й зміна статусу платежу (`COMPLETED` / `REFUNDED`).
   - [`PaymentEventFeedController`](payments-app/src/main/java/com/acme/pay/payments/internal/PaymentEventFeedController.java) надає `GET /internal/feed/payment-events?after=&limit=100` із фільтром `occurred_at < now() - safetyLag` (`payments.feed.safety-lag: 2s`).
2. **Споживач (`reporting-service`):**
   - Міграція [`V1__reporting_init.sql`](reporting-service/src/main/resources/db/migration/V1__reporting_init.sql) створює таблиці в схемі `public`: `daily_merchant_stats`, `consumer_offset` (`'payment-events'`), `processed_events`.
   - [`PaymentEventsPoller`](reporting-service/src/main/java/com/acme/reporting/PaymentEventsPoller.java) кожні `500 ms` забирає пачки (`BATCH_SIZE = 100`) через [`FeedClient`](reporting-service/src/main/java/com/acme/reporting/FeedClient.java) у власний DTO [`PaymentEventDto`](reporting-service/src/main/java/com/acme/reporting/PaymentEventDto.java) із `@JsonIgnoreProperties(ignoreUnknown = true)`.
   - [`StatsProjector.apply`](reporting-service/src/main/java/com/acme/reporting/StatsProjector.java) у межах однієї `@Transactional` транзакції перевіряє `processed_events.existsById(eventId)`, оновлює `daily_merchant_stats`, зберігає `ProcessedEventEntity` та просуває `consumer_offset`.
   - Контрактні тести обох сторін: [`PaymentEventsFeedContractTest`](payments-app/src/test/java/com/acme/pay/PaymentEventsFeedContractTest.java) та [`PaymentEventsConsumerContractTest`](reporting-service/src/test/java/com/acme/reporting/PaymentEventsConsumerContractTest.java) звіряють JSON із [`contracts/payment-events/`](contracts/payment-events/v1-payment-completed.json).
3. **Пояснення підступної деталі `BIGSERIAL` (`[ЗВІТ]`):**
   - PostgreSQL видає `BIGSERIAL` (`nextval`) **під час `INSERT`, а не під час `COMMIT`**. Якщо транзакція `T1` отримала `id=10` і триває, а коротша `T2` отримала `id=11` і закомітилася раніше, запит `after=9` без затримки побачить лише `id=11`, споживач зафіксує `last_id=11`, а після пізнішого коміту `T1` подія `id=10` буде **пропущена назавжди**.
   - Фільтр `occurred_at < now() - interval '2 seconds'` **лише зменшує** ймовірність цієї проблеми (більшість транзакцій завершуються за десятки мс), але **не усуває її на 100 %**: будь-яка транзакція довша за `2s` (блокування, пауза GC) або розбіжність годинників (clock skew) усе одно можуть відкрити дірку. Надійне промислове рішення — **CDC (Debezium по WAL LSN)** або брокер із журналом у порядку коміту.

### 4.2. Крок B3. Одноразове перенесення історичних даних `[ЗВІТ]`

Міграцію перевірено на живій БД із 3 історичними агрегатами (`m-hist-alpha`, `m-hist-beta`) та 6 подіями в `payments.payment_events` (`MAX(id) = 6`):

```bash
docker compose exec -T postgres sh -c '
  PGPASSWORD=postgres pg_dump -h localhost -U postgres -d payments_db -n reporting --data-only -t reporting.daily_merchant_stats \
    | sed "s/reporting\.daily_merchant_stats/public.daily_merchant_stats/g" \
    | PGPASSWORD=reporting psql -h localhost -U reporting -d reporting_db -v ON_ERROR_STOP=1
'
MAX_ID=$(docker compose exec -T postgres psql -U payments -d payments_db -Atc \
  "SELECT COALESCE(MAX(id), 0) FROM payments.payment_events;")
docker compose exec -T postgres psql -U reporting -d reporting_db -v ON_ERROR_STOP=1 -c \
  "UPDATE consumer_offset SET last_id = $MAX_ID WHERE consumer = 'payment-events';"
```

- **Спостережений результат:** `COPY 3`, `Fetched MAX(id): 6`, `UPDATE 1`; `GET http://localhost:8081/api/reports/daily?merchantId=m-hist-alpha&date=2026-12-15` повернув `paymentsCount=2, completedAmountMinor=7500, refundedAmountMinor=1000`, `consumer_offset.last_id` лишився `6` (події `1..6` не перечитані вдруге).
- **Чому `last_id = MAX(id)`, і що буде при `0`:** `pg_dump` переносить уже пораховані агрегати, але `processed_events` у `reporting_db` порожня. Якщо залишити `last_id = 0` (значення за замовчуванням у `V1__reporting_init.sql`), poller на першому ж циклі витягне всі історичні події `1..6`, не знайде їх у `processed_events` і **подвоїть усі історичні суми та лічильники**.
- **Порівняння з альтернативою (Backfill `payment_events` + Replay з `after=0`):**
  - *`pg_dump` + `MAX(id)`:* миттєво переносить велику історію у вигляді компактних агрегатів, але вимагає узгодженого зрізу (cutover / `REPEATABLE READ`) і залишає `processed_events` порожньою для історії.
  - *Backfill + Replay з `after=0`:* повільніше на мільйонах подій, але заповнює `processed_events` для всієї історії, дозволяє перебудувати нову модель/інші метрики читання без простою старого модуля перед перемиканням фасаду.

### 4.3. Кроки B4–B5. Фасад Strangler Fig, видалення модуля та Chaos-експеримент `[ЗВІТ]`

- У `payments-app` додано [`ReportingFacadeController`](payments-app/src/main/java/com/acme/pay/facade/internal/ReportingFacadeController.java) + [`ReportingFacadeClient`](payments-app/src/main/java/com/acme/pay/facade/internal/ReportingFacadeClient.java) (`GET /api/reports/**` → `reporting-service:8081`, повертає `503 Service Unavailable` з `REPORTING_UNAVAILABLE` при недоступності/`5xx`), старий пакет `com.acme.pay.reporting` видалено, схему видалено міграцією [`V2_2__drop_reporting.sql`](payments-app/src/main/resources/db/migration/payments/V2_2__drop_reporting.sql), додано ArchUnit-правила в [`ArchitectureRules`](payments-app/src/test/java/com/acme/pay/ArchitectureRules.java) і ввімкнено `SystemIT` (45/45 тестів зелені на етапі Part B).

#### Таблиця експерименту B5 («Дія → Очікування → Факт») `[ЗВІТ]`

| № | Дія | Очікування | Факт (спостережено в живому Docker Compose) |
|---:|---|---|---|
| **1** | `docker compose stop reporting-service`, потім **20** платежів `POST /api/payments` (`m-b5-stop-1`, разом `41 000`) | Платежі не залежать від звітності: `20/20` повернуть `201 COMPLETED`, події збережуться в `payments.payment_events`. | **20 / 20** `HTTP 201 COMPLETED` (латентність `5.5–75.5 ms`, сер. `10.3 ms`); баланс `41 000`; у `payments.payment_events` зафіксовано `20` подій (`max_id = 20`). |
| **2** | `GET /api/reports/daily?merchantId=m-b5-stop-1&date=2026-12-17` через фасад `:8080` | Фасад чесно повертає `503 Service Unavailable`, а не `500` чи нулі. | **`HTTP 503 Service Unavailable`** (`2006.0 ms` через `connect-timeout=2s`), JSON `{"status":503,"code":"REPORTING_UNAVAILABLE",...}`. |
| **3** | `docker compose start reporting-service`, перевірка логів та `reporting_db` | Після запуску `reporting-service` дочитає з `last_id=0` без втрат і дублів. | JVM стартувала за `2.559 s`; пакет із 20 подій оброблено в БД за **`72.5 ms`** (`22:09:40.687`–`40.759Z`); клієнт `:8080` отримав повний звіт (`paymentsCount=20`, `completedAmountMinor=41000`) через `3.758 s`; `distinct_events = 20`, `last_id = 20`. |
| **4** | **200** платежів (`m-b5-kill-1`, сума `300 000`), пауза `2.5 s`, старт і `docker compose kill -s KILL reporting-service` посеред обробки, потім повторний `start` | `SIGKILL` перерве обробку посеред пачки, але атомарність `processed_events` + `consumer_offset` виключить дублі й втрати. | `SIGKILL` зупинив обробку на `processed_events = 58` (`38` платежів `m-b5-kill-1` на суму `57 000`, `last_id = 58`). Після повторного запуску (`2.571 s`) решта 162 події (`59..220`) дочитано за **`460 мс`** (`22:09:57.884Z`; фасад оновився через `10.130 s` через 10s negative DNS-кеш JVM). Фінал у БД: **`200` платежів, `300 000` сума, `220/220` унікальних подій, `last_id = 220`**, `0` дублікатів, `0` втрат. |

- **Чому при `SIGKILL` не виникло дублікатів:** кожна подія обробляється у `StatsProjector.apply(...)` в окремій `@Transactional` (відомо про перевірку `processed_events` + оновлення `daily_merchant_stats` + запис `ProcessedEventEntity` + оновлення `consumer_offset`). Перервана `SIGKILL` транзакція відкотилася PostgreSQL цілком (`offset` лишився `58`), а після рестарту poller чисто дочитав `59..220`.
- **Чому коректна поведінка фасаду — `503` (а не нулі):** відповідь `200 OK` з нулями (`paymentsCount=0`) дезінформує мерчанта про нульову виручку; **`503 Service Unavailable`** чесно сигналізує про тимчасову недоступність звітності, доки прийом грошей працює на 100 % *(альтернатива для кращого UX — stale cache з явною міткою `staleAsOf`)*.
- **Зіставлення з §5.1 та Кроком A2:** асинхронна межа прибрала `60 % CPU` звітності з ядра й зберегла довжину критичного шляху оплат **$n = 1$ ($A = 99.9000\%$)** — що й довів факт `220 / 220` успішних оплат при падінні `reporting-service`.

---

## 5. Частина C. «Поворот»: виділення `ledger-service` та втрата спільної ACID-транзакції (Кроки C1–C4)

### 5.1. Кроки C1–C2. `ledger-service` та Branch by Abstraction

- Реалізовано [`ledger-service`](ledger-service/) (`:8082`, `ledger_db` у схемі `public`): [`LedgerController`](ledger-service/src/main/java/com/acme/ledger/LedgerController.java) (`POST /ledger/captures`, `POST /ledger/refunds`, `GET /ledger/merchants/{merchantId}/balance`) та [`LedgerService`](ledger-service/src/main/java/com/acme/ledger/LedgerService.java) із перевіркою подвійного запису (`DEBIT == CREDIT`).
- У `payments-app` збережено незмінний інтерфейс `LedgerApi` і зовнішній `MerchantController` (`balanceMinor`); додано ACL [`HttpLedgerClient`](payments-app/src/main/java/com/acme/pay/ledger/internal/HttpLedgerClient.java) (мапить `{amountMinor, currency}` у `Money`, таймаути за замовчуванням) та [`LedgerWiring`](payments-app/src/main/java/com/acme/pay/ledger/internal/LedgerWiring.java) (`ledger.mode=local|remote`). У [`ApiExceptionHandler`](payments-app/src/main/java/com/acme/pay/ApiExceptionHandler.java) додано обробку `RestClientException` → **`502 Bad Gateway`** (що усунуло перетворення `UnresolvedAddressException` на `400`).
- **Перевірка Branch by Abstraction:** `SystemIT` (9/9) та всі 54 тести успішно пройшли як у режимі `LEDGER_MODE=local`, так і в режимі `LEDGER_MODE=remote`.

### 5.2. Крок C3. Живий експеримент «ACID більше не безкоштовна» (ДО ідемпотентності C4) `[ЗВІТ]`

Експеримент виконано в режимі `ledger.mode=remote` із перемикачем `faults.fail-after-ledger=true` у [`PaymentService`](payments-app/src/main/java/com/acme/pay/payments/internal/PaymentService.java) (базовий платіж `P0 = ...0000`, `1000` UAH `COMPLETED`).

| № | Сценарій та відтворення | HTTP-відповідь клієнту (`:8080`) | Стан у `payments_db` | Стан у `ledger_db` | Що «думає» провайдер (PSP) |
|---:|---|---|---|---|---|
| **1** | `ledger-service` недоступний (`docker compose stop ledger-service`, `P1 = ...0001`, `m-c3-s1`, `2000`, `tok_ok`) | **`502 Bad Gateway`** (`"Downstream service unavailable: I/O error on POST..."`) | **`0` рядків** (транзакція `payments_db` відкотилася) | **`0` рядків** для `P1`, баланс `m-c3-s1` = `0` | **Авторизація ВЖЕ виконана (`approved`)!** `MockProviderClient.authorize(...)` відпрацював *до* виклику `ledger-service`. |
| **2** | `ledger` записав, `payments` відкотився (`FAULTS_FAIL_AFTER_LEDGER=true`, `P2 = ...0002`, `m-c3-s2`, `2500`, `tok_ok`) | **`500 Internal Server Error`** | **`0` рядків** (`payments` і `payment_events` відкотилися) | **«Сирітські» 2 проводки** за `P2` (`DEBIT 2500` + `CREDIT 2500`), баланс `m-c3-s2` = **`2500`** | **Авторизація ВЖЕ виконана (`approved`)!** Гроші авторизовані у PSP, баланс мерчанта збільшено, а в `payments_db` платежу немає. |
| **3** | `ledger` записав, відповідь «загубилася» / `payments` відкотився, клієнт повторив запит із тим самим `paymentId` (`P3 = ...0003`, `m-c3-s3`, `3000`) | 1-й: **`500`**;<br>2-й (retry): **`201 Created`** (`COMPLETED`) | **`1` рядок** для `P3` (`COMPLETED`, `3000`) | **ДУБЛІКАТ — `4` проводки** (`2×` пари `DEBIT/CREDIT` по `3000` у `22:29:09Z` та `22:29:14Z`). Баланс `m-c3-s3` = **`6000` (2×!)** | **Авторизовано двічі!** На першому запиті та на повторі PSP окремо схвалив авторизацію. |

#### Результат звірки (reconciliation: `psql` + `comm -3 p.txt l.txt`) `[ЗВІТ]`

```text
--- p.txt (payments_db COMPLETED/REFUNDED) ---
00000000-0000-4000-8000-000000000000
00000000-0000-4000-8000-000000000003

--- l.txt (ledger_db DISTINCT payment_id) ---
00000000-0000-4000-8000-000000000000
00000000-0000-4000-8000-000000000002
00000000-0000-4000-8000-000000000003

--- comm -3 p.txt l.txt ---
	00000000-0000-4000-8000-000000000002
```

- Права колонка (`\t`) викрила «сирітську» проводку **`P2` (`...0002`)** у `ledger_db`. При цьому `comm -3` по `DISTINCT payment_id` **не бачить дублікат `P3`**, який виявляється лише підрахунком проводок і сум (`P3`: `entries_cnt = 4`, `merchant_credited = 6000`).
- **Порівняння з `AtomicityIT` (ЛР № 1) та відповідь на питання `[ЗВІТ]`:**  
  У ЛР № 1 локальна `@Transactional` БД гарантувала **all-or-nothing** між `payments` і `ledger`: відкат одного автоматично відкочував інше (`0` рядків у всіх таблицях). Після виділення `ledger-service` спільного `ROLLBACK` більше не гарантує ніхто (`ledger_db` комітить *до* `payments_db`). При таймауті або `5xx` викликач **не може відрізнити**, чи `ledger` не записав нічого, чи записав і відповідь загубилася. Безпечно повторювати запит **не можна** доки запис не стане ідемпотентним (інакше виникає `2×` баланс як у `P3`).

### 5.3. Крок C4. Ідемпотентний запис у `ledger-service` та повтор Сценарію 3 `[ЗВІТ]`

- Міграція [`V2__ledger_idempotency.sql`](ledger-service/src/main/resources/db/migration/V2__ledger_idempotency.sql) додала колонку `operation` (`CAPTURE`/`REFUND`) і унікальний індекс `ux_ledger_idem ON ledger_entries (payment_id, operation, account, direction)`.
- Повторний запит із тим самим `(paymentId, operation)` і параметрами повертає **`200 OK`** із збереженим результатом; змінена сума/валюта/мерчант повертає **`409 Conflict`**; паралельні перегони обробляються через `TransactionTemplate` (`PROPAGATION_REQUIRES_NEW`) та перечитування при `DataIntegrityViolationException`. Автоматичний тест [`LedgerIdempotencyIT`](ledger-service/src/test/java/com/acme/ledger/LedgerIdempotencyIT.java) перевірив 4 одночасні потоки (`ExecutorService` + `CountDownLatch`): `1 × 201 + 3 × 200`, рівно **`2` рядки** в БД.
- **Повтор Сценарію 3 на живому стеку (`P3_c4 = ...0013`, `m-c4-s3`, `3000` UAH):**
  1. Спроба 1 (`FAULTS_FAIL_AFTER_LEDGER=true`) → `HTTP 500`, у `ledger_db` закомітилися 2 проводки (`22:30:42.488785+00`).
  2. Спроба 2 (`FAULTS_FAIL_AFTER_LEDGER=false`, retry `P3_c4`) → `HTTP 201 COMPLETED`; у `ledger_db` лишилися **ті самі 2 проводки з первісними UUID та часом `22:30:42.488785+00`**, баланс **`m-c4-s3 = 3000` (1×!)**.
  3. Водночас у паралельному тесті `P2_c4 = ...0012` (Сценарій 2 без retry) звірка `comm -3 p_c4.txt l_c4.txt` знову показала **`	00000000-0000-4000-8000-000000000012`** у правій колонці (`entries_cnt = 2`, `merchant_credited = 2500`).
- **Що ідемпотентність розв'язала, а що ні (`[ЗВІТ]`):**
  - **Розв'язала:** **Сценарій 3** (дублювання проводок при повторах і конкурентних перегонах).
  - **НЕ розв'язала:** **Сценарій 1** (недоступність критичного сервісу → `502` після PSP) і **Сценарій 2** («сирітські» проводки при падінні викликача без повтору). Сценарій 2 залишається, тому що ідемпотентність захищає лише повторний запит у `ledger`, але не координує дві незалежні БД при одноразовому відкаті `payments_db`. Його розв'язують **Saga** (із компенсуючим `POST /ledger/refunds` та void у PSP) або **двофазна локальна фіксація (`AUTHORIZED` + Transactional Outbox)**.

---

## 6. Частина D. Документування архітектури: ISO/IEC/IEEE 42010, C4 та `ADR-004..007`

### 6.1. Опис архітектури за ISO/IEC/IEEE 42010:2022 (`docs/architecture/AD.md`)

Повний архітектурний опис розміщено в [`docs/architecture/AD.md`](docs/architecture/AD.md). Він формалізує 6 зацікавлених сторін (**Merchant**, **Фінансовий відділ / Аудитор**, **SRE / DevOps**, **Команда розробки**, **Регулятор / PCI DSS**, **Product Owner**), 5 точок зору (**Context**, **Container**, **Dynamic & Runtime Behavior**, **Deployment**, **Data Ownership**), подання, 6 перевірених правил відповідності (`C-1..C-6`), обґрунтування через `ADR-001..007` та повний перелік відомих ризиків із C3/B2/D2.

### 6.2. Єдина модель C4 (`docs/c4/workspace.dsl`) та експортовані діаграми

Усі 4 обов'язкові діаграми згенеровані з єдиної валідованої моделі [`docs/c4/workspace.dsl`](docs/c4/workspace.dsl) (валідація `structurizr/structurizr validate` без помилок, експорт SVG у [`docs/c4/export/`](docs/c4/export/)):

1. **L1 System Context:** [`c4-l1-system-context.svg`](docs/c4/export/c4-l1-system-context.svg)  
   ![C4 L1 System Context](docs/c4/export/c4-l1-system-context.svg)
2. **L2 Container (Database-per-Service, явні протоколи та `sync`/`async`):** [`c4-l2-container.svg`](docs/c4/export/c4-l2-container.svg)  
   ![C4 L2 Container](docs/c4/export/c4-l2-container.svg)
3. **Dynamic View (`Create Payment`, `POST /api/payments`, `ledger.mode=remote`):** [`c4-dynamic-create-payment.svg`](docs/c4/export/c4-dynamic-create-payment.svg)  
   ![C4 Dynamic Create Payment](docs/c4/export/c4-dynamic-create-payment.svg)
4. **Deployment View (`Docker Compose`):** [`c4-deployment-docker-compose.svg`](docs/c4/export/c4-deployment-docker-compose.svg)  
   ![C4 Deployment Docker Compose](docs/c4/export/c4-deployment-docker-compose.svg)

### 6.3. Реєстр архітектурних рішень (`ADR-004` .. `ADR-007`)

| ADR | Назва | Статус | Ключовий зміст |
|---|---|---|---|
| [`ADR-004`](docs/adr/ADR-004-extract-reporting-service-first.md) | Виділення `reporting-service` першим за Strangler Fig | **Прийнято** | Закриває вузьке місце `60 % CPU` vs `1 000 req/s, p95 < 200 мс`; `0` вхідних залежностей, складність `1/5`, збереження $n = 1$ ($A = 99.90\%$). |
| [`ADR-005`](docs/adr/ADR-005-http-event-feed-for-reporting.md) | HTTP-стрічка подій (Event Feed) для `reporting-service` | **Прийнято** | `payments.payment_events` у тій самій TX + HTTP polling (`2s` lag, `500ms`) + `processed_events` і `consumer_offset` замість sync REST, shared DB/read-replica чи Kafka; аналіз ризику `BIGSERIAL`. |
| [`ADR-006`](docs/adr/ADR-006-database-per-service-shared-postgres-instance.md) | Database-per-Service через окремі БД і ролі в одному PostgreSQL | **Прийнято** | Гарантує заборону cross-DB `JOIN`/`FK` та контроль доступу `REVOKE CONNECT`; НЕ гарантує ізоляції CPU/RAM/IOPS і захисту від SPOF єдиного контейнера `postgres`. |
| [`ADR-007`](docs/adr/ADR-007-extract-ledger-service-sync.md) | Виділення `ledger-service` у синхронний сервіс | **Прийнято з відомими ризиками** | Branch by Abstraction (`HttpLedgerClient` ACL, `ledger.mode=local|remote`) + C4 ідемпотентність (`ux_ledger_idem`); фіксує нереалізовані ризики C3 (втрата ACID, «сирітські» проводки Сценарію 2, default timeouts, $0.999^2$) та посилання на Saga/Outbox/Resilience. |

### 6.4. Підсумкова верифікація (`./mvnw clean verify`)

У конфігурації за замовчуванням (`ledger.mode=remote`, `faults.fail-after-ledger=false`) повний багатомодульний прогін **`./mvnw clean verify`** проходить усі **54 тести** (`0` помилок, `0` пропущених), зокрема `SystemIT` (9 чорно-скринькових сценаріїв проти Docker Compose на `:8080`), контрактні тести обох сторін, `LedgerIdempotencyIT`, `ModularityTests` та `ArchitectureRules`:

| Maven-модуль | Набір тестів | Кількість тестів | Статус |
|---|---|---:|---|
| `payments-app` | `ArchitectureRules` (8), `ModularityTests` (2), `PaymentPlatformApplicationTests` (2), `AtomicityIT` (1), `PaymentFlowIT` (9), `PaymentEventsFeedContractTest` (1), `ReportingFacadeClientTest` (2), `ReportingFacadeIT` (5), `HttpLedgerClientTest` (2), `LedgerRemoteIntegrationTest` (2), `LedgerUnreachableHostIT` (1), `FailAfterLedgerFaultIT` (1) | **36** | PASS |
| `reporting-service` | `ReportingServiceApplicationTests` (1), `PaymentEventsPollerTest` (2), `PaymentEventsConsumerContractTest` (2) | **5** | PASS |
| `ledger-service` | `LedgerServiceApplicationTests` (2), `LedgerIdempotencyIT` (2) | **4** | PASS |
| `system-tests` | `SystemIT` (Docker Compose `ComposeContainer` проти `localhost:8080`) | **9** | PASS |
| **Разом** | — | **54** | **PASS (0 failed / 0 skipped)** |

---

## 7. Відповіді на контрольні питання (Розділ 8 методички)

1. **Чим фізична межа сервісу відрізняється від логічної межі модуля? Що змінилося в цій роботі, а що залишилось як у ЛР 1?**  
   Логічна межа модуля існує всередині одного процесу JVM (виклики методів за наносекунди, спільна ACID-транзакція БД, спільна компіляція та деплой). Фізична межа сервісу розділяє процеси мережею та окремими БД: з'являються мілісекундна латентність і хвости `p99`, незалежні коміти, таймаути, часткові відмови («виклик виконався, але відповідь загубилася»), дублікати при повторах та еволюція контрактів між релізами. У ЛР № 2 змінилося: `reporting` і `ledger` винесені в окремі процеси (`:8081`, `:8082`) зі своїми БД (`reporting_db`, `ledger_db`) і мережевою взаємодією. Як у ЛР № 1 залишилися: зовнішній HTTP-контракт на `:8080` (`SystemIT`), модульний поділ `payments`/`fraud`/`provider`/`notifications` всередині `payments-app` під контролем Spring Modulith і ArchUnit, інваріант подвійного запису (`DEBIT == CREDIT`) в межах `ledger`.

2. **Яка вимога з п. 5.1 виправдовує виділення `reporting`? Чому «`reporting` — окрема папка» не є аргументом?**  
   Виділення виправдовує конфлікт навантаження з §5.1: аналітика споживає **до `60 % CPU` моноліту** в години пік, що загрожує вимозі платіжного ядра **`1 000 req/s, p95 < 200 мс`**, при цьому звітність допускає затримку оновлення (eventual consistency). Натомість «окрема папка» або «великий клас» не дає жодної бізнес- чи операційної вигоди — винесення в сервіс має ціну мережі, деплою та втрати спільної транзакції, і виправдане лише реальною потребою в ізоляції ресурсів, збоїв, незалежному масштабуванні чи автономії релізів.

3. **Що таке розподілений моноліт? Наведіть дві ознаки, за якими ви б розпізнали його у своєму проєкті.**  
   Розподілений моноліт — система, фізично розбита на кілька процесів/сервісів, які залишаються жорстко зв'язаними і не можуть змінюватися, розгортатися чи відмовляти незалежно. Дві ознаки в нашому контексті: (1) поява спільної бібліотеки доменних класів `shared-domain.jar`, зміна якої вимагає одночасної перезбірки й редеплою `payments-app`, `reporting-service` та `ledger-service`; (2) спільна БД або прямі SQL-запити одного сервісу до таблиць іншого, або наївний синхронний виклик `payments → reporting` у критичному шляху, через що падіння `reporting-service` зупиняє платежі.

4. **Чому сервіси не повинні використовувати спільну БД, навіть «тільки для читання»?**  
   Навіть read-only доступ напряму через SQL прив'язує споживача до внутрішньої фізичної схеми постачальника (назв таблиць, колонок, типів, індексів): постачальник не може безпечно проводити рефакторинг БД або змінювати модель даних без поломки іншого сервісу. Крім того, важкі read-запити конкурують за CPU, IOPS, пам'ять і блокування (`VACUUM`, buffer cache) тієї самої СУБД. Для ізоляції між сервісами використовують явний контракт API або події (`Open Host Service + Published Language`), а не спільні таблиці.

5. **Поясніть Strangler Fig і Branch by Abstraction. Яку роль у вашій роботі відіграє фасад і яку — `LedgerApi`?**  
   **Strangler Fig** поступово «обплітає» моноліт новим сервісом через фасад/маршрутизатор, зберігаючи стару точку входу для клієнтів, доки старий код не буде видалено. У нашій роботі `ReportingFacadeController` (`GET /api/reports/**` на `:8080`) є таким фасадом, що непомітно перенаправляє запити на `reporting-service:8081` (після чого старий модуль `reporting` і його схему в `payments_db` видалено). **Branch by Abstraction** дозволяє замінити реалізацію всередині коду за стабільним інтерфейсом: у нас інтерфейс `LedgerApi` залишився незмінним, `LedgerWiring` за прапорцем `ledger.mode` перемикає `LedgerService` (`local`) на ACL `HttpLedgerClient` (`remote`), тож обидва режими проходять ті самі тести, а відкат — це зміна конфігурації.

6. **Чому подія потрапляє в `payment_events` у тій самій транзакції, що й зміна платежу? Що станеться, якщо писати її після коміту?**  
   Запис у `payment_events` через синхронний `@EventListener` у тій самій `@Transactional` гарантує атомарність: подія з'являється в журналі **тоді й лише тоді**, коли закомітився платіж (немає «фантомних» подій при `ROLLBACK`). Якщо писати подію вже *після* коміту платежу (наприклад, через `@ApplicationModuleListener` / `@Async`), JVM може впасти або зникнути з'єднання з БД у вікні між двома транзакціями — платіж залишиться `COMPLETED`, але подія буде **втрачена назавжди**, і `reporting-service` ніколи її не порахує (що було спостережено і в ЛР № 1 C1 Прогін 2).

7. **Чому споживач зберігає `offset` у тій самій транзакції, що й результат обробки? Яку гарантію доставки ви отримали?**  
   Збереження оновленої статистики `daily_merchant_stats`, запису в `processed_events` та `consumer_offset.last_id` в одній локальній транзакції `StatsProjector.apply(...)` гарантує їхню атомарність: при збої або `SIGKILL` (Експеримент B5) або фіксуються обидва (і статистика, і `offset`), або не фіксується жоден. Якби `offset` оновлювався *до* обробки — падіння призвело б до втрати подій; якби *після* — до повторної доставки. У поєднанні з опитуванням за збереженим `last_id` ми отримали доставку **at-least-once**, а завдяки перевірці `processed_events` — **ідемпотентну обробку** (де-факто exactly-once ефект для проєкції).

8. **У чому проблема `BIGSERIAL` як позиції в стрічці подій? Чому затримка в 2 с не є повним розв'язком?**  
   PostgreSQL виділяє значення `BIGSERIAL` (`nextval`) у момент `INSERT`, а видимим воно стає лише після `COMMIT`. Якщо конкурентна транзакція `T1 (id=10)` затрималася і закомітилася *пізніше* за `T2 (id=11)`, poller бачить і обробляє `11`, зберігає `last_id=11` і більше ніколи не прочитає `10`. Фільтр `occurred_at < now() - 2s` лише знижує ризик (більшість транзакцій тривають мілісекунди і встигають закомітитися за 2 с), але не усуває його на 100 % при довгих транзакціях (> 2 с через блокування чи паузу GC) або розбіжності системних годинників (clock skew) між інстансами. Повний розв'язок дає CDC (читання WAL LSN у порядку коміту) або брокер повідомлень.

9. **Чому `SystemIT` використовує `Awaitility` для звітів, а для балансу мерчанта — ні (у режимі `remote`)?**  
   Тому що `reporting-service` працює **асинхронно** через event feed із `safety-lag = 2s` та опитуванням раз на `500 ms` — після відповіді `201 Created` звіт є **eventually consistent** і оновлюється за ~2–3 с, тому тест чекає через `Awaitility`. Натомість `ledger-service` у режимі `remote` викликається **синхронно на критичному шляху** *до* завершення `POST /api/payments` (§5.3): коли клієнт отримує `201 Created`, проводки в `ledger_db` вже закомічені, тому `GET /api/merchants/{id}/balance` має **strong consistency** і повертає актуальний баланс миттєво.

10. **Опишіть три сценарії з C3. Який з них розв'язує ідемпотентність, а який ні? Чому?**  
    (1) `ledger-service` недоступний (`stop`) → `payments` відкочується і повертає `502 Bad Gateway`, хоча PSP вже авторизував платіж; (2) `ledger` записав проводки й закомітив `ledger_db`, а `payments` відкотився (`500`) → виникає **«сирітська» проводка** в `ledger_db`; (3) відповідь загубилася / `payments` упав після запису в `ledger`, а клієнт повторив запит із тим самим `paymentId` → без захисту створюються дублікати проводок і `2×` баланс.  
    Ідемпотентність `(payment_id, operation, account, direction)` (C4) **розв'язує лише Сценарій 3** (повтор безпечно повертає `200 OK` без нових рядків). Вона **не розв'язує Сценарій 1** (бо сервіс усе ще синхронний і недоступний) і **Сценарій 2** (якщо клієнт не повторює запит, ідемпотентність на боці `ledger` не здатна відкотити вже закомічену локальну транзакцію `ledger_db` — для цього потрібні Saga з компенсацією або двофазний стан + Outbox).

11. **Як розрахувати доступність синхронного ланцюга з `n` сервісів? Як асинхронна взаємодія змінює цей розрахунок?**  
    Для послідовного ланцюга з $n$ незалежних синхронних сервісів із доступністю $A_i$ кожного (наприклад, $0.999$) загальна доступність дорівнює добутку: $A = \prod_{i=1}^n A_i = 0.999^n$ (при $n=1$: $99.90\% \approx 8.76$ год простою/рік; при $n=2$: $99.8001\% \approx 17.51$ год; при $n=4$: $99.6006\% \approx 34.99$ год; при $n=6$: $99.4015\% \approx 52.43$ год). Винесення сервісів в **асинхронну взаємодію** (`reporting`, `notifications`) виключає їх із критичного шляху запиту `POST /api/payments`, зменшуючи $n$ (наприклад, з $n=6$ до $n=4$ у цільовій схемі, або залишаючи $n=1$ у Частині B) — тим самим падіння периферійних сервісів не знижує доступність прийому платежів.

12. **Які елементи опису архітектури вимагає ISO/IEC/IEEE 42010? Як вони відповідають рівням C4 та ADR?**  
    Стандарт вимагає: (1) **зацікавлених сторін (stakeholders)** та їхні **занепокоєння (concerns)**; (2) **точки зору (viewpoints)** — правила побудови подань для конкретних сторін; (3) **подання (views)** і моделі в них; (4) **відповідності (correspondences)** та правила узгодженості між поданнями; (5) **обґрунтування рішень (architecture rationale)**. У нашій роботі рівні C4 (`L1 System Context`, `L2 Container`, `Dynamic`, `Deployment`) реалізують окремі **viewpoints і views** зі спільної моделі `workspace.dsl`, доповнені табличним поданням `Data Ownership`, а **ADR-001..007** фіксують **architecture rationale**, прив'язане до stakeholder concerns.

13. **Чому спільна бібліотека доменних типів між сервісами шкідлива? Чим її замінити?**  
    Спільна бібліотека (`shared-domain.jar`) створює **зчеплення часу збірки та розгортання**: будь-яка зміна її класу змушує перекомпілювати, тестувати й координовано перерозгортати всі сервіси одночасно, перетворюючи архітектуру на розподілений моноліт, а також провокує витік внутрішніх деталей домену постачальника. Замість неї кожен сервіс має **власні локальні DTO** (із *tolerant reader*, наприклад `@JsonIgnoreProperties(ignoreUnknown = true)`), а взаємодія фіксується через **версіоновані контракти даних (Published Language)** — у нашому проєкті це JSON-схеми в [`contracts/payment-events/`](contracts/payment-events/v1-payment-completed.json), перевірені автоматичними контрактними тестами обох сторін (`PaymentEventsFeedContractTest`, `PaymentEventsConsumerContractTest`).

---

## 8. Загальні висновки

1. **Декомпозиція має спиратися на вимоги, а не на модулі чи папки:** вибір `reporting-service` першим (`ADR-004`) безпосередньо ізолював пікові `60 % CPU` аналітики від `1 000 req/s, p95 < 200 мс` платіжного ядра без втрати доступності оплат ($n=1$, $A=99.90\%$), що експериментально підтверджено в B5 (`220/220` успішних платежів при `stop` і `SIGKILL` `reporting-service`).
2. **Strangler Fig + HTTP Event Feed забезпечують безпечну еволюцію без «великого переписування»:** зовнішній контракт `:8080` залишився незмінним (`SystemIT` 9/9), `payments.payment_events` у тій самій транзакції + `processed_events` і `consumer_offset` у споживачі гарантували нуль втрат і нуль дублікатів при аварійному завершенні процесу, а `contracts/payment-events/` замінили потребу в `shared-domain.jar`.
3. **Фізична межа на критичному шляху (`ledger-service`) радикально змінює гарантії системи:** як довів експеримент C3, за межею процесу зникає безкоштовна локальна ACID-транзакція, падає доступність ($0.999^2$), з'являються «сирітські» проводки та дублікати при повторах. Ідемпотентність C4 (`ux_ledger_idem`) повністю лікує повторні запити (Сценарій 3), але не усуває часткові відмови при падінні викликача (Сценарій 2), що обґрунтовує необхідність **Saga / Transactional Outbox** і патернів стійкості у наступних етапах еволюції (`ADR-007`).
4. **Єдина модель C4 + ISO/IEC/IEEE 42010 + ADR робить архітектуру перевірюваною та прозорою:** [`workspace.dsl`](docs/c4/workspace.dsl), [`AD.md`](docs/architecture/AD.md) та [`ADR-001..007`](docs/adr/) однозначно пов'язують вимоги стейкхолдерів із кодом, міграціями БД, тестами (`54/54` зелених) і відомими архітектурними ризиками.
