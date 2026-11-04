# CyberFlow 前端设计令牌 v1（P0 冻结稿）

> 状态：**已冻结并落地**。实现见 `frontend/src/styles/tokens.css`、`element-overrides.css`；业务页面只允许引用令牌。
> 方向：组合方案（A 精修企业蓝为主 + B 的登录/概览深色块 + C 的表格密度）
> 关联：[视觉美化方案](FRONTEND_UI_BEAUTIFICATION_PLAN.md) · [页面清单](FRONTEND_UI_PAGE_INVENTORY.md) · [改造前基线](ui-baseline/README.md) · [改造后基线](ui-after/README.md)

---

## 1. 使用规则

1. **唯一来源**：颜色、字号、圆角、阴影、间距、动效一律引用 `--cf-*` 变量，不在页面里写裸值。
2. **例外**：ECharts 配色、业务状态映射（如订单状态）允许集中定义在 `src/styles/palette.js`，不得散落在模板。
3. **禁止**：新增 `#rrggbb` 到 `.vue` 文件；新增 9px/10px 中文；新增第 5 种圆角；新增第 4 个断点。
4. **Element Plus**：通过 `--el-*` 映射到 `--cf-*`，不直接改组件默认色。
5. **破坏性变更**：本文件版本号 +0.1，并在 PR 描述里列出迁移页面。

---

## 2. 颜色

### 2.1 基础与表面

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `--cf-canvas` | `#F5F7FB` | 页面画布 |
| `--cf-surface` | `#FFFFFF` | 卡片、弹窗、表格 |
| `--cf-surface-sunken` | `#F8F9FC` | 表头、筛选区、只读块 |
| `--cf-surface-raised` | `#FFFFFF` | 悬浮层（配合阴影使用） |
| `--cf-line` | `#E6EAF2` | 默认边框、分割线 |
| `--cf-line-strong` | `#D5DBE6` | 悬停边框、强调分割 |

### 2.2 文字

| 令牌 | 值 | 白底对比度 | 用途 |
| --- | --- | --- | --- |
| `--cf-ink` | `#131C2E` | 15.8:1 | 主文字、标题、数字 |
| `--cf-ink-2` | `#46536B` | 8.2:1 | 次级标题、正文 |
| `--cf-muted` | `#5F6B7E` | 5.6:1 | 辅助说明、表头、标签 |
| `--cf-subtle` | `#8A94A6` | 3.2:1 | 占位符、装饰（≥12px，不承载关键信息） |
| `--cf-on-primary` | `#FFFFFF` | — | 主色底上的文字 |

### 2.3 品牌与语义

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `--cf-primary` | `#4F6BED` | 主操作、链接、选中 |
| `--cf-primary-hover` | `#4058D6` | 主操作悬停 |
| `--cf-primary-active` | `#3549BD` | 主操作按下 |
| `--cf-primary-soft` | `#EEF1FF` | 主色浅底、选中行 |
| `--cf-primary-soft-strong` | `#DFE4FF` | 主色浅底强调 |
| `--cf-accent` | `#7059E0` | 渐变终点、强调 |
| `--cf-accent-soft` | `#F3EDFF` | 紫色浅底 |
| `--cf-success` | `#1F9D74` | 成功图标、进度 |
| `--cf-success-text` | `#15795A` | 成功文字（5.4:1） |
| `--cf-success-soft` | `#EAF9F3` | 成功浅底 |
| `--cf-warning` | `#C98A2B` | 警告图标 |
| `--cf-warning-text` | `#8A5A12` | 警告文字（6.1:1） |
| `--cf-warning-soft` | `#FFF6E3` | 警告浅底 |
| `--cf-danger` | `#D14343` | 危险图标、删除 |
| `--cf-danger-text` | `#B02A2A` | 危险文字（6.5:1） |
| `--cf-danger-soft` | `#FDEEEE` | 危险浅底 |
| `--cf-info` | `#4A6FA5` | 信息图标 |
| `--cf-info-text` | `#38577F` | 信息文字 |
| `--cf-info-soft` | `#EEF4FC` | 信息浅底 |

### 2.4 深色导航

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `--cf-nav-bg` | `#0D1627` | 侧栏底色 |
| `--cf-nav-surface` | `#151F34` | 侧栏悬浮块 |
| `--cf-nav-hover` | `#1B2740` | 菜单悬停 |
| `--cf-nav-text` | `#C7D0E0` | 菜单文字 |
| `--cf-nav-muted` | `#8493AD` | 分组标签、版本号 |
| `--cf-nav-active-from` | `#3F5FE0` | 激活渐变起点 |
| `--cf-nav-active-to` | `#5A6FF0` | 激活渐变终点 |

---

## 3. 字体与排版

### 3.1 字体栈

```css
--cf-font-sans: "CyberFlow Sans", Inter, "PingFang SC", "HarmonyOS Sans SC",
  "Microsoft YaHei", system-ui, -apple-system, "Segoe UI", sans-serif;
--cf-font-mono: "CyberFlow Mono", ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
```

- **已自托管**：Inter（英文/数字）+ Noto Sans SC GB2312 子集（中文）+ JetBrains Mono（日志/ID），通过 `unicode-range` 分流。
- 字体来源、体积、许可证与再生成方式见 [字体统一方案](FONT_UNIFICATION.md)。
- 数值统一 `font-variant-numeric: tabular-nums;`，金额右对齐。
- 字重只使用 `400 / 500 / 600 / 700`，禁止 650/720/750/760 等中间值。

### 3.2 字号阶梯（只允许 7 档）

| 令牌 | 字号 | 行高 | 字重 | 用途 |
| --- | --- | --- | --- | --- |
| `--cf-text-display` | 32px | 1.2 | 600 | 登录页主标题 |
| `--cf-text-h1` | 26px | 1.3 | 600 | 页面标题 |
| `--cf-text-h2` | 20px | 1.4 | 600 | 区块标题 |
| `--cf-text-h3` | 16px | 1.5 | 600 | 卡片标题 |
| `--cf-text-body` | 14px | 1.6 | 400 | 正文、表单、表格 |
| `--cf-text-small` | 12px | 1.5 | 400 | 元信息、说明、表头 |
| `--cf-text-micro` | 11px | 1.4 | 700 | **仅全大写英文 eyebrow**，禁止中文 |

字距：仅 `display/h1` 使用 `letter-spacing: -0.02em`；eyebrow 使用 `0.14em`。

---

## 4. 间距、圆角、阴影、层级、动效

### 4.1 间距（4 的倍数）

```css
--cf-space-1: 4px;
--cf-space-2: 8px;
--cf-space-3: 12px;
--cf-space-4: 16px;
--cf-space-5: 20px;
--cf-space-6: 24px;
--cf-space-8: 32px;
--cf-space-10: 40px;
--cf-space-14: 56px;
```

| 场景 | 值 |
| --- | --- |
| 页面左右留白 | 桌面 32 / 平板 24 / 手机 16 |
| 页面区块间距 | 24 |
| 卡片内边距 | 20–24 |
| 统计卡网格间距 | 16 |
| 表格单元格横向内边距 | 14 |

### 4.2 圆角

| 令牌 | 值 | 用途 |
| --- | --- | --- |
| `--cf-radius-sm` | 8px | 按钮、输入、标签 |
| `--cf-radius` | 12px | 卡片、表格容器、统计卡 |
| `--cf-radius-lg` | 16px | 页面面板、弹窗、抽屉 |
| `--cf-radius-pill` | 999px | 胶囊、状态点容器 |

### 4.3 阴影

```css
--cf-shadow-sm: 0 1px 2px rgb(16 24 40 / 4%);
--cf-shadow-md: 0 8px 24px -12px rgb(16 24 40 / 18%);
--cf-shadow-lg: 0 24px 48px -24px rgb(16 24 40 / 28%);
```

- 默认卡片只用 `sm`；悬停用 `md`；弹窗/抽屉用 `lg`。
- 禁止再写 `0 4px 16px ...`、`0 7px 18px ...` 等一次性阴影。

### 4.4 层级与动效

```css
--cf-z-sticky: 10;
--cf-z-topbar: 20;
--cf-z-scrim: 30;
--cf-z-sidebar: 40;
--cf-z-toast: 50;

--cf-dur-fast: 120ms;
--cf-dur-base: 180ms;
--cf-dur-slow: 240ms;
--cf-ease: cubic-bezier(.2, .7, .3, 1);
```

- 悬停/颜色变化 120ms；进入/展开 180ms；抽屉/弹窗 240ms。
- 保留 `prefers-reduced-motion` 全局降级，新增动画必须同样降级。

### 4.5 布局与断点

| 断点 | 行为 |
| --- | --- |
| `1440px` | 内容最大宽度，超出居中 |
| `1200px` | 4 列 → 2 列，表格工具栏换行 |
| `900px` | 侧栏转抽屉，页面留白 24 |
| `640px` | 单列，筛选纵向，表格横向滚动 + 首列粘性 |

只允许这 4 个断点。现有 220–1440 之间的其他值在 P3/P4 逐步合并。

---

## 5. Element Plus 映射

```css
:root {
  --el-font-family: var(--cf-font-sans);
  --el-color-primary: var(--cf-primary);
  --el-color-primary-light-3: #7186f2;
  --el-color-primary-light-5: #9aabf6;
  --el-color-primary-light-7: #c3ccfa;
  --el-color-primary-light-8: #dce1fc;
  --el-color-primary-light-9: var(--cf-primary-soft);
  --el-color-primary-dark-2: var(--cf-primary-hover);

  --el-color-success: var(--cf-success);
  --el-color-warning: var(--cf-warning);
  --el-color-danger: var(--cf-danger);
  --el-color-error: var(--cf-danger);
  --el-color-info: var(--cf-info);

  --el-text-color-primary: var(--cf-ink);
  --el-text-color-regular: var(--cf-ink-2);
  --el-text-color-secondary: var(--cf-muted);
  --el-text-color-placeholder: var(--cf-subtle);
  --el-text-color-disabled: var(--cf-subtle);

  --el-border-color: var(--cf-line);
  --el-border-color-light: var(--cf-line);
  --el-border-color-lighter: var(--cf-line);
  --el-fill-color-light: var(--cf-surface-sunken);
  --el-fill-color-lighter: var(--cf-surface-sunken);
  --el-bg-color: var(--cf-surface);
  --el-bg-color-page: var(--cf-canvas);

  --el-font-size-base: var(--cf-text-body);
  --el-border-radius-base: var(--cf-radius-sm);
  --el-border-radius-small: 6px;
  --el-border-radius-round: var(--cf-radius-pill);

  --el-box-shadow-light: var(--cf-shadow-sm);
  --el-box-shadow: var(--cf-shadow-md);
}
```

### 5.1 需要单独覆盖的组件

| 组件 | 覆盖要点 |
| --- | --- |
| `el-tabs` | 去下划线，改 3px 圆角指示条；tab 字号 14；间距 24 |
| `el-segmented` | 高 32，圆角 8，选中白底 + `sm` 阴影；作为唯一分段控件 |
| `el-radio-button` | 仅用于表单单选，样式与 segmented 拉开；避免与 segmented 混用 |
| `el-switch` | 高 20，关闭态 `line-strong`，开启态 `primary` |
| `el-alert` | 圆角 10，内边距 12/14，图标与文字 13/14px，浅底 + 无边框 |
| `el-descriptions` | 标签列宽 110，标签色 `muted`，内容色 `ink`，行距 10 |
| `el-empty` | 插画 64，标题 14/600，描述 12，底部主操作 |
| `el-tree` | 行高 32，选中 `primary-soft`，连接线 `line` |
| `el-dropdown-menu` | 圆角 10，item 高 34，阴影 `md` |
| `el-tooltip` | 深底 `#1C2536`，字号 12，圆角 6，最大宽 280 |
| `el-progress` | 线宽 6，圆角 pill，底色 `line` |
| `el-badge` | 数字 10px/600，主色底 |
| `el-checkbox` | 16px 方块，圆角 4，标签 14 |
| `el-collapse` | 去外边框，标题 14/600，内容 14/1.7 |
| `el-pagination` | 按钮 32×32，圆角 8，当前页主色浅底 |
| `el-message-box` | 圆角 16，标题 16/600，正文 14/1.7 |
| `el-skeleton` | 圆角 8，底色 `surface-sunken`，动画 1.4s |

> 弹窗、下拉、Message 会 teleport 到 `body`，这些规则必须放在全局样式文件，不能写 `scoped`。

---

## 6. 核心组件规格

### 6.1 PageHeader

- 结构：eyebrow（可选）→ title → description（可选）→ actions（右侧）
- 标题 26/1.3/600；描述 14/1.6/`muted`，与标题间距 8
- 底部留白 20，与下方内容间距 24；不加分割线
- 操作区右对齐，按钮间距 8；窄屏（<640）纵向堆叠，操作区占满
- 所有路由页面必须有且只有一个 PageHeader

### 6.2 StatCard

- 容器：`surface` + `line` 1px + `radius` 12 + `sm` 阴影；内边距 18/20
- 标签 12/`muted`；数值 30/1.1/650 + tabular；脚注 12/`subtle`
- 图标 36×36，圆角 10，浅底（primary/success/warning/danger soft）
- 悬停：`translateY(-1px)` + `md` 阴影，120ms
- 网格：≥1200 四列；640–1199 两列；<640 单列

### 6.3 FilterBar

- 容器：`surface-sunken` + `line` + 12 圆角，内边距 16
- 标签 12/600/`muted`，与控件间距 6；控件高 38
- 字段最小宽 180，间距 12；操作区右对齐
- 默认最多展示 3 个高频条件，其余收进“更多筛选”
- <900 改为两列；<640 单列，日期范围占满整行

### 6.4 DataPanel

- 白底 + `line` + 16 圆角 + `sm` 阴影
- 头部：标题 16/600 + 副标题 12/`muted`；操作区右对齐；内边距 20/24
- 主体内边距 24；表格贴边时改为 0，由表格自身控制
- 底部工具栏（批量操作/分页）与主体间距 16

### 6.5 DataTable

- 表头高 44，`surface-sunken`，12/600/`muted`，无粗边框
- 行高 48；单元格横向内边距 14；行悬停 `primary-soft` 的 40% 透明度
- 数字列右对齐 + tabular；金额固定 2 位小数
- 表头粘性；固定列只保留“操作”一列
- 空数据：`EmptyState`，区分“无数据”和“无筛选结果”
- 加载：骨架屏 10 行，不用全屏遮罩

### 6.6 EmptyState

- 垂直内边距 48；插画/图标 64；标题 14/600；描述 12/`muted`；主操作按钮
- 文案必须说明“为什么空”和“下一步做什么”

### 6.7 FormDialog

| 尺寸 | 宽度 |
| --- | --- |
| sm | 480px |
| md | 640px |
| lg | 860px |
| xl | 1080px |

- 统一 `width: min(var(--dialog-width), calc(100vw - 32px))`
- 头部 20/24，标题 16/600；主体 24；底部 16/24 右对齐
- 表单标签优先顶部对齐；同一弹窗内不混用 left/top

---

## 7. 旧值迁移映射（P1–P4 使用）

| 现有值 | 迁移到 |
| --- | --- |
| `#4f6bed` `#536ff1` `#3563e9` `#3d62e9` | `--cf-primary` |
| `#3d57d8` `#6179ef` | `--cf-primary-hover` |
| `#7559e8` `#8a64e8` `#7059e0` | `--cf-accent` |
| `#172033` `#25344f` `#263550` `#17243b` `#111d35` | `--cf-ink` |
| `#34415a` `#46536b` `#526078` | `--cf-ink-2` |
| `#7b879b` `#7d899d` `#8793a5` `#8b98ad` `#536078` | `--cf-muted` |
| `#a7b0bf` `#9aa7b8` `#98a5b8` | `--cf-subtle` |
| `#e7ebf2` `#e8edf5` `#eef0f3` `#edf0f5` | `--cf-line` |
| `#f6f7fb` `#f8faff` `#fafbfc` | `--cf-canvas` / `--cf-surface-sunken` |
| `#2fb386` `#36ad82` `#16a085` | `--cf-success` |
| `#f56c6c` `#df6577` | `--cf-danger` |
| `#d99a37` `#d79a36` | `--cf-warning` |
| 9px / 10px（中文） | `--cf-text-small`（12px） |
| 11px（中文） | `--cf-text-small`（12px） |
| 11px（全大写英文） | `--cf-text-micro` |
| 圆角 9 / 14 / 18 | 8 / 12 / 16 |
| 圆角 6 / 7 / 10 / 11 / 13 / 17 | 8 或 12 |
| 13 种一次性阴影 | `sm` / `md` / `lg` |
| 28 个断点 | 1440 / 1200 / 900 / 640 |

---

## 8. Do / Don't

**Do**

- 一个页面只有一个主操作按钮（primary），其余用默认/文字按钮
- 状态同时用文字 + 颜色表达，不只靠颜色
- 金额、数量、比率右对齐并使用等宽数字
- 表格空态给出下一步动作
- 所有图标按钮带 `aria-label`

**Don't**

- 不在 `.vue` 里写新的十六进制颜色
- 不使用 9px/10px 中文
- 不新增渐变按钮（主按钮渐变保留一处即可）
- 不用 `!important` 解决布局问题（Element Plus 覆盖除外）
- 不混用 `el-segmented` 与 `el-radio-button` 表达同一种选择
- 不在 scoped 样式里覆盖 teleport 组件

---

## 9. 自动化检查建议（P1 接入）

```bash
# 1. 裸色值（应逐步降到 0，palette/chart 例外）
grep -rnE '#[0-9a-fA-F]{6}\b' frontend/src/views frontend/src/components --include='*.vue'

# 2. 微型中文
grep -rnE 'font-size:\s*(9|10)px' frontend/src/views frontend/src/components --include='*.vue'

# 3. 断点白名单
grep -rhoE 'max-width:\s*[0-9]+px' frontend/src | sort -u

# 4. 内联样式
grep -rn 'style="' frontend/src/views --include='*.vue'
```

目标：第 1 项 ≤ 20 处（图表/状态映射），第 2 项为 0，第 3 项只剩 4 个值，第 4 项仅动态值。
