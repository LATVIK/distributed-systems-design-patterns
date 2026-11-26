# ADR-002: Асинхронні доменні події для модулів `notifications` та `reporting`

**Статус:** Прийнято  
**Дата:** 2026-11-26  
**Контекстна система:** Payment Platform (модульний моноліт на Spring Boot 3.4.5 / Spring Modulith 1.3.5)

---

## Контекст

Після завершення платежу (`COMPLETED`) або повернення коштів (`REFUNDED`) платформа має виконати дві побічні дії:
1. Зафіксувати сповіщення для мерчанта (`notifications.notification_log`, у перспективі — відправлення webhook/email/SMS).
2. Оновити денні агрегати статистики мерчанта (`reporting.daily_merchant_stats` для `GET /api/reports/daily`).

У базовому шаровому моноліті (Етап 0) `PaymentService` викликав `NotificationService` і `ReportService` синхронно всередині тієї самої `@Transactional`-транзакції створення та повернення платежу. Це породжувало три архітектурні дефекти:
- **Неправильний напрямок залежностей:** ключовий домен (`payments`) залежав від допоміжних побічних модулів (`notifications`, `reporting`); додавання нового споживача (наприклад, аудиту чи CRM-синхронізації) вимагало редагування `PaymentService`.
- **Зв'язаність відмов (failure coupling):** будь-яка помилка в оновленні звітності чи логуванні сповіщень відкочувала всю транзакцію платежу вже **після** авторизації коштів у PSP.
- **Зайва робота в критичному шляху:** клієнт змушений був чекати запису в таблиці звітності та сповіщень, а транзакція платежу додатково конкурувала за блокування рядків `daily_merchant_stats` (hot row по `merchant_id + day`).

---

## Рішення

1. **Інвертувати залежність через публікацію доменних подій:** у корені модуля `payments` визначено незмінні події `PaymentCompleted` та `PaymentRefunded` (Java `record` на базі `shared` Value Objects). `PaymentService` публікує їх через `ApplicationEventPublisher` і не має жодних залежностей від `notifications` чи `reporting` (`allowedDependencies = {"fraud", "provider", "ledger", "shared"}`).
2. **Споживати події асинхронно після коміту (`@ApplicationModuleListener`):**
   - у `notifications.internal.PaymentNotificationListener` (модуль `notifications` не має публічного API взагалі);
   - у `reporting.internal.StatsProjector` (у `ReportingApi` залишено лише read-метод `dailyReport`).
3. **Увімкнути `@EnableAsync`**, завдяки чому кожен слухач виконується в окремому потоці та у власній незалежній транзакції БД (`AFTER_COMMIT` + `@Async` + `Propagation.REQUIRES_NEW`).

---

## Альтернативи

1. **Синхронні виклики через публічні `NotificationApi` та `ReportingApi` у тій самій транзакції.**
   - *Чому відхилено:* зберігає пряму залежність `payments` від побічних модулів, залишає відмовозалежність (збій `reporting` ламає оплату) та створює конкуренцію блокувань на агрегованому рядку `daily_merchant_stats` у критичному шляху прийому платежів.
2. **Синхронні `@TransactionalEventListener(AFTER_COMMIT)` без `@Async`.**
   - *Чому відхилено:* усуває залежність у коді та захищає коміт від відкату, але все ще виконує запис сповіщень і статистики в HTTP-потоці запиту, затримуючи відповідь клієнту (особливо критично, коли `notifications` почне робити зовнішні HTTP-виклики webhook).
3. **Одразу впровадити зовнішній брокер повідомлень (Apache Kafka / RabbitMQ) і `spring-modulith-starter-jdbc` Outbox.**
   - *Чому відхилено для поточного етапу:* надлишкова інфраструктурна складність у межах одного процесу для ЛР №1. Обраний дизайн із `PaymentCompleted` / `PaymentRefunded` і `@ApplicationModuleListener` є архітектурно готовим до прозорого підключення `spring-modulith-starter-jdbc` (таблиця `event_publication`) або зовнішнього брокера без зміни бізнес-логіки `payments`, `notifications` і `reporting`.

---

## Наслідки (Trade-offs)

### Позитивні
- **Ізоляція відмов:** виняток у `StatsProjector` або `PaymentNotificationListener` не відкочує закомічений платіж і не впливає на інші слухачі (доведено тестом `ReportingListenerFailureIT`).
- **Інверсія залежностей та розширюваність (Open/Closed):** нові побічні модулі можуть підписуватися на `PaymentCompleted` / `PaymentRefunded` без жодної зміни в `payments`.
- **Готовність до екстракції в мікросервіси:** `notifications` і `reporting` мають `0` вхідних залежностей від інших модулів і мінімальну складність виділення (`1–2/5`).
- **Гарантія відсутності «фантомних» подій при відкаті:** завдяки `AFTER_COMMIT` при збої PSP (`tok_error`) або `ledger` (`AtomicityIT`) події не доставляються.

### Негативні та обмеження
- **Eventual consistency для звітності та сповіщень:** одразу після `201 Created` денний звіт може ще не містити нового платежу протягом одиниць-десятків мілісекунд (у `PaymentFlowIT` перевірку `GET /api/reports/daily` довелося адаптувати через `Awaitility`).
- **Ризик втрати подій в in-memory режимі:** без `spring-modulith-starter-jdbc` (Event Publication Registry) або зовнішнього брокера виняток у `@Async`-слухачі лише логується (`SimpleAsyncUncaughtExceptionHandler`), а перезапуск JVM у момент обробки призведе до втрати події. У production обов'язково потрібно ввімкнути персистентний Outbox (`event_publication`), алерти на помилки слухачів та періодичну звірку (reconciliation) агрегатів `reporting`.
- **Спільний пул з'єднань БД:** поки модулі працюють в одному процесі з єдиним `HikariPool-1`, асинхронні слухачі у `REQUIRES_NEW` транзакціях усе ще конкурують за той самий пул БД під піковим навантаженням.
