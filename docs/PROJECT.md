# CyberFlow：站点运营与收入管理

CyberFlow 保留站点列表、收录记录、支付订单、支付通道补充、正常订单去重、特殊通道计价、收入转化和提成、健康检查、定时调度、通知及账号权限。

商品与建站工作台已迁入 **CyberFlow Studio**。功能边界及迁移方式见 [PROJECT_SPLIT.md](PROJECT_SPLIT.md)，部署和支付同步规则见根目录 [README.md](../README.md)。

## 模块

| 目录 | 职责 |
| --- | --- |
| frontend | Vue 3 运营管理界面，开发端口 5173 |
| backend-admin | Java 17 / Spring Boot 3.4 API、JWT、RBAC、Quartz、业务汇总，端口 8080 |
| crawler-consumer | Python 站点、收录、支付订单及通道增量同步 |
| script | 当前运营数据库基线、历史增量迁移和运维工具 |

后端发布站点/收录/订单任务到 RabbitMQ；消费者执行同步并写入 `cyberflow` 数据库，再回传任务结果。健康检查由后端管理。原项目不再启动商品消费者，也不再依赖 Redis 或 Scrapy。

## 数据与权限

运营站点以 `site_info` 为准，商品采集的数据源归 Studio 管理。原站点、订单、收入的组别、归属、共享字段与管理员权限逻辑保留；组员不能查看具体支付通道。

原项目历史商品任务从列表、统计和日志接口隐藏，原数据继续保留。菜单不仅按权限过滤，也按本项目实际路由过滤，旧数据库中保留的建站菜单不会重新出现在界面。

## 开发和验证

后端：`cd backend-admin && mvn test`。前端：`cd frontend && npm ci && npm test && npm run build`。消费者：安装 `crawler-consumer/requirements.txt` 后运行 `python -m unittest discover -s tests`。数据库集成测试需显式指定隔离测试库，默认跳过。
