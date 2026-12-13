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

-- =========================================================================
-- 5. BẢNG CHO MODULE ADMIN-SERVER (CHỈ NẰM TRÊN COORDINATOR, KHÔNG PHÂN MẢNH)
--    AdminSchemaInitializer cũng tự tạo nếu thiếu (volume cũ) - DDL ở đây idempotent.
-- =========================================================================

-- 5.1 TÀI KHOẢN QUẢN TRỊ
CREATE TABLE IF NOT EXISTS admin_users (
    admin_id VARCHAR(36) PRIMARY KEY,
    username VARCHAR(64) UNIQUE NOT NULL,
    password VARCHAR(255) NOT NULL,           -- BCrypt
    full_name VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL DEFAULT 'ADMIN',
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    last_login_at TIMESTAMP NULL
);

-- 5.2 NHẬT KÝ THAO TÁC ADMIN
CREATE TABLE IF NOT EXISTS admin_audit_logs (
    log_id VARCHAR(36) PRIMARY KEY,
    admin_id VARCHAR(36),
    admin_username VARCHAR(64),
    action VARCHAR(64) NOT NULL,
    target VARCHAR(100),
    detail TEXT,
    status VARCHAR(20),
    client_ip VARCHAR(64),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_admin_audit_created ON admin_audit_logs (created_at DESC);

-- 5.3 NHẬT KÝ TRUY CẬP HỆ THỐNG
CREATE TABLE IF NOT EXISTS system_access_logs (
    log_id VARCHAR(36) PRIMARY KEY,
    client_ip VARCHAR(64),
    server_node VARCHAR(64),
    command VARCHAR(64),
    routing_key VARCHAR(64),
    status VARCHAR(32),
    message TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_access_logs_created ON system_access_logs (created_at DESC);

-- 5.4 OUTBOX ĐỒNG BỘ SANG STANDBY (mỗi thao tác ghi admin = 1 bản ghi PENDING)
CREATE TABLE IF NOT EXISTS admin_sync_outbox (
    sync_id VARCHAR(36) PRIMARY KEY,
    operation VARCHAR(32) NOT NULL,
    account_id VARCHAR(20),
    target_cluster VARCHAR(20) NOT NULL,
    payload TEXT,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    last_error TEXT,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sync_outbox_status ON admin_sync_outbox (status, created_at);

