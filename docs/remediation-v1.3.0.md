# v1.3.0 整改施工图

> **怎么用这份文档**：先读第 1~3 节（验收总则、环境约束、回滚方案），再按第 4 节顺序施工。
> 每一项都给了「症状 / 复现 / 位置 / 改法 / 断言 / 工作量」，断言可直接照着写进自检。
> 目标版本：**1.3.0 / versionCode 16**。仓库主分支仍是 v1.2.2 的已验证代码，
> v1.3.0 的改动在本地工作区推进，未提交到本仓库。

---

## 1. 目标与验收总则（DoD）

### 1.1 目标

1. 修完审计发现的全部问题：6 严重（S1–S6）、14 一般（G1–G14）、12 组建议（C1–C12）、3 疑似（U1–U3）。
2. 抽出统一设计系统（`Ui`），消除面板与说明页的视觉漂移，可点元素达 48dp。
3. 版本升 1.3.0 / 16，构建 release APK 并通过全部静态验证。

### 1.2 完成定义（全部满足才算完成）

- [ ] 模块级 `javac`：**0 error**；警告为 0（第三方 libxposed jar 的注解类警告显式用 `-Xlint:all,-classfile` 压制并注明理由）
- [ ] `tools/SelfCheck.java` 全绿，且新增用例覆盖本文每个「断言」
- [ ] `verifyModuleVersion` 通过（`app/build.gradle` / `module.prop` / `SignEngine` 三处均为 1.3.0 / 16）
- [ ] `assembleRelease` 成功；`apksigner verify` 证书指纹与 v1.2.2 一致；
      `aapt dump badging` 显示 versionName=1.3.0、versionCode=16
- [ ] 面板与说明页使用同一套调色板（静态核对），浅色模式涟漪可见
- [ ] **真机未验证的项逐条列进报告**，不得用「静态通过」替代运行验证
- [ ] 整改报告七段齐全：结果状态与结论 / 实际变更 / 需求与验收覆盖 / 审查摘要 / 实际验证 / 剩余事项 / 下一步

### 1.3 工作量分级

| 级别 | 含义 | 典型耗时 |
| --- | --- | --- |
| XS | 改 1~5 行，单点替换 | < 15 分钟 |
| S | 单方法内改动 | 半小时 |
| M | 跨方法或多文件联动，需新增函数 | 1~2 小时 |
| L | 整文件重写或架构性调整 | 半天以上 |

---

## 2. 环境约束（动手前必读）

| 约束 | 具体事实 | 影响与对策 |
| --- | --- | --- |
| 离线构建 | SDK 只有 `android-34`，build-tools 只有 `34.0.0`，JDK 17，Gradle 8.7，AGP 8.5.2 | `compileSdk/targetSdk` **只能保持 34**；升级须先准备新 SDK 与 AGP，属范围外 |
| 无真机 / 无模拟器 | 只能静态验证 | 真实发送、判定成功率、抽屉入口、通知点击、备份迁移一律标注「未验证」 |
| 禁开混淆 | 反射按名发现类名/字段名 | `minifyEnabled=false` 必须保持 |
| 版本三处门禁 | `verifyModuleVersion` | 改版本号必须三处同时改，否则构建直接失败 |
| 中文路径坑 | PowerShell 5.1 按 GBK 读 UTF-8 无 BOM 脚本 | 脚本保持纯 ASCII，路径用 `$PSScriptRoot` 推导 |
| 编码坑 | `Get-Content`/`Set-Content` 往返会破坏中文 | 批量改含中文的文件一律用 Python `io.open(encoding='utf-8')` |

---

## 3. 基线、回滚与分支策略

### 3.1 基线（改坏了退到哪）

| 资产 | 位置 | 说明 |
| --- | --- | --- |
| 干净源码 | `.temp\snapshot-v1.2.2\TgxAutoSign` | 44 个文件，含 keystore；**整改前**的完整快照 |
| 已发布 APK | 工作区根目录 `TGX自动签到-v1.2.2.apk` | 460,033 字节，SHA-256 `CB65A4A5…FD36BC9` |
| 仓库固定版 | GitHub `TGXsign` 提交 `5250dfb` | 可直接从仓库取回 v1.2.2 源码 |
| 签名材料 | 私有仓库 `TGXsign-secrets` | keystore + 签名说明 |

### 3.2 回滚步骤

1. 停手，不提交任何半成品。
2. 用快照覆盖 `TgxAutoSign/app/src/`（保留 `.temp`、`tools`）。
3. 删除新增文件 `Ui.java`（快照里没有）。
4. 版本退回 `1.2.2 / 15`（三处同步）。
5. `gradle verifyModuleVersion assembleRelease` 重建，核对 SHA-256 与上表一致。

### 3.3 分支建议

改动集中在 13 个文件，建议先 `git checkout -b wip/v1.3.0` 再动手；验证通过后合并回 main，
避免主分支长时间处于不可构建状态。

---

## 4. 实施顺序与依赖

底层先改，避免上层反复返工：

| 序 | 批次 | 内容 | 依赖理由 |
| --- | --- | --- | --- |
| 1 | 基础层 | `Text`（S1 前缀、G5 整词、G6 空白、C1 空词、C2/C3 时间） | 所有模块都调用 |
| 2 | 存储层 | `ConfigStore`（G1 锁、G8 损坏、G9 钳制） | 引擎与面板都读写 |
| 3 | 引擎 | `SignEngine`（S2、S3、G2、G4、C4–C8） | 业务核心 |
| 4 | 统计 | `Diag` 结构化（C10） | 面板统计页依赖 |
| 5 | 设计系统 | 新建 `Ui`（C9） | 面板与说明页依赖 |
| 6 | 面板 | `Panel`（S1 调用点、G11、G14、C10） | 依赖 4、5 |
| 7 | 抽屉 | `Drawer`（S4、G7、U1、U2） | 独立 |
| 8 | 备份 | `Backup`（S5、S6、G13） | 依赖 2 |
| 9 | 通知 | `Notify`（G12） | 独立 |
| 10 | 工具类 | `Reflect`（C12）、`BtnHit`（C12） | 独立 |
| 11 | 说明页 | `MainActivity` 接 `Ui`（C9） | 依赖 5 |
| 12 | 自检与基建 | `SelfCheck` 扩充、wrapper、门禁正则、CI（C11） | 依赖全部 |
| 13 | 发布 | 版本升 1.3.0/16、构建、校验、出报告 | 最后 |

---

## 5. 严重项（S1–S6）

### S1 通知文案前缀截断（XS）

- **症状**：通知中心与主面板摘要里的正文开头少 2~3 个字符。前缀 `[TGX自动签到]` 实际 **9 字符**（含空格 10 字符），代码硬编码 `substring(13)`，多剥 3 个字符，
  于是「账号123 已签到」显示成「123 已签到」，账号标识被吃掉一部分。
- **复现**：开发者选项里发一条 `/sign test`，等事件写入后打开面板「通知中心」，对比正文与对话里的原文。
- **位置**：`Panel` 两处 —— 主面板摘要截断、通知中心正文渲染（特征：`startsWith("[TGX自动签到]") && length() > 13`）。
- **改法**：统一调用 `Text.stripNotePrefix(s)`；判断「有无前缀」也只比常量，不写字符数。
- **断言**：
  - `stripNotePrefix("[TGX自动签到] 账号123 已签到")` == `"账号123 已签到"`
  - `stripNotePrefix("[TGX自动签到]账号123")` == `"账号123"`（无空格）
  - `stripNotePrefix("普通文本")` == `"普通文本"`
  - `NOTE_PREFIX.length()` == 10，`NOTE_TAG.length()` == 9
- **验收**：面板里不再出现 `substring(13)` 字面量；通知中心与实际事件文案逐字一致。

### S2 放弃本轮被记成成功（S）

- **症状**：某目标单轮连败达到上限时，被写成「今日已签」，并且连败计数被清零 —— 当天不再重试、3 天告警也永远触发不了，统计进度虚高。
- **复现**：把某目标判定词设成永不命中、关闭宽松模式，让它连续失败到上限；
  观察目标状态从「重试中（连败 N）」变成「今日已签」，且统计「今日已签」多 1。
- **位置**：`SignEngine` 每轮签到的「达到最大失败次数」分支。
- **改法**：新增 `markAbandoned(targets, idx, now)`，语义严格限定为：
  清 `pendingSince`/`pendingMsgId`、写 `nextAt = computeNext(now)`；
  **不动** `last`、`successCount`，**不清** `failCount`（连败天数要留给 3 天告警判断）。
- **断言**：
  - 放弃后 `last` 不变（不等于 today0）
  - `successCount` 不变
  - `failCount` 保持原值
  - `nextAt > now`
  - 统计页该目标不计入「今日已签」
- **验收**：连败上限后状态显示「重试中（连败 N）」而非「今日已签」。

### S3 三天告警绕过统一出口（S）

- **症状**：连续 3 天失败的告警既不带账号标签，也不写通知中心、不受「对话推送」开关控制 —— 多账号时无法判断是哪个账号。
- **复现**：构造 failCount ≥ 3 的目标触发一次；对比面板通知中心是否有该条记录。
- **位置**：`SignEngine` 的 `failCount >= 3` 判断处直接发消息。
- **改法**：改走 `notifyEvent(tdlib, uid, Text.NOTE_PREFIX + "⚠ " + accTag(uid) + " 连续 N 天失败 …")`。
- **断言**：触发后通知中心新增一条记录，正文含「账号<id>（显示名）」；关闭对话推送后仍进通知中心。

### S4 抽屉列表项查重误清缓存（M）

- **症状**：抽屉入口偶尔不出现；已学到的列表项类型字段被清空，需重新学习；自诊断「抽屉入口」变为未挂接（重试次数已耗尽）。
- **复现**：冷启动后立即手滑切抽屉（列表数据尚未就绪）→ 回主界面 → 再开抽屉，入口缺失。
- **位置**：`Drawer.indexItemById`。
- **改法**：把「查不到」拆成两种：
  - 字段本身失效（字段不存在 / 类型不是 int）→ 清缓存；
  - 本次列表里没有该 id（数据未就绪）→ **不清缓存**，返回 -1 由上层重试。
- **断言**：三条返回路径的静态核对 —— 字段可用且命中 / 字段可用未命中（不清）/ 字段不可用（清）。
- **验收**：多次开关抽屉后自诊断仍为「已挂接」（真机项）。

### S5 备份导入顺序不可控（S）

- **症状**：目录里有两份以上备份时，导入结果取决于文件系统枚举顺序，可能是**旧备份覆盖新配置**。
- **复现**：放两份备份（旧：目标 A 命令 `/old`；新：目标 A 命令 `/new`），导入后查看目标命令。
- **位置**：`Backup.importConfig` 的 `listFiles()` 遍历。
- **改法**：按 `lastModified` **升序**排序（新备份后写入即胜出），时间戳相同按文件名兜底，保证结果确定。
- **断言**：上述场景导入后命令为 `/new`；两份文件时间戳相同则文件名较大者胜出（可写单测）。

### S6 备份落在外部存储（M）

- **症状**：备份 JSON（含账号 ID、bot 名、按钮回调票据）写在 `getExternalFilesDir`，持有存储权限的其它应用可读；
  面板文案「需 root 文件管理器访问」与实际不符。
- **复现**：`adb shell ls /sdcard/Android/data/org.thunderdog.challegram/files/tgxautosign/`。
- **位置**：`Backup.backupDir` / `Panel` 备份页文案。
- **改法**：
  1. 主目录改 `getFilesDir()/tgxautosign`（宿主私有）；
  2. 读取旧外置目录并**复制**到私有目录（同名跳过），**不删除**；
  3. 面板提供「迁移并清理原文件」，二次确认后只删本模块生成的 `tgxautosign-export-*.json`；
  4. 文案改为「应用私有目录，其它应用读不到；换机建议用剪贴板搬运」。
- **断言**：新导出路径包含 `/files/tgxautosign`；迁移后旧目录文件仍在；确认删除后旧目录仅剩非本模块文件。
- **兼容**：见第 6 节。

---

## 6. 升级兼容（对用户可见的变化）

| 变化 | 用户感知 | 处理方式 |
| --- | --- | --- |
| 备份目录：外置 → 内部私有 | 老用户在原目录找不到新备份 | 打开备份页自动迁移复制；提供「迁移并清理」；文案说明新路径 |
| 导入按时间升序合并 | 多份备份的合并结果更确定 | 文档与面板说明「新备份优先」 |
| 按钮触达 30dp → 48dp | 面板变高、滚动变长 | 无需处理；分页与卡片密度已重排 |
| 统计页改结构化渲染 | 展示更细（逐目标状态） | 无需处理 |
| 通知 id 改注册表分配 | 旧 id 的残留通知可能留着 | 首次启动可 `cancel` 旧 id 段，或提示用户手动清理 |
| 每账号事件通知带 `contentIntent` | 点通知直接进面板 | 无需处理 |
| 广播带 token 校验 | 第三方伪造打开请求失效 | 无需处理；模块内 PendingIntent 已带 token |

---

## 7. 一般项（G1–G14）

| 编号 | 症状 | 复现 | 位置 | 改法 | 断言 | 量 |
| --- | --- | --- | --- | --- | --- | --- |
| G1 | notes / 屏蔽名单并发丢写：刚记录的结果被并发清空覆盖，或新增记录丢失 | 面板点「清空」的同时引擎写入一条 | `ConfigStore` notes/blocked 读写 | `NOTE_LOCK`/`BLOCK_LOCK` 包裹全部读改写，失败记日志 | 全部入口（load/add/save/clear/block/unblock）都在锁内；并发压测 100 次无丢写 | S |
| G2 | 待删消息发出请求后立即从清单移除，失败（FLOOD_WAIT/断网）就永久漏删 | 断网后发签到命令，恢复网络也不删 | `SignEngine` flush 待删 | `sendDeleteMessages` 带结果回调，**成功才移除**，失败保留到下轮 | 断网场景清单条目不减少（真机） | M |
| G3 | 命令来自消息更新线程直接改 prefs，与引擎并发丢写 | 同时发 `/sign add` 与到点签到 | `Commands.doCommand`、`Learning.learnOwnChatThen` | 入口判线程并 `handler.post`；回调改 `handler.post` 执行 | 静态核对入口有线程判定 | S |
| G4 | 发送方法赋值顺序不一致，`HANDLER_CLS` 可能为空 → 消息构造失败 | 取决于宿主方法布局，难主动复现 | `SignEngine.findClientSend` | 两个分支都先赋 `HANDLER_CLS` 再赋 `SEND_METHOD` | 静态核对两分支顺序一致 | XS |
| G5 | 失败判定按子串，「0 errors」「无失败」「errorless」被判失败 → 白重试 3 轮、误告警 | 让 bot 回「签到成功，0 errors」 | `Text.looksLikeFailure` | 英文走整词边界；`FAIL_NEGATE` 否定词前置检查 | `looksLikeFailure("签到成功，0 errors")==false`；`("签到失败")==true`；`("errorless")==false`；`("no failures")==false` | S |
| G6 | 命令分词不折叠全角空格，`/sign　add` 判未知命令 | 手机输入法切换到全角空格 | `Commands.doCommand`、`Text.normalizeSpaces` | 分词前统一折叠 U+3000/U+00A0/\t\r\n 为半角空格 | `normalizeSpaces("/sign\u3000add")=="/sign add"` | XS |
| G7 | 抽屉入口冷启动抢跑失败后再也不出现；列表 Hook 可能重复安装导致多次点击 | 冷启动立即切抽屉 | `Drawer.setupDrawerEntry` | 退避重试上限 10 次；列表 Hook 用 CAS 只装一次；点击 Hook 成功才置 `installed`；图标回退框架资源 | 自诊断「抽屉入口」在 10 次内变已挂接（真机）；重复安装计数为 0 | M |
| G8 | 配置 JSON 损坏时字段静默丢弃，下一次保存把损坏内容覆盖成空 → 目标全丢 | 把 prefs 里 `u<id>` 值改成 `{` | `ConfigStore.load/save` | 损坏标记 + 原文留存 `corrupt_raw_u<id>`；`save` 先序列化失败即中止；损坏时拒绝空覆写 | 导入损坏 JSON 后目标仍在、`corrupt_raw_*` 存在、自诊断出现⚠行 | M |
| G9 | 锚点导入可写越界值，Calendar 宽松进位把下次签到推到几十天后 | 备份里把 `time_anchor` 改 99999 | `ConfigStore.setTimeAnchorMinutes` | 钳制为 `-1` 或 `0..1439` | `setTimeAnchorMinutes(99999)` 读回 1439；`(-5)` 读回 -1 | XS |
| G10 | 日志/回执有裸数字，多账号分不清 | 触发一条带账号的日志 | 多处 | 统一 `accTag(id)` | 静态检索无 `"账号" + id` 裸拼接 | S |
| G11 | 静态导航标志残留：账号一览→目标→返回 会跳回账号一览；对话框关闭后 `current` 未清理 | 面板来回翻页后关闭再打开 | `Panel` 静态字段 | 导航来源改方法参数；`setOnDismissListener` 清引用并作废旧渲染；异步渲染加页面代号 | 静态核对无静态导航布尔量 | M |
| G12 | 事件通知 id 用 `(100000+acc)%2.1e9`：相差 2.1e9 的账号互顶；`acc≡2099901001` 覆盖常驻入口 1001 | 构造两个特定 accId | `Notify.pushEvent` | 持久化「账号→id」注册表，从 2000 线性探测，入口固定 1001 | 两账号 id 不同、均 ≥2000 且 ≠1001；重启后同账号 id 不变 | S |
| G13 | 备份导入用硬编码默认值覆盖用户设置；`entry_notification` 导入后不联动通知栏；摘要不反映实际 | 导入一份只含 `interval_hours` 的备份 | `Backup.applyImportedSettings` | 字段存在且类型相符才应用；`entry_notification` 应用后调 `postEntryNotification`；摘要用真实计数 | 只含 `interval_hours` 的备份导入后 `window_minutes` 不变；导入后常驻通知与开关一致 | M |
| G14 | `/sign pause @bot -5` 回执「已暂停 -5 天」但实际立即到期；push 跳过数按「群数×账号数」虚高；三处「清空」无确认 | 发 `/sign pause @bot 0`；3 个群 × 10 账号做 push | `Commands.cmdPause`、`pushTargetsToAllAccounts`、`Panel` 三个清空按钮 | 天数校验 1~3650；跳过数只计源目标；清空全部加二次确认与后果说明 | `pause @bot 0` 回执报错；3 群 10 账号 push 回执「跳过 3 个」 | M |

---

## 8. 建议项（C1–C12）与疑似项（U1–U3）

| 编号 | 症状 | 改法 | 断言 | 量 |
| --- | --- | --- | --- | --- |
| C1 | `boundaryContains(text, "")` 死循环（`indexOf` 恒返回长度） | 空词/空串守卫 + `from <= length()` 上界 | `boundaryContains("abc","")==false` 且立即返回 | XS |
| C2 | `+= 86_400_000` 跨夏令时/时区会偏移 1 小时 | `plusDays()` 用 `Calendar.add(DAY_OF_YEAR)` | 跨夏令时日期仍为次日 00:00 | S |
| C3 | 日期键/时间格式依赖默认 Locale，非公历 locale 会漂 | 固定 `Locale.US` + `ThreadLocal` 复用 | `dayKey()` 恒为 8 位数字 | XS |
| C4 | 进程名读取失败时无兜底 | `/proc/self/cmdline` 兜底 + 非空判断 + 失败记警告 | 两路径都为空时记警告并继续 | S |
| C5 | 身份核验去重集合只增不减 | 改带时间戳 Map，120 秒超龄清理 | 超时条目被清除 | S |
| C6 | 待删清单无上限无去重 | 上限 300 + 去重 + 加锁 | 插入 400 条后长度 ≤300 | S |
| C7 | `Client.execute` 类静态方法被误 Hook；自检注册在每个发送回调都跑 | 跳过 static 方法；自检 5 秒限流 | 静态核对；连续 10 次发送只注册 1 次 | S |
| C8 | 面板 Activity 静态引用不清理；账号列表非原子访问 | `onDestroy` 清引用；`lastKnownAccount()` 原子快照 | 静态核对无 `isEmpty()`+`get(size-1)` 复合读 | S |
| C9 | 调色板/间距/字号两处各写一套；浅色下白色涟漪不可见 | 新建 `Ui`：调色板/触达/间距/字号/涟漪单源 | 面板与说明页同源；浅色 ripple 为半透明黑 | L |
| C10 | 统计页反解析展示字符串，文案一改统计失真 | `Diag.accountStats()` 结构化，页面直读字段 | `Panel` 内无 `statsSnapshot()`、无 `parseDone/parseTotal` | M |
| C11 | 缺 `.gitignore`/wrapper；门禁正则会被注释里的同名文本误匹配；CI 不跑自检 | 补 `.gitignore`（已入库）、wrapper、门禁先剥注释、CI 增自检与 `assembleRelease` | 门禁对含注释源码取到正确版本；CI 有自检步骤 | L |
| C12 | 反射失败静默；候选方法顺序 JVM 不保证；BtnHit 共享来源数组 | 失败留痕（同处一次）、候选按名排序、`byte[]` 防御拷贝 | `findZeroArgReturning` 多次调用返回同一方法 | M |
| U1 | 抽屉入口回退的宿主资源 id 只在实测版本有效 | 仅宿主版本号为 1817 才回退，否则跳过 | 非 1817 版本不回退 | XS |
| U2 | 列表项类型字段靠猜（默认 79） | 同类多项交叉验证一致才认，歧义跳过 | 歧义时跳过且记日志 | S |
| U3 | 类名枚举走已废弃 `DexFile` 构造器 | 优先从已加载 dex 元素收集，回退旧路径并压制警告 | 无 deprecation 警告 | S |

---

## 9. 验证流水线（含判据）

```powershell
# 1) 模块级编译：不进 Gradle，只编 java，带全量 lint
#    需把 tools/selfcheck.ps1 的 -nowarn -Xlint:none 改为 -Xlint:all,-classfile
#    判据：0 error；无实质警告
tools\selfcheck.ps1

# 2) 自检用例（69 条 + 本次新增）
#    判据：全部 PASS，失败数为 0
java -cp . selfcheck.SelfCheck

# 3) 版本三处一致
gradle verifyModuleVersion
#    判据：输出 [verifyModuleVersion] OK: 1.3.0 (16) 三处一致

# 4) 构建 release
gradle assembleRelease
#    判据：BUILD SUCCESSFUL，产出 app-release.apk

# 5) 产物校验
apksigner verify --print-certs app\build\outputs\apk\release\app-release.apk
#    判据：证书指纹 d408e4b4…9540（与 v1.2.2 一致，才能覆盖升级）
aapt dump badging app\build\outputs\apk\release\app-release.apk | findstr versionName
#    判据：versionName='1.3.0'
Get-FileHash TGX自动签到-v1.3.0.apk -Algorithm SHA256
#    判据：记录 SHA-256 写入报告
```

**注意**：`aapt`、`apksigner` 不支持中文路径，构建与校验都在 `.temp\b\TgxAutoSign` 下进行。

---

## 10. 进度台账

| 批次 | 文件 | 状态 |
| --- | --- | --- |
| 基础层 | `Text` | 已改写，未验证 |
| 存储层 | `ConfigStore` | 已改写，未验证 |
| 引擎 | `SignEngine` | 已改写，未验证 |
| 统计 | `Diag`（结构化重写） | 已改写，未验证 |
| 设计系统 | `Ui`（新增） | 已新增，未验证 |
| 面板 | `Panel`（整体重写） | 已改写，未验证 |
| 抽屉 | `Drawer` | 已改写，未验证 |
| 备份 | `Backup`（整体重写） | 已改写，未验证 |
| 通知 | `Notify`（整体重写） | 已改写，未验证 |
| 工具类 | `Reflect` / `BtnHit` | 已改写，未验证 |
| 说明页 | `MainActivity` | **未开始**（仍用旧调色板） |
| 自检 | `SelfCheck` | **未开始**（需按第 5~8 节断言扩充） |
| 基建 | wrapper / 门禁正则 / CI / selfcheck.ps1 | **未开始** |
| 发布 | 版本号 + 构建 + 校验 | **未开始** |

---

## 11. 剩余事项与风险

### 11.1 剩余事项（按第 4 节顺序）

1. `MainActivity` 接入 `Ui`，删除自带调色板
2. `SelfCheck` 按第 5~8 节「断言」列扩充用例
3. 工程基建：`gradle wrapper`、门禁正则先剥注释、CI 增自检与 `assembleRelease`、`selfcheck.ps1` 改 lint 参数
4. 构建脚本剔除明文签名密码：改读未入库的 `keystore.properties`
5. 版本升 1.3.0 / 16（三处同步）
6. 走第 9 节流水线
7. 出整改报告（七段）

### 11.2 已知风险

| 风险 | 说明 | 缓解 |
| --- | --- | --- |
| 无真机 | 发送、判定、抽屉、通知点击、备份迁移全部未运行验证 | 报告逐条标注；提供真机自测清单 |
| 面板改异步渲染 | 页面切换时序只做静态推演 | 页面代号 + 生命周期守卫；真机重点回归翻页 |
| 宿主升级 | TGX 混淆符号变化会让符号发现失效，与本次整改无关 | 保留 `rescan`；自诊断核对发送路径 |
| 公开仓库残留明文密码 | 历史提交里 `build.gradle` 有明文口令（密钥未公开，单靠口令无法签名） | 第 11.1 第 4 项处理；若加密上传密钥须先清历史 |
| 备份目录变更 | 老用户升级后感知到路径变化 | 第 6 节兼容策略 |

### 11.3 真机自测清单（交付时附给用户）

1. 冷启动 TGX → 看到「已注入」→ 发 `/sign` 面板打开
2. 面板翻页：主面板 → 账号一览 → 目标 → 返回 → 关闭 → 再打开，无错位、无崩溃
3. 通知中心正文与对话原文逐字一致（验证 S1）
4. 手动点一次签到按钮 → 目标自动出现 → 状态「待执行/下次 …」
5. 断开网络点「立即」→ 目标进入重试 → 恢复网络后自动完成（验证 G2）
6. 备份导出 → 改两个设置 → 导入 → 设置恢复且未覆盖未导出项（验证 G13）
7. 备份页出现旧目录迁移按钮 → 迁移 → 原文件仍在 → 确认清理后消失（验证 S6）
8. 关闭常驻通知开关 → 通知栏入口立即消失（验证 G13 联动）