---
name: "卓羽项目协同"
description: "锁定单一项目、面向交付动作的专业协作工作区"
colors:
  project-navy: "#0f1f35"
  action-blue: "#2563eb"
  action-blue-deep: "#1d4ed8"
  action-blue-soft: "#eaf1ff"
  work-ink: "#1f2937"
  muted-ink: "#5f6b7a"
  quiet-line: "#dbe5f1"
  strong-line: "#c5d4e5"
  canvas: "#f6f9fc"
  surface: "#fbfdff"
  success: "#18794e"
  warning: "#9a6700"
  danger: "#b42318"
typography:
  headline:
    fontFamily: "Inter, Noto Sans SC, PingFang SC, Microsoft YaHei, system-ui, sans-serif"
    fontSize: "24px"
    fontWeight: 700
    lineHeight: 1.25
  title:
    fontFamily: "Inter, Noto Sans SC, PingFang SC, Microsoft YaHei, system-ui, sans-serif"
    fontSize: "18px"
    fontWeight: 700
    lineHeight: 1.35
  body:
    fontFamily: "Inter, Noto Sans SC, PingFang SC, Microsoft YaHei, system-ui, sans-serif"
    fontSize: "14px"
    fontWeight: 400
    lineHeight: 1.6
  label:
    fontFamily: "Inter, Noto Sans SC, PingFang SC, Microsoft YaHei, system-ui, sans-serif"
    fontSize: "13px"
    fontWeight: 650
    lineHeight: 1.35
rounded:
  compact: "6px"
  control: "8px"
  surface: "12px"
spacing:
  xs: "6px"
  sm: "10px"
  md: "16px"
  lg: "24px"
  xl: "32px"
components:
  button-primary:
    backgroundColor: "{colors.action-blue}"
    textColor: "{colors.surface}"
    typography: "{typography.body}"
    rounded: "{rounded.control}"
    padding: "8px 16px"
    height: "44px"
  button-secondary:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.work-ink}"
    typography: "{typography.body}"
    rounded: "{rounded.control}"
    padding: "8px 16px"
    height: "44px"
  input:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.work-ink}"
    typography: "{typography.body}"
    rounded: "{rounded.control}"
    padding: "10px 12px"
    height: "44px"
---

# Design System: 卓羽项目协同

## Overview

**Creative North Star: "清晰的项目作业台"**

界面服务于项目现场和办公室中的高频任务。白天、亮环境、桌面显示器与手机都是主要使用场景，因此采用浅色、低对比大面积表面和高对比文字。蓝色只承担主操作、当前选中和焦点，不做装饰。

页面优先显示项目、状态、数据和操作。禁止用大段架构解释、安全边界或“下一步建议”卡片抢占业务主视觉，也不把专业页面做成零代码大表格。

**Key Characteristics:**

- 锁定当前项目，上下文持续可见。
- 紧凑但不拥挤，详细数据按业务组分段。
- 桌面侧边导航与手机底部导航共享同一套权限。
- 状态变化有明确文案，不只靠颜色。

## Colors

这是一套受控的冷中性色系：深蓝建立信任，鲜蓝指向动作，蓝灰表面保持长时阅读舒适。

### Primary

- **作业蓝**：只用于主操作、当前导航、链接和焦点。
- **项目深蓝**：用于页面标题、品牌与需要最强阅读对比的文字。

### Neutral

- **蓝灰画布**：应用背景，让工作表面自然分层。
- **微冷表面**：表单、列表和主内容区。
- **安静边线**：用于分组，禁止用重阴影代替结构。

**The One Action Color Rule.** 作业蓝在单屏中保持稀缺；非互动装饰不得使用高饱和蓝。

## Typography

**Display Font:** Inter（回退 Noto Sans SC、PingFang SC 与系统无衬线）

**Body Font:** Inter（回退 Noto Sans SC、PingFang SC 与系统无衬线）

**Character:** 一套字体承担全部层级，以字号、字重和留白建立秩序，避免中英文混排时的风格跳变。

### Hierarchy

- **Headline**（700，24px，1.25）：页面唯一主标题。
- **Title**（700，18px，1.35）：业务分组标题。
- **Body**（400，14px，1.6）：表单值、说明和结果；连续文字不超过 70ch。
- **Label**（650，13px，1.35）：字段、按钮和状态标签。

**The One Heading Rule.** 每页只有一个 h1；不用超大数字或宣传式标题代替业务层级。

## Elevation

默认使用画布、表面和细边线分层。只有需要从页面中明确浮起的登录面板、移动抽屉或对话界面使用低强度环境阴影。

### Shadow Vocabulary

- **表面低浮起** (`0 8px 22px rgba(15, 31, 53, 0.06)`)：只用于独立表单面板。
- **互动浮层** (`0 8px 22px rgba(15, 31, 53, 0.16)`)：只用于必须覆盖当前内容的小型互动容器。

**The Flat-by-Default Rule.** 普通数据分组始终使用边线而不是阴影；如果每个分组都像漂浮卡片，就已过度设计。

## Components

### Buttons

- **Shape:** 清晰圆角（8px），最小高度 44px。
- **Primary:** 作业蓝底色与浅色文字，每个任务区只有一个主操作。
- **Hover / Focus:** hover 变深，focus-visible 使用 3px 半透明蓝色轮廓。
- **Secondary:** 表面背景与强边线，不与主操作争抢。

### Chips

- **Style:** 浅蓝灰底色、6px 圆角、12px 文字。
- **State:** 必须同时有文字；颜色只是辅助。

### Cards / Containers

- **Corner Style:** 工作表面使用 12px 圆角。
- **Background:** 微冷表面放在蓝灰画布上。
- **Shadow Strategy:** 普通表面无阴影，使用安静边线。
- **Internal Padding:** 桌面 24px，手机 16px。

### Inputs / Fields

- **Style:** 表面底色、1px 强边线、8px 圆角、最小 44px 高。
- **Focus:** 与全局焦点轮廓一致，不通过布局位移表示焦点。
- **Error / Disabled:** 错误有文字消息；禁用降低透明度并保留可读标签。

### Navigation

桌面使用 232px 项目侧栏，手机使用底部导航。激活项使用浅蓝背景、深蓝文字和完整文字标签，禁止只使用图标表达。

## Do's and Don'ts

### Do:

- **Do** 让项目名称、页面任务和主操作在一屏内可识别。
- **Do** 在 1440px、1024px 和 390px 验证布局，移动端主要操作不小于 44px。
- **Do** 对加载、空数据、保存、冲突和权限失效提供可理解的状态。

### Don't:

- **Don't** 做管理层多项目大屏，不在项目内提供快捷切换。
- **Don't** 做明道云式的大表格和零代码设计器。
- **Don't** 用大段架构解释、安全边界或“下一步建议”卡片抢占业务主视觉。
- **Don't** 用只在前端隐藏字段的方式伪装权限保护。
- **Don't** 使用大于 1px 的左右彩色边条、渐变文字、装饰性玻璃拟态或弹跳动效。
