-- =========================================================================
-- BANGL PHÂN TÁN CHO NGÂN HÀNG (CITUS DISTRIBUTED DATABASE SCHEMA)
-- =========================================================================

CREATE EXTENSION IF NOT EXISTS citus;

-- 1. BẢNG TÀI KHOẢN (ACCOUNTS)
CREATE TABLE IF NOT EXISTS accounts (
    account_id VARCHAR(20) NOT NULL,
    full_name VARCHAR(100) NOT NULL,
    cccd VARCHAR(20) NOT NULL,
    phone VARCHAR(20) NOT NULL,
    password VARCHAR(255) NOT NULL,
    pin VARCHAR(255) NOT NULL, -- Đã nâng độ dài để lưu BCrypt Hash (Lỗi 12)
    balance NUMERIC(15, 2) DEFAULT 0.00 CHECK (balance >= 0),
    status VARCHAR(20) DEFAULT 'ACTIVE',
    failed_pin_attempts INT DEFAULT 0,
    pin_locked_until TIMESTAMP NULL,
    failed_login_attempts INT DEFAULT 0,
    login_locked_until TIMESTAMP NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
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

-- 4. PHÂN MẢNH CITUS THEO ACCOUNT_ID
SELECT create_distributed_table('accounts', 'account_id')
WHERE NOT EXISTS (SELECT 1 FROM pg_dist_partition WHERE logicalrelid = 'accounts'::regclass);

SELECT create_distributed_table('transactions', 'from_account', colocate_with => 'accounts')
WHERE NOT EXISTS (SELECT 1 FROM pg_dist_partition WHERE logicalrelid = 'transactions'::regclass);

SELECT create_distributed_table('idempotency_keys', 'account_id', colocate_with => 'accounts')
WHERE NOT EXISTS (SELECT 1 FROM pg_dist_partition WHERE logicalrelid = 'idempotency_keys'::regclass);

