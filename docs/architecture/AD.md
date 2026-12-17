# Architecture Description: Payment Platform (ISO/IEC/IEEE 42010:2022)

> **Статус:** Стартовий шаблон (`lab2-start`) — буде заповнено у Частині D.

## 1. Ідентифікація документа

| Атрибут | Значення |
| :--- | :--- |
| **Система** | Payment Platform |
| **Версія AD** | 0.1 (Draft, `lab2-start`) |
| **Автори** | TODO (Part D) |
| **Дата** | TODO (Part D) |
| **Пов'язана модель C4** | [`docs/c4/workspace.dsl`](../c4/workspace.dsl) |

---

## 2. Зацікавлені сторони та занепокоєння (Stakeholders & Concerns)

| Зацікавлена сторона (Stakeholder) | Основні занепокоєння (Concerns) | Пов'язані точки зору (Viewpoints) |
| :--- | :--- | :--- |
| Merchant | TODO (латентність, доступність API, коректність звітів) | Context, Container, Dynamic |
| Фінансовий відділ / Аудитор | TODO (подвійний запис, звірка, консистентність балансів) | Container, Data Ownership |
| SRE / DevOps | TODO (розгортання, ізоляція збоїв, healthcheck, порти) | Deployment, Container |
| Команда розробки | TODO (незалежні релізи, відсутність shared-domain.jar, контракти) | Container, Data Ownership |
| Регулятор / PCI DSS | TODO (де зберігаються cardToken, межі даних) | Context, Data Ownership |

---

## 3. Архітектурні точки зору (Architecture Viewpoints)

| Viewpoint | Аудиторія (Stakeholders) | Занепокоєння (Concerns) | Нотація / Інструмент |
| :--- | :--- | :--- | :--- |
| **Context Viewpoint** | TODO | Зовнішні межі системи та інтеграції | C4 L1 (`systemContext`, Structurizr DSL) |
| **Container Viewpoint** | TODO | Сервіси, БД, протоколи, sync/async | C4 L2 (`container`, Structurizr DSL) |
| **Dynamic Viewpoint** | TODO | Критичний шлях `POST /api/payments` | C4 Dynamic (`dynamic`, Structurizr DSL) |
| **Deployment Viewpoint** | TODO | Контейнери, порти, мережа Docker | C4 Deployment (`deployment`, Structurizr DSL) |
| **Data Ownership Viewpoint** | TODO | Принцип database-per-service та власники таблиць | Таблиця володіння даними |

---

## 4. Архітектурні подання (Architecture Views)

### 4.1. System Context (C4 L1)
TODO (Part D — посилання на експортовану діаграму з `docs/c4/workspace.dsl`).

### 4.2. Container View (C4 L2)
TODO (Part D — посилання на експортовану діаграму з `docs/c4/workspace.dsl`).

### 4.3. Dynamic View (Потік створення платежу)
TODO (Part D — покроковий потік `POST /api/payments` при `ledger.mode=remote`).

### 4.4. Deployment View (`docker-compose.yml`)
TODO (Part D — вузли розгортання, порти `8080`, `8081`, `8082`, `5432`).

### 4.5. Data Ownership View

| БД | Власник | Таблиці / Схеми |
| :--- | :--- | :--- |
| `payments_db` | `payments-app` | Схеми `payments`, `fraud`, `notifications` (+ `payments.payment_events` у Part B) |
| `reporting_db` | `reporting-service` | `daily_merchant_stats`, `consumer_offset`, `processed_events` (Part B) |
| `ledger_db` | `ledger-service` | `ledger_entries` (Part C) |

---

## 5. Правила відповідності (Correspondences)

| № | Правило відповідності | Статус перевірки |
| :--- | :--- | :--- |
| C-1 | Кожна БД на діаграмі C4 L2 має рівно одного власника в Data Ownership View | TODO (Part D) |
| C-2 | Кожен зв'язок між контейнерами на C4 L2 має явний протокол і позначку `sync`/`async` | TODO (Part D) |
| C-3 | Усі контейнери C4 L2 відображені у Deployment View та `docker-compose.yml` | TODO (Part D) |

---

## 6. Архітектурне обґрунтування (Architecture Rationale)

TODO (Part D — мапінг занепокоєнь на [`ADR-001..003`](../adr/) та нові `ADR-004..007`).

---

## 7. Відомі проблеми та відкриті питання (Known Issues)

TODO (Part D — підсумок знайденого в експерименті C3: втрата ACID, «сирітські проводки», відсутність Saga/таймаутів).
