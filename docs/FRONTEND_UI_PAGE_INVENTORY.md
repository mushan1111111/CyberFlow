# 前端页面清单与改造批次（P0 清单 · 进度跟踪）

> 用途：P1–P4 的施工清单。每改完一页，把“现状骨架”一列替换成统一组件，并在 PR 里勾选。
> 关联：[设计令牌](FRONTEND_UI_TOKENS.md) · [改造前基线](ui-baseline/README.md) · [改造后基线](ui-after/README.md) · [执行记录](FRONTEND_UI_IMPLEMENTATION_LOG.md)

---

## 1. 总览

- 路由页面：**19 个**（18 个业务页 + 登录页）
- 视图文件：24 个（含布局、包装页、占位页、弹窗）
- 现有标题区写法：**7 种**（详见第 2 节）
- 使用 `el-card` 的页面：17 个；其中 12 个用卡片头当页面标题
- 表格页面：16 个；分页实现：11 处
- 改造批次：P2（2 页 + 壳）→ P3（6 页）→ P4（11 页）
- **总体进度：19 / 19 个路由页面已完成**

### 施工进度（2026-10-27）

| 批次 | 范围 | 状态 | 已完成 |
| --- | --- | --- | --- |
| P1 | 令牌、Element Plus 覆盖、共享组件 | ✅ 完成 | 5 个组件 + 3 个样式文件 |
| P2 | 布局壳、登录、概览 | ✅ 完成 | 登录、概览 |
| P3 | 站点、订单、商品、健康、历史、计划 | ✅ 6/6 | 站点、订单、商品、健康、历史、计划 |
| P4 | 其余 11 页 | ✅ 11/11 | 用户、分类、同步、收入、选择器、数据源、新站点、角色、菜单、通知、日志 |

---

## 2. 页面明细

| # | 路由 | 文件 | 现状骨架 | 主要区块 | 移动端风险 | 批次 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `/login` | `views/login/index.vue` | ✅ PageHeader（登录专用布局） | 品牌故事 + 表单 | 低（溢出已修复） | P2 ✅ |
| 2 | `/dashboard/overview` | `views/dashboard/Overview.vue` | ✅ PageHeader + StatCard | 深色 brief + 4 张 KPI + 较昨日条 + 收入面板 | 低 | P2 ✅ |
| 3 | `/dashboard/sites` | `views/dashboard/SiteList.vue` → `IndexingList.vue` | ✅ PageHeader + StatCard | 4 张统一指标卡 + 分段视图 + 筛选 + 表格 | 中（窄屏取消固定列） | P3 ✅ |
| 4 | `/dashboard/orders` | `views/dashboard/OrderList.vue` | ✅ PageHeader + 折叠筛选 | 4 项高频筛选 + 4 张 StatCard + 可展开表格 | 中 | P3 ✅ |
| 5 | `/dashboard/products` | `views/dashboard/ProductList.vue` | ✅ PageHeader + DataPanel ×2 | 6+3 项筛选 + 结果表 + 导出抽屉 | 中 | P3 ✅ |
| 6 | `/dashboard/site-health` | `views/crawler/SiteHealth.vue` | ✅ PageHeader + StatCard + FilterBar | 4 张摘要 + 筛选 + 表格 | 中 | P3 ✅ |
| 7 | `/crawler/history` | `views/crawler/TaskHistory.vue` | ✅ PageHeader + StatCard + DataPanel | 4 项状态摘要 + 筛选 + 表格 + 日志抽屉 | 中 | P3 ✅ |
| 8 | `/crawler/schedule` | `views/crawler/ScheduleTask.vue` | ✅ PageHeader + StatCard + DataPanel | 计划表 + 触发操作 | 中 | P3 ✅ |
| 9 | `/categories` | `views/category/CategoryList.vue` | ✅ PageHeader + DataPanel | 提示条 + 工具条 + 树表 | 低 | P4 ✅ |
| 10 | `/crawler/site` | `views/crawler/SiteCrawler.vue` | ✅ PageHeader + DataPanel ×4 | 3 张同步卡 + 配置面板 | 中 | P4 ✅ |
| 11 | `/crawler/revenue-config` | `views/crawler/RevenueConfig.vue` | ✅ PageHeader + DataPanel ×2 | 订单参数 + 人员参数 | 中 | P4 ✅ |
| 12 | `/crawler/selector-template` | `views/crawler/SelectorTemplate.vue` | ✅ PageHeader + DataPanel | 筛选 + 表格 + 编辑弹窗 | 中 | P4 ✅ |
| 13 | `/crawler/site-config` | `views/crawler/SiteConfig.vue` | ✅ PageHeader + DataPanel | 采集选项 + 表格 + 弹窗 | 中（窄屏取消固定列） | P4 ✅ |
| 14 | `/new-site` | `views/newsite/NewSiteList.vue` | ✅ PageHeader + DataPanel | 筛选 + 表格 + 创建/批量/AI 配置弹窗 | 中（窄屏取消固定列） | P4 ✅ |
| 15 | `/system/user` | `views/system/UserList.vue` | ✅ PageHeader + DataPanel | 表格 + 分页 + 用户/角色弹窗 | 中（窄屏取消固定列） | P4 ✅ |
| 16 | `/system/role` | `views/system/RoleList.vue` | ✅ PageHeader + DataPanel | 表格 + 权限树弹窗 | 中 | P4 ✅ |
| 17 | `/system/menu` | `views/system/MenuTree.vue` | ✅ PageHeader + DataPanel | 树表 + 菜单弹窗 | 中 | P4 ✅ |
| 18 | `/system/notification` | `views/system/NotificationConfig.vue` | ✅ PageHeader + DataPanel | 通知渠道表格 + 编辑/测试弹窗 | 中 | P4 ✅ |
| 19 | `/system/log` | `views/system/OperationLog.vue` | ✅ PageHeader + DataPanel | 内联筛选 + 表格 + 分页 | 中 | P4 ✅ |

> 说明：`CollectCrawler.vue`、`OrderCrawler.vue` 已被路由重定向，属于历史占位文件，不在改造范围。

---

## 3. 组件覆盖矩阵

| 页面 | PageHeader | FilterBar | StatGrid | DataPanel | DataTable | EmptyState | FormDialog |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 登录 | 专用 | — | — | — | — | — | — |
| 概览 | ✓ | — | ✓（4 张） | ✓ | ✓ | ✓ | — |
| 站点与收录 | ✓ | ✓ | ✓（4 张） | ✓ | ✓ | ✓ | — |
| 订单 | ✓ | ✓（折叠） | ✓（4 张） | ✓ | ✓ | ✓ | — |
| 商品 | ✓ | ✓ | — | ✓ ×2 | ✓ | ✓ | 导出抽屉 |
| 健康检查 | ✓ | ✓ | ✓（4 张） | ✓ | ✓ | ✓ | 策略弹窗 |
| 任务历史 | ✓ | ✓ | ✓（4 项） | ✓ | ✓ | ✓ | 日志抽屉 |
| 计划任务 | ✓ | — | ✓（4 张） | ✓ | ✓ | ✓ | — |
| 自定义分类 | ✓ | — | — | ✓ | ✓ | ✓ | ✓ |
| 同步控制台 | ✓ | — | — | ✓ ×3 | — | — | 配置面板 |
| 收入参数 | ✓ | — | — | ✓ ×2 | — | — | — |
| 选择器模板 | ✓ | ✓ | — | ✓ | ✓ | ✓ | ✓ |
| 数据源站点 | ✓ | ✓ | — | ✓ | ✓ | ✓ | ✓ |
| 新站点 | ✓ | ✓ | — | ✓ | ✓ | ✓ | ✓ |
| 用户 | ✓ | ✓ | — | ✓ | ✓ | ✓ | ✓ |
| 角色 | ✓ | — | — | ✓ | ✓ | ✓ | ✓ |
| 菜单 | ✓ | — | — | ✓ | ✓（树） | ✓ | ✓ |
| 通知配置 | ✓ | — | — | ✓（卡片列表） | — | ✓ | ✓ |
| 操作日志 | ✓ | ✓ | — | ✓ | ✓ | ✓ | — |

---

## 4. 每页改造要点

### 4.1 登录

- 修复 900px 横向溢出（`grid-template-columns` 两个 min 值相加 920px > 视口）
- 修复“记住登录状态”和“忘记密码”死点
- 表单标签、焦点环、按钮高度对齐令牌
- 移动端品牌区补全

### 4.2 概览

- 8 张同权卡片 → 4 张主 KPI + 1 条“较昨日”对比
- 删除 brief 与卡片之间的重复指标
- 收入面板日期控件收进筛选；规则说明改 tooltip
- 增加 7 日趋势 sparkline
- 首屏骨架屏

### 4.3 站点与收录

- 顶部 4 张“彩色顶条卡”改为统一 `StatCard`（图标 + 数值 + 脚注）
- 页面标题缺失：补 PageHeader
- 筛选区从白卡改为 `FilterBar`，与列表页一致
- “收录状态 0 0”双零展示需要产品确认语义
- 表格窄屏：首列粘性 + 横向滚动提示

### 4.4 订单

- 补 PageHeader
- 9 项筛选 → 3 项高频 + “更多筛选”
- 摘要条纳入 `StatGrid`
- 展开商品卡片统一间距与图片尺寸
- 窄屏筛选改为抽屉；表格提供卡片视图或横向提示

### 4.5 商品

- 两个卡片的 `.section-heading` 改为 PageHeader + DataPanel 头
- 筛选 6+3 项保留（业务需要），但用 `FilterBar` 的折叠规范
- 商品图片懒加载补占位骨架，避免截图中的空白格
- 导出任务抽屉统一圆角/间距

### 4.6 健康 / 历史 / 计划

- 三页的统计卡合并为 `StatCard`，颜色只用于图标/趋势
- 任务历史增加状态时间轴或进度条
- 计划任务补“下次执行倒计时 + cron 可读描述”
- 健康检查异常行可展开，减少宽表

### 4.7 系统页

- 统一 `PageHeader` + `DataPanel`，删除卡头当标题
- 用户页“新增用户”从 `float:right` 改为头部 actions
- 角色/菜单的权限树补连接线与选中态
- 通知配置从表格改为渠道卡片
- 操作日志补路径/耗时的可读格式

---

## 5. 施工顺序与验收

| 批次 | 页面 | 完成标志 |
| --- | --- | --- |
| P2 | 壳层、登录、概览 | 3 个页面标题/间距/按钮一致；登录无横向溢出 |
| P3 | 站点、订单、商品、健康、历史、计划 | 6 页均使用 PageHeader + FilterBar + StatGrid + DataTable |
| P4 | 其余 10 页 | 全部页面无卡头当标题；弹窗宽度走预设 |

每批完成后：

1. 更新本表“现状骨架”列为“已统一”；
2. 用同一账号、同一分辨率重截基线图；
3. 对比 `baseline-metrics.json`：小字号文本数下降、无横向溢出、标题字号/字重一致。
