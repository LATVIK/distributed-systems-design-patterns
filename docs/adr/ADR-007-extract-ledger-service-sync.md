# ADR-007: Виділення `ledger-service` у синхронний сервіс (Branch by Abstraction)

**Статус:** Прийнято з відомими ризиками (Accepted with known risks)  
**Дата:** 2026-12-18  
**Контекстна система:** Payment Platform (`payments-app` → `ledger-service`)

---

## Контекст

За вимогами домену модуль `ledger` забезпечує бухгалтерський облік за подвійним записом (`DEBIT == CREDIT` між `PLATFORM_CLEARING` та `MERCHANT`) і має високу вимогу сильної узгодженості (§5.1). Нова вимога §5.3 посилює цю залежність: **платіж може бути підтверджений (`COMPLETED`) лише після успішної авторизації провайдером і успішного запису в `ledger`**.

У ЛР № 1 (`ADR-001`) та Частині B модуль `ledger` працював усередині `payments-app` у межах однієї локальної ACID-транзакції з `payments`, що гарантувало атомарність статусу платежу та проводок (`AtomicityIT`). У Частині C виконується архітектурний «поворот»: ми виносимо `ledger` в окремий синхронний сервіс **`ledger-service`** (`:8082`, БД `ledger_db`) — не тому, що це оптимально на поточному етапі, а щоб зафіксувати реальну інженерну ціну втрати спільної транзакції на мережевій межі.

---

## Рішення

1. **Виділити `ledger-service` (:8082) із власною БД `ledger_db` (`public.ledger_entries`):**
   - Сервіс не має залежності від `payments-app` і містить власні DTO та контролер `LedgerController`:
     - `POST /ledger/captures` `{paymentId, merchantId, amountMinor, currency}` → `201 Created` (`200 OK` на повторі);
     - `POST /ledger/refunds` `{paymentId, merchantId, amountMinor, currency}` → `201 Created` (`200 OK` на повторі);
     - `GET /ledger/merchants/{merchantId}/balance?currency=UAH` → `200 OK` `{amountMinor, currency}`.
   - Інваріант подвійного запису (`verifyDoubleEntryInvariant`: непорожній набір, 1 валюта, `SUM(DEBIT) == SUM(CREDIT)`) перевіряється всередині `LedgerService` у локальній транзакції `ledger_db`.
2. **Застосувати Branch by Abstraction + ACL у `payments-app`:**
   - Публічний інтерфейс `com.acme.pay.ledger.LedgerApi` та зовнішній контролер `MerchantController` (`GET /api/merchants/{id}/balance`, що віддає `balanceMinor`) залишаються без змін.
   - Реалізовано `HttpLedgerClient` — Anti-Corruption Layer (ACL), який перекладає доменні Value Objects у HTTP-виклики та мапить поле `amountMinor` від `ledger-service` назад у `Money` (і далі у `balanceMinor` на `:8080`).
   - Конфігурація `LedgerWiring` за прапорцем `ledger.mode` (`local` / `remote`, типово `remote`) обирає між локальним `LedgerService` та `HttpLedgerClient`, дозволяючи миттєвий відкат без зміни коду.
   - Таймаути `RestClient` навмисно залишені за замовчуванням для виявлення режимів відмови; у `ApiExceptionHandler` додано мапінг `RestClientException` → `502 Bad Gateway` (щоб `UnresolvedAddressException` при зупиненому контейнері не маскувався під `400 Bad Request`).
3. **Запровадити ідемпотентний запис у `ledger-service` (Крок C4):**
   - Міграція `V2__ledger_idempotency.sql` додає колонку `operation VARCHAR(16)` (`CAPTURE` | `REFUND`) та унікальний індекс `ux_ledger_idem ON ledger_entries (payment_id, operation, account, direction)`.
   - Повторний запит із тим самим `(paymentId, operation)` і тими самими параметрами повертає **`200 OK`** без створення нових рядків; інша сума, валюта чи мерчант для того самого ключа повертають **`409 Conflict`** (`LedgerConflictException`).
   - Для безпечної обробки конкурентної гонки (`LedgerIdempotencyIT`) кожен запис виконується у `TransactionTemplate` (`PROPAGATION_REQUIRES_NEW`), а при `DataIntegrityViolationException` відкривається чиста транзакція читання `readTx` і повертається результат першої транзакції.

---

## Альтернативи

1. **Залишити `ledger` модулем усередині `payments-app` (`ledger.mode=local`, `ADR-001`).**
   - *Коментар:* з погляду SLA, ACID та продуктивності це кращий варіант для поточного обсягу трафіку (1:1 з платежами), тому прапорець `ledger.mode=local` збережено як механізм відкату. Проте без фізичного виділення неможливо експериментально зафіксувати часткові відмови та необхідність ідемпотентності/Saga.
2. **Асинхронний запис у `ledger-service` через стрічку подій (`payment_events`).**
   - *Чому відхилено:* порушує бізнес-вимогу §5.3 (`COMPLETED` лише *після* успішного запису в `ledger`) і переводить баланс мерчанта в eventual consistency, що ламає негайну перевірку `GET /api/merchants/{id}/balance` у `SystemIT`.
3. **Розподілені транзакції 2PC / XA між `payments_db` та `ledger_db`.**
   - *Чому відхилено:* несумісно з HTTP/REST-межею, створює тривалі блокування при збоях координатора та все одно не охоплює зовнішнього PSP.

---

## Наслідки та відомі ризики (Trade-offs & Known Risks)

### Позитивні наслідки
- **Підтверджена замінність (Branch by Abstraction):** усі **54 / 54** тести включно з `SystemIT` (9/9) проходять як із `LEDGER_MODE=remote`, так і з `LEDGER_MODE=local`.
- **Локальний подвійний запис збережено:** усередині `ledger_db` інваріант `DEBIT == CREDIT` лишається атомарним.
- **Усунено дублювання при повторах (Сценарій 3, Крок C4):** до впровадження C4 повтор `P3` створював `4` проводки й подвоював баланс (`6000` замість `3000`); після C4 повтор `P3_c4` залишив рівно `2` первісні проводки та точний баланс `3000` (`1×`), а паралельний тест 4 потоків у `LedgerIdempotencyIT` дав `1 × 201 + 3 × 200` і рівно `2` рядки в БД.

### Відомі нерозв'язані ризики (зафіксовані в Експерименті C3)
1. **Втрата спільної ACID-транзакції та «сирітські» проводки (Сценарій 2 — НЕ розв'язано ідемпотентністю):**
   - `ledger_db` комітить проводки й віддає `201 Created` *до* коміту `payments_db`. Якщо `payments-app` падає після виклику `ledger` (`faults.fail-after-ledger=true`) і клієнт **не повторює** запит із тим самим `paymentId`, у `ledger_db` назавжди лишається «сирітська» проводка, а в `payments_db` платежу немає (виявлено звіркою `comm -3 p_c4.txt l_c4.txt` → `00000000-0000-4000-8000-000000000012`).
2. **Неузгодженість із зовнішнім PSP (Сценарії 1 і 2):**
   - `ProviderApi.authorize(...)` виконується *до* `ledgerApi.recordCapture(...)`. При недоступності `ledger-service` (`502 Bad Gateway` у Сценарії 1) або падінні `payments-app` (Сценарій 2) провайдер уже авторизував кошти (`approved`), але компенсуючого виклику void/refund не виконується.
3. **Падіння доступності критичного шляху ($n=1 \to n=2$):**
   - `ledger-service` стоїть на синхронному шляху оплати: доступність `POST /api/payments` знижується з $0.999^1 = 99.9000\%$ (`8.76` год/рік) до $0.999^2 = 99.8001\%$ (`17.51` год/рік простою). Повна зупинка `ledger-service` блокує нові платежі (`502`) та читання балансів.
4. **Неналаштовані таймаути за замовчуванням та відсутність Circuit Breaker (`HttpLedgerClient`):**
   - `HttpLedgerClient` використовує стандартні налаштування `RestClient` без явних `connect/read` таймаутів, Circuit Breaker та обмеження паралелізму; оскільки виклик виконується всередині `@Transactional` методу `PaymentService.createPayment(...)`, повільна мережа до `ledger-service` знову загрожує вичерпанням пулу `HikariPool-1`.
5. **Обмеженість простої звірки за ідентифікаторами (`comm -3`):**
   - Перевірка `SELECT DISTINCT payment_id` виявляє лише відсутні або «сирітські» `payment_id`, але не бачить дублювань (як `P3` до C4) чи розходжень сум — потрібні агреговані звірки за кількістю та сумою проводок.

### Посилання на подальші роботи, де ризики будуть розв'язані
- **Шаблон Saga (Orchestration / Choreography з компенсуючими діями `POST /ledger/refunds` та void у PSP) або двофазна локальна фіксація (`AUTHORIZED` + Outbox-оркестрація):** розв'язує проблему «сирітських» проводок (Сценарій 2) та неузгодженості з PSP у наступних лабораторних роботах із патернів надійності розподілених систем.
- **Transactional Outbox + Debezium CDC / брокер повідомлень:** гарантована міжсервісна координація та доставка подій без прогалин `BIGSERIAL`.
- **Патерни стійкості (Resilience: явні Timeouts, Circuit Breaker, Bulkhead та виведення зовнішніх HTTP-викликів за межі локальних `@Transactional`):** захист від каскадного зависання `payments-app` при деградації `ledger-service` чи PSP.
