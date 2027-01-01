# 球房照片与视频的本地校准

[CC-033](tasks/CC-033.md) 先处理彩色球上的白面比例。现场只需拍原片，抽帧、标注、拟合、复验都可以在开发机上完成。当前应用仍带原有 23% 分界值。实拍候选参数需通过按局隔离的对照才能替换。

[开发者可选的当局配色校准](BALL_NUMBER_RECOGNITION.md#4-在本局临时学习)使用另一套按轨迹隔离的临时样本。此处的白面阈值不代表号码、色系或推断可信度。临时学习不导入、不覆盖本页参数。

## 采集与分组

1. 取得拍摄及使用许可，尽量只拍台面。保留原片。静止球局拍完整四角，多拍一组白边朝向不同、同色全色与花色相邻、贴库和反光的球。换一局再拍，留给独立复核。击球过程、球面特写与袋肩近照另存，本工具只评估能标定全桌的静止画面。
2. 在仓库外建立 `source/train/a01/`、`source/holdout/b01/` 等目录，按匿名场景编号放置素材。编号只用英文字母、数字、下划线及短横线。同一静止球局的所有角度、同源视频、裁切或转码副本必须在同一组。要判断新球桌或新球房表现时，按整桌或整间球房隔离。没有独立组时先留存，别把相邻帧拆成训练与验收数据。
3. 支持 JPG、PNG、WebP、HEIC、HEIF 与本机 FFmpeg 能解码的 MP4、MOV、AVI、MKV、M4V、WebM。使用新目录保留每次结果。原片、帧、标注、报告和设备信息留在本机。仅重复源文件或完全一致的跨组抽帧能自动查重，仍需人工核对近似帧及同源关系。

## 从原片到候选参数

离线工具用 Python 3.10+、NumPy、OpenCV、Pillow、JDK 和项目现有 Kotlin 测试类。HEIC 与 HEIF 照片另装 pillow-heif。视频需要 FFmpeg 和 ffprobe，广色域转换需要 zscale，HDR 另用 tonemap。Android 运行时不需要 Python 或 OpenCV。按 [测试计划](TEST_PLAN.md) 配好构建环境。以下示例在仓库根目录运行，源目录与输出目录在仓外。其他系统将类路径分隔符替换为相应平台的值。

```powershell
.\gradlew.bat :core:testClasses
$stdlib = Get-ChildItem "$HOME/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.3.21" -Filter 'kotlin-stdlib-2.3.21.jar' -Recurse | Select-Object -First 1
$cp = "core/build/classes/kotlin/main;core/build/classes/kotlin/test;$($stdlib.FullName)"
python -B scripts/calibrate_stripes.py sample ../source ../run01 --step 30
python -B scripts/calibrate_stripes.py prepare ../run01 --cp $cp --profile STUDY
```

- `sample` 从第 0 帧开始每 30 个解码帧取一张，照片逐张读取。长边超过 2560 时按二倍逐步缩小。输出 PNG 和 `frames.json`，记录匿名组、源文件摘要、帧序号、图片摘要和解码方式。序号不代表真实时间，视频解码和旋转结果需核对原片。不得据此测速度或丢帧率。
- 新抽帧直接读原片。照片使用 EXIF 方向，内嵌 ICC 时转到 sRGB 并保存配置摘要，无标签仅标记为未校色。视频与[离线复算](CAPTURE_REVIEW.md#电脑上查看手机-hdr-与广色域片)共用方向与色彩转换。发现损坏时中止，不生成可供拟合的清单。抽样数与容器声明不符时另数实际输出帧，报错或仍不匹配就停下复查。
- 复核历史结果可给 `sample` 加 `--legacy-decode` 复用 OpenCV 旧路径。该模式不处理 HDR、广色域或 HEIF。不同版本的结果使用各自目录，重新标注和划分对照，不混用候选值。
- `prepare` 调用 [StripeStudy](../core/src/test/kotlin/io/github/dugege007/cuecontour/core/StripeStudy.kt)，按选定桌型使用现有检测器。可选 `STUDY` 或 `HUACAI`，一次只用一种桌型。自动四角失败时，可在新一轮 `sample` 后、`prepare` 前为对应帧补 `"corners": [x1,y1,x2,y2,x3,y3,x4,y4]`，在输出 PNG 上从短边开始顺时针量四个内沿交点，单位为像素。保留自动和手标两轮结果。
- 查看 `review/` 带编号的图及原片，给 `labels.csv` 末列填写 `SOLID`、`STRIPE` 或 `IGNORE`。不要改行序、帧号前导零或候选序号。误检、遮挡或无法确认时标为 `IGNORE`，另记原因。锁定标注前不要用 `predictions.json` 的预测反推真值。该文件还列出各帧的标定状态和检测总数，`corners` 表示无法自动确定或拟合四角，`multiple` 表示选区有歧义。

```powershell
python -B scripts/calibrate_stripes.py fit ../run01 --cp $cp --current app/src/main/resources/cuecontour/stripe_calibration.txt
```

只在已检出的彩色球候选上改变全色与花色的分界。颜色充分的候选用白面像素数与球心采样区域像素数比较，严格超过阈值按花色处理。脚本对 17% 至 30% 的整数逐一运行同一 Kotlin 检测器。弱彩色、母球、黑八、待定及其他判定路径保持原有规则。重新读取帧和预测以核对修改与分组，拟合时只以训练组择优。分别按类别求各场景错误率的均值，再对两类取均值。并列优先靠近对照值，仍并列取较小值。

留出组只判一次。两组都必须有两类有效标注。留出平均错误率严格降低且任何留出场景的任一类别错数均不增加时，才输出 `stripe_calibration.txt`。否则保留原值。查看 `report.json` 的候选与对照、标注摘要、忽略数及逐场景的 `[错误数, 有效数]`。重试调参须另取独立留出组。报告仅覆盖候选分类，漏球、误报、未定、其他类错判、完全无法识别的帧和自动标定失败另按 CC-008 计入整局评估。

## 导入、复验与撤回

候选格式为单行 ASCII `cuecontour-stripe-v1 23`，末尾可有一个换行。版本、数字和范围严格校验，接收上限 32 字节。训练脚本只输出候选，不写入手机。复核误报、漏报、标签质量和独立场景后，才把候选文本传给试用者。

- **本机试用。** 在「设置」底部展开「识球校准」，点「导入校准文件」选取本地的 `stripe_calibration.txt`。检查面板显示的本机分界值。下一次取景定格或选择首图时使用新值，无需重装。已定格的首图、重新标角和同局补拍沿用首图的参数。对比同一张照片的初检结果，确认母球、黑八、未定、球数和球位不变。
- **撤回。** 点「恢复随包值」即可重新使用当前安装包内的参数。取消选择、读写失败、超长、未知版本及格式错误都不会清除上一份有效校准。只在应用的本机非备份目录保存规范化参数，不留文件名、外部地址或持久访问权限。应用不联网，不改历史快照、球桌档案、球路推荐或实景功能的开放条件。若存档损坏，回退随包值，随包参数也不可读时再用 23%。
- **更新随包默认值。** 仅需替换[参数文本](../app/src/main/resources/cuecontour/stripe_calibration.txt)，按测试计划构建、验证和覆盖安装同签名 APK。已有本机选择继续优先，验证新默认值前请先恢复随包值。仪器测试覆盖参数可读、输入限制、持久化、写入失败保留、恢复和旧帧隔离。再次校准时将 `--current` 指向实际对照版本，保留该版本原文。

运行 `python -B scripts/test_calibrate_stripes.py --cp $cp` 可用自制照片和无损视频复查流程，需 OpenCV 支持 FFV1 编码。测试包含分组泄漏、同源复制、单类缺失、留出退化和无收益的拒绝条件。合成数据只证明校准流程可执行。
