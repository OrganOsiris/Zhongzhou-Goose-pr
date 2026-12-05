# 完整 Foxy Rime 资料索引

本索引常驻；以下 24 份原资源逐字节保留，另附实际提示词装配方法的静态字符串档案。正文按需读取，不用摘要代替原知识。所有链接、出处、示例、fixtures 和 Lua 类型资源均保留在原文。

读取示例：{"type":"read_knowledge","path":"foxy/knowledge/rime-gears/references/full-reference.md","offset":0,"limit":16384}。

offset/limit/totalCharacters 为 UTF-16 code units，offset 从 0 起。使用返回的 nextOffset 连续读取，complete=true 才是文末；sha256 标识原字节。跨页不得漏读或声称已读全文。未指定 limit 时为 4096，上限 16384；单轮 read 总项 ≤8、其中资料项 ≤4、与用户文件共享 65536 字符。最多 4 轮。预算不足时保留已知/未知界线，缩小问题，不能简写或截掉剩余知识后声称完整。

下表给出每份正文的原字节、UTF-16 长度与默认/最大 limit 下的全文页数。每份资料可在最多 4×4 页内读完；先依据主题读 SKILL，再按章节 offset 定位完整参考。章节 offset 只是入口，可从任意合法边界继续到末尾。

## 宿主差异与出处

原文中的 Foxy search/read/context、suite/tester、workspaceRevision/files、删除与桌面命令描述为原平台资料，不授予本宿主工具。这里使用外层 system 的 read_file/read_knowledge/operations；真实用户文件的全文读取、原 hash、确认后 owner 事务仍是写入前提。通用 Lua、拼写、引擎、方案、工作流与测试语义均可完整解释；没有工具执行能力时给出人工验证点，不删知识或编造通过。

原文指向 rime-plum、rime-weasel、agents/ 等未随此 24 文件源包提供的相对资源时，链接原样保留；这些不是可读取的本地资料，也不应猜造内容。外部网址全部保留，本工具不联网抓取。原 SOURCES 中面向 Foxy 的许可陈述按原文保留，不代表对本项目的再授权。

## 主题与全文成本

| 主题 | read_knowledge 精确 path | 字节 | UTF-16 | 页数 4096 / 16384 |
| --- | --- | ---: | ---: | ---: |
| 原提示词实际调用链、静态模板与提取来源（参考，非本宿主协议） | `foxy/foxy-prompts.json` | 52048 | 52045 | 13 / 4 |
| 知识来源、原提交与原授权陈述（不外推授权） | `foxy/knowledge/SOURCES.md` | 601 | 601 | 1 / 1 |
| processors、segmentors、translators、filters、tag 与反查链；完整 SKILL | `foxy/knowledge/rime-gears/SKILL.md` | 5653 | 5653 | 2 / 1 |
| processors、segmentors、translators、filters、tag 与反查链；完整参考 | `foxy/knowledge/rime-gears/references/full-reference.md` | 49691 | 30475 | 8 / 2 |
| Lua 生命周期、组件签名、类型、内存及通知器；完整 SKILL | `foxy/knowledge/rime-lua/SKILL.md` | 4539 | 4539 | 2 / 1 |
| Lua 生命周期、组件签名、类型、内存及通知器；类型资源 | `foxy/knowledge/rime-lua/assets/librime.lua` | 27840 | 27604 | 7 / 2 |
| Lua 生命周期、组件签名、类型、内存及通知器；完整参考 | `foxy/knowledge/rime-lua/references/full-reference.md` | 23004 | 16482 | 5 / 2 |
| 方案结构、custom 补丁、开关、词典与编译依赖；完整 SKILL | `foxy/knowledge/rime-schema/SKILL.md` | 5179 | 5179 | 2 / 1 |
| 方案结构、custom 补丁、开关、词典与编译依赖；完整参考 | `foxy/knowledge/rime-schema/references/full-reference.md` | 24027 | 17324 | 5 / 2 |
| 拼写代数、格式规则、Boost.Regex 与编译期拼写集合；完整 SKILL | `foxy/knowledge/rime-spelling-algebra/SKILL.md` | 3507 | 3505 | 1 / 1 |
| 拼写代数、格式规则、Boost.Regex 与编译期拼写集合；完整参考 | `foxy/knowledge/rime-spelling-algebra/references/full-reference.md` | 11457 | 7164 | 2 / 1 |
| 工作流、目录、部署、日志、同步与证据；完整 SKILL | `foxy/knowledge/rime-workflow/SKILL.md` | 8926 | 8922 | 3 / 1 |
| 工作流、目录、部署、日志、同步与证据；完整参考 | `foxy/knowledge/rime-workflow/references/operations.md` | 8485 | 8443 | 3 / 1 |
| 原 tester 固定输入资料（只读，不代表当前方案或测试已运行） | `foxy/schema-test/fixtures/default.yaml` | 159 | 159 | 1 / 1 |
| 原 tester 固定输入资料（只读，不代表当前方案或测试已运行） | `foxy/schema-test/fixtures/rimeapi_qjs_test.dict.yaml` | 250 | 230 | 1 / 1 |
| 原 tester 固定输入资料（只读，不代表当前方案或测试已运行） | `foxy/schema-test/fixtures/rimeapi_qjs_test.schema.yaml` | 693 | 693 | 1 / 1 |
| 原 schema-test v1 完整 JSON Schema（资料，无执行能力） | `foxy/schema-test/v1/schema-test.schema.json` | 5520 | 5520 | 2 / 1 |
| Foxy 编辑契约、保留真实值与最小修改；完整 SKILL | `foxy/skills/rime-schema-edit/SKILL.md` | 2722 | 2722 | 1 / 1 |
| Foxy 编辑契约、保留真实值与最小修改；示例 | `foxy/skills/rime-schema-edit/examples/invalid-path.json` | 194 | 194 | 1 / 1 |
| Foxy 编辑契约、保留真实值与最小修改；示例 | `foxy/skills/rime-schema-edit/examples/patch.json` | 370 | 370 | 1 / 1 |
| Foxy 测试证据、基线、回归与不支持的区别；完整 SKILL | `foxy/skills/rime-schema-test/SKILL.md` | 2318 | 2314 | 1 / 1 |
| Foxy 测试证据、基线、回归与不支持的区别；示例 | `foxy/skills/rime-schema-test/examples/report-cases.json` | 572 | 572 | 1 / 1 |
| Foxy schema-test v1 数据模型与断言语义；完整 SKILL | `foxy/skills/schema-tester-config/SKILL.md` | 3776 | 3772 | 1 / 1 |
| Foxy schema-test v1 数据模型与断言语义；示例 | `foxy/skills/schema-tester-config/examples/invalid.json` | 477 | 473 | 1 / 1 |
| Foxy schema-test v1 数据模型与断言语义；示例 | `foxy/skills/schema-tester-config/examples/valid.json` | 554 | 542 | 1 / 1 |

## 章节定位（offset）

### foxy/knowledge/SOURCES.md

Bundled Rime knowledge → 0

### foxy/knowledge/rime-gears/SKILL.md

Rime Gears → 476; How To Use This Skill → 490; Engine Pipeline → 1595; Debug Checklist → 2923; Important Edge Case → 3770; Lua Component Syntax → 4352; Full Reference → 5092

### foxy/knowledge/rime-gears/references/full-reference.md

Rime Gears Full Reference → 0; 組件名稱、命名空間與候選流程 → 433; 處理器（Processors） → 1393; 或發送按鍵序列： → 5560; 或切換開關（一般開關反轉，radio 群組循環）： → 5626; 或強制設為 true： → 5701; 或設為 false（radio 群組中已選項會恢復群組預設）： → 5766; 或切換方案（.next 表示下一個方案）： → 5853; <schema_id>.custom.yaml → 7875; 分段器（Segmentors） → 13123; 翻譯器（Translators） → 15939; <schema_id>.custom.yaml → 18512; <schema_id>.custom.yaml：啓用最多四音節的相鄰分段組合學習 → 21644; 過濾器（Filters） → 24567; 選單（Menu） → 28305; 格式化器（Formatters） → 28825; Lua 組件引用語法總覽 → 29064

### foxy/knowledge/rime-lua/SKILL.md

Rime Lua → 536; How To Use This Skill → 548; Component Shape → 1466; Return Values And Output → 2319; Schema Reference Forms → 2947; Debug Checklist → 3626

### foxy/knowledge/rime-lua/assets/librime.lua

RimeAPI → 132; Log → 770; Set → 1942; Env → 2273; Engine → 2340; Context → 2662; Preedit → 4582; Composition → 4705; Segmentation → 5094; Segment → 5898; Spans → 6668; Schema → 7302; Config → 7535; ConfigMap → 9253; ConfigList → 9773; ConfigValue → 10406; ConfigItem → 11036; KeyEvent → 11333; KeySequence → 11981; Candidate → 12367; UniquifiedCandidate: Candidate → 13387; ShadowCandidate: Candidate → 13627; Language → 13907; Phrase → 14029; Sentence → 14644; Menu → 15153; Opencc → 15505; Dictionary → 15848; DictEntryIterator → 16081; UserDictionary → 16259; UserDictEntryIterator → 16587; ReverseDb → 16777; ReverseLookup → 16935; DictEntry → 17166; CommitEntry → 17508; Code → 17732; Translation → 17878; Memory → 18179; Projection → 19729; Component → 19986; Processor → 21194; Segmentor → 21324; Translator → 21445; ScriptTranslator → 21575; TableTranslator → 22938; Filter → 24416; CandidateList → 24634; Notifier → 24659; OptionUpdateNotifier: Notifier → 24764; PropertyUpdateNotifier: Notifier → 24905; KeyEventNotifier: Notifier → 25048; Connection → 25186; Switcher → 25245; CommitRecord → 25715; CommitHistory → 25783; CommitHistoryIterator → 26417; DbAccessor → 26450; UserDb → 26659; LevelDb: UserDb → 27399; TableDb: UserDb → 27502

### foxy/knowledge/rime-lua/references/full-reference.md

Rime Lua Full Reference → 0; 本地核對基準 → 27; 資源：librime.lua → 405; 組件在 schema.yaml 中的引用語法 → 912; 組件函數規範 → 2004; env 物件 → 5477; Context：回傳值與更新 → 5740; 讀取 Schema 配置 → 6580; Notifier 訂閱 → 7080; Candidate 類型選擇 → 8330; Component 動態建立組件 → 9857; Memory：詞庫查詢與使用者詞庫 → 10632; CommitHistory → 12208; Projection：拼寫運算 → 12745; 全局工具 → 13439; 常見範例 → 13714; 本地原始碼證據 → 15307

### foxy/knowledge/rime-schema/SKILL.md

Rime Schema → 456; How To Use This Skill → 471; Required Files → 1178; Schema Build Order → 2350; Typical Engine Templates → 3040; Cross-Skill Routing → 3825; Validation Checklist → 4202; Full Reference → 4772

### foxy/knowledge/rime-schema/references/full-reference.md

Rime Schema Full Reference → 0; 文件命名與位置 → 114; schema.yaml 頂層結構 → 1235; schema 元數據 → 1711; switches 開關 → 2036; engine 引擎組件 → 3265; speller 拼寫器 → 4553; translator 翻譯器 → 5261; punctuator 標點符號 → 6968; key_binder 按鍵綁定 → 7270; recognizer 識別器 → 7818; 反查（Reverse Lookup）配置 → 8028; 1. 此方案須已安裝；部署其主 translator 的詞庫產物 → 8123; 2. recognizer 中定義觸發模式 → 8201; 3. 保留 recognizer processor 與 matcher segmentor → 8284; 4. 專用反查翻譯器已會附上目標詞庫的編碼 → 8401; 5. 配置節點 → 8473; menu 選單 → 9389; dict.yaml 格式 → 9606; vocabulary: essay                   # 可另指定資料名；設定此欄位亦會啟用預設詞彙資料 → 9878; columns:                            # 自定義列順序，默認如下： → 9942; - text                            #   詞條文字 → 9995; - code                            #   編碼 → 10042; - weight                          #   權重 → 10087; import_tables:                      # 導入其他詞庫 → 10132; - other_dict → 10179; 這是注釋 → 10631; 完整範例 → 11999; 常見錯誤 → 14595; Core Source Checkpoints → 15035

### foxy/knowledge/rime-spelling-algebra/SKILL.md

Rime Spelling Algebra → 516; How To Use This Skill → 541; Operator Choice → 1438; Syntax Reminder → 2346; Debug Checklist → 2868

### foxy/knowledge/rime-spelling-algebra/references/full-reference.md

Rime Spelling Algebra Full Reference → 0; 拼寫集合與單字串的差別 → 541; 分隔符 → 828; 運算符 → 1153; 倉頡：將字母替換為對應倉頡字根名稱 → 1288; 注音：將按鍵映射為注音符號 → 1371; 將 nue/lue 統一為 nve/lve（改寫，不保留 nue） → 1611; preedit_format：還原顯示，把 v 改回 ü → 1673; 去除聲調數字（1–5），只保留音節本體 → 1726; 大寫首字母（搭配 \u，見下文） → 1768; 刪除所有帶聲調數字的拼寫（無調版本必須由其他規則先產生） → 1912; 刪除以 v 結尾的拼寫（不需要此別名時） → 1960; 允許 nue 與 nve 互通（兩者皆可輸入） → 2189; 允許 gui 與 guei 互通 → 2242; 允許省略 zh/ch/sh 的 h（模糊音容錯） → 2280; 允許 ing 與 in 混淆 → 2356; 模糊音：z/zh 不分；獨立輸入的限制另由 strict_spelling 決定 → 3095; n/l 不分（模糊） → 3181; 聲母簡拼：只保留首字母 → 3462; zh/ch/sh 雙字母簡拼 → 3502; 零聲母的整音節縮寫 → 3546; 各運算符行為對照 → 4223; 替換字串中的 Boost Regex 特殊序列 → 4739; \u：首字母大寫（用於 preedit_format 顯示） → 5248; "pinyin" → "Pinyin" → 5311; \U：全部大寫 → 5334; "abc" → "ABC" → 5365; \L：全部小寫 → 5382; "ABC" → "abc" → 5413; \U...\E：只大寫部分字串 → 5430; "foo_bar" → "FOO_bar" → 5486; \u 結合捕獲組：聲母大寫、韻母保持 → 5511; "zhong" → "Zhong" → 5566; 完整範例 → 5596; Core Source Checkpoints → 6393

### foxy/knowledge/rime-workflow/SKILL.md

Rime Workflow → 407; How To Use This Skill → 424; First Checks → 1232; Engine Flow → 1809; Data Directories → 2541; Schema Basics → 3936; Patching Rules → 4465; Redeploy Checklist → 8197

### foxy/knowledge/rime-workflow/references/operations.md

Rime Operations Reference → 0; Log Locations → 310; Useful Searches → 2272; Errors and warnings → 2300; Deployment and build messages → 2393; One schema or dictionary → 2467; Common Problems → 2749; Sync Setup → 4166; Core Source Checkpoints → 6655

### foxy/skills/rime-schema-edit/SKILL.md

Rime schema edit → 141; Workflow → 376; Patch envelope → 1482; More context and safety → 2186

### foxy/skills/rime-schema-test/SKILL.md

Rime schema test and repair loop → 122; Workflow → 275; Distinctions → 1188; Evidence and privacy → 2047

### foxy/skills/schema-tester-config/SKILL.md

Rime schema test configuration → 123; Workflow → 283; Choosing assertions → 1334; Contract → 2293; Example → 2847; Repair rules → 3299
