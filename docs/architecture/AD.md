# Architecture Description: Payment Platform (ISO/IEC/IEEE 42010:2022)

## 1. Ідентифікація документа (Document Identification)

| Атрибут | Значення |
| :--- | :--- |
| **Система** | **Payment Platform** |
| **Версія AD** | `1.0` (Фінальна для ЛР № 2) |
| **Автор** | Віталій Косолапов |
| **Дата** | `2026-12-18` |
| **Стандарт** | `ISO/IEC/IEEE 42010:2022` (*Software, systems and enterprise — Architecture description*) |
| **Базовий стан / Конфігурація** | Багатомодульний Maven-проєкт (`payments-app`, `reporting-service`, `ledger-service`, `system-tests`), режим за замовчуванням `ledger.mode=remote`, `faults.fail-after-ledger=false` |
| **Єдина модель C4 (Architecture-as-Code)** | [`docs/c4/workspace.dsl`](../c4/workspace.dsl) |
| **Реєстр архітектурних рішень (ADR)** | [`ADR-001`](../adr/ADR-001-ledger-module-sync-api.md), [`ADR-002`](../adr/ADR-002-async-events-for-notifications-and-reporting.md), [`ADR-003`](../adr/ADR-003-schema-per-module-single-db.md), [`ADR-004`](../adr/ADR-004-extract-reporting-service-first.md), [`ADR-005`](../adr/ADR-005-http-event-feed-for-reporting.md), [`ADR-006`](../adr/ADR-006-database-per-service-shared-postgres-instance.md), [`ADR-007`](../adr/ADR-007-extract-ledger-service-sync.md) |

### Призначення та межі опису

Цей документ описує архітектуру **Payment Platform** після еволюції від модульного моноліту (ЛР № 1) до розподіленої системи з трьох незалежних Spring Boot-сервісів: `payments-app` (`:8080`), `reporting-service` (`:8081`) та `ledger-service` (`:8082`). Застосовано шаблони поступової міграції **Strangler Fig** (для `reporting-service` через HTTP-стрічку подій і фасад) та **Branch by Abstraction** (для `ledger-service` через незмінний інтерфейс `LedgerApi` і перемикач `ledger.mode=local|remote`).

---

## 2. Зацікавлені сторони та занепокоєння (Stakeholders & Concerns)

| № | Зацікавлена сторона (Stakeholder) | Основні занепокоєння (Concerns) | Пов'язані точки зору (Viewpoints) |
|---:|---|---|---|
| **S1** | **Merchant** *(зовнішній клієнт API)* | Збереження зовнішніх контрактів `:8080` без змін; пропускна здатність **`1 000 req/s` та `p95 < 200 мс`**; висока доступність оплат; негайна точність балансу (`GET /api/merchants/{id}/balance`); чесна індикація деградації звітів (`503`) замість нулів. | Context, Container, Dynamic |
| **S2** | **Фінансовий відділ / Аудитор** | Дотримання інваріанту подвійного запису (`DEBIT == CREDIT`); виконання вимоги §5.3 (`COMPLETED` лише після `ledger`); відсутність дублювання проводок при повторах; механізм звірки (reconciliation) розбіжностей між `payments_db` та `ledger_db`. | Container, Dynamic, Data Ownership |
| **S3** | **SRE / DevOps** | Незалежний запуск, оновлення й масштабування сервісів; ізоляція `60 % CPU` аналітики від платіжного ядра; ізоляція збоїв (`reporting-service` не ламає платежі); контроль портів/контейнерів (`8080`, `8081`, `8082`, `5432`), мережевих таймаутів і поведінки єдиного контейнера `postgres`. | Container, Deployment, Dynamic |
| **S4** | **Команда розробки** | Автономність сервісів; відсутність спільного JAR (`shared-domain.jar`); версіоновані JSON-контракти (`contracts/payment-events/v1-*.json`); захист внутрішніх меж модулів у `payments-app` (`ModularityTests`, `ArchitectureRules`); миттєвий відкат `ledger.mode=local`. | Container, Dynamic, Data Ownership |
| **S5** | **Регулятор / PCI DSS** | Локалізація та мінімізація розповсюдження карткових токенів (`card_token`), чіткі межі зберігання даних та ізоляція доступу на рівні ролей СУБД (`REVOKE CONNECT ... FROM PUBLIC`). | Context, Data Ownership, Deployment |
| **S6** | **Product Owner / Бізнес-власник** | Безперервність прийому платежів (цільова доступність $A$ критичного шляху), прозора вартість архітектурних меж (порівняння асинхронного `reporting` і синхронного `ledger`), керований план усунення ризиків у наступних етапах. | Context, Container, Dynamic |

---

## 3. Архітектурні точки зору (Architecture Viewpoints)

Кожна точка зору визначає аудиторію, цільові concerns, нотацію та правила побудови відповідного подання.

| Точка зору (Viewpoint) | Аудиторія (Stakeholders) | Адресовані занепокоєння (Concerns) | Нотація / Джерело моделі | Правила побудови та конвенції |
|---|---|---|---|---|
| **1. Context Viewpoint** | Merchant (S1), Регулятор (S5), Product Owner (S6) | Зовнішні межі системи, актори, зовнішні залежності (`PSP`, `ML / Risk Engine`, `Email / SMS / Webhook Gateway`), синхронність/асинхронність. | C4 Level 1 (`systemContext platform` у [`workspace.dsl`](../c4/workspace.dsl)) | Позначати всіх зовнішніх провайдерів як зовнішні системи (`External`); кожна лінія вказує напрямок, протокол і `sync`/`async`. |
| **2. Container Viewpoint** | Усі технічні та продуктові сторони (S1–S4, S6) | Декомпозиція на розгортання та сховища (`payments-app`, `reporting-service`, `ledger-service`, 3 БД), протоколи, напрямки залежностей, ACL і фасади. | C4 Level 2 (`container platform` у [`workspace.dsl`](../c4/workspace.dsl)) | Кожен сервіс звертається **виключно до власної БД**; кожна стрілка має протокол та `sync` (суцільна лінія) або `async` (пунктирна зелена лінія). |
| **3. Dynamic & Runtime Behavior Viewpoint** | Merchant (S1), Фінвідділ (S2), SRE (S3), Розробники (S4), PO (S6) | Послідовність кроків `POST /api/payments` (`ledger.mode=remote`), межі локальних ACID-транзакцій, момент коміту `ledger_db` vs `payments_db`, асинхронний `2s` lag. | C4 Dynamic (`dynamic platform` у [`workspace.dsl`](../c4/workspace.dsl)) | Кроки нумеруються строго в порядку виконання; явно вказуються межі транзакцій (`single ACID TX` vs `local TX`) та асинхронний polling. |
| **4. Deployment Viewpoint** | SRE / DevOps (S3), Регулятор (S5) | Фізичне розміщення контейнерів у середовищі `Docker Compose`, образи, порти, мережа, ізоляція кількох БД в одному інстансі PostgreSQL. | C4 Deployment (`deployment platform "Docker Compose"` у [`workspace.dsl`](../c4/workspace.dsl)) | Усі контейнери мають відповідати [`docker-compose.yml`](../../docker-compose.yml), портам `:8080`, `:8081`, `:8082`, `:5432` та [`init.sql`](../../infra/postgres/init.sql). |
| **5. Data Ownership Viewpoint** | Фінвідділ (S2), SRE (S3), Розробники (S4), Регулятор (S5) | Принцип *database-per-service*, власники БД/схем/таблиць, ідемпотентність, відсутність cross-DB `FK`/`JOIN`, розміщення `card_token`. | Таблиця володіння даними + DDL ([`init.sql`](../../infra/postgres/init.sql), Flyway-міграції) | Рівно 1 власник на БД; перехресні зв'язки лише за логічними UUID (`payment_id`, `event_id`); чутливі `card_token` лише в `payments_db`. |

---

## 4. Архітектурні подання (Architecture Views)

Усі діаграми C4 (п. 4.1–4.4) згенеровано з єдиної моделі [`docs/c4/workspace.dsl`](../c4/workspace.dsl) за допомогою `structurizr/structurizr` (валідовано без помилок) та відрендерено у векторний формат SVG.

### 4.1. System Context View (C4 L1)

![C4 L1 System Context — Payment Platform](../c4/export/c4-l1-system-context.svg)

**Опис подання:**
- **`Merchant`** взаємодіє виключно з єдиною зовнішньою точкою входу **Payment Platform** (`HTTPS/JSON, sync` на `:8080`).
- **Payment Platform** синхронно інтегрується з двома зовнішніми залежностями критичного шляху: **`PSP (3 External Providers)`** (авторизація/повернення, захищено ACL) та **`ML / Risk Engine`** (оцінка ризику), а також асинхронно передає повідомлення до **`Email / SMS / Webhook Gateway`**.
- *Примітка про межі реалізації ЛР № 2:* у поточному навчальному середовищі зовнішні системи імітуються всередині `payments-app` (`MockProviderClient` для PSP, правила `AMOUNT_LIMIT`/`VELOCITY` у `FraudService` і запис у `notifications.notification_log` через `NotificationService`), що дозволяє безшовну заміну на реальні клієнти без зміни архітектурних меж.

---

### 4.2. Container View (C4 L2)

![C4 L2 Container — Payment Platform](../c4/export/c4-l2-container.svg)

**Опис контейнерів та міжконтейнерних контрактів:**

| Контейнер | Технологія / Порт | Відповідальність та ключові компоненти | Вхідні / Вихідні інтерфейси |
|---|---|---|---|
| **`payments-app`** | Java 21, Spring Boot `3.4.5` (`:8080`) | Ядро оркестрації (`PaymentService`, `PaymentController`), модулі `fraud`, `provider` (ACL), `notifications` (`@ApplicationModuleListener`), журнал подій (`PaymentEventJournal`, `PaymentEventFeedController`), фасад Strangler Fig (`ReportingFacadeController` + `ReportingFacadeClient`) та клієнт `HttpLedgerClient` (ACL, `LedgerWiring`). | Публікує `/api/payments/**`, `/api/merchants/{id}/balance`, фасад `/api/reports/**`, внутрішній feed `/internal/feed/payment-events`. Викликає `ledger-service` (`sync`), `reporting-service` (`sync` проксі звітів). |
| **`reporting-service`** | Java 21, Spring Boot `3.4.5` (`:8081`) | Споживач стрічки подій (`PaymentEventsPoller` кожні `500 ms` через `FeedClient`, `StatsProjector`) та read-API звітності (`ReportController`, `ReportService`). Власний tolerant reader `PaymentEventDto` (`@JsonIgnoreProperties(ignoreUnknown = true)`). | Споживає `GET /internal/feed/payment-events` (`HTTP polling, async`). Надає `GET /api/reports/daily` (`sync` для фасаду `:8080`). |
| **`ledger-service`** | Java 21, Spring Boot `3.4.5` (`:8082`) | Сервіс подвійного запису (`DEBIT == CREDIT`, `LedgerService`), ідемпотентної фіксації за `(payment_id, operation)` та розрахунку балансів мерчантів (`LedgerController`). | Надає `POST /ledger/captures`, `POST /ledger/refunds`, `GET /ledger/merchants/{merchantId}/balance` (`HTTP/JSON, sync`). |
| **`payments_db`** | PostgreSQL 16 (`:5432`) | Схеми `payments`, `fraud`, `notifications` (+ `ledger` лише для `ledger.mode=local`). | JDBC (`sync`, `payments`). |
| **`reporting_db`** | PostgreSQL 16 (`:5432`) | Схема `public`: `daily_merchant_stats`, `consumer_offset`, `processed_events`. | JDBC (`sync`, `reporting`). |
| **`ledger_db`** | PostgreSQL 16 (`:5432`) | Схема `public`: `ledger_entries` (з індексом ідемпотентності `ux_ledger_idem`). | JDBC (`sync`, `ledger`). |

---

### 4.3. Dynamic View: потік «Create Payment» (`POST /api/payments`, `ledger.mode=remote`)

![C4 Dynamic — Create Payment](../c4/export/c4-dynamic-create-payment.svg)

**Покрокове виконання в runtime (`PaymentService.createPayment`):**

1. **Крок 1 (`sync HTTPS/JSON`):** `Merchant` надсилає `POST /api/payments` (`merchantId`, `amountMinor`, `currency`, `cardToken`) на `payments-app` (`:8080`). `PaymentService` відкриває `@Transactional` у `payments_db` і фіксує первинний стан `NEW`.
2. **Крок 2 (`sync`):** `payments-app` виконує перевірку антифроду (`FraudApi.check` → `FraudService` / цільовий `ML / Risk Engine`). При `REJECT` транзакція зберігає `FRAUD_REJECTED` і завершується.
3. **Крок 3 (`sync`):** `payments-app` викликає `ProviderApi.authorize` (захищений ACL до зовнішніх `PSP`). При `tok_decline` фіксується `DECLINED`; при `tok_error` кидається `ProviderUnavailableException` (`5xx`, повний відкат `payments_db`).
4. **Крок 4 (`sync HTTP/JSON`):** після успішної авторизації в PSP (`providerRef`) `payments-app` через `HttpLedgerClient` (ACL, прапорець `ledger.mode=remote`) викликає `POST http://ledger-service:8082/ledger/captures`.
5. **Крок 5 (`JDBC, local TX у ledger_db`):** `ledger-service` у власній ізольованій транзакції (`writeTx`, `PROPAGATION_REQUIRES_NEW`) записує 2 проводки (`PLATFORM_CLEARING DEBIT` + `MERCHANT CREDIT` з `operation = 'CAPTURE'` та індексом `ux_ledger_idem`), перевіряє `verifyDoubleEntryInvariant` та **комітить `ledger_db`** (`201 Created`, або `200 OK` при ідемпотентному повторі). *Важливо:* з цього моменту проводки вже зафіксовані незалежно від подальшої долі транзакції `payments_db`.
6. **Крок 6 (`JDBC, single ACID TX у payments_db`):** `payments-app` переводить платіж у статус `COMPLETED`, публікує `PaymentCompleted`, синхронний слухач `PaymentEventJournal` (`@EventListener`) вставляє запис у `payments.payment_events`, після чого **`payments_db` виконує єдиний `COMMIT`** і клієнт отримує `201 Created`. *(Якщо тут спрацьовує збій або `faults.fail-after-ledger=true`, `payments_db` відкочується, залишаючи в `ledger_db` «сирітську» проводку — див. розділ 7).*
7. **Крок 7 (`async, AFTER_COMMIT`):** після успішного коміту `payments_db` асинхронний слухач `PaymentNotificationListener` (`@ApplicationModuleListener`) записує подію сповіщення (цільова інтеграція з `Email / SMS / Webhook Gateway`).
8. **Крок 8 (`HTTP polling, async`):** `reporting-service` через `PaymentEventsPoller` (кожні `500 ms`) опитує `GET /internal/feed/payment-events?after=<last_id>&limit=100`. `PaymentEventFeedController` повертає лише закомічені події, старші за `safety-lag` (`2s`).
9. **Крок 9 (`JDBC, local TX у reporting_db`):** `StatsProjector.apply(...)` для кожної події в одній локальній `@Transactional` транзакції перевіряє `processed_events`, оновлює `daily_merchant_stats`, зберігає `ProcessedEventEntity` та просуває `consumer_offset.last_id`.

---

### 4.4. Deployment View (`docker-compose.yml`)

![C4 Deployment — Docker Compose](../c4/export/c4-deployment-docker-compose.svg)

| Сервіс у `docker-compose.yml` | Образ / Базовий runtime | Порти (Host:Container) | Ключові змінні середовища | Мережева та DB-ізоляція |
|---|---|---|---|---|
| **`payments-app`** | `eclipse-temurin:21-jre-alpine` (`payments-app/Dockerfile`) | `8080:8080` | `SPRING_DATASOURCE_URL=.../payments_db`, `LEDGER_MODE=remote`, `LEDGER_BASE_URL=http://ledger-service:8082`, `REPORTING_BASE_URL=http://reporting-service:8081`, `FAULTS_FAIL_AFTER_LEDGER=false` | Працює в bridge-мережі Docker Compose; БД-доступ лише як користувач `payments`. |
| **`reporting-service`** | `eclipse-temurin:21-jre-alpine` (`reporting-service/Dockerfile`) | `8081:8081` | `SPRING_DATASOURCE_URL=.../reporting_db`, `PAYMENTS_BASE_URL=http://payments-app:8080` | Без вхідного доступу до `payments_db` / `ledger_db`; БД-доступ лише як `reporting`. |
| **`ledger-service`** | `eclipse-temurin:21-jre-alpine` (`ledger-service/Dockerfile`) | `8082:8082` | `SPRING_DATASOURCE_URL=.../ledger_db` | Жодного вихідного трафіку до інших сервісів; БД-доступ лише як `ledger`. |
| **`postgres`** | `postgres:16-alpine` | `5432:5432` | `POSTGRES_USER=postgres`, ініціалізація `./infra/postgres/init.sql` (`postgres_lr2_data` volume) | Містить усі 3 БД, доступ до кожної закрито через `REVOKE CONNECT ... FROM PUBLIC`. |

---

### 4.5. Data Ownership View (Володіння даними, §5.4)

| База даних | Єдиний сервіс-власник | Користувач БД | Схеми та таблиці | Обмеження доступу, індекси та PCI DSS межі |
|---|---|---|---|---|
| **`payments_db`** | **`payments-app`** | `payments` | `payments.payments`, `payments.payment_events` (`V2_1`), `fraud.fraud_decisions`, `notifications.notification_log` *(+ legacy `ledger.ledger_entries` лише для `ledger.mode=local`)* | Схему `reporting` повністю видалено (`V2_2__drop_reporting.sql`). Лише тут зберігаються **`card_token`** (`payments.payments`, `fraud.fraud_decisions`); `payment_events` не містить карткових токенів! `REVOKE CONNECT ... FROM PUBLIC`. |
| **`reporting_db`** | **`reporting-service`** | `reporting` | `public.daily_merchant_stats` (`uq_daily_merchant_stats_merchant_day`), `public.consumer_offset`, `public.processed_events` | Zero PII / zero `card_token`. Зберігає лише агрегати по `(merchant_id, day)` і метадані at-least-once доставки. Заборонено доступ іншим сервісам (`REVOKE CONNECT`). |
| **`ledger_db`** | **`ledger-service`** | `ledger` | `public.ledger_entries` (`V1` + `V2`: `operation`, унікальний індекс `ux_ledger_idem (payment_id, operation, account, direction)`) | Zero `card_token`. Зв'язок із платежами виключно за логічним `payment_id UUID` без зовнішніх ключів. Інваріант `DEBIT == CREDIT` гарантується сервісом у локальній TX. |

---

## 5. Правила відповідності та верифікація (Correspondences & Verification)

| № | Правило відповідності (Correspondence Rule) | Пов'язані подання / Артефакти | Метод і фактичний статус перевірки |
|---:|---|---|---|
| **C-1** | Кожна БД на діаграмі C4 L2 (`payments_db`, `reporting_db`, `ledger_db`) має рівно одного сервіса-власника в Data Ownership View та ізольованого користувача в PostgreSQL. | C4 L2 ↔ Data Ownership ↔ [`init.sql`](../../infra/postgres/init.sql) | **Виконано:** 3 БД ↔ 3 власники (`payments`, `reporting`, `ledger`); `REVOKE CONNECT ... FROM PUBLIC`; `docker exec ... psql -U reporting -d payments_db` повертає `FATAL: permission denied`. |
| **C-2** | Кожен зв'язок між сервісами та зовнішніми системами на C4 L1/L2/Deployment має явний протокол і позначку `sync`/`async`, узгоджену з кодом клієнтів. | C4 L1/L2/Deployment ↔ код (`HttpLedgerClient`, `ReportingFacadeClient`, `FeedClient`) | **Виконано:** `workspace.dsl` маркує кожен зв'язок (`HTTPS/JSON, sync`, `HTTP/JSON, sync`, `HTTP polling, async`, `JDBC, sync (ACID TX)`), візуально розрізнені суцільними та пунктирними стрілками. |
| **C-3** | Усі контейнери та порти на C4 L2 точно відповідають Deployment View та конфігурації `docker-compose.yml`. | C4 L2 ↔ C4 Deployment ↔ [`docker-compose.yml`](../../docker-compose.yml) | **Виконано:** 3 app-контейнери (`:8080`, `:8081`, `:8082`) + 3 БД у контейнері `postgres:16-alpine` (`:5432`); `SystemIT` піднімає цей стек через `ComposeContainer` і перевіряє готовність усіх 3 портів. |
| **C-4** | Усі зовнішні сценарії `Merchant` із C4 L1/Dynamic зберігають контракт ЛР № 1 виключно на `:8080` незалежно від фізичної декомпозиції. | C4 L1/Dynamic ↔ `SystemIT` (`system-tests`) | **Виконано:** усі **9 / 9** чорно-скринькових тестів `SystemIT` проходять як у `ledger.mode=remote`, так і в `ledger.mode=local`. |
| **C-5** | Вилучення `reporting` з `payments-app` і додавання Strangler Fig фасаду не порушили внутрішніх модульних меж `payments-app`. | C4 L2 ↔ `ModularityTests` + `ArchitectureRules` + `PaymentPlatformApplicationTests` | **Виконано:** `ModularityTests` (2) і `ArchitectureRules` (8, включно з `no_reporting_module_in_payments_app`, `no_dependencies_on_reporting_package`, `facade_stays_isolated_from_domain_modules`, `entity_table_schema_matches_module`) — зелені; 0 cross-schema FK у `payments_db`. |
| **C-6** | Асинхронний потік подій між `payments-app` і `reporting-service` (кроки 6 і 8–9 Dynamic View) відповідає єдиній опублікованій схемі без спільного JAR. | C4 Dynamic ↔ [`contracts/payment-events/`](../../contracts/payment-events/v1-payment-completed.json) | **Виконано:** `pom.xml` не містить спільного модуля; `PaymentEventsFeedContractTest` (постачальник) і `PaymentEventsConsumerContractTest` (споживач з `@JsonIgnoreProperties(ignoreUnknown = true)`) — зелені. |

---

## 6. Архітектурне обґрунтування (Architecture Rationale)

| Занепокоєння (Stakeholder Concerns) | Обране архітектурне рішення (ADR) | Як рішення адресує занепокоєння |
|---|---|---|
| **SLA оплати `1 000 req/s, p95 < 200 ms` vs `60 % CPU` звітності** (S1, S3, S6) | [`ADR-004`](../adr/ADR-004-extract-reporting-service-first.md) | Виносить `reporting` із JVM/БД ядра за шаблоном Strangler Fig, зберігаючи критичний шлях оплати $n=1$ (при асинхронному `reporting`) і незмінну точку входу `:8080`. |
| **Ізоляція збоїв і надійна доставка подій без Kafka/спільного JAR** (S1, S3, S4) | [`ADR-002`](../adr/ADR-002-async-events-for-notifications-and-reporting.md), [`ADR-005`](../adr/ADR-005-http-event-feed-for-reporting.md) | Публікує `PaymentCompleted`/`PaymentRefunded` у `payments.payment_events` у тій самій транзакції; `reporting-service` асинхронно дочитує їх з ідемпотентністю (`processed_events` + `consumer_offset`). |
| **Database-per-Service та захист `card_token`** (S2, S3, S4, S5) | [`ADR-003`](../adr/ADR-003-schema-per-module-single-db.md), [`ADR-006`](../adr/ADR-006-database-per-service-shared-postgres-instance.md) | 3 окремі БД і ролі з `REVOKE CONNECT ... FROM PUBLIC` унеможливлюють cross-DB `JOIN`/`FK` на рівні PostgreSQL і обмежують зберігання `card_token` лише `payments_db`. |
| **Сильна узгодженість фінансів, подвійний запис і ціна мережевої межі** (S1, S2, S4, S6) | [`ADR-001`](../adr/ADR-001-ledger-module-sync-api.md), [`ADR-007`](../adr/ADR-007-extract-ledger-service-sync.md) | Переносить `ledger` у `ledger-service` через Branch by Abstraction (`HttpLedgerClient` ACL, відкат `ledger.mode=local`), додає DB-ідемпотентність (`ux_ledger_idem`) для захисту від дублювання при повторах та чесно фіксує нереалізовані ризики втрати ACID. |

---

## 7. Відомі проблеми та відкриті питання (Known Issues & Open Questions)

Усі перелічені нижче проблеми експериментально виявлені та підтверджені в ході робіт B2, B5, C3, C4 і зафіксовані як відкритий архітектурний борг у [`ADR-005`](../adr/ADR-005-http-event-feed-for-reporting.md), [`ADR-006`](../adr/ADR-006-database-per-service-shared-postgres-instance.md) та [`ADR-007`](../adr/ADR-007-extract-ledger-service-sync.md):

1. **Втрата спільної ACID-транзакції та «сирітські» проводки (Сценарій 2, C3/C4):**
   - `ledger_db` комітить проводки на кроці 5 *раніше*, ніж `payments_db` на кроці 6. Якщо `payments-app` аварійно завершується між кроками 5 і 6 (`faults.fail-after-ledger=true`) і клієнт **не повторює** запит із тим самим `paymentId`, у `ledger_db` лишається «сирітська» проводка (виявлено `comm -3 p_c4.txt l_c4.txt` → `00000000-0000-4000-8000-000000000012`). Ідемпотентність C4 лікує лише повторні запити (Сценарій 3), а не одиночний відкат викликача — необхідна **Saga з компенсуючими транзакціями** або двофазна локальна фіксація (`AUTHORIZED` + Outbox).
2. **Неузгоджені авторизації у зовнішньому PSP (Сценарії 1 і 2, C3):**
   - Авторизація у PSP (крок 3) виконується до `ledger` і `payments_db` commit. При відмові `ledger-service` (`502 Bad Gateway`) або відкаті `payments_db` (`500`) гроші на боці PSP вже авторизовані без компенсаційного void/reversal.
3. **Таймаути за замовчуванням і ризик вичерпання пулу БД в `HttpLedgerClient`:**
   - Клієнт `HttpLedgerClient` навмисно лишений із таймаутами `RestClient` за замовчуванням без Circuit Breaker і Bulkhead. Оскільки `ledgerApi.recordCapture(...)` викликається всередині `@Transactional` методу `PaymentService.createPayment(...)`, зависання `ledger-service` блокує JDBC-з'єднання `HikariPool-1` у `payments-app`.
4. **Зниження доступності та вплив негативного DNS-кешу JVM:**
   - Синхронний виклик `ledger-service` подвоює очікуваний річний простій оплат: $A = 0.999^2 = 99.8001\%$ (`17.51` год/рік проти `8.76` год/рік).
   - Під час експерименту B5 (`SIGKILL` контейнера `reporting-service`) виявлено, що при тимчасовому `NXDOMAIN` у Docker DNS стандартний негативний DNS-кеш JVM (`networkaddress.cache.negative.ttl = 10` с) затримував відновлення фасаду на `~10 s`, навіть коли сервіс уже стартував за `2.57 s`.
5. **Евристика `2s` safety-lag для `BIGSERIAL` у `payment_events`:**
   - Затримка `occurred_at < now() - 2s` не гарантує 100 % захисту від пропуску події, якщо паралельна транзакція в `payments_db` триває довше `2s` перед комітом або є clock skew між репліками. Повне вирішення — **Debezium CDC** по WAL LSN PostgreSQL.
6. **Спільний контейнер PostgreSQL як SPOF і shared I/O (`ADR-006`):**
   - Хоча `REVOKE CONNECT` фізично розділяє дані, єдиний процес `postgres:16-alpine` залишається спільною точкою відмови та ділить CPU/RAM/IOPS між OLTP (`payments_db`, `ledger_db`) та OLAP (`reporting_db`).
7. **Недостатність звірки `DISTINCT payment_id` (`comm -3`):**
   - Просте порівняння множин `payment_id` не ловить розбіжностей сум або дублікатів проводок (як `P3` до C4); продуктивна звірка має звіряти пару `(payment_id, COUNT(*), SUM(amount_minor))` за проміжками часу.
