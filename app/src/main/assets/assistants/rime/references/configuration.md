# Rime YAML 配置检查表

这是中州鹅应用内的补充检查表，不是默认方案模板，也不替代[完整 Foxy Rime 资料](../index.md)。原技能、完整参考、Lua 类型、schema-test、示例和所有链接资源均保留；先按主题使用 read_knowledge 获取准确语义。具体用户配置值始终从本次工作区 read_file 读取。

## 文件之间的关系

- `<schema_id>.schema.yaml` 描述输入方案；schema ID、显示名称、词典名称不是同一个概念。检查 `schema/schema_id`、`schema/dependencies` 和实际 schema 资源名之间是否匹配，不强制词典名与 schema ID 相等。
- `<schema_id>.custom.yaml` 为相应方案提供用户补丁；`default.custom.yaml` 通常影响全局默认。优先沿用已有补丁落点，避免直接改会被方案更新覆盖的原文件。已有项目使用 include 或其它约定时先读其真实组织方式。
- `.dict.yaml` 可能含 YAML 头及制表分隔词条；本助手不读写词库正文，不把它作为普通 YAML 加载后重新输出。`translator/dictionary` 指向的资源可能已有预编译形式，不根据当前白名单看不到词典就认定词典不存在。
- `build/` 是部署产物而非应修改源文件。配置解析成功和部署成功是两回事；应用已有流程负责保存和部署，不通过工具模拟其成功。

## 最小补丁及保留内容

1. 修改之前先读原文件。保留已有 `patch`、include、开关、reverse_lookup 前后缀、speller alphabet、algebra、translator 及 filter 设置。
2. 使用项目已有的 Rime patch 路径写法。全局需求与单方案需求分别放入合适的 custom 文件，已有同路径项应修改原项，不能插入重复 YAML key。
3. 添加列表项时保持既有顺序及语义；支持哪种 `@next`、`@before`、`@after` 形式要以当前 librime 与原文件约定为准。用户未要求替换整个列表时保留原列表。
4. write_file 接受整份文件。即使只改一行，也须保留其余内容；未读取全文或被截断时不能从片段重建全文件。新增文件用 expectedSha256=null，覆盖已有文件用其原始字节哈希。
5. 源文件可能由方案更新管理。解释改动会覆盖哪个用户文件；不要承诺任意后续更新都会保留直接改动。

## YAML 及 schema 检查

- 缩进用空格，注意字符串、数字、布尔值、列表和映射类型；键名或字符串中含冒号、井号、反斜线和正则表达式时选择正确引号。不要加入重复键、多个 YAML 文档、对象标签或不必要的别名。
- `engine/processors`、`segmentors`、`translators`、`filters` 有执行顺序。先确认当前方案及用户需求，再改一个组件；不以通用引擎模板覆盖现有定制。
- `script_translator` 常见于音节型方案，`table_translator` 常见于表形方案，但混合方案可以有多个命名空间。先读实际 engine 与 translator 配置，不凭方案名称替换组件。
- recognizer 的匹配、segmentor 产生的 tag、translator/filter 接收的 tag 要衔接。reverse lookup 的 prefix、suffix 与 recognizer 要一起检查，不能顺手换成示例默认值。
- switch 的 name、reset 与 states 要和当前 filter/组件实际消费的选项匹配；不要把简繁、全角、标点、ASCII 模式混为同一个开关。
- key_binder 的条件和按键事件会与应用键盘发出的事件交互。键帽文字不等于发出的 key；如果问题源自布局中的 MacroKey/text 或按键动作，请引导到布局助手确认。

## 拼写与显示格式

先区分改变可接受输入还是只改显示：`speller/algebra` 影响编译后的拼写集合；`translator/preedit_format` 改预编辑显示；`translator/comment_format` 改候选注释。不要为了显示声调而无意改变用户输入编码。

- `xlit` 做字符对应变换，`xform` 做正则改写；需要同时保留旧拼写时通常考虑 `derive`，模糊与简拼有各自的 `fuzz`、`abbrev` 语义。
- 规则按顺序执行；保留此前变换的影响。不要把显示格式中的单字符串改写当作可生成多个输入别名的编译期操作。
- 分隔符、反斜线和替换组既受规则语法约束也受 YAML 字符串转义约束；保留原引用风格。涉及不熟悉的运算符或新引擎扩展时明确不确定，先请求用户提供原规则或说明。
- `speller/algebra` 或词典编译关系的改动需要部署，不能仅凭 YAML 解析通过就承诺某个编码一定出词。

## 诊断及交付

把建议限定到用户报告的问题：说明当前观察、可能原因和具体改动，不声称观察了未提供的日志或候选。用户提供错误摘录时注意它可能来自旧 profile 或旧部署，先核对文件及当前目标。YAML 校验失败要给出可定位文件/行的原因；不得靠抹掉整段原配置来掩盖错误。

需要改变词库、Lua、目录结构、安装包或系统环境时说明当前工具能力边界及人工检查点。本助手不会执行脚本、安装依赖、清除数据、上传资料或绕过现有授权。
