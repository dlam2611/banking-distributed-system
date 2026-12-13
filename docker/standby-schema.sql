-- =========================================================================
-- SCHEMA CHO STANDBY DATABASE (POSTGRESQL REPLICA)
-- =========================================================================

-- 1. BẢNG TÀI KHOẢN (ACCOUNTS)
CREATE TABLE IF NOT EXISTS accounts (
    account_id VARCHAR(50) NOT NULL,
    full_name VARCHAR(100) NOT NULL,
    cccd VARCHAR(20) NOT NULL,
    phone VARCHAR(20) NOT NULL,
    password VARCHAR(255) NOT NULL,
    pin VARCHAR(255) NOT NULL,
    balance NUMERIC(15, 2) DEFAULT 0.00 CHECK (balance >= 0),
    status VARCHAR(20) DEFAULT 'ACTIVE',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    failed_pin_attempts INT DEFAULT 0,
    pin_locked_until TIMESTAMP NULL,
    failed_login_attempts INT DEFAULT 0,
    login_locked_until TIMESTAMP NULL,
    CONSTRAINT pk_accounts PRIMARY KEY (account_id)
);

-- 2. BẢNG LỊCH SỬ GIAO DỊCH (TRANSACTIONS)
CREATE TABLE IF NOT EXISTS transactions (
    transaction_id VARCHAR(64) NOT NULL,
    from_account VARCHAR(20) NOT NULL,
    to_account VARCHAR(20) NOT NULL,
    amount NUMERIC(15, 2) NOT NULL CHECK (amount > 0),
    transaction_type VARCHAR(20) NOT NULL,
    status VARCHAR(20) NOT NULL,
    description TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_transactions PRIMARY KEY (transaction_id, from_account)
);

-- 3. BẢNG CHỐNG TRÙNG LẶP GIAO DỊCH (IDEMPOTENCY KEYS)
CREATE TABLE IF NOT EXISTS idempotency_keys (
    request_id VARCHAR(64) NOT NULL,
    account_id VARCHAR(20) NOT NULL,
    command VARCHAR(32) NOT NULL,
    status VARCHAR(20) NOT NULL,
    response_payload TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_idempotency PRIMARY KEY (request_id, account_id)
);

-- 4. MARKER ĐỒNG BỘ CỦA MODULE ADMIN-SERVER (chống áp dụng lặp, idempotent)
--    AdminSchemaInitializer cũng tự tạo nếu thiếu (volume cũ).
CREATE TABLE IF NOT EXISTS admin_sync_applied (
    sync_id VARCHAR(36) PRIMARY KEY,
    applied_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

