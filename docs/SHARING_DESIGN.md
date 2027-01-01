# 采集包与媒体分享模块设计

**模块契约**　[实施计划](SHARING_PLAN.md) · [CC-050 任务卡](tasks/CC-050.md) · [导出数据契约](RECORDING_DATA.md)

## 1. 目标

开发者可把一组采集包交给协作者复算，普通用户可把已保存的视频、截图分享给好友。两条路径共用一份可核对的附件清单和一次系统分享请求。接收应用、好友与最终发送由用户选择。

**设计原则**　录像选择决定导出内容，文件选择决定分享内容。选择视频不会自动配上同名 ZIP，选择 ZIP 也不会再附一份包内视频。

## 2. 现状与选择依据

0.5.0 的 [ExportScreen](../app/src/main/java/io/github/dugege007/cuecontour/ui/ExportScreen.kt) 支持跨批多选录像。[ExportPlan](../app/src/main/java/io/github/dugege007/cuecontour/history/ExportPlan.kt) 按完整片段分包，约 1,800 MiB 是每包估算目标，单段过大可超出。[独立 MP4](../app/src/main/java/io/github/dugege007/cuecontour/history/ClipExport.kt) 每次导出一段。

[ExportDestination](../app/src/main/java/io/github/dugege007/cuecontour/history/ExportDestination.kt) 写后读回校验，通过后返回 `SavedExport`。0.5.0 只能逐件分享当前结果。新一轮导出会清空结果，旧包和截图需要另一条选取路径。

| 选项 | 多件与旧文件 | 对原流程和存储的影响 | 取舍 |
| --- | --- | --- | --- |
| 继续逐件分享 | 本次结果逐个操作，旧文件另找 | 没有额外副本 | 保留作回退 |
| 复用成功结果和系统文件选择器 | 同一接口接受一个或多个附件 | 只传读取地址，沿用原文件和分包 | 首选，接收能力按应用验证 |
| 再套一层 ZIP | 只需接收一件，视频和截图需解压 | 另占空间，大包可能更难发送，改变电脑核包入口 | 首期不采用 |

## 3. 模块与接口

代码在 `:app` 的 [sharing 包](../app/src/main/java/io/github/dugege007/cuecontour/sharing)内。[依赖方向](ARCHITECTURE.md)保持 `:app → :core`。分享模块不依赖录像库、开发者开关或目标应用 SDK，Android URI 和权限处理留在应用层。

| 职责 | 输入和输出 | 约束 |
| --- | --- | --- |
| 导出结果适配 | `SavedExport` 保存导出时的分包和内容信息，[ExportSharing](../app/src/main/java/io/github/dugege007/cuecontour/ui/ExportSharing.kt) 生成附件和界面提示 | 原计划总件数、组号、包号、去音及 AR 选项来自导出计划。实际文件名来自存储提供方。避免依赖重名后的文件名推断包序 |
| 已有文件适配 | [OpenMultipleDocuments](https://developer.android.com/reference/androidx/activity/result/contract/ActivityResultContracts.OpenMultipleDocuments) 返回用户点选的 URI，后台读取名称、MIME 和可得字节数 | [系统选择器](https://developer.android.com/training/data-storage/shared/documents-files)按 ZIP、视频和图片过滤。可重复「添加文件」，取消保留原清单。无需扫描目录、长期持有授权或读取通讯录 |
| 确认页 | `ShareAttachment` 含 `uri`、`displayName`、`mimeType`、可空 `sizeBytes` 和异常原因 `problem`。按 URI 保留首次出现顺序，确认后冻结成非空 `ShareRequest` | 包号、导出状态及来源提示只供页面展示。通用请求不含录像对象、文件路径、接收应用、用户身份或联系人 |
| 系统分享 | [ShareDialog](../app/src/main/java/io/github/dugege007/cuecontour/sharing/ShareDialog.kt) 调用 `ShareReview.verify`，核对通过后用 [SystemShare.chooser(request)](../app/src/main/java/io/github/dugege007/cuecontour/sharing/SystemShare.kt) 构造选择器并发起系统交接 | 打开面板后无法据此判断目标应用是否收齐、好友是否收到。页面不显示「发送成功」 |

导出适配层在 [ExportScreen](../app/src/main/java/io/github/dugege007/cuecontour/ui/ExportScreen.kt) 每次追加成功结果时保留对应的 `part` 和本轮总件数。`SavedExport` 提供实际文件名、类型、经读回校验的字节数和 URI。[已有文件入口](../app/src/main/java/io/github/dugege007/cuecontour/sharing/ShareFilesButton.kt)接在导出页与 [HistoryScreen](../app/src/main/java/io/github/dugege007/cuecontour/ui/HistoryScreen.kt) 的列表内容之外，避免受「已有录像才显示批量导出」的条件限制。

未来训练回放页、截图或球局卡片生成器可先提供可读的媒体 URI 和预览，再复用确认页及系统分享。各自负责内容生成、脱敏、授权来源和可读期限。本接口不提供自动截屏、站内发送或上传。

## 4. 选择和确认

### 分享本次导出

1. 「采集记录」与历史的「批量导出」复用导出页。写入、校验或系统另存位置选择期间禁用分享。完成、停止或失败后，仅已返回成功回执的文件可勾选。导出结束不会自行打开面板。
2. 单件和多件都可点「分享本次导出」。多件时提供「仅分享这一包」「全选已完成」和逐项选择。分享清单与录像勾选相互独立。保留最初计划件数，即使「结束本次导出」清空了剩余队列，也应能识别缺包。重试中新增的文件不能自动加入已确认请求。
3. 每个成功包可单独读取。部分完成或只选部分时提示缺少哪些包，允许主动分享所选子集。按包号判断分包是否齐全，根据导出记录另行提示哪些片段只保留了原画。

**示例**　计划导出 3 包，第 3 包写入失败，用户仅勾选第 2 包。确认页应给出足够的信息判断是否继续。

> 已导出 2 / 3 包　已选 1 个文件 · 86 MiB
>
> ✓ 第 2 包　`CC_example_002of003.zip`
>
> 第 1 包未选，第 3 包未完成。复算整组需要全部 3 包。
>
> 采集包可能含声音、画面和传感器数据。
>
> 返回修改　　打开系统分享（1）

### 选择已有文件

「历史记录」和「采集记录」均提供「选择文件分享」，窄屏时简写为「分享」，空列表也能使用。独立进入时清单为空，不带入当前导出结果或上次选择。可从 `Download/CueContour/Exports`、另存位置或截图目录选择。系统提供方只支持单选时可分次添加。提供方把 ZIP 标成通用类型而导致列表漏显时，可主动改用「显示所有文件」，返回后仍按支持的类型逐项检查。

- 显示每件文件的类型、文件名、大小及选中状态。同名不同 URI 分行保留，增加来源或序号区分。未知大小明确显示「大小未知」，汇总为「已知共 86 MiB，另有 1 件大小未知」。
- 「只选图片」「只选视频」「只选 ZIP」只保留当前勾选中的对应类型，不恢复之前取消的文件。「查看已选」只列出将交出的文件，「显示全部」返回完整清单。移除只改变清单，清单为空时不能提交。混选时提示部分应用可能无法接收，可改选同类、单件，或点「继续混选并分享」。
- 重选旧包只能确认当前可读。尤其是系统另存失败后可能留有残件，应标明「包内容未核验」，不推断整组齐全。必要时按[电脑核包步骤](CAPTURE_REVIEW.md#打开整包)复核。已有文件按原样分享，提示视频可能含声音、图片可能含个人信息。需要去音时返回录像导出流程。

## 5. 系统交接、失败与恢复

**核对**　仅接受可读的 `content://` 文件。按提供方声明核对具体 MIME，规范化常见 ZIP 别名。已返回的文件缺少类型或只有通用类型时，可从显示名尝试识别，再由用户核对。无法识别、类型冲突、空文件、授权失效或读取失败时标出对应行，阻止提交，允许移除或重新选择。检查在后台进行，不解压、不转码、不复制大包。

**确认**　点击「打开系统分享」或「继续混选并分享」后冻结清单并再次检查可读性。文件名、已知大小或类型发生变化时返回清单重新确认。相同 URI 下内容被替换、这些信息均未变化时无法据此发现，导出时的校验只对当时有效。检查时锁定提交，取消、改选或离页使旧请求失效，迟到结果不得拉起面板。进程重建后重新选取，禁止自动恢复外发。

**构造请求**　按 [Android 系统分享规则](https://developer.android.com/develop/ui/compose/sharing/send)选用最具体的类型，单件使用 `ACTION_SEND`，多件使用 `ACTION_SEND_MULTIPLE`。

| 已确认附件 | 请求 MIME | `EXTRA_STREAM` |
| --- | --- | --- |
| 一件 ZIP、MP4 或 PNG | 分别用 `application/zip`、`video/mp4`、`image/png` | 单个 URI |
| 多件同类型 | 保持具体类型，如 `application/zip` | 有序 URI 列表 |
| 多种图片或多种视频 | 分别用 `image/*` 或 `video/*` | 有序 URI 列表 |
| 跨类别且确认继续 | `*/*` | 有序 URI 列表 |

按 [Intent 的 URI 授权规则](https://developer.android.com/reference/android/content/Intent#ACTION_SEND_MULTIPLE)，以同一清单、同一顺序填充 `ClipData` 与 `EXTRA_STREAM`，仅授予 `FLAG_GRANT_READ_URI_PERMISSION`，用 `Intent.createChooser` 打开面板。禁止传递原选择器返回的整份 Intent、未勾选 URI、写权限、持久权限或目录权限。不在日志中存文件名、路径、URI 或收件人。

**返回**　启动失败时保留清单并提示重新授权、减少件数或改选文件。系统面板中找不到目标应用、对方拒收或用户取消时，返回本页可手动改选。应用不猜测拒收原因、不写死平台大小限制、不自动拆发或重试。已交出的外部副本不能由本应用撤回。

## 6. 验证用例

| 编号 | 操作与反例 | 通过条件 |
| --- | --- | --- |
| A | 单个 ZIP、原画、带 AR 或去音 MP4 各分享一次 | 单 URI、类型正确。本地测试接收端逐件读回与导出内容相同，去音片无音轨，无附带资料 |
| B | 沿用 [ExportPlanTest](../app/src/androidTest/java/io/github/dugege007/cuecontour/ExportPlanTest.kt) 的小容量分包方法，三包选 1、3 后再全选 | 确认页、两个 URI 载体与独立接收端的数量、顺序、内容一致。用无额外存储权限的接收端验证未选文件无新增授权、已选不能写 |
| C | 第二包取消、读回失败、结束导出、继续重试、新一轮导出 | 已完成项保留原分母和包号。停止后可重试，主动结束后不错误报告齐全。未核验文件不入本次结果，新旧轮次不混用 |
| D | 空历史、重开后选旧 ZIP、两段 MP4、PNG 与 JPEG，含重名、重复 URI 和未知大小 | 同名可分辨、同 URI 只出现一次，大小无虚报，旧 ZIP 无校验通过标签。「显示所有文件」可选通用类型的 ZIP，仍拒绝不支持的类型 |
| E | 混选 ZIP、视频、截图后「只选图片」，再试明确混选 | 只选图片时两个载体均无 ZIP 或视频。明确混选时各件齐全，跨类别使用 `*/*` |
| F | 空清单、不可读、零字节、非内容 URI、权限撤回、移走一件或改变名称、已知大小或 MIME | 空清单禁用提交。异常件标明原因，移除或重新核对后再确认，其余文件不受损 |
| G | 取消选取、连续点击、后台返回、转屏、退出后迟到回调、启动失败 | 一次确认至多发起一次。无自动重发、残留授权扩张或虚假成功。横竖屏可查看全部附件和操作 |
| H | 在目标手机上分别试 QQ 和微信，每种应用覆盖单包、多包、单段和多段视频、截图、混选及较大文件 | 分项记录系统和应用版本、大小、入口是否出现、预览件数、接收件数、ZIP 核包或媒体打开结果及回退。按授权范围止于系统面板、目标应用预览或测试会话接收，后续未执行项记待验 |

## 7. 实施与交接

先验证导出结果可按清单交接，再复用至系统选取。分阶段依赖与回退见[实施计划](SHARING_PLAN.md)，结果和继续条件统一维护在 [CC-050](tasks/CC-050.md)。设计不改变现有导出格式和应用权限。
