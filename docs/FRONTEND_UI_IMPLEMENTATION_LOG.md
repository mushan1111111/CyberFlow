# 前端视觉升级执行记录（P1–P4）

> 执行日期：2026-10-27
> 范围：设计系统地基 + 布局壳 + 全部 19 个路由页面
> 结果：构建通过，60 项测试通过，19 个页面 × 3 个宽度无横向溢出
> 对照：[改造后基线](ui-after/README.md) · [设计令牌](FRONTEND_UI_TOKENS.md) · [页面清单](FRONTEND_UI_PAGE_INVENTORY.md)

---

## 1. 已完成

### P1 设计系统地基

| 产出 | 文件 | 说明 |
| --- | --- | --- |
| 设计令牌 | `frontend/src/styles/tokens.css` | 颜色、字体、间距、圆角、阴影、动效、层级 |
| 基础重置 | `frontend/src/styles/base.css` | 替代 Tailwind preflight；标题字重显式 600 |
| Element Plus 桥接 | `frontend/src/styles/element-overrides.css` | 14 类组件的统一主题，含 teleport 浮层 |
| 全局入口 | `frontend/src/index.css` | 仅保留 `@import` 顺序 |

Tailwind 已移除：

- `package.json` 删除 `tailwindcss`、`@tailwindcss/vite`
- `vite.config.js` 删除插件
- `index.css` 删除 `@import "tailwindcss"`
- `package-lock.json` 已同步

### P1 共享组件

| 组件 | 用途 |
| --- | --- |
| `PageHeader` | 页面标题区（eyebrow / title / description / actions） |
| `StatCard` | 关键指标卡（label / value / note / trend / icon / tone） |
| `FilterBar` | 筛选容器（默认条件 + 可折叠高级条件） |
| `DataPanel` | 内容面板（标题 / 描述 / actions / footer / 贴边模式） |
| `EmptyState` | 空状态（图标 / 标题 / 说明 / 操作） |

组件已在 `main.js` 全局注册，页面模板可直接使用；有脚本级测试的页面（如订单）不需要新增 import。

### P2 布局壳

- 侧栏、顶栏、内容区全部令牌化，去掉硬编码色值
- 品牌区改为 `router-link`，键盘可达
- 移除“系统运行中 / 采集服务正常 / 企业版”等假状态
- 通知铃铛点击反馈“暂无新通知”
- 新增“跳到主要内容”链接、`aria-controls` / `aria-expanded`
- ESC 关闭移动端抽屉
- 断点统一为 900 / 640

### P2 登录页

- 双栏最小宽度收敛，`1024px` 以下切单栏，**900px 横向溢出消失**
- 表单标签改为顶部对齐，字号/间距/焦点环走令牌
- “记住登录状态”真实生效：
  - 勾选 → `localStorage`
  - 不勾选 → `sessionStorage`
  - 新增 `frontend/src/utils/authStorage.js`，`store/user.js`、`request.js`、`router/index.js` 统一读取
- “忘记密码”改为可执行提示，不再是空链接
- 保留管理员登录后的站点健康提醒逻辑

### P2 概览页

- 使用 `PageHeader`，标题 26px/600
- 8 张同权卡片 → 4 张主 KPI（`StatCard`）
- 昨日指标下沉为“较昨日”对比条
- 深色 brief 只保留一个结论 + “查看订单明细”
- 收入面板改用 `DataPanel`，汇率/折算/提成规则收进 tooltip
- 首屏加载增加骨架屏，避免数字闪烁

### 试点页：订单、商品（P3）与用户（P4 提前）

**订单**

- 补 `PageHeader`
- 9 项筛选 → 4 项高频 + “更多筛选”
- 摘要改用 `StatCard`，带图标与语义色
- 分页去掉内联样式

**商品**

- 两个 `el-card` 改为 `DataPanel`，页面标题独立
- 表格列宽收敛，1440px 下“采集时间”不再被截断
- 11px 文本提升到 12px
- 筛选/导出/批量删除逻辑未改动

**用户（P4 提前完成）**

- 补 `PageHeader`，“新增用户”移到 actions
- 窄屏取消固定操作列，增加“左右滑动”提示
- 操作列加宽，避免按钮换行
- 弹窗宽度改为 `min(预设, 94vw)`

### 字体统一（2026-10-28）

- 自托管 `CyberFlow Sans`：Inter（英文/数字）+ Noto Sans SC GB2312 子集（中文），通过 `unicode-range` 分流
- 自托管 `CyberFlow Mono`：JetBrains Mono，用于任务 ID 与日志
- Element Plus 设置 `--el-font-family`；ECharts 两个图表写入 `textStyle.fontFamily`
- 字体许可证随源码和 `dist/fonts/` 提供
- 体积：Inter 47KB + Noto 子集 1.8MB + JetBrains Mono 39KB
- 详见 [字体统一方案](FONT_UNIFICATION.md)

### P4 十页

**自定义分类**：PageHeader + DataPanel，工具条与弹窗令牌化。

**站点/收录/订单同步**：PageHeader + 4 个 DataPanel，步骤条、同步卡、配置面板统一；保留“手动同步”与分组独立执行逻辑。

**收入参数**：PageHeader + 2 个 DataPanel，5 张费率摘要卡改为令牌化面板，移动端 2/1 列。

**选择器模板**：PageHeader + DataPanel，筛选、表格、编辑弹窗统一；列宽收敛后 1440px 下“系统”列不再被操作列遮挡。

**数据源站点**：PageHeader + DataPanel，采集选项折叠面板与表格统一；窄屏取消固定操作列。

**新站点**：PageHeader + DataPanel，筛选/创建/AI 配置入口统一；窄屏取消固定列，筛选按钮收为一行。

**角色 / 菜单**：PageHeader + DataPanel，操作按钮移出卡头，窄屏取消固定操作列。

**通知配置**：PageHeader + DataPanel，安全提示、渠道表格、编辑/测试弹窗令牌化。

**操作日志**：PageHeader + DataPanel，筛选栏、表格、分页统一。

### P3 剩余四页

**站点与收录（IndexingList）**

- 补 `PageHeader`，刷新/导出/清空移入 actions
- 4 张彩色顶条卡改为 `StatCard`（站点、Google 收录、商品、平均收录）
- 两个 `el-card` 改为 `DataPanel`，表头独立
- 窄屏取消首列与操作列固定，避免遮挡
- 9–11px 文本统一到 12px

**站点健康检查**

- `PageHeader` + 4 张 `StatCard`（含最近检查时间）
- 筛选区改为 `FilterBar`，查询/重置放 actions
- 表格、分页、弹窗统一密度与宽度

**任务历史**

- `PageHeader` + 4 张 `StatCard`（正在执行/今日成功/今日失败/累计）
- 自动刷新开关与刷新按钮移入 actions
- 表格操作列窄屏取消固定

**计划任务**

- `PageHeader` + 4 张 `StatCard`（含最近同步时间）
- “同步控制台”下沉为 `DataPanel` 标题，保留原有测试与提示
- 表格操作列窄屏取消固定

---

## 2. 验证结果

| 项目 | 结果 |
| --- | --- |
| `npm test` | **60 / 60 通过**（新增 4 项 auth storage 测试） |
| `npm run build` | 通过，9s 左右；主 chunk 约 1.19MB（既有体积警告，未新增明显负担） |
| 视觉基线 | 60 张改造后截图（含站点页重复采集），覆盖 19 个页面 × 3 宽度 |
| 横向溢出 | 0（19 页 × 3 宽度复查） |
| 页面标题 | 19 个页面统一 26px / 600 |
| 中文最小字号 | 19 个页面均 ≥ 12px；11px 仅英文 eyebrow / 编号 |
| 登录交互 | 未勾选“记住”后确实只写 `sessionStorage` |
| 忘记密码 | 弹出“联系管理员重置密码”提示 |
| axe 可访问性 | 19 页 × 1440/640，**0 违规**（修复前 377 节点） |
| 字体 | CyberFlow Sans（Inter + Noto 子集）与 CyberFlow Mono 均实际加载 |

复测命令：

```bash
cd frontend
npm test
npm run build
```

视觉复测：

```bash
# 需要本地后端 8080 与前端 5173
node script/...   # 当前使用临时 CDP 脚本；下期接入 Playwright
```

---

## 3. 可访问性修复

全站 axe-core 4.10.3 审计（WCAG 2.0/2.1 A/AA）：

- 修复前：19 页共 **377 个问题节点**
  - 对比度 327、表单标签 21、进度条名称 20、图片 alt 7、滚动区域 2
- 修复后：**19 页 × 1440/640 均为 0 违规**

主要修复：

- `--cf-subtle` 从 `#8A94A6` 提升到 `#667184`；eyebrow 改用 `primary-hover`
- 浅色标签、链接、plain 按钮按语义色重新映射
- 健康检查/计划任务/任务历史/商品等页面补齐 `aria-label`
- 商品图片补 `alt`，任务进度补 `aria-label`
- `main.js` 增加轻量 DOM 补丁：分页下拉命名、表单控件继承标签、表格滚动区域可聚焦

完整报告与证据：[可访问性审计](a11y/README.md)。

---

## 4. 本轮改动文件

**新增**

- `frontend/src/styles/tokens.css`
- `frontend/src/styles/base.css`
- `frontend/src/styles/element-overrides.css`
- `frontend/src/styles/fonts.css`
- `frontend/src/assets/fonts/`（3 个字体 + 许可证 + 说明）
- `frontend/src/utils/chartFont.js`
- `frontend/src/components/PageHeader.vue`
- `frontend/src/components/StatCard.vue`
- `frontend/src/components/FilterBar.vue`
- `frontend/src/components/DataPanel.vue`
- `frontend/src/components/EmptyState.vue`
- `frontend/src/utils/authStorage.js`
- `frontend/tests/auth-storage.test.mjs`

**修改**

- `frontend/src/index.css`
- `frontend/src/main.js`
- `frontend/src/views/layout/index.vue`
- `frontend/src/views/login/index.vue`
- `frontend/src/views/dashboard/Overview.vue`
- `frontend/src/views/dashboard/OrderList.vue`
- `frontend/src/views/dashboard/ProductList.vue`
- `frontend/src/views/dashboard/IndexingList.vue`
- `frontend/src/views/crawler/SiteHealth.vue`
- `frontend/src/views/crawler/TaskHistory.vue`
- `frontend/src/components/RevenueRowDetails.vue`
- `frontend/src/views/crawler/ScheduleTask.vue`
- `frontend/src/views/crawler/SiteCrawler.vue`
- `frontend/src/views/crawler/RevenueConfig.vue`
- `frontend/src/views/crawler/SelectorTemplate.vue`
- `frontend/src/views/crawler/SiteConfig.vue`
- `frontend/src/views/category/CategoryList.vue`
- `frontend/src/views/newsite/NewSiteList.vue`
- `frontend/src/views/system/UserList.vue`
- `frontend/src/views/system/RoleList.vue`
- `frontend/src/views/system/MenuTree.vue`
- `frontend/src/views/system/NotificationConfig.vue`
- `frontend/src/views/system/OperationLog.vue`
- `frontend/src/store/user.js`
- `frontend/src/utils/request.js`
- `frontend/src/router/index.js`
- `frontend/package.json`、`frontend/package-lock.json`
- `frontend/vite.config.js`

> 工作区在本轮开始前已有其他未提交改动（如 `api/dashboard.js`、部分测试文件），本轮未触碰这些内容。

---

## 5. 收尾与后续

页面改造已全部完成，以下属于下一阶段：

- 整体视觉验收：对照 `docs/ui-after/` 的 60 张截图做一次人工走查
- 人工键盘/屏幕阅读器走查：axe 已清零，但仍需验证焦点顺序与动态播报
- 订单表格列多，窄屏仍依赖横向滚动；后续可做“常用列”或卡片视图
- 深色模式本期不做；如要做，先壳层 + 概览
- Playwright 视觉回归与 axe 接入 CI
- 组件文档：把 `PageHeader / StatCard / FilterBar / DataPanel / EmptyState` 的用法沉淀到团队 Wiki

---

## 6. 组件使用约定（维护参考）

```vue
<PageHeader
  eyebrow="SECTION"
  title="页面标题"
  description="一句话说明页面价值"
>
  <template #actions>
    <el-button type="primary">主操作</el-button>
  </template>
</PageHeader>

<DataPanel title="区块标题" description="区块说明">
  <template #actions>...</template>
  ...
</DataPanel>
```

- 页面标题只由 `PageHeader` 承担，`DataPanel` 只做区块标题
- 统计区用 `StatCard`，不要新建 `.metric-card`
- 筛选区优先 `FilterBar`，低频条件放 `advanced` 插槽
- 空状态用 `EmptyState`，说明“为什么空 + 下一步”
- 表格操作列在窄屏取消 `fixed`，配滚动提示
- 中文不小于 12px；11px 仅英文 eyebrow / 编号
