# ADR-010: Шаблон Transactional Outbox із Polling Publisher (`OutboxRelay`)

**Статус:** Прийнято  
**Дата:** 2026-12-20  
**Контекстна система:** Payment Platform (`payments-app`, `payments_db`, `reporting-service`, Apache Kafka)

---

## Контекст

Після переходу на Apache Kafka ([ADR-008](ADR-008-kafka-instead-of-http-event-feed.md)) `payments-app` має одночасно оновлювати власну БД `payments_db` (PostgreSQL) і публікувати доменні події `PaymentCompleted` / `PaymentRefunded` у топік `payments.events`. Оскільки PostgreSQL і Kafka є двома незалежними розподіленими системами без спільної локальної ACID-транзакції, прямий подвійний запис (**Dual Write**) породжує три фундаментальні режими збою, експериментально відтворені в Частині B:

1. **Зв'язана доступність** (`events.mode=naive` + зупинена Kafka): синхронний `kafka.send().get()` всередині транзакції чекає `max.block.ms=3000` і падає з `TimeoutException` (HTTP `500` клієнту за ~3.32 с), відкочуючи платіж у `payments_db`. Недоступність брокера повністю блокує прийом платежів.
2. **Фантомна подія** (`events.mode=naive` + `faults.fail-after-publish=true`): подія вже записана в `payments.events`, після чого виняток відкочує транзакцію PostgreSQL (`0` рядків у `payments_db`, HTTP `500` клієнту). Повідомлення з Kafka відкотити неможливо — у звітності мерчанта з'являється неіснуючий платіж.
3. **Втрачена подія** (`events.mode=after-commit` + `faults.crash-before-publish=true` через `halt(1)`): платіж успішно закомічений у `payments_db` (`COMPLETED`), але процес падає у вікні між `COMMIT` БД і `kafka.send()`. Після перезапуску подія назавжди загублена (`0` нових повідомлень у Kafka).

Жодне переставляння `save()` і `send()` місцями не усуває всі три режими збою одночасно. Необхідне архітектурне рішення, що гарантує атомарну фіксацію факту платежу й факту події без 2PC/XA та не блокує прийом платежів при тимчасовій недоступності брокера.

---

## Альтернативи

| Варіант | Атомарність БД + події | Доступність при падінні Kafka | Порядок та затримка | Складність впровадження та експлуатації |
|---|---|---|---|---|
| **1. Публікація всередині бізнес-транзакції (`NaivePublisher`)** | Немає (ризик фантомної події при rollback) | Заблокована (зв'язана доступність) | Мінімальна (~мс), якщо брокер живий | Низька, але **неприйнятно** через втрату цілісності даних |
| **2. Публікація після коміту (`AfterCommitPublisher`)** | Немає (ризик втраченої події при збої після `COMMIT`) | Заблокована для доставки подій (виняток після коміту губить подію) | Мінімальна (~мс) | Низька, але **неприйнятно** через втрату подій |
| **3. Transactional Outbox + Polling Publisher (`OutboxRelay`, обрано)** | **Повна локальна ACID-атомарність** (`payments` + `payments.outbox` в одній транзакції PostgreSQL) | **Повна незалежність:** платежі приймаються штатно (`201 COMPLETED`), події накопичуються в `payments.outbox` і доставляються після підняття Kafka | Затримка опитування (`200 ms`); без проблеми out-of-order `BIGSERIAL` завдяки умові `WHERE published_at IS NULL` | Помірна: таблиця в БД + `@Scheduled` relay у `payments-app`; не потребує зовнішніх конекторів |
| **4. Transactional Outbox + CDC / Transaction Log Tailing (Debezium)** | **Повна локальна ACID-атомарність** (`payments.outbox` в одній транзакції PostgreSQL) | **Повна незалежність** (події лежать у WAL / `outbox`, доки брокер підніметься) | Мінімальна затримка (мілісекунди, читання WAL без polling-навантаження на БД) та строгий порядок за LSN WAL | Висока: потрібні Kafka Connect, Debezium PostgreSQL connector, `wal_level=logical`, replication slots, налаштування Outbox Event Router SMT |

---

## Рішення

1. **Створити таблицю `payments.outbox` (`V5_1__outbox.sql`):**
   - Поля: `id BIGSERIAL PRIMARY KEY`, `event_id UUID NOT NULL UNIQUE`, `aggregate_type VARCHAR(32) NOT NULL`, `aggregate_id VARCHAR(64) NOT NULL` (`paymentId`), `event_type VARCHAR(64) NOT NULL`, `payload JSONB NOT NULL`, `created_at TIMESTAMPTZ NOT NULL DEFAULT now()`, `published_at TIMESTAMPTZ`.
   - Частковий індекс для швидкого пошуку неопублікованих записів:
     `CREATE INDEX ix_outbox_unpublished ON payments.outbox (id) WHERE published_at IS NULL;`
2. **Атомарний запис через `OutboxWriter` (`events.mode=outbox`):**
   - `OutboxWriter` використовує синхронний `@EventListener` (а не `@TransactionalEventListener(AFTER_COMMIT)`), тому вставка в `payments.outbox` виконується **в тій самій транзакції PostgreSQL**, що й зміна статусу платежу (`OutboxAtomicityIT`).
3. **Асинхронна доставка через `OutboxRelay` (Polling Publisher):**
   - `@Scheduled(fixedDelayString = "${outbox.poll-interval-ms:200}")` у локальній транзакції вибирає до 100 неопублікованих рядків із `WHERE published_at IS NULL ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED`.
   - Для кожного рядка формує `ProducerRecord` (`key = aggregate_id`, headers `event_id`, `event_type`, JSON `payload`), синхронно чекає підтвердження брокера (`kafka.send(record).get(5, SECONDS)`) і проставляє `UPDATE payments.outbox SET published_at = now() WHERE id = ?`.
   - Перевірка за `published_at IS NULL` повністю усуває проблему пропуску транзакції з меншим `BIGSERIAL id`, яка закомітилася пізніше (MVCC приховує незакомічену транзакцію до моменту її коміту, після чого вона з'являється з `published_at IS NULL`).
4. **Пакетне очищення таблиці за розкладом (`cleanupPublished`):**
   - Раз на годину (`@Scheduled(fixedDelayString = "${outbox.cleanup-interval-ms:3600000}")`) виконується `DELETE FROM payments.outbox WHERE published_at < now() - interval '7 days'`.
   - Видалити застарілі методи запису в `payments.payment_events` після переведення `reporting-service` на Kafka (`V5_2__drop_payment_events.sql`).

---

## Наслідки

### 1. Семантика доставки `at-least-once`
- Якщо брокер Kafka тимчасово недоступний, платежі не блокуються (`E1`: 20/20 запитів отримали `201 COMPLETED` за ~62 мс/запит, а після запуску Kafka всі 20 подій наздогнали за 13.96 с).
- Водночас можливе вікно відмови **між успішним `sendAndWait()` у Kafka та фіксацією `UPDATE payments.outbox SET published_at = now()`** (наприклад, падіння JVM, обрив з'єднання з БД, тайм-аут коміту). Після рестарту `OutboxRelay` знову побачить рядок із `published_at IS NULL` і відправить його вдруге (підтверджено в експерименті E2: при падінні релею `halt(1)` після відправки у `payments.events` потрапило `+12` повідомлень на `10` платежів).
- Отже, `OutboxRelay` гарантує доставку **`at-least-once`**, а не `exactly-once`.

### 2. Обов'язкова потреба в ідемпотентних консюмерах (`processed_events`)
- Через `at-least-once` на боці релею (та `at-least-once` з `ack-mode: record` на боці Kafka-консюмера) **кожен споживач зобов'язаний бути ідемпотентним**.
- У `reporting-service` (`StatsProjector`) дедуплікація виконується в тій самій транзакції PostgreSQL, що й оновлення `daily_merchant_stats`, за допомогою первинного ключа `event_id`:
  ```sql
  INSERT INTO processed_events(event_id) VALUES (?) ON CONFLICT DO NOTHING
  ```
- Якщо вставлено `0` рядків, дублікат ігнорується (`duplicate <eventId> skipped`), що перетворює `at-least-once` доставку на **`effectively-once` бізнес-ефект** (в експерименті E2 усі `10` платежів дали точний звіт `10 / 10000` попри `2` дублікати в топіку).

### 3. Пакетне очищення таблиці `payments.outbox` за розкладом (`published_at < now() - interval '7 days'`)
- **Чому не видаляти рядок одразу після публікації:**
  1. **Аудит та діагностика:** збережені протягом 7 днів записи дозволяють перевірити `created_at`, `published_at`, `event_id` та `payload` при розслідуванні інцидентів.
  2. **Ручний replay:** у разі потреби повторної відправки подій за минулі дні достатньо скинути `published_at = NULL`, не піднімаючи бекапи.
  3. **Продуктивність PostgreSQL:** часте поштучне `DELETE` на гарячому шляху генерує велику кількість мертвих кортежів (`dead tuples`) і навантажує `VACUUM` та індекси; натомість оновлення `published_at = now()` виводить рядок із часткового індексу `ix_outbox_unpublished` (`WHERE published_at IS NULL`), тримаючи робочий індекс малим і швидким, а періодичне пакетне `DELETE FROM payments.outbox WHERE published_at < now() - interval '7 days'` відбувається поза критичним шляхом.

### 4. Додаткові операційні обмеження (Polling vs CDC та багатоекземплярність)
- **Затримка та polling-навантаження:** за замовчуванням `OutboxRelay` опитує `payments.outbox` кожні `200 ms`, створюючи фонові SQL-запити навіть за відсутності платежів.
- **Ризик порушення порядку при ≥ 2 екземплярах `OutboxRelay`:** конструкція `FOR UPDATE SKIP LOCKED` дозволяє запускати кілька воркерів без блокувань, але якщо Екземпляр #1 заблокує `PaymentCompleted` (`id=10`) і затримається перед `send()`, Екземпляр #2 пропустить `id=10`, візьме `PaymentRefunded` (`id=11`) того самого платежу і відправить його в Kafka першим. Тому на поточному етапі активним має бути один екземпляр `OutboxRelay` (або потрібен leader election), а для високопродуктивного production без polling-затримок і гонки воркерів наступним кроком є перехід на **CDC (Debezium Outbox Event Router)**, який читає єдиний впорядкований WAL PostgreSQL без зміни таблиці `payments.outbox` та `OutboxWriter`.

### 5. Реалізований бонусний режим `events.relay=debezium` (Частина F — Transaction Log Tailing)
- У `payments-app` додано перемикач `events.relay` (`polling` за замовчуванням, `debezium` для CDC), реалізований через `OutboxPollingCondition` (`AllNestedConditions`): за `events.mode=outbox` і `events.relay=debezium` `OutboxWriter` продовжує атомарно писати в `payments.outbox`, а `OutboxRelay` не реєструється як бін.
- У `docker-compose.yml` для `postgres` увімкнено `wal_level=logical`, а сервіс `kafka-connect` (`quay.io/debezium/connect:3.0.0.Final`) винесено в опційний профіль `cdc` (`--profile cdc`), щоб базовий стек і `SystemIT` залишалися швидкими.
- Конектор `infra/debezium/outbox-connector.json` (`pgoutput` + `io.debezium.transforms.outbox.EventRouter`) маршрутизує `payments.outbox` у топік `payments.events` із ключем `aggregate_id`, розгорнутим JSON-тілом `payload` і заголовками `event_id` та `event_type` — із повною зворотною сумісністю з `reporting-service` без змін споживача.
- Як і polling-релей, CDC-конвеєр забезпечує `at-least-once` доставку (при `SIGKILL` `kafka-connect` до чергового `offset.flush.interval.ms` Debezium перечитує некомічені LSN із WAL), тому ідемпотентність споживача (`processed_events`) залишається обов'язковою для `effectively-once` результату.
