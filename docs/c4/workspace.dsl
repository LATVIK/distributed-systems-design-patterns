workspace "Payment Platform" "ЛР 2 — Архітектура Payment Platform (ISO/IEC/IEEE 42010, C4)" {

  !identifiers hierarchical

  configuration {
    scope softwaresystem
  }

  model {
    merchant = person "Merchant" "Мерчант (зовнішній клієнт REST API :8080): створює платежі та повернення, перевіряє баланс і денні звіти."

    psp = softwareSystem "PSP (3 External Providers)" "Три зовнішні платіжні провайдери для авторизації та повернення коштів (часті зміни API; у ЛР 1–2 імітуються через MockProviderClient)." "External"
    mlRisk = softwareSystem "ML / Risk Engine" "Зовнішній ML/risk-рушій оцінки фроду (цільова зовнішня інтеграція; у ЛР 1–2 — правила AMOUNT_LIMIT і VELOCITY в модулі fraud)." "External"
    notificationGateway = softwareSystem "Email / SMS / Webhook Gateway" "Зовнішні канали доставки сповіщень мерчантам (у ЛР 1–2 події фіксуються в notifications.notification_log)." "External"

    platform = softwareSystem "Payment Platform" "Платіжна платформа: прийом і повернення платежів, антифрод, подвійний запис і денна звітність мерчантів." {
      tags "Platform"
      paymentsApp = container "payments-app" "Платіжне ядро та шлюз (:8080): модулі payments, fraud, provider ACL, notifications + фасад Strangler Fig (/api/reports/daily) + ACL HttpLedgerClient." "Java 21 / Spring Boot 3.4.5" {
        tags "Service"
      }
      paymentsDb = container "payments_db" "Операційна БД ядра (власник payments): схеми payments (payments, payment_events), fraud (fraud_decisions), notifications (notification_log)." "PostgreSQL 16" {
        tags "Database"
      }

      reporting = container "reporting-service" "Сервіс денної статистики (:8081): опитування event feed (/internal/feed/payment-events), проєкція агрегатів і REST API /api/reports/daily." "Java 21 / Spring Boot 3.4.5" {
        tags "Service"
      }
      reportingDb = container "reporting_db" "БД звітності (власник reporting): public.daily_merchant_stats, public.consumer_offset, public.processed_events." "PostgreSQL 16" {
        tags "Database"
      }

      ledger = container "ledger-service" "Сервіс бухгалтерського обліку (:8082): подвійний запис (DEBIT == CREDIT), ідемпотентність (payment_id, operation) та баланси мерчантів." "Java 21 / Spring Boot 3.4.5" {
        tags "Service"
      }
      ledgerDb = container "ledger_db" "БД головної книги (власник ledger): public.ledger_entries з унікальним індексом ідемпотентності ux_ledger_idem." "PostgreSQL 16" {
        tags "Database"
      }
    }

    # Зовнішні взаємодії та міжконтейнерні зв'язки (явні протоколи та sync/async)
    merchant -> platform.paymentsApp "Створює платежі, повернення, читає баланси та звіти" "HTTPS/JSON, sync"
    platform.paymentsApp -> mlRisk "Перевірка антифроду / ML-скоринг (у ЛР 2 — локальні правила fraud)" "HTTPS/JSON, sync"
    platform.paymentsApp -> psp "Авторизація та повернення платежів через provider ACL" "HTTPS/JSON, sync"
    platform.paymentsApp -> platform.ledger "recordCapture / recordRefund / balance через HttpLedgerClient ACL" "HTTP/JSON, sync"
    platform.paymentsApp -> platform.reporting "Проксує GET /api/reports/* (Strangler Fig фасад)" "HTTP/JSON, sync"
    platform.reporting -> platform.paymentsApp "Опитує GET /internal/feed/payment-events (polling 500ms, 2s safety lag)" "HTTP polling, async" "Async"
    platform.paymentsApp -> notificationGateway "Надсилає сповіщення мерчанту (AFTER_COMMIT, @Async)" "HTTPS/SMTP, async" "Async"

    # Володіння даними (Database per Service — жодних cross-DB JDBC/JOIN)
    platform.paymentsApp -> platform.paymentsDb "R/W (payments, payment_events, fraud, notifications)" "JDBC, sync (ACID TX)"
    platform.reporting -> platform.reportingDb "R/W (daily_merchant_stats, processed_events, consumer_offset)" "JDBC, sync (ACID TX)"
    platform.ledger -> platform.ledgerDb "R/W (ledger_entries + ux_ledger_idem)" "JDBC, sync (ACID TX)"

    # Deployment model (Docker Compose)
    deploymentEnvironment "Docker Compose" {
      deploymentNode "Docker Host (Local / CI)" "Середовище виконання контейнерів" "Linux + Docker Engine / Compose" {
        deploymentNode "docker-compose bridge network" "Ізольована внутрішня мережа сервісів" "Docker Network" {
          deploymentNode "payments-app" "Сервіс платежів і фасад Strangler Fig (:8080)" "eclipse-temurin:21-jre-alpine" {
            containerInstance platform.paymentsApp
            properties {
              "port" "8080"
              "ledger.mode" "remote"
            }
          }
          deploymentNode "reporting-service" "Сервіс денної звітності (:8081)" "eclipse-temurin:21-jre-alpine" {
            containerInstance platform.reporting
            properties {
              "port" "8081"
              "feed.poll-interval-ms" "500"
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

    container platform "c4-l2-container" "L2 Container: 3 сервіси та 3 ізольовані БД (Database-per-Service)" {
      include *
      autolayout lr 380 260
    }

    dynamic platform "c4-dynamic-create-payment" "Dynamic: Create Payment (POST /api/payments, ledger.mode=remote)" {
      merchant -> platform.paymentsApp "POST /api/payments (cardToken, amountMinor, currency)"
      platform.paymentsApp -> mlRisk "Перевірка ризику / антифрод-правил (sync)"
      platform.paymentsApp -> psp "Авторизація платежу в зовнішньому PSP (sync)"
      platform.paymentsApp -> platform.ledger "POST /ledger/captures (HttpLedgerClient ACL, sync)"
      platform.ledger -> platform.ledgerDb "INSERT 2 проводки (ux_ledger_idem, DEBIT == CREDIT)"
      platform.paymentsApp -> platform.paymentsDb "COMMIT payments + payment_events (single ACID TX)"
      platform.paymentsApp -> notificationGateway "Асинхронне сповіщення (AFTER_COMMIT, @Async)"
      platform.reporting -> platform.paymentsApp "Опитування /internal/feed/payment-events (2s lag, async)"
      platform.reporting -> platform.reportingDb "COMMIT daily_merchant_stats + processed_events + offset"
      autolayout tb 220 200
    }

    deployment platform "Docker Compose" "c4-deployment-docker-compose" "Deployment: локальний/CI стек у Docker Compose" {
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