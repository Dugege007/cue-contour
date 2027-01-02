# cue-contour

**CueContour** 是面向中式八球初、中级玩家的手机训练辅助项目。规划从手持扫桌或随机练习出发，沿出杆方向用[正交投影](docs/PRODUCT_REQUIREMENTS.md)解释击球厚度，支持[实景 AR 和双人点球切组](docs/AR_DESIGN.md)。仅用于允许辅助的训练场景。

**Android 训练预览**　[试用说明](docs/TRAINING_PREVIEW.md) · [0.5.0 复验与已知限制](docs/tasks/CC-036.md) · [球房拍摄图解](docs/HALL_CAPTURE.md) · [识球校准](docs/CALIBRATION.md) · [更新日志](CHANGELOG.md) · [后续建议](docs/NEXT_STEPS.md)

**扫描开发**　[自动对齐与库鼻](docs/tasks/CC-048.md) · [近景跟随与退远复核](docs/tasks/CC-042.md) · [球位累积与防抖](docs/tasks/CC-035.md) · [单图框选最近桌](docs/tasks/CC-015.md) · [多图对照](docs/tasks/CC-008.md) · [我的球桌](docs/tasks/CC-017.md) · [实桌高模与扫描反馈设计](docs/TABLE_RECONSTRUCTION.md) · [任务索引](docs/tasks/CC-014.md)

**录像与分析**　[录制和导出](docs/TRAINING_PREVIEW.md#录一段再回看) · [电脑逐帧对照与 HDR 处理](docs/CAPTURE_REVIEW.md) · [颜色与花纹推断球号](docs/BALL_NUMBER_RECOGNITION.md) · [实拍分组核验](docs/FIELD_CHECKS.md) · [任务索引](docs/tasks/CC-036.md)

**逐球标注编辑器 · 电脑离线**　[启动与使用](docs/ANNOTATION_GUIDE.md) · [Windows 启动器](scripts/open_annotation.bat) · [选图、校圆与改组](docs/BALL_ANNOTATION.md) · [工作台示意](docs/figures/ball-annotation.svg) · [数据与训练设计](docs/BALL_ANNOTATION_DATA.md) · [任务索引](docs/tasks/CC-051.md)

**批量分享**　[操作步骤](docs/TRAINING_PREVIEW.md#分享采集包视频或截图) · [实施计划](docs/SHARING_PLAN.md) · [通用分享模块设计](docs/SHARING_DESIGN.md) · [验证与兼容性](docs/tasks/CC-050.md)

**球生欲 · 随机练习可选**　[16 球角色](docs/figures/ball-cast.svg) · [对话与烟迹分镜](docs/figures/ball-cast-beats.svg) · [动静表演设计](docs/BALL_CAST.md) · [任务索引](docs/tasks/CC-024.md)

进入「随机练习」即可点球换组、查看直进路线和出杆方向的等径瞄准示意。双指缩放，点「调整球位」纠错。点顶部局号可选八种练习示例，或输入数字并调整每组球数。第一次可选「半球切」，生成后查看 30° 切球的半球重叠。设置可换桌和切换极简黑、台呢绿。「视图 → 母球走位」可看定杆或自然滚动的碰后方向。绿线从假想球出发，碰库用剩余长度反射，红线提醒自落风险。点「视图 → 球生欲」开启角色，精瞄时自动收起。当前球路仅用于合成练习，见[几何依据](docs/TABLE_GEOMETRY.md)和[CC-005](docs/tasks/CC-005.md)。

点「扫描球桌」就会[自动对齐](docs/TRAINING_PREVIEW.md#边移动边核对球位)，无需框选或另开 AR。先让一张桌的四角和中袋入镜。青线估算球能碰到的库鼻，木框接缝仅供定位。保持球静止，向侧面缓慢走动。白弧表示单方向候选，金弧表示从多个方向看到了它。走近后丢失库边，只要还能认出同一颗球就继续标记。退远后再核对整桌。回到全桌视角点「定格核球」。有误可重扫，导入照片仍可单独纠错。

也可直接拍下静止全桌或选择一张照片。单桌画面满足预检条件时直接核对四角与球位。金线应为短边，点「标定」可改角。四角不稳时顺时针手标，再点「检查球位」。疑似多桌时可用「点选台布找四角」，点最近桌的空白台布，再确认亮区。可双指缩放、拖动、补球、改类别、撤销，逐组核对数量，通过「找问题」选中待定或冲突的球。确认后可切换球组。所有实拍球局仍需人工核对，未开启实拍推荐与移动瞄准。见[采集验证](docs/tasks/CC-006.md)。

在单桌球位核对页，相机定格可用「换角度补拍」，导入图可用「补一张照片」。保持球位不变，换个角度拍全四角。相机补拍默认按「连拍择一」，握稳手机，最多比较 3 帧，只加入 1 张。单拍或手标可从「补拍选项」选择。

需要自己标角时，在补拍或补图选项打开「先核对补图四角」，调整后点「加入对照」。通过核对后点「查看多图对照」，在首图或平面图上比较候选。分区小图显示各区看清的方向数，平面图虚线提示复核位置。返回时保留手动调整，补图不会自动写入球局。

在「设置 → 我的球桌」添加手动参考、旋转预览、修改或撤回。定格核对后可选「记住这张桌」或「仅本次」。下次扫描时点右上角桌型，进入「我的球桌」选择当前版。「重扫本局」沿用手选尺寸，「换一张桌」解除选择，「重新建桌」保留原档。仍要核对四角和球位，[自动认桌](docs/tasks/CC-018.md)只做受控测试。

球桌详情可逐侧「校对袋肩」，在同一张毫米网格图上复核轮廓和改变量。手改的参数会锁定。换库或修袋后请停用旧参考并重新测量。[多视角补测](docs/tasks/CC-020.md)尚未接入手机取景。

在练习或已确认的定格球局中点「保存」，从「历史记录」继续使用。更改后可「另存」。仅保存球位和训练数据，不随球局保存原照片。数据仅在本机，卸载应用会丢失。见[历史约定](docs/tasks/CC-011.md)。

在取景页主动点「录像」。普通设置中「录制音频」「录制 AR 效果」默认都开，可分别关闭。原画独立保存，历史中可切换查看当时的 AR。有声录制需麦克风授权。重扫前先停录，切到后台会结束录制。

想复查跟踪，进「设置 → 开发者选项 → 全数据录像」，再点「录像」。可另选双声道与兼容后摄的深度。进「采集记录」整批或多选导出 ZIP，Android 10 起默认位置为 `Download/CueContour/Exports`。电脑复算请保留整包，详见[同步数据与批量导出](docs/RECORDING_DATA.md)。

点「分享本次导出」可勾选多个完成的包。也可从「历史记录」或「采集记录」右上角重新选择 ZIP、视频和截图。确认后在系统分享面板选择接收应用和好友。QQ、微信可接收的类型和件数以设备实测为准。

近景球距微调、球面读号、颜色推断和本局配色学习是可选试验，默认关闭。近景仍需要可跟随的球缘，无法靠惯性长时间推算。现场精度与真机延迟待测。

## 快速开始

使用 JDK 21（推荐，CI 选择 Temurin 21）、Android SDK 和 Python 3.9+。常规构建仅环境检查用到 Python。可选的离线校准另需 NumPy 和 OpenCV。可用 Android Studio 打开仓库根目录，或仅安装 [Android 命令行工具](https://developer.android.com/studio#command-tools)。无需全局 Gradle。

1. 将 `JAVA_HOME` 指向 JDK，`ANDROID_HOME` 指向 SDK，按需将 `platform-tools` 加到 PATH。也可用 Android Studio 自动生成本机 `local.properties`。环境变量与本地路径应一致，切勿提交本机配置。
2. 准备 `platforms;android-36`、`build-tools;35.0.0` 和 `platform-tools`。在已有 Command-line Tools 的 SDK 下可用下方脚本补齐。首次安装按提示阅读和接受所需许可。首次构建需联网访问 Gradle 分发及重定向地址、Google Maven、Maven Central 和插件仓库。
3. 在仓库根目录执行对应命令。仅想检查环境时省略 `--install-sdk`。

**Windows PowerShell**

```powershell
python scripts/check_env.py --install-sdk
.\gradlew.bat :core:test :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

**Linux、macOS 和云端**

```sh
python3 scripts/check_env.py --install-sdk
./gradlew :core:test :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

应用包输出到 `app/build/outputs/apk/debug/app-debug.apk`。单台已授权设备连接后可运行 `./gradlew :app:installDebug`，再从桌面打开 CueContour。Windows 使用 `.\gradlew.bat`。多设备选取、仪器测试与报告位置见[测试计划](docs/TEST_PLAN.md)。

## 工程约定

| 入口 | 用途 |
| --- | --- |
| [app](app/) | Kotlin、Jetpack Compose、Material 3、Navigation Compose，最低 Android 8.0（API 26），编译和目标 API 36 |
| [core](core/) | Kotlin/JVM 模型与纯接口。单独执行 `./gradlew :core:test`，无需启动设备 |
| [test-data](test-data/) | 可公开的合成样本与解释 |
| [版本目录](gradle/libs.versions.toml) · [Wrapper](gradle/wrapper/gradle-wrapper.properties) | 固定插件、依赖与 Gradle 分发版本。按 [AGP](https://developer.android.com/build/releases/agp-8-13-0-release-notes)、[Kotlin](https://kotlinlang.org/docs/gradle-configure-project.html) 和 [Gradle](https://docs.gradle.org/current/userguide/compatibility.html) 兼容表联合核对升级 |
| [环境检查](scripts/check_env.py) · [Android CI](.github/workflows/android.yml) | 校验 Wrapper JAR、JDK 和 SDK。面向 main 的 PR、main 推送和手动运行触发验证，仅手动运行保留 7 天 Debug APK |
| [版本](VERSION) · [更新日志](CHANGELOG.md) | 主线版本与用户可见变化，均不代表发布状态 |

## 从仓库接续工作

先读 [AGENTS.md](AGENTS.md) 和[协作流程](docs/DEVELOPMENT_WORKFLOW.md)，再按任务编号进入[任务卡](docs/tasks/)。本地与云端默认在 `main` 串行开发，确需隔离时才按功能模块建分支。

产品范围见[产品需求](docs/PRODUCT_REQUIREMENTS.md)，模块边界见[架构](docs/ARCHITECTURE.md)，后续优先级见[路线图](docs/ROADMAP.md)。公开仓库不依赖个人工具或私有服务。
