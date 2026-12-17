workspace "Payment Platform" "ЛР 2" {
  model {
    merchant = person "Merchant"
    psp      = softwareSystem "PSP" "Зовнішній платіжний провайдер" "External"

    platform = softwareSystem "Payment Platform" {
      paymentsApp = container "payments-app" "Payments, fraud, provider ACL, notifications, фасад звітів" "Spring Boot"
      paymentsDb  = container "payments_db" "" "PostgreSQL" "Database"
      reporting   = container "reporting-service" "Денна статистика мерчантів" "Spring Boot"
      reportingDb = container "reporting_db" "" "PostgreSQL" "Database"
      ledger      = container "ledger-service" "Подвійний запис, баланси" "Spring Boot"
      ledgerDb    = container "ledger_db" "" "PostgreSQL" "Database"
    }

    merchant    -> paymentsApp "Створює платежі, повернення" "HTTPS/JSON"
    paymentsApp -> psp         "authorize / refund" "HTTPS, sync"
    paymentsApp -> ledger      "recordCapture / recordRefund" "HTTP/JSON, sync"
    reporting   -> paymentsApp "Читає стрічку подій" "HTTP polling, async"
    paymentsApp -> reporting   "Проксує /api/reports/**" "HTTP, sync"
    paymentsApp -> paymentsDb  "R/W" "JDBC"
    reporting   -> reportingDb "R/W" "JDBC"
    ledger      -> ledgerDb    "R/W" "JDBC"
  }
  views {
    systemContext platform { include * autolayout lr }
    container platform     { include * autolayout lr }
    styles {
      element "Database" { shape cylinder }
      element "External" { background #999999 }
    }
  }
}
