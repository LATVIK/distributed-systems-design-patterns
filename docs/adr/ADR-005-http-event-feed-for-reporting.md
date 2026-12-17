# ADR-005: HTTP-стрічка подій (Event Feed) замість синхронного REST та брокера для `reporting-service`

**Статус:** Прийнято  
**Дата:** 2026-12-18  
**Контекстна система:** Payment Platform (`payments-app` → `reporting-service`)

---

## Контекст

Після винесення `reporting-service` в окремий процес (:8081) із власною БД `reporting_db` внутрішньопроцесні події Spring Modulith (`@ApplicationModuleListener`) перестали бути доступними для споживача. Водночас експеримент C1 з ЛР № 1 (Прогін 2 із `connection-timeout=5s`) довів, що асинхронні слухачі в оперативній пам'яті без персистентного журналу втрачають події при вичерпанні пулу або падінні JVM (`41` оновлення статистики втрачено).

Потрібно передавати події `PaymentCompleted` і `PaymentRefunded` від `payments-app` до `reporting-service` між окремими процесами так, щоб:
1. Падіння або відставання `reporting-service` ніколи не блокувало і не відкочувало `POST /api/payments` та `POST /api/payments/{id}/refund`.
2. Жодна подія закоміченого платежу не губилася і не з'являлася «фантомно» при відкаті.
3. Між сервісами не виникала спільна бібліотека `shared-domain.jar` і не розгорталася надлишкова брокерна інфраструктура на поточному етапі.

---

## Рішення

1. **Транзакційний журнал подій у `payments_db` (прообраз Transactional Outbox):**
   - Додати таблицю `payments.payment_events` (`V2_1__payment_events.sql`: `id BIGSERIAL PRIMARY KEY`, `event_id UUID NOT NULL UNIQUE`, `event_type`, `payment_id`, `merchant_id`, `amount_minor`, `currency`, `occurred_at`, `schema_version`).
   - У `payments-app` клас `PaymentEventJournal` використовує **синхронний `@EventListener`** (а не `@ApplicationModuleListener`), щоб запис у `payments.payment_events` відбувався **у тій самій локальній транзакції БД**, що й фіксація статусу `COMPLETED` чи `REFUNDED`.
2. **Внутрішня HTTP-стрічка (Open Host Service + Published Language):**
   - `PaymentEventFeedController` надає `GET /internal/feed/payment-events?after=<id>&limit=100`, повертаючи події, впорядковані за `id ASC`, із фільтром `occurred_at < now() - safetyLag` (типово `payments.feed.safety-lag: 2s`) для пом'якшення проблеми out-of-order комітів `BIGSERIAL`.
   - Схему повідомлень зафіксовано у версіонованих JSON-прикладах `contracts/payment-events/v1-payment-completed.json` та `v1-payment-refunded.json`; споживач перевіряє їх у `PaymentEventsConsumerContractTest`, а постачальник — у `PaymentEventsFeedContractTest`.
3. **Ідемпотентний споживач у `reporting-service`:**
   - `PaymentEventsPoller` опитує `FeedClient` кожні `500 ms` (`feed.poll-interval-ms: 500`, `BATCH_SIZE = 100`), десеріалізуючи події у власний DTO `PaymentEventDto` з `@JsonIgnoreProperties(ignoreUnknown = true)` (tolerant reader).
   - `StatsProjector.apply(...)` у власній локальній `@Transactional` транзакції: перевіряє `processed_events.existsById(eventId)`, оновлює `daily_merchant_stats`, записує `ProcessedEventEntity` і просуває `consumer_offset.last_id` **атомарно в одному коміті**.

---

## Альтернативи

1. **Синхронний REST-виклик `payments-app → reporting-service` при завершенні платежу.**
   - *Чому відхилено:* створює жорстку часову та відмовозалежність — `reporting-service` потрапляє на критичний шлях платежу, погіршує `p95 < 200 ms`, знижує доступність прийому оплат до $0.999^2$ та спричиняє неузгодженість при частковій відмові після авторизації в PSP.
2. **Спільна база даних або PostgreSQL Read-Replica (пряме читання таблиць `payments.*` із `reporting-service`).**
   - *Чому відхилено:* порушує принцип `database-per-service` (§4.3) і перетворює систему на розподілений моноліт. Будь-яке перейменування колонки чи зміна схеми в `payments-app` ламатиме SQL-запити `reporting-service`, а репліка не дає стабільного версіонованого контракту (Published Language).
3. **Зовнішній брокер повідомлень (Apache Kafka / RabbitMQ) + Debezium CDC одразу.**
   - *Чому відхилено для поточного етапу:* додає значну інфраструктурну складність у `docker-compose.yml` та `SystemIT` (додаткові контейнери брокера/конекторів) заради одного споживача. Таблиця `payments.payment_events` уже реалізує ключову частину шаблону **Transactional Outbox**, тому перехід на Debezium/Kafka в майбутньому не вимагатиме переписування доменної логіки `payments`.

---

## Наслідки (Trade-offs)

### Позитивні
- **Повна незалежність життєвого циклу та доступності:** `payments-app` не знає, чи живий `reporting-service`, скільки в ньому екземплярів і коли він читає події.
- **At-least-once доставка + де-факто exactly-once ефект на проєкцію:** при `docker compose kill -s KILL` посеред обробки батча (Експеримент B5) транзакційне поєднання `processed_events` + `consumer_offset` забезпечило `220/220` оброблених подій без втрат і з `0` дублікатів.
- **Атомарність публікації:** завдяки `@EventListener` в одній TX подія потрапляє в `payment_events` тоді й лише тоді, коли закомітився платіж (підтверджено `AtomicityIT`).
- **Нульове зчеплення кодом:** відсутній `shared-domain.jar`; еволюція схеми подій захищена `schemaVersion` і tolerant reader.

### Негативні та обмеження
- **Пастка `BIGSERIAL` (зменшення ризику, а не усунення на 100 %):** PostgreSQL видає значення `BIGSERIAL` (`nextval`) у момент `INSERT`, а не `COMMIT`. Якщо транзакція `T1 (id=10)` затримається довше за `safety-lag` (`2s`), а коротша `T2 (id=11)` закомітиться раніше, poller може зберегти `last_id=11` і пропустити `id=10`. Затримка `occurred_at < now() - 2s` робить такий перетин украй малоймовірним за нормальної тривалості TX у десятки мс, але не дає формальної 100 % гарантії (особливо при довгих блокуваннях/GC-паузах > 2с або clock skew). Промислове вирішення — CDC (Debezium по WAL LSN) або брокер із коміт-впорядкованим журналом.
- **Мінімальна видима затримка (`2s` lag + `500ms` polling):** свіжий платіж з'являється у звіті приблизно через `2–2.5 с`.
- **Постійний polling та ріст журналів:** періодичні HTTP-запити навіть за відсутності трафіку та потреба в архівації/очищенні `payments.payment_events` і `processed_events` у production.
