# v1.3.0 整改计划

> 本文档记录 v1.2.2 审计发现的问题、修复方向、当前进度与验证清单。
> 目标版本：**1.3.0 / versionCode 16**。仓库主分支仍是 v1.2.2 的已验证代码，
> v1.3.0 的改动在本地工作区推进，未提交到本仓库。

## 目标

1. 修复审计发现的全部问题：**6 项严重（S1–S6）、14 项一般（G1–G14）、12 组建议（C1–C12）、3 项疑似（U1–U3）**。
2. 抽出统一设计系统，消除面板与说明页之间的视觉漂移，所有可点元素达到 48dp 触达。
3. 版本升到 1.3.0 / 16，构建 release APK 并通过全部静态验证。

## 环境约束（必须遵守）

| 约束 | 影响 |
| --- | --- |
| 离线构建环境 | **SDK 只有 android-34、build-tools 34.0.0**，`compileSdk/targetSdk` 只能保持 34；升级需先准备新 SDK |
| 无真机 / 无模拟器 | 只能做静态验证与自检；运行期行为（真实发送、判定、抽屉入口）必须如实标注「未在真机验证」 |
| AGP 8.5.2 + Gradle 8.7 + JDK 17 | 不能引入需要更高 AGP 的依赖 |
| `minifyEnabled=false` | 反射按名发现依赖类名/字段名，禁止开启混淆 |
| 版本三处门禁 | `app/build.gradle`、`module.prop`、`SignEngine.MODULE_VERSION(_CODE)` 必须一致，否则构建失败 |

---

## 一、严重项（S1–S6）

| 编号 | 问题 | 位置 | 修复方向 |
| --- | --- | --- | --- |
| S1 | 通知文案前缀硬编码 `substring(13)`，中文前缀实际 9~10 字符，多剥 3 字符把账号 ID 截错 | `Panel` 摘要与通知中心两处 | 统一走 `Text.stripNotePrefix()`，长度取 `NOTE_PREFIX.length()` |
| S2 | 单轮连败达到上限时记为「成功」，并重置连败天数 | `SignEngine` 放弃分支 | 新增 `markAbandoned()`：清 pending、重置本轮计数、写 `nextAt`，**不计成功、不重置连败** |
| S3 | 连续 3 天失败告警绕过统一消息出口，不经 `notifyEvent`、不带账号标签 | `SignEngine` 3 天告警 | 改走 `notifyEvent` + `accTag` |
| S4 | 抽屉列表项查重失败被当成「字段失效」，把已学到的定位字段清掉 | `Drawer.indexItemById` | 区分「字段失效」与「本次无该 id」：后者不清缓存 |
| S5 | 备份目录导入按文件系统顺序合并，旧备份可能覆盖新备份 | `Backup.importConfig` | 按 `lastModified` 升序合并（新备份优先），同时间戳按文件名兜底 |
| S6 | 备份写在外部存储应用专属目录，持有存储权限的其它应用可读（含账号 ID、bot 名、按钮票据） | `Backup.backupDir` | 改存内部私有目录；旧外置文件**复制**迁移，**原文件删除需面板二次确认** |

## 二、一般项（G1–G14）

| 编号 | 问题 | 修复方向 |
| --- | --- | --- |
| G1 | notes / 屏蔽名单的读改写无锁，并发丢写 | 分别加 `NOTE_LOCK` / `BLOCK_LOCK`，失败记日志 |
| G2 | 待删消息在发出请求后立即从列表移除，失败就永久漏删 | 改为「远端确认成功后才移除」，失败的保留到下一轮 |
| G3 | 命令处理与学习回调可能在非引擎线程直接改配置 | 入口统一切到引擎线程；`handler.post` 替代直接 `run()` |
| G4 | 发送方法在两个分支里赋值顺序不一致，`HANDLER_CLS` 可能为空 | 两个分支都先赋 `HANDLER_CLS` 再赋 `SEND_METHOD` |
| G5 | 失败判定按子串匹配，「0 errors」「无失败」被误判为失败 | 改为整词边界 + 否定词前置检查 |
| G6 | 命令分词不折叠全角空格 / 不换行空格，`/sign　add` 被判为未知命令 | 统一 `normalizeSpaces()` 后再分词 |
| G7 | 抽屉入口挂接失败只重试一次，且列表 Hook 可能重复安装 | 退避重试上限 10 次、CAS 保证只装一次、点击 Hook 成功才置 `installed` |
| G8 | 配置解析失败静默丢字段，损坏时还可能被空配置覆盖 | 解析失败标记损坏、留存原文、`save` 先序列化失败即中止、损坏时拒绝空覆写 |
| G9 | 定时锚点导入可写入越界值，Calendar 宽松进位把下次签到推到几十天后 | `setTimeAnchorMinutes` 钳制为 -1 或 0..1439 |
| G10 | 部分日志/回执用裸数字，多账号时分不清 | 统一 `accTag` |
| G11 | 面板静态状态未随对话框生命周期清理 | 导航来源改参数传递、`setOnDismissListener` 清引用、异步渲染加页面代号 |
| G12 | 事件通知 id 用 `(100000+acc)%2.1e9`，长周期会互撞，极端值还会覆盖常驻入口 | 持久化「账号 → 通知 id」注册表，入口固定 1001 |
| G13 | 备份导入用硬编码默认值覆盖用户设置；`entry_notification` 不联动通知栏；导入摘要文案不反映实际 | 字段类型校验后应用、联动 `postEntryNotification`、摘要按实际结果显示 |
| G14 | `/sign pause` 天数未校验（负数/0 立即失效但回执说已暂停）；push 跳过数按「群数×账号数」虚高；三处「清空」无二次确认 | 天数 1~3650 校验、跳过数只计源目标、清空全部加确认与后果说明 |

## 三、建议项（C1–C12）与疑似项（U1–U3）

| 编号 | 问题 | 修复方向 |
| --- | --- | --- |
| C1 | `boundaryContains` 传空词时 `indexOf` 恒返回长度，死循环 | 空词/空串守卫 + 上界检查 |
| C2 | 时间计算用 `+= 86_400_000`，夏令时/时区切换会偏移 | 统一 `Calendar.add(DAY_OF_YEAR)` 的 `plusDays()` |
| C3 | 日期键与时间格式依赖默认 Locale | 固定 `Locale.US` + `ThreadLocal` 复用 |
| C4 | 进程名读取缺兜底 | 增加 `/proc/self/cmdline` 兜底与非空判断，失败记警告 |
| C5 | 身份核验去重集合只增不减，超时记录永久残留 | 改带时间戳的 Map，120 秒超龄清理 |
| C6 | 待删消息重试无上限、无去重 | 上限 300 条 + 去重 + 加锁 |
| C7 | `Client.execute` 类静态方法被误 Hook；自检注册在每个发送回调都跑 | 跳过 static 方法；自检限流 5 秒 |
| C8 | 面板 Activity 静态引用不清理；账号列表非原子访问 | `onDestroy` 清引用 + `lastKnownAccount()` 原子快照 |
| C9 | 调色板/间距/字号在 Panel 与 MainActivity 两处各写一套，浅色下白色涟漪不可见 | 抽 `Ui` 设计系统，令牌单源，涟漪随主题 |
| C10 | 统计页反解析展示字符串（`indexOf`/`parseInt`），文案一改统计就失真 | `Diag.accountStats()` 结构化快照，页面直读字段 |
| C11 | 缺 `.gitignore`、无 gradle wrapper、版本门禁正则会被注释里的同名文本误匹配、CI 不跑自检 | 补 `.gitignore`（已入库）、wrapper、门禁先剥注释、CI 增自检与 `assembleRelease` |
| C12 | 反射失败静默、候选方法顺序不确定；BtnHit 缩进混乱且共享来源数组 | 失败留痕（同处只记一次）、候选按名排序取第一个、`byte[]` 防御性拷贝 |
| U1 | 抽屉入口回退的宿主资源 id 只在实测版本有效 | 仅当宿主版本号为 1817 才回退硬编码，否则跳过 |
| U2 | 列表项类型字段靠猜 | 同类多项交叉验证一致才认，歧义则跳过 |
| U3 | 类名枚举走已废弃的 `DexFile` 构造器 | 优先从已加载 dex 元素收集，回退旧路径并压制警告 |

---

## 四、当前进度（本地工作区，未提交、未验证）

已完成改写（尚未编译验证）：

- `Text`：前缀常量与剥离、整词边界、否定词、`normalizeSpaces`、日期键、`formatTimeFull`
- `ConfigStore`：`NOTE_LOCK`/`BLOCK_LOCK`、损坏留存、锚点钳制、`prefs` 包内可见
- `SignEngine`：`plusDays`、`markAbandoned`、身份核验超时、待删确认、发送路径赋值顺序、静态跳过与限流、线程跳转、原子账号快照、dex 收集
- `Commands`：线程跳转、分词折叠、天数校验、跳过计数
- `Learning` / `MainActivity`：账号标签与前缀统一
- `Diag`：结构化统计（`AccountStat`/`TargetStat`），移除字符串快照
- `Drawer`：入口退避重试、类型交叉验证、查重区分
- `Backup`：内部存储 + 迁移 + 清理（用户确认）、升序合并、类型校验导入、schema 版本
- `Notify`：通知 id 注册表、广播令牌校验、事件通知补 `contentIntent`
- `Reflect` / `BtnHit`：失败留痕、确定性候选、防御拷贝
- `Panel`：整体重写，接入 `Ui`，修复 S1，统计页读结构化数据，去除嵌套滚动与静态导航标志
- 新增 `Ui`：调色板/触达/间距/字号单源

## 五、剩余步骤

1. `MainActivity` 接入 `Ui`（去掉自己那套调色板）
2. `SelfCheck` 扩充用例：前缀长度、整词/否定判定、空白折叠、`plusDays` 跨夏令时、锚点边界、空词边界
3. 工程基建：gradle wrapper；版本门禁正则先剥注释再匹配；CI 增加自检与 `assembleRelease`；`selfcheck.ps1` 改 `-Xlint:all,-classfile`
4. 构建脚本剔除明文签名密码：改读未入库的 `keystore.properties`
5. 版本升 1.3.0 / 16（三处同步）
6. 构建与验证（见下）
7. 输出整改报告（结果状态、实际变更、验收覆盖、审查摘要、验证证据、剩余事项、下一步）

## 六、验证清单

```bash
# 1. 模块级编译（-Xlint:all）
tools/selfcheck.ps1

# 2. 版本三处一致性
gradle verifyModuleVersion

# 3. 构建 release
gradle assembleRelease

# 4. 产物校验
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
aapt dump badging app/build/outputs/apk/release/app-release.apk | findstr versionName
```

## 七、已知未验证 / 风险

- 本轮所有改动**均未在真机验证**：真实发送、判定成功率、抽屉入口、通知点击、备份迁移属运行期行为。
- 面板数据改为「引擎线程读取 + UI 线程渲染」后，页面切换时序只做了静态推演。
- 宿主 TGX 若升级，混淆符号需重新 `rescan`，与本次整改无关但会影响验证结论。
- 公开仓库历史提交里仍有明文签名密码（密钥未公开，单靠密码无法签名）；
  一旦决定加密上传密钥，必须先清理历史并改造构建脚本读取方式。