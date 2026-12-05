# 文件文法与布局选择

本页维护唯一的根结构、命名与选择规则。键字段见[按键](<keys.md>)，动作见[宏](<actions.md>)。下文“实现”表示当前源码确认；“推荐”表示为跨手机和网页稳定使用而采用的写法。证据编号链接到[来源](<sources.md>)。

<a id="structure"></a>
## 标准文法

实现：根是对象，每个顶层键是布局名。布局值可直接为二维行数组，也可为对象；对象的 `default`（兼容空字符串键）保存普通行，其他条目保存方案、层或分体。每个键位是完整对象，没有共享键的 `ref` 机制。([P1](<sources.md#p1>)、[P2](<sources.md#p2>))

```text
Profile := { LayoutName: Entry, ... }
Entry   := Rows | {
  "default": Rows,
  "__meta__": Metadata?,
  "__variant__:split": Rows?,
  SchemaId: Rows | { "default": Rows, "__variant__:split": Rows?, "__meta__": Metadata? },
  "__layer__:名称": Rows | { "default": Rows, "__variant__:split": Rows?, "__meta__": Metadata? }
}
Rows    := [ [ Key, Key, ... ], ... ]
```

上面的问号和 SchemaId 是文法说明，不能粘进 JSON。实际范例见[层与分体文件](<../examples/02-layers-split.json>)。只有需要元数据、方案或 split 时才把数组提升成对象，并把原数组放入 `default`；不要丢原有内容。

推荐：根至少一个有效布局，行和键都非空。新文件仅用 `default`，不新建空字符串回退键。顶层 `default` 是全局回退布局；`rime.default` 是 Rime 无专用条目时的普通排列，两者不是同一层。

## 编码、注释和重复定义

推荐：UTF-8 无 BOM、标准 JSON、双引号、有限数字、真正的布尔值，结尾一个换行；LF 和常规 JSON 空白即可。字符串内换行写 `\n`，双引号和反斜线必须转义。十六进制颜色/keysym 必须加引号，例如 `"0xffe9"`，不能写 JSON 数字 `0xffe9`。

网页用 `JSON.parse`，手机部分加载入口先移除 `//` 注释并用 lenient parser；这些不是 JSON5 承诺，块注释、尾逗号、非法字段类型均不应生成。([P1](<sources.md#p1>)、[E1](<sources.md#e1>))

同一对象内不重复任何成员名；同一数组中重复放键则是两个独立键位。对象解析后按成员名存储，重复信息可能已经丢失，不能靠编辑器的“重复名称”检查保证发现原文重复项。既有未知字段应保留，但“往返保留”不代表运行时会消费该字段。不要自行往根对象加 `author`、`type` 或 `version` 等无此格式依据的标记。([P1](<sources.md#p1>)、[E1](<sources.md#e1>))

## 名称与条目身份

| 身份 | 磁盘位置或含义 |
| --- | --- |
| profile | 整份布局文件，由手机偏好选择；不是根 JSON 的一个字段 |
| 顶层布局 | 通常以输入法 uniqueName 命中，例如 `rime`；也可作为显式跳转的独立条目 |
| 方案子布局 | 例如 `rime.luna_pinyin`，新增时取真实 schema ID；既有按显示名存储的键继续保留 |
| 层 | 当前文件内 `rime["__layer__:数字"]`，通过 layer 动作跳转，不是 Rime schema |
| split | 该子布局内 `__variant__:split`，与它自己的 `default` 同级 |
| 编辑器 entryKey | 内部选择标识，例如 `rime:luna_pinyin:__variant__:split`；不能把它直接平铺成根 JSON 键 |

用户起的布局名、层名避免空串、冒号和保留前缀；机器键 `__layer__:`、`__variant__:` 自带冒号，不能任意 split 或删去。`__meta__`、`default` 及空字符串是结构键。未知 `__variant__:xxx` 可能被兼容成普通子布局保留，并不会创建一种新运行形态。([P1](<sources.md#p1>)、[E1](<sources.md#e1>))

<a id="selection"></a>
## 选择与回退顺序

这些链分别在不同条件下运行，不应拼成“所有对象逐层深度合并”。选中一份 Rows 后，不会继承未写的按键或把其它 Rows 补到尾部。分体和普通 Rows 是独立数组。([P2](<sources.md#p2>)、[P3](<sources.md#p3>))

| 场景 | 实现顺序 |
| --- | --- |
| 普通文本键盘 | 显式 forced 层先处理；否则密码模式走专用链；否则输入法 uniqueName 对应条目（仅该键不存在时再试 displayName）→ 全局 `default` → 内置键盘 |
| 当前方案候选 | 从输入法信息取 schemaId → subMode.label → subMode.name；trim、去空、去重；仅选择可提供当前排列行的候选 |
| 普通排列 Docked | 可用方案普通项 → 基础布局 `default`/空字符串键；不主动选择 split |
| 分体排列 Split | 可用方案的 split → 基础布局的 split → 方案普通项 → 基础布局普通项 |
| 密码默认链 | 当前 uniqueName → displayName → rime → default → keyboard-us，去重后只取各条目的普通默认 Rows，跳过只有占位键的结果，最终内置 QWERTY；不按当前 schema 挑子布局 |
| 数字布局偏好 | `@builtin` 强制内置；显式目标有效则使用；空或无效走自动：当前 base 命名数字层 → 独立数字条目 → 其它 base 下唯一匹配层 → 内置 |
| 文本编辑布局偏好 | 同样支持 `@builtin`、显式、自动；自动优先当前 base 编辑层 → 独立编辑条目 → 其它 base 唯一匹配层；详见[特殊布局](<special-layouts.md#editing>) |

基础 split 优先于方案普通项：如果给默认配置了一套 split，而某方案只有普通排列，分体时会选默认 split。这是有意的选择规则，不是编辑器丢了方案。坏的 split 值不当作可用排列，但“空数组存在”也不等于一个完整可用键盘；生成时必须补齐有效行与按键。

当前运行形态仅 **Docked / Split**。横屏不另选 `landscape` 或 `split_landscape` 行集合；横屏高度使用元数据。分体 JSON 不负责开启全局自动分体设置。([P3](<sources.md#p3>))

## 元数据

元数据放在**布局或子布局对象本身**的 `__meta__`；不要放进行数组、单键或 split 变体对象中期待生效。普通和 split 共用所属子布局的设置。辅助栏的运行 owner 随实际选中行的所属子布局确定；若回退到了 base split，也会取 base 的辅助栏。([P2](<sources.md#p2>)、[P3](<sources.md#p3>))

窗口高度按以下分支选择覆盖值，先命中的分支直接返回，结果为空也不会继续后面的分支：

| 条件（按顺序） | 高度元数据来源 |
| --- | --- |
| 强制目标能解析出普通 Rows | 目标子布局 → 所属 base；强制顶层目标则只取该顶层布局；只有 split 行而无普通 Rows 不命中此分支 |
| 启用密码默认布局，且没有命中的强制目标 | 直接取全局 `default` 的高度元数据；与密码行选择链独立 |
| 当前输入法条目能提供 Docked 普通行 | 所选方案子布局 → 当前 base |
| 当前输入法不能提供上述普通行，且全局 `default` 有普通行 | 全局 `default` |

任何分支没有高度覆盖值时，窗口最终采用全局键盘高度偏好。分体与否不参与窗口级高度选择；该函数按 Docked 解析方案行，变体行本身不提供高度。因此，有可用普通行但没有高度的 `rime` 布局不会继续继承全局 `default` 布局的高度。横屏先取所选对象的横屏高度，再取其普通高度。([P2](<sources.md#p2>))

| 字段 | 规范值 | 行为 |
| --- | --- | --- |
| keyboard_height_percent | 整数 10..90 | 该布局键盘总高度覆盖；不是行高 |
| keyboard_height_percent_landscape | 整数 10..90 | 横屏优先；缺省回普通高度，再随布局/全局偏好回退 |
| aux_bar.position | top / bottom / left / right / above_preedit | 辅助选择栏位置；省略或未知位置不构造该配置 |
| aux_bar.size_percent | 数字 5..95 | 前四种位置需要；手机对有限值夹紧至范围，网页导入拒绝越界；above_preedit 不用此尺寸 |
| aux_bar.tab_visible_count | 数字 3..9 | 可小数，缺省 6.5；手机有限值夹紧至范围 |
| aux_bar.pin_last_key | 布尔，缺省 false | 固定末尾自定义键 |
| aux_bar.keys | 一维按键对象数组 | 同键型/宏文法；它不是主键盘的二维 Rows |

推荐完整片段：

```json
{"__meta__":{"keyboard_height_percent":35,"keyboard_height_percent_landscape":45,"aux_bar":{"position":"above_preedit","tab_visible_count":6.5,"pin_last_key":true,"keys":[{"type":"MacroKey","label":"复制","tap":{"macro":[{"type":"edit","action":"copy"}]}}]}}}
```

只有这段元数据不能单独当完整布局文件。网页可兼容某些二维 keys 输入，新生成始终使用一维以匹配手机读取。其它导入/保存差异见[配置说明](<configuration.md#differences>)。
