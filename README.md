# CyberFlow

CyberFlow 是电商数据采集与管理平台，提供站点和订单同步、商品采集、任务调度、数据看板及基于角色的权限管理。商品采集支持 Shopify、WooCommerce、BigCommerce、Magento、Wix、Ecwid 和 Shopline；具体站点的页面结构与授权条件可能影响采集结果。

## 快速开始

### 使用 Docker Compose 启动服务

需要 Docker 和 Docker Compose。以下命令在仓库根目录执行：

```bash
cp .env.docker.example .env
# 编辑 .env，至少替换 MySQL、RabbitMQ、JWT 和通知加密密钥的占位值
docker compose up -d --build
docker compose ps
```

Compose 会启动 MySQL、RabbitMQ、Redis、管理后端和爬虫消费者，并通过一次性的 `db-migrate` 服务执行尚未应用的 SQL 迁移。首次启动时，MySQL 会使用 `script/init_all_databases.sql` 初始化数据库。迁移记录保存在 `cyberflow.schema_migrations`；迁移失败时，后端和消费者不会启动。

爬虫镜像构建时默认通过清华镜像下载 Debian 软件包、安全更新和 Python 依赖，保留 HTTPS、APT 下载重试及软件包签名校验。镜像配置参考[清华 Debian 镜像说明](https://mirrors.tuna.tsinghua.edu.cn/help/debian/)和[PyPI 镜像说明](https://mirrors.tuna.tsinghua.edu.cn/help/pypi/)。如在海外构建，可使用以下命令切回官方源，再执行 `docker compose up -d`：

```bash
docker compose build \
  --build-arg DEBIAN_MIRROR=https://deb.debian.org/debian \
  --build-arg DEBIAN_SECURITY_MIRROR=https://deb.debian.org/debian-security \
  --build-arg PIP_INDEX_URL=https://pypi.org/simple \
  crawler-consumer
```

前端不在 Compose 编排中，需要另开终端运行：

```bash
cd frontend
npm ci
npm run dev
```

打开 <http://localhost:5173>。前端开发服务器将 `/admin` 请求代理到 `http://localhost:8080`。首次初始化的管理员账号为 `admin`，初始密码为 `admin123`；部署后请及时修改。

| 入口 | 默认地址 |
| --- | --- |
| 前端开发服务器 | <http://localhost:5173> |
| 后端 API | <http://localhost:8080> |
| Swagger UI | <http://localhost:8080/admin/swagger-ui.html> |
| OpenAPI 文档 | <http://localhost:8080/admin/api-docs> |
| RabbitMQ 管理界面 | <http://localhost:15672> |

MySQL、RabbitMQ 和 Redis 默认分别占用主机端口 `3306`、`5672` 和 `6379`；后端默认占用 `8080`。这些端口可通过 `.env` 中的 `MYSQL_PORT`、`RABBITMQ_PORT`、`REDIS_PORT` 和 `ADMIN_PORT` 修改。前端开发服务器的代理目标固定为本机 `8080`，修改后端端口时需同步调整 `frontend/vite.config.js`。

### 本地开发后端与消费者

需要 JDK 17、Maven 3.9、Node.js 20+ 和 Python 3.12。先启动依赖服务与数据库迁移：

```bash
docker compose up -d mysql rabbitmq redis db-migrate
```

然后在不同终端启动所需模块：

```bash
# 管理后端
cd backend-admin
mvn spring-boot:run
```

```bash
# 爬虫消费者
cd crawler-consumer
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
python main.py
```

本地进程不会自动读取仓库根目录的 Compose `.env`。启动前，需为后端设置 `MYSQL_USER`、`MYSQL_PASSWORD`、`RABBITMQ_USER`、`RABBITMQ_PASS` 等环境变量；消费者还需设置指向本机数据库的 `DATABASE_URL` 和 `SCRAPED_DB_URL`。两者的凭据应与 `.env` 保持一致。商品消费者会从相邻的 `crawler-service` 目录运行 Scrapy 项目；`crawler-service/app/main.py` 不是可独立启动的 FastAPI 服务入口。

## 功能与架构

| 模块 | 主要职责 |
| --- | --- |
| `frontend/` | Vue 3 管理界面，包含看板、站点、订单、商品、任务和系统管理页面 |
| `backend-admin/` | Spring Boot API、JWT/RBAC、业务配置、Quartz 调度和消息发布 |
| `crawler-consumer/` | 消费 RabbitMQ 任务，执行站点、订单及商品采集并回传结果 |
| `crawler-service/` | 供商品消费者调度的 Scrapy 爬虫项目 |
| `script/` | 数据库初始化与增量迁移脚本 |
| `docs/` | 专题设计、修复和升级文档 |

任务由后端发布到 RabbitMQ，消费者执行采集并写入 MySQL，随后将执行结果回传给后端。MySQL 使用 `cyberflow` 存储管理数据、`scraped_data` 存储采集数据；Redis 用于相关缓存功能。

主要技术：Vue 3、Vite 6、Element Plus、Pinia、ECharts、Tailwind CSS 4；Spring Boot 3.4、Java 17、MyBatis-Plus、Spring Security、Quartz；Python 3.12、Scrapy；MySQL 8.0、RabbitMQ 3.13、Redis 7。

### 支付平台风控与有效订单

订单按现有增量游标采集新增记录，同时保存支付平台的 `is_alarm`（0=正常，非 0=风控，例如 10009）和 `is_valid`（0=有效，1=无效）标记。平台风控码归一化后保存在本地 `is_fraud`（1=风控，0=非风控），接口原始 `is_fraud` 不用于风控判定，不扫描或刷新历史订单标记。首页“今日风控订单”按今日下单且平台标记为风控的原始订单数量展示，遵循当前用户与组别的数据权限。

去重订单统计全部订单，按邮箱或收货地址关联去重，包含平台风控订单；有效去重订单仅统计平台有效且非风控的订单。风控订单按原始笔数独立统计。标记未同步时显示“未同步”，不会推断为非风控，也不计入有效去重。邮箱格式与历史人工审核记录不再参与订单判定，订单列表支持查看和筛选平台风控状态。

### 站点与收录同步的网络错误

站点与收录同步在解析 JSON 前检查 HTTP 状态。遇到 502/503/504、限流、超时或临时 SSL 连接中断时，对当前页最多尝试 4 次，默认间隔 5、10、20 秒；重试记录会显示在任务日志中。响应缺少或错误标记 Content-Type 时仍校验实际 JSON 内容，HTML、SVG 和空响应不会当成空列表。

当前页重试后仍返回 500/502/503/504 时，自动将分页大小减半（最低 20 条，例如 100 → 50 → 25 → 20），等待 5 秒后丢弃当前接口已拉取的部分数据，从第 1 页重建完整快照。分页大小变化会改变每页的数据范围，因此不直接沿用失败页码。达到最小分页仍失败时才终止同步；鉴权、证书或无效 JSON 错误不会触发分页降级。正常分页请求间隔为 0.3 秒。

分页降级后仍持续失败、缺少有效列表或在总数未读完时提前返回空页，都会停止同步；不会保存部分站点/收录快照、推进游标或执行基于部分数据的站点镜像清理。站点与收录请求使用独立连接，避免复用网关已关闭的长连接；消费者镜像显式安装系统 CA 证书包。SSL 证书校验失败会提示检查 API 域名、证书链、有效期和系统时间；协议错误会提示检查 HTTP/HTTPS 与端口。SSL 校验遵循「同步配置」中的现有设置，不自动降低校验要求。

支付订单的登录与分页也使用上述当前请求重试策略，重试写入任务日志，并区分 DNS 解析失败、连接被拒绝、连接被重置和证书错误；订单分页保留原有增量游标和分页大小，不执行站点快照的分页降级。支付请求使用独立连接及 60 秒总超时，遵循各组 Payment API 的 SSL 校验设置。连接失败或返回无效订单列表时停止任务，不保存部分订单或推进游标。`Cannot connect to host ... ssl:default [None]` 本身不代表证书无效，需在实际运行消费者的机器或容器中检查 DNS、代理、出站端口和 TLS 连通性。

## 支付订单同步与 Admin API 通道补充

订单始终由各组原支付平台接口同步，金额、状态、收货邮箱、地址、风控标记和正常去重均以支付平台数据为准。源码快照保存在 `backups/payment-order-sync-before-admin-api-20261103.zip`。已有订单及其本地 ID 保留，保存时用组别、标准化域名和商户订单号识别订单，新记录分配本地自增 ID；上游数字 ID 不参与订单识别。

「同步配置 → 订单同步」可启用「补充支付通道」，默认通道接口为 `http://216.152.147.6/adminapi/order/getOrderList`，可单独修改地址或留空复用站点 Admin API 地址。复用站点用户名和密码，通过 `/adminapi/login` 自动登录，不保存浏览器 Cookie 或临时 Bearer 令牌。通道接口分页使用 `page/pageSize`。

旧接口 `orderSn` 对应新接口 `shop_order_num`。以标准化域名和商户订单号一起匹配，避免不同站点相同编号串单；同一匹配键存在多个不同通道时跳过并记录数量。新接口只更新已有订单的 `payment_channel` 和可唯一确定的 `platform_order_num`，从不创建订单或覆盖金额、支付状态、收货信息和风控标记。未匹配订单保留原值。

订单列表和站点订单详情展示支付平台商户订单号（`orderSn`，保存为文本字段 `merchant_order_num`）；订单号搜索以及对应数量、金额汇总均使用该字段。商户订单号保留前导零和完整长数字，缺失时显示「未获取」。现有「订单号」共享字段权限同时控制商户订单号。商户号变化即使上游数字 ID 相同也会保存为不同订单；商户号不变而上游数字 ID 改变时更新同一订单。

支付订单使用独立的 `order_merchant_time_<组别>` 时间游标，读取创建时间倒序列表并向前重读 30 分钟，不再用上游数字 ID 过滤订单。切换后的首次同步建立一次历史基线，后续只读取增量窗口；同一站点、商户号在一次拉取中出现多次时取创建时间最新的记录，较早记录不会覆盖已保存的新记录。缺少商户号或站点的记录跳过并记入日志，时间无效或排序异常时停止且不推进游标。清空订单时同时重置该时间游标。

`20261104_merchant_order_identity.sql` 为订单建立商户号唯一约束，并把 ID 改为本地自增。历史同商户号多次尝试的原始记录保留，只指定创建时间最新的一条供后续更新；迁移不会删除旧记录或改写金额。新写入由数据库唯一约束保证同组、同站点、同商户号不重复新增。通道补充的查询与写入均按组别、域名、商户号匹配。

商户号指纹以十六进制文本参数传入 SQL，使用 `UNHEX` 写入或查询原二进制索引，兼容 `aiomysql 0.2.0` 与固定的 `PyMySQL 1.2.3`。无需修改已应用的商户号迁移。若旧消费者在「开始保存」后报 `'str' object is not callable`，更新消费者镜像后重新发起失败任务；保存事务回滚且时间游标未推进时，首次历史基线会重新读取。

通道补充按 `submit_date` 增量拉取：同一 Admin API 地址和账号共用持久缓存与时间游标，首次建立历史基线，后续只读取最新页至上次游标前 30 分钟的边界页，并读完边界处相同时间的记录。接口 ID 并非倒序，不使用 ID 提前停止。多个组同时同步时通过数据库锁共享刷新结果，30 秒内复用缓存，避免按组反复请求相同历史。通道先到、旧订单后到的记录也保留在缓存中，后续可直接本地匹配。

一次通道拉取全部成功后，缓存与游标在同一事务中提交；请求或写入失败不推进通道游标，下次重试。新接口请求失败仅记录警告，不回滚或阻断已完成的旧接口订单同步。若接口总数显示增量后仍有历史记录缺口（例如新导入了提交时间较早的订单），额外完整补齐一次，然后继续增量。若接口不再按提交时间倒序返回，则停止通道刷新并保留游标，避免提前停止造成遗漏。

升级需应用 `script/migrations/20261103_order_channel_enrichment.sql`、`script/migrations/20261103_incremental_order_channel_cache.sql` 和 `script/migrations/20261104_merchant_order_identity.sql`，再更新后端、消费者及前端。Docker Compose 的 `db-migrate` 会自动执行未应用迁移。具体支付通道名称及其配置仅管理员可见；组员的订单列表、域名订单详情、收入汇总和参数接口均不返回具体通道，后台计价与提成计算保持一致。在「收入参数」选择或输入特殊通道名称，精确匹配 `paymentChannel`（区分大小写）。同一正常去重身份的任一订单命中该通道时，这个身份整体按特殊通道计价，支付失败也计入；扣除其原普通成功金额后，再按每笔默认 $30 计入，避免重复计价。个人、实习生同步、组长提成和月度站点转化金额采用同一规则。已上传记录与同步订单按平台订单号、组别去重计入，避免再次叠加。

## 特殊通道订单导入

管理员可在「运营总览 → 收入转化与提成 → 上传特殊通道」手动上传 `.xlsx`（最大 10MB、50000 笔订单）。文件需要包含「平台订单号」「建站人」「提交时间」列；「组」列为空时从建站人账号的组别前缀读取。长订单号必须在 Excel 中保存为文本。

特殊通道上传只追加订单，不新增站点。运营总览按「建站人 + 组别」分别汇总订单与站点，再汇总到个人；上传记录中的组别不会覆盖已有站点的组别。相同建站人在多个组别有数据时，各组站点数保留各自来源，个人站点数汇总各组已有站点，特殊通道订单本身不增加站点数。

上传文件应提前完成订单去重。文件中的域名及其他站点信息会被忽略，不保存到特殊通道订单记录，也不用于创建或补充站点。迁移 `20261103_discard_special_channel_domains.sql` 会清空历史特殊通道记录的域名，保留订单、归属、日期及已有站点；旧 `domain` 列仅用于兼容，后续导入保持为空。首页个人与小组站点数取当前站点列表，退役站点仅保留在历史报表中。

文件有误时，管理员可点击上传窗口中的「清空已上传数据」。确认窗口展示当前总笔数；确认后清空全部特殊通道上传记录，包含所有日期、组别和被排除统计的记录，随后自动刷新收入统计并允许重新上传。普通采集订单、站点及收入参数保留。该操作清空所有上传批次，不能在页面撤销。

特殊通道按每笔去重订单直接计价，默认 $30，不再折算 50% 成功率。单笔金额可在「收入参数 → 特殊通道结算与组别排除」修改，历史订单按新金额重新核算。旧版 50% × $60 的配置会通过迁移换算为每笔 $30；原有自定义金额同样减半以保持金额不变，迁移标记防止重复换算。

收入参数提供两种结算方式，回款系数使用现有 `rateFactor`：

- **回款前计入（默认）**：回款后成功金额 =（普通成功金额 + 特殊通道成功金额）× 回款系数。
- **回款后计入**：回款后成功金额 = 普通成功金额 × 回款系数 + 特殊通道成功金额。

两种方式均先以美元计算回款后金额，再按汇率换算人民币并计算提成，实习生同步、组长扣除本人业绩与组长提成采用同一结算方式。批量站点原有规则保持一致。个人绩效和组长汇总显示「回款后成功金额」，可展开详情查看单独金额和提成基数。例如普通金额 $100、特殊金额 $60、回款系数 42% 时，两种方式分别得到 $67.20 和 $102.00。

组别排除默认 `AB、C、D`，精确匹配组名（AB 与 A、B 是不同组），在查询聚合、分页及导出之前生效。被排除的组别不出现在订单、站点与收入统计中；原始数据与采集记录保留，移除排除项后可恢复。上传结果会单列本次新增中被排除的笔数，反馈的成功金额仅包含未排除部分。

平台订单号在特殊通道记录中唯一，重复上传会跳过；导入时使用现有多账号合并配置匹配主账号与组别。缺少建站人的行会跳过并提示，其余关键字段错误会使整次导入失败，避免部分入账。新功能首次运行需应用 `script/migrations/20261102_add_special_channel_orders.sql`（Docker Compose 的 `db-migrate` 会自动执行）；后端初始化脚本也包含新表。

## 配置

以 [`.env.docker.example`](.env.docker.example) 为 Docker 配置模板。该文件列出了可覆盖的环境变量；不要将填有真实凭据的 `.env` 提交到仓库。

| 配置 | 用途 |
| --- | --- |
| `MYSQL_ROOT_PASSWORD`、`MYSQL_USER` | MySQL 访问凭据 |
| `RABBITMQ_USER`、`RABBITMQ_PASS` | RabbitMQ 访问凭据 |
| `JWT_SECRET` | 登录令牌签名密钥 |
| `NOTIFICATION_ENCRYPTION_KEY` | 通知 Webhook 等凭据的加密密钥 |
| `DEEPSEEK_API_KEY` | AI 辅助新站点生成；使用该功能时配置 |
| `ADMIN_API_*`、`PAYMENT_API_*` | 外部平台连接的环境兜底值；后台配置优先 |
| `PRODUCT_*` | 商品采集超时、代理、币种、页面上限和平台配置等选项 |
| `ADMIN_PORT`、`MYSQL_PORT`、`REDIS_PORT`、`RABBITMQ_PORT`、`RABBITMQ_MGMT_PORT` | 主机端口覆盖值 |

数据库初始管理员账号来自 `script/init_all_databases.sql`。站点素材和商品导出分别保存在 Docker 持久化卷中。更新后端或消费者代码后，使用 `docker compose up -d --build` 重新构建并启动镜像。

### 定时任务

默认计划定义在 `backend-admin/src/main/resources/application.yml`，使用 Asia/Shanghai 时区：

| 任务 | 默认 Cron | 执行时间 |
| --- | --- | --- |
| 站点采集 | `0 0 */6 * * ?` | 每 6 小时整点 |
| 订单采集 | `0 0 */6 * * ?` | 每 6 小时整点 |
| 站点收录快照 | `0 0 0 * * ?` | 每天 00:00 |

任务计划与启用状态可在管理后台调整。站点和订单采集使用数据库游标续采；实际运行计划以后台保存的配置为准。

## 升级与相关文档

从旧版本升级商品采集时，先暂停相关任务并备份商品表。Shopify 现在按变体存储；旧的聚合商品不会自动删除，可能与新记录共存。商品身份修复、各平台适配范围及部署核验步骤见 [商品采集修复执行文档](docs/PRODUCT_CRAWL_REPAIR_EXECUTION.md)。

- [项目详细说明](docs/PROJECT.md)
- [商品质量与分类](docs/PRODUCT_QUALITY_AND_CATEGORIES.md)
- [商品工作台](docs/PRODUCT_WORKSPACE.md)
- [分类编码修复](docs/CATEGORY_ENCODING_REPAIR.md)
