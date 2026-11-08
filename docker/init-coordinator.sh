#!/bin/bash
set -e

echo "[init] Checking Citus Coordinator..."

# Register worker nodes into coordinator (idempotent)
echo "[init] Registering Citus worker nodes..."
psql -v ON_ERROR_STOP=0 -U "$POSTGRES_USER" -d "$POSTGRES_DB" <<-EOSQL
    SELECT citus_add_node('citus-worker-1', 5432) WHERE NOT EXISTS (
        SELECT 1 FROM pg_dist_node WHERE nodename = 'citus-worker-1' AND nodeport = 5432
    );
    SELECT citus_add_node('citus-worker-2', 5432) WHERE NOT EXISTS (
        SELECT 1 FROM pg_dist_node WHERE nodename = 'citus-worker-2' AND nodeport = 5432
    );
EOSQL
echo "[init] Workers registered successfully."

# Chạy kịch bản khởi tạo bảng phân tán (Lỗi 10)
if [ -f "/docker-entrypoint-initdb.d/schema.sql" ]; then
    echo "[init] Applying distributed schema.sql..."
    psql -v ON_ERROR_STOP=0 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -f /docker-entrypoint-initdb.d/schema.sql
    echo "[init] Schema applied successfully."
fi
