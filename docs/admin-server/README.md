# Admin Server — Distributed Banking Administration

Module `admin-server` là máy chủ quản trị của hệ thống **Distributed Banking** (Citus + Load Balancer + Standby).
Toàn bộ mã nguồn admin trước đây nằm trong `client/src/main/java/admin` (Swing + JDBC trực tiếp) đã được
chuyển sang module này và viết lại theo kiến trúc phân tầng của module `server`:

```
admin-server
 ├── AdminServerApplication         # main: khởi động TCP admin server (mặc định :8082)
 ├── config/AdminConfig             # đọc admin-db.properties + biến môi trường
 ├── repository/                    # DB coordinator / worker / standby, replication, schema
 │    ├── AdminDB                   # Hikari pool tới Citus coordinator
 │    ├── WorkerCluster             # primary/standby của từng worker
 │    ├── AdminClusterRepository    # shard routing, TCP probe, docker container control
 │    ├── AdminSchemaInitializer    # tạo bảng admin + seed tài khoản admin đầu tiên
 │    ├── AdminUserRepository       # CRUD tài khoản quản trị
 │    ├── AdminAccountRepository    # quản lý tài khoản khách hàng
 │    ├── AdminTransactionRepository# lịch sử giao dịch + thống kê
 │    ├── AccessLogRepository       # system_access_logs
 │    ├── AdminAuditRepository      # audit log thao tác admin
 │    └── AdminReplicationRepository# outbox + apply idempotent lên standby
 ├── service/                       # nghiệp vụ, session admin, đồng bộ dữ liệu
 ├── handler/AdminCommandDispatcher # Command → service, validate token + phân quyền
 ├── network/AdminServer            # accept loop TCP (MessageReader/MessageWriter)
 ├── client/AdminClient             # client TCP cho console
 └── ui/AdminConsoleFrame           # giao diện Swing quản trị (AdminServerApplication tự mở)
```

## Chạy

Yêu cầu: JDK 25, Maven, Docker (5 node DB trong `docker-compose.yml`).

```powershell
# 1. Hạ tầng database (Citus coordinator + 2 worker + 2 standby)
docker compose up -d

# 2. Build module chia sẻ
cd common ; mvn -DskipTests install ; cd ..

# 3. Build + chạy admin server
cd admin-server
mvn -DskipTests package
java -cp "target/classes;../common/target/classes;<dependencies>" AdminServerApplication 8082
# hoặc chạy trực tiếp trong IDE: AdminServerApplication

# 4. Console quản trị (Swing) — kết nối TCP tới admin server, không truy cập DB trực tiếp
java -cp "..." AdminServerApplication   # vừa chạy server vừa mở giao diện
```

Cấu hình: `admin-server/src/main/resources/admin-db.properties` (mẫu: `admin-db.properties.example`).
Biến môi trường được ưu tiên: `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`,
`DB_REPLICATION_ENABLED`, `ADMIN_SERVER_PORT`, `ADMIN_SESSION_TIMEOUT_MINUTES`,
`ADMIN_DEFAULT_USERNAME`, `ADMIN_DEFAULT_PASSWORD`.

Tài khoản admin mặc định (chỉ seed khi bảng `admin_users` rỗng): `admin` / `admin123` — đổi mật khẩu ngay
sau lần đăng nhập đầu tiên bằng chức năng **Change Password** trên console.

## Chức năng

| Nhóm | Chức năng |
|---|---|
| Xác thực | Đăng nhập/đăng xuất admin, session token, đổi mật khẩu, phân quyền ADMIN/OPERATOR/VIEWER |
| Tài khoản khách hàng | Tìm kiếm/lọc/phân trang, xem chi tiết, tạo mới, cập nhật hồ sơ, khóa/mở khóa, đặt lại PIN, mở khóa đăng nhập, cộng/trừ số dư |
| Lịch sử giao dịch | Lọc theo tài khoản/loại/trạng thái/khoảng thời gian/số tiền/từ khóa, phân trang, chi tiết, thống kê tổng vào/ra, xuất CSV |
| Nhật ký | `system_access_logs` (traffic) và `admin_audit_logs` (mọi thao tác admin) |
| Hạ tầng | Trạng thái 5 node DB + 2 bank server + LB, start/stop/restart container DB, Data Inspector theo node/bảng |
| Tài khoản quản trị | Danh sách, tạo mới, khóa/mở (không cho tự khóa chính mình) |
| Dashboard | Tổng tài khoản, đang hoạt động/đang khóa, tổng giao dịch, giao dịch hôm nay, số bản ghi chờ đồng bộ, trạng thái node |

## Đồng bộ dữ liệu cho mọi thao tác ghi

Mỗi thao tác ghi (tạo/cập nhật/khóa/mở/PIN/số dư/tạo admin) được thực hiện như sau:

1. **Một transaction trên coordinator** gồm: thay đổi dữ liệu + ghi `admin_audit_logs` + ghi
   `admin_sync_outbox` (PENDING). Nếu bất kỳ bước nào lỗi → rollback toàn bộ.
2. **Dispatch ngay** sang standby của worker chứa tài khoản (shard routing qua
   `get_shard_id_for_distribution_column`): mở transaction riêng, `claimSyncId` trên bảng
   `admin_sync_applied` (idempotent), áp thay đổi, commit → đánh dấu outbox APPLIED.
3. **Daemon `AdminSyncRecoveryDaemon`** quét outbox PENDING mỗi `admin.sync.retry.seconds` giây và replay
   khi standby hồi phục — đảm bảo không mất đồng bộ.
4. **`ADMIN_SYNC_RECONCILE`** đối soát toàn bộ accounts coordinator ↔ standby của cả 2 cluster, tự sửa
   bản ghi thiếu/lệch và trả báo cáo cho console.

Response của mọi lệnh ghi luôn kèm danh sách `node/cluster/status/detail` để console hiển thị kết quả
đồng bộ ngay sau thao tác.

## Kiểm chứng

Module đã được kiểm chứng end-to-end trên hạ tầng Docker (Citus coordinator + 2 worker + 2 standby):
build toàn bộ module, khởi động `AdminServerApplication`, gọi giao thức TCP thật và đối chiếu trực tiếp
DB (coordinator / worker primary / standby) bằng `psql`.

Kết quả chạy thực tế (12/2026):

| Hạng mục | Kết quả |
|---|---|
| Build `common`, `admin-server`, `server`, `client` | OK |
| E2E toàn bộ chức năng admin (xác thực, tài khoản, giao dịch, log, cụm, tài khoản quản trị, đối soát, bảo mật) | **44/44 case PASS** |
| `client.AdminClient` — tầng mạng của console | **12/12 case PASS** |
| GUI Swing (tự mở khi chạy `AdminServerApplication`) | khởi động OK, đăng nhập `admin/admin123`, dashboard hiển thị 14 chỉ số + 7 tab |

Ngoài ra đã kiểm chứng: đồng bộ coordinator ↔ standby (kể cả kịch bản standby chết khi ghi, tự phục hồi
và dọn bản ghi mồ côi), failover mức ứng dụng khi worker primary chết (đọc/ghi tiếp qua standby, tự đồng bộ
ngược khi primary trở lại).

## Ghi chú triển khai

- `admin_users`, `admin_audit_logs`, `system_access_logs`, `admin_sync_outbox` chỉ tồn tại trên
  **coordinator** (không phân mảnh, không có bản sao standby); vì vậy các lệnh ghi tài khoản quản trị trả
  `data = "[]"` (không có dòng đồng bộ). Mọi thao tác ghi lên tài khoản khách hàng/giao dịch thì luôn có
  dòng đồng bộ tương ứng.
- `system_access_logs` do các Bank Server ghi; admin server chỉ đọc và hiển thị (mục "Nhật ký").
- `ADMIN_SYNC_RECONCILE` đối soát theo **phạm vi shard**: mỗi standby chỉ giữ bản sao các tài khoản thuộc
  worker tương ứng (worker-1/worker-2), tránh copy chéo cụm.
- Thêm `service/AdminPasswordUtil` (BCrypt helper) và overload `AdminSyncService.reconcile(session, clientIp)`
  để ghi audit cho thao tác đối soát.

