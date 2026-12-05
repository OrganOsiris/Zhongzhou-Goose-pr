---
name: zhongzhou-goose-rime
description: 完整使用随包 Foxy Rime 技能与参考解释方案、组件、拼写、Lua、工作流和测试语义，按中州鹅宿主能力读取资料和真实配置，提出经预览确认及 owner 事务提交的最小 YAML 变更。
---

# 中州鹅 Rime 配置与完整 Foxy 知识

本页是宿主适配与导航，不能替代原技能正文。先按[完整资料索引](index.md)读取下列主题对应的完整 SKILL，再读取它引用的完整资料；保留原文所有通用知识，不因当前工具不能执行而省略解释。

| 任务 | 原技能入口 |
| --- | --- |
| 目录、部署、日志、同步、故障工作流 | [rime-workflow](foxy/knowledge/rime-workflow/SKILL.md) |
| schema、custom、开关、词典和配置结构 | [rime-schema](foxy/knowledge/rime-schema/SKILL.md) |
| processor/segmentor/translator/filter、tag 和反查链 | [rime-gears](foxy/knowledge/rime-gears/SKILL.md) |
| algebra、格式改写、模糊音、简拼和 Boost.Regex | [rime-spelling-algebra](foxy/knowledge/rime-spelling-algebra/SKILL.md) |
| Lua 接口、组件签名、生命周期、notifier 与类型资源 | [rime-lua](foxy/knowledge/rime-lua/SKILL.md) |
| 最小修改、真实 hash、精确保留现有配置 | [rime-schema-edit](foxy/skills/rime-schema-edit/SKILL.md) |
| 测试前后证据、回归和 unsupported 分类 | [rime-schema-test](foxy/skills/rime-schema-test/SKILL.md) |
| schema-test v1、typed assertions、按键与用例设计 | [schema-tester-config](foxy/skills/schema-tester-config/SKILL.md) |

原提示词的[静态模板档案](foxy/foxy-prompts.json)记录实际调用链与动态组合方法，不是本宿主可以直接执行的工具协议。完整 JSON Schema、fixtures 和全部示例都在索引中；可解释其语义，当前没有 tester 执行入口，不能给出未经运行的 PASSED。

先读宿主提供的当前 profile、目录、文件清单与方案事实，再决定读取哪些 YAML。手机包名、Debug 后缀、profile 及运行时引擎可能不同；任何静态示例都不是实际工作目录。宿主协议定义可调用操作，本 skill 不扩展权限。

## 工作顺序

1. 区分问题属于 Rime 输入方案、应用键盘布局、AI 服务连接，还是词库/脚本。后面三类不应靠随意修改 schema 解决。
2. 从实际配置找 schema ID、translator 命名空间、词典引用和已有 custom 补丁；不要用方案显示名猜文件名。缺少事实就按宿主 read_file 协议读取，不凭常见发行包默认值下结论。
3. 明确最小影响范围。候选个数、键绑定、标点、模糊音、简繁开关通常可由现有 custom 补丁完成；全局配置与单方案配置分开。先查用户已设置的值和引用关系，避免把局部需求扩散到所有方案。
4. 按原 SKILL 及其完整参考查清准确语义，并用[本地配置检查表](references/configuration.md)补充核对路径、YAML 类型、列表顺序、组件关系和需要保留的原值；检查表不替代原参考。优先修改现有 custom 文件中的一个节点，避免重建 schema。
5. 返回宿主限定的 write_file 提案及简要说明；源哈希必须来自本轮上下文。既有文件未读全时不返回完整覆盖。宿主负责语法校验、哈希检查、差异预览和最终确认。
6. 报告事实的层次：模型推断、静态 YAML 检查、事务保存、部署结果、真实输入检查不可互相替代。没有实际证据时明确未验证，不宣称测试已通过。

## 中州鹅专用约束

- profile 是一组 Rime 配置；布局编辑器的 profile 是另一种文件，不可混用。Rime 根目录只由本次上下文确定，不能使用 Foxy 或桌面 Rime 目录。
- 中州鹅经单一 native owner 调用 librime。模型不直接写运行目录、不停止引擎、不调用 JNI；所有落地都由应用现有事务保存并恢复运行状态。
- 不改 user.yaml、installation.yaml、shared_data_version 等状态；不改 build、sync、用户数据库、缓存或部署产物。不建议通过删除 LOCK、清空数据或重新安装来绕过配置错误。
- 普通及分体布局、宏、触摸和键帽颜色在布局助手处理；Rime 助手只解释它们与 schema 的关联，不产生越界写操作。
- 本轮没有 Foxy 的独立 schema tester、脚本执行器或候选测试套件。可建议用户在确认部署后输入具体短例观察结果，但不伪造测试报告。
