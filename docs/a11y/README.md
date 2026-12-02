# 可访问性审计报告（axe-core）

> 日期：2026-10-27
> 工具：axe-core 4.10.3（注入 Headless Chrome，通过 CDP 运行）
> 规则集：`wcag2a`、`wcag2aa`、`wcag21a`、`wcag21aa`
> 范围：19 个路由页面 × 两个宽度（1440 / 640），登录后以 `admin` 身份访问
> 结果：**修复前 377 个问题节点 → 修复后 0 违规（两个宽度均为 0）**

---

## 1. 结果总览

| 指标 | 修复前 | 修复后 1440 | 修复后 640 |
| --- | --- | --- | --- |
| 有违规的页面 | 19 / 19 | 0 / 19 | 0 / 19 |
| 违规节点数 | 377 | 0 | 0 |
| 违规规则数 | 5 | 0 | 0 |

### 修复前按规则分布

| 规则 | 影响 | 节点数 | 说明 |
| --- | --- | --- | --- |
| `color-contrast` | serious | 327 | 次级文字、浅色标签、链接按钮对比度不足 |
| `label` | critical | 21 | 下拉框/开关缺少可访问名称，分页每页条数无标签 |
| `aria-progressbar-name` | serious | 20 | 任务进度条没有可访问名称 |
| `image-alt` | critical | 7 | 商品图片缺少 `alt` |
| `scrollable-region-focusable` | serious | 2 | 横向滚动表格无法用键盘聚焦 |

### 修复前按页面

| 页面 | 节点 | 页面 | 节点 |
| --- | --- | --- | --- |
| 登录 | 1 | 任务历史 | 66 |
| 概览 | 8 | 计划任务 | 13 |
| 站点与收录 | 17 | 选择器模板 | 2 |
| 订单 | 17 | 数据源站点 | 3 |
| 商品 | 16 | 新站点 | 7 |
| 健康检查 | 40 | 用户 | 3 |
| 自定义分类 | 24 | 角色 | 5 |
| 同步控制台 | 2 | 菜单 | 125 |
| 收入参数 | 3 | 通知配置 | 2 |
| 操作日志 | 23 | | |

---

## 2. 已修复内容

### 2.1 颜色对比度

| 调整 | 前 | 后 |
| --- | --- | --- |
| `--cf-subtle` | `#8A94A6`（白底 3.06:1） | `#667184`（画布 4.60:1） |
| 页面 eyebrow | `--cf-primary`（画布 4.20:1） | `--cf-primary-hover`（5.46:1） |
| 浅色标签 | Element Plus 默认浅色文字 | 按语义改为 `success-text / warning-text / danger-text / primary-hover` |
| 链接与链接按钮 | `--cf-primary` | `--cf-primary-hover` |
| 主色 plain 按钮 | 主色文字 | `primary-hover` 文字 + 深一档边框 |
| 表格空状态 | `--cf-subtle` | `--cf-muted` |
| 登录版权 | `--cf-subtle` | `--cf-muted` |

涉及的令牌/文件：

- `frontend/src/styles/tokens.css`
- `frontend/src/styles/element-overrides.css`
- `frontend/src/components/PageHeader.vue`
- `frontend/src/views/login/index.vue`
- `frontend/src/views/crawler/SiteHealth.vue`

### 2.2 表单与控件名称

- 健康检查的 5 个筛选控件补 `aria-label`
- 选择器模板的平台筛选、新站点的使用状态补 `aria-label`
- 计划任务的 3 个自动同步开关补 `aria-label`
- 任务历史的自动刷新开关、状态筛选、进度条补 `aria-label`
- 商品页的来源域名、分类、标签、语言、常用筛选方案补 `aria-label`
- 全局 DOM 补丁（`frontend/src/main.js`）：
  - 分页“每页条数”下拉自动补 `aria-label`
  - `el-form-item` 内的下拉/开关自动继承可见标签
  - 表格滚动容器补 `tabindex="0"`

### 2.3 图片与进度

- 商品列表 `el-image` 补 `:alt`
- 任务历史 `el-progress` 补 `:aria-label="任务进度 xx%"`

---

## 3. 证据文件

| 文件 | 说明 |
| --- | --- |
| `axe-1440-before.json` | 修复前 1440px 全量结果（19 页，377 节点） |
| `axe-1440-final.json` | 修复后 1440px（19 页，0 违规） |
| `axe-640-final.json` | 修复后 640px（19 页，0 违规） |

复现方式：

1. 启动后端 8080 与前端 5173。
2. 用 `admin` 登录，将 token/userInfo 写入 `localStorage`。
3. 通过 CDP 注入 axe-core 4.10.3，逐页执行：
   ```js
   axe.run(document, {
     runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] }
   })
   ```
4. 每页等待表格/面板渲染完成、加载遮罩消失后执行。

> 审计使用临时 CDP 脚本，未新增项目依赖。后续接入 Playwright 时可把同样规则固化到 CI。

---

## 4. axe 覆盖不到、仍需人工确认

- **键盘顺序**：Tab 是否能按“侧栏 → 顶栏 → 页面操作 → 筛选 → 表格”顺序移动
- **焦点可见性**：所有自定义按钮、树节点、下拉触发的焦点环
- **屏幕阅读器**：表格排序、展开行、任务进度的播报是否符合预期
- **200% 缩放**：表格与弹窗是否仍可操作
- **触摸目标**：移动端表格内链接、分页按钮的点击区域
- **减少动效**：`prefers-reduced-motion` 下骨架屏/进度条的表现
- **颜色以外的状态表达**：标签文字已带语义，但仍需确认色盲可读性
- **动态更新**：任务轮询、骨架屏切换时的 `aria-live` 播报

建议下一阶段用 Playwright + axe 固化到 CI，并补一次键盘走查。
