CREATE USER payments  WITH PASSWORD 'payments';
CREATE USER reporting WITH PASSWORD 'reporting';
CREATE USER ledger    WITH PASSWORD 'ledger';

CREATE DATABASE payments_db  OWNER payments;
CREATE DATABASE reporting_db OWNER reporting;
CREATE DATABASE ledger_db    OWNER ledger;

REVOKE CONNECT ON DATABASE payments_db, reporting_db, ledger_db FROM PUBLIC;
