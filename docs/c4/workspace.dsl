workspace "Payment Platform" "ПР 5 — Архітектура Payment Platform (Apache Kafka + Transactional Outbox, C4)" {

  !identifiers hierarchical

  configuration {
    scope softwaresystem
  }

  model {
    merchant = person "Merchant" "Мерчант (зовнішній клієнт REST API :8080): створює платежі та повернення, перевіряє баланс і денні звіти."

    psp = softwareSystem "PSP (3 External Providers)" "Три зовнішні платіжні провайдери для авторизації та повернення коштів (імітуються через MockProviderClient)." "External"
    mlRisk = softwareSystem "ML / Risk Engine" "Зовнішній ML/risk-рушій оцінки фроду (у поточній версії — локальні правила AMOUNT_LIMIT і VELOCITY в модулі fraud)." "External"
    notificationGateway = softwareSystem "Email / SMS / Webhook Gateway" "Зовнішні канали доставки сповіщень мерчантам (фіксуються в notifications.notification_log)." "External"

    platform = softwareSystem "Payment Platform" "Платіжна платформа: прийом і повернення платежів, антифрод, подвійний запис, асинхронна шина подій (Kafka + Transactional Outbox) і денна звітність мерчантів." {
      tags "Platform"
      paymentsApp = container "payments-app" "Платіжне ядро та шлюз (:8080): модулі payments, fraud, provider ACL, notifications + фасад Strangler Fig (/api/reports/daily) + HttpLedgerClient ACL + OutboxWriter & OutboxRelay." "Java 21 / Spring Boot 3.4.5" {
        tags "Service"
      }
      paymentsDb = container "payments_db" "Операційна БД ядра (власник payments): схеми payments (payments, outbox), fraud (fraud_decisions), notifications (notification_log)." "PostgreSQL 16" {
        tags "Database"
      }

      kafka = container "Apache Kafka" "Брокер повідомлень у режимі KRaft (:9092 / :19092): топіки payments.events (3 партиції, key=paymentId) та payments.events.DLT (3 партиції)." "Apache Kafka 4.0.0" {
        tags "Broker"
      }

      reporting = container "reporting-service" "Сервіс денної статистики (:8081): Kafka-консюмер (@KafkaListener, group=reporting, DLT), ідемпотентна проєкція агрегатів і REST API /api/reports/daily." "Java 21 / Spring Boot 3.4.5" {
        tags "Service"
      }
      reportingDb = container "reporting_db" "БД звітності (власник reporting): public.daily_merchant_stats, public.processed_events." "PostgreSQL 16" {
        tags "Database"
      }

      ledger = container "ledger-service" "Сервіс бухгалтерського обліку (:8082): подвійний запис (DEBIT == CREDIT), ідемпотентність (payment_id, operation) та баланси мерчантів." "Java 21 / Spring Boot 3.4.5" {
        tags "Service"
      }
      ledgerDb = container "ledger_db" "БД головної книги (власник ledger): public.ledger_entries з унікальним індексом ідемпотентності ux_ledger_idem." "PostgreSQL 16" {
        tags "Database"
      }
    }

    # Зовнішні взаємодії та міжконтейнерні зв'язки (на кожній стрілці явно вказано протокол і sync/async)
    merchant -> platform.paymentsApp "Створює платежі, повернення, читає баланси та звіти" "HTTPS/JSON, sync"
    platform.paymentsApp -> mlRisk "Перевірка антифроду / ML-скоринг (локальні правила fraud)" "HTTPS/JSON, sync"
    platform.paymentsApp -> psp "Авторизація та повернення платежів через provider ACL" "HTTPS/JSON, sync"
    platform.paymentsApp -> platform.ledger "recordCapture / recordRefund / balance через HttpLedgerClient ACL" "HTTP/JSON, sync"
    platform.paymentsApp -> platform.reporting "Проксує GET /api/reports/* (Strangler Fig фасад)" "HTTP/JSON, sync"

    # Асинхронна публікація та споживання подій через Apache Kafka + Transactional Outbox
    platform.paymentsApp -> platform.kafka "OutboxRelay (Polling Publisher) публікує події в payments.events (key=paymentId, at-least-once)" "Kafka/TCP, async" "Async"
    platform.kafka -> platform.reporting "PaymentEventsListener читає payments.events (group=reporting, ack-mode=record)" "Kafka/TCP, async" "Async"
    platform.reporting -> platform.kafka "DefaultErrorHandler відправляє отруєні повідомлення в payments.events.DLT" "Kafka/TCP, async" "Async"
    platform.paymentsApp -> notificationGateway "Надсилає сповіщення мерчанту (AFTER_COMMIT, @Async)" "HTTPS/SMTP, async" "Async"

    # Володіння даними (Database per Service — жодних cross-DB JDBC/JOIN)
    platform.paymentsApp -> platform.paymentsDb "R/W (payments, outbox, fraud, notifications)" "JDBC, sync (ACID TX)"
    platform.reporting -> platform.reportingDb "R/W (daily_merchant_stats, processed_events)" "JDBC, sync (ACID TX)"
    platform.ledger -> platform.ledgerDb "R/W (ledger_entries + ux_ledger_idem)" "JDBC, sync (ACID TX)"

    # Deployment model (Docker Compose)
    deploymentEnvironment "Docker Compose" {
      deploymentNode "Docker Host (Local / CI)" "Середовище виконання контейнерів" "Linux + Docker Engine / Compose" {
        deploymentNode "docker-compose bridge network" "Ізольована внутрішня мережа сервісів" "Docker Network" {
          deploymentNode "payments-app" "Сервіс платежів, фасад Strangler Fig і OutboxRelay (:8080)" "eclipse-temurin:21-jre-alpine" {
            containerInstance platform.paymentsApp
            properties {
              "port" "8080"
              "events.mode" "outbox"
              "outbox.poll-interval-ms" "200"
              "ledger.mode" "remote"
            }
          }
          deploymentNode "kafka" "Брокер подій у режимі KRaft (топіки payments.events, payments.events.DLT)" "apache/kafka:4.0.0" {
            containerInstance platform.kafka
            properties {
              "ports" "9092 (host), 19092 (internal)"
              "partitions" "3"
              "auto.create.topics" "false"
            }
          }
          deploymentNode "reporting-service" "Сервіс денної звітності (:8081)" "eclipse-temurin:21-jre-alpine" {
            containerInstance platform.reporting
            properties {
              "port" "8081"
              "kafka.group-id" "reporting"
              "kafka.ack-mode" "record"
            }
          }
          deploymentNode "ledger-service" "Сервіс головної книги (:8082)" "eclipse-temurin:21-jre-alpine" {
            containerInstance platform.ledger
            properties {
              "port" "8082"
            }
          }
          deploymentNode "postgres" "Спільний контейнер PostgreSQL (:5432); ізоляція прав через REVOKE CONNECT ... FROM PUBLIC" "postgres:16-alpine" {
            containerInstance platform.paymentsDb
            containerInstance platform.reportingDb
            containerInstance platform.ledgerDb
            properties {
              "port" "5432"
              "isolation" "3 DB + 3 users, REVOKE CONNECT FROM PUBLIC"
            }
          }
        }
      }
    }
  }

  views {
    systemContext platform "c4-l1-system-context" "L1 System Context: Payment Platform та її зовнішнє оточення" {
      include *
      autolayout lr 380 300
    }

    container platform "c4-l2-container" "L2 Container: 3 сервіси, Apache Kafka (payments.events / DLT) та 3 ізольовані БД" {
      include *
      autolayout lr 380 260
    }

    dynamic platform "c4-dynamic-create-payment" "Dynamic: Create Payment (POST /api/payments, Transactional Outbox + Kafka)" {
      merchant -> platform.paymentsApp "POST /api/payments (cardToken, amountMinor, currency) [HTTPS/JSON, sync]"
      platform.paymentsApp -> mlRisk "Перевірка ризику / антифрод-правил [HTTPS/JSON, sync]"
      platform.paymentsApp -> psp "Авторизація платежу в зовнішньому PSP [HTTPS/JSON, sync]"
      platform.paymentsApp -> platform.ledger "POST /ledger/captures (HttpLedgerClient ACL) [HTTP/JSON, sync]"
      platform.ledger -> platform.ledgerDb "INSERT 2 проводки (ux_ledger_idem, DEBIT == CREDIT) [JDBC, sync]"
      platform.paymentsApp -> platform.paymentsDb "COMMIT payments + payments.outbox (single ACID TX) [JDBC, sync]"
      platform.paymentsApp -> notificationGateway "Асинхронне сповіщення (AFTER_COMMIT, @Async) [HTTPS/SMTP, async]"
      platform.paymentsApp -> platform.kafka "OutboxRelay публікує в payments.events (key=paymentId) [Kafka/TCP, async]"
      platform.paymentsApp -> platform.paymentsDb "UPDATE payments.outbox SET published_at = now() [JDBC, sync]"
      platform.kafka -> platform.reporting "PaymentEventsListener (group=reporting, ack-mode=record) [Kafka/TCP, async]"
      platform.reporting -> platform.reportingDb "COMMIT processed_events + daily_merchant_stats [JDBC, sync]"
      autolayout tb 220 200
    }

    deployment platform "Docker Compose" "c4-deployment-docker-compose" "Deployment: локальний/CI стек у Docker Compose (ПР 5)" {
      include *
      autolayout tb 300 250
    }

    styles {
      element "Person" {
        shape Person
        background #08427b
        color #ffffff
      }
      element "Software System" {
        background #dbeafe
        color #1e3a8a
        stroke #1d4ed8
      }
      element "Platform" {
        background #dbeafe
        color #1e3a8a
        stroke #1d4ed8
      }
      element "External" {
        background #64748b
        color #ffffff
        stroke #475569
      }
      element "Container" {
        background #2563eb
        color #ffffff
      }
      element "Service" {
        background #2563eb
        color #ffffff
      }
      element "Broker" {
        shape Pipe
        background #0f766e
        color #ffffff
        stroke #115e59
      }
      element "Database" {
        shape Cylinder
        background #1e40af
        color #ffffff
      }
      element "Deployment Node" {
        background #f8fafc
        color #0f172a
        stroke #94a3b8
      }
      relationship "Relationship" {
        thickness 2
        style solid
        color #334155
      }
      relationship "Async" {
        thickness 2
        style dashed
        color #047857
      }
    }
  }

}
