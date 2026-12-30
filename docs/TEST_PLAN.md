# 测试与验收

## 初始化检查

在仓库根目录执行。Windows PowerShell 将 `./gradlew` 换为 `.\gradlew.bat`，`python3` 可换为 `python`。

```sh
python3 scripts/check_env.py
./gradlew :core:test :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
```

| 检查 | 通过条件 | 反例或限制 |
| --- | --- | --- |
| 环境 | JDK、Wrapper JAR 校验与指定 SDK 文件齐全 | SDK 缺件时退出非零。安装工具返回成功仍应核对文件 |
| [核心单测](../core/src/test/kotlin/io/github/dugege007/cuecontour/core/CoreContractTest.kt) | 从[合成夹具](../test-data/README.md)读取球 ID、类别、毫米位置。纠正未知类别后能创建确认球局 | 缺袋、非法球径、非有限坐标、错误帧长度、置信度越界、重复标识或母球、越界球心均需拒绝 |
| Android 工程 | Lint 无错误。应用与仪器测试 Debug APK 均能打包。核对启动入口、版本与相机权限 | 记录警告并判断影响。打包测试 APK 不等于执行仪器测试 |
| [导航仪器测试](../app/src/androidTest/java/io/github/dugege007/cuecontour/NavigationTest.kt) | 六个入口均有对应标题和未实现提示，可返回首页。重建后仍保留分析说明，系统返回能回到首页 | 需要模拟器或获准测试的真机。无设备时单独标未执行 |
| 人工检查 | 小屏可滚动、系统栏不遮挡内容、应用启动不索取相机权限。说明页不渲染虚构训练结果 | 补充不同字体缩放与屏幕尺寸的检查，记录数据来源 |

### 安装与运行

用 `adb devices -l` 核对目标。只有一台且获准测试时，可运行 `./gradlew :app:connectedDebugAndroidTest`。该任务会管理测试安装与清理。多设备或想保留调试包时，指定序列号执行如下命令，把 `SERIAL` 替换为目标设备。先确认没有需要保留的同包名应用或签名冲突。

```sh
adb -s SERIAL install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s SERIAL install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s SERIAL shell am instrument -w io.github.dugege007.cuecontour.test/androidx.test.runner.AndroidJUnitRunner
adb -s SERIAL shell am start -W -n io.github.dugege007.cuecontour/.MainActivity
```

核对仪器输出的测试数、失败栈和最终 `OK`，再检查启动状态与可见首页。仅凭 ADB 进程退出码不能判断仪器测试通过。安装失败时保留原应用与数据。

JVM 测试报告位于 `core/build/reports/tests/test/index.html`，Lint 报告位于 `app/build/reports/lint-results-debug.html`。CI 运行静态检查、单元测试和两种 APK 构建，设备测试单列。提交时保留可公开的结果摘要，不提交带主机名与原始路径的报告。

## P0 起的回归设计

下列均为后续验收目标。具体精度门槛、样本量与测量方法应在对应任务开始前确认，不能用实现后的最佳个例倒推门槛。

- **手动球局**　编辑、撤回、重开后核对配置、位置、类别与球组。尺寸变化导致非法坐标时需反馈，不能静默改写。
- **直接路线**　直球 0° 对应 100%，30° 对应 50%。覆盖左右镜像、零向量、贴边、擦边、两段各自受阻及无解。检查合法目标与六袋组合、未清组禁推黑八、漏检不等于清台、评分与概率区分。
- **双视图**　同一方案上下图一致。切换目标、袋口或编辑球位后检查旧方案失效。改变手机姿态不得改变标准化重叠比例。
- **采集与标定**　核对权限拒绝、暂停恢复、姿态与帧方向、四点标定、球心高度、迟到帧、重扫、低端设备降级和无 AR 设备使用手动路径。
- **历史**　保存后重启读回，核对版本、桌面配置及已确认球局。无效记录需可诊断，原始记录应可保留。

## 真机与球房证据

按设备档位、光照、反光、遮挡、斜视角度和球局难度分层。区分开发样本与独立验证样本，固定版本和场景编号。合成、录制回放、模拟器、真机采集、人工纠正前后分别统计。失败样本和补扫均计入，不能只保留成功帧。

| 指标 | 建议测量方法 |
| --- | --- |
| 识别 | 建立人工复核真值和一对一匹配容差。按球类、袋口与桌边分别记录总数、正确、误报、漏检及整台完整率 |
| 球心误差 | 同一毫米坐标系下计算匹配球心到独立真值的距离，报告中位数、P95 和最大误差，漏检另计 |
| 切角误差 | 同一目标与袋口下对照参考几何，记录绝对角度误差和左右方向错误数 |
| 时间 | 分开记录开始采集到采集结束、到可确认结果及人工纠正耗时。注明实际分辨率、帧率、补扫次数，对照 3～10 秒采集目标 |
| 瞄准效果 | 固定球局、记录玩家水平和重复次数，比较有无辅助时的方向、打厚或打薄及实际进球结果。控制练习顺序影响 |

任务卡记录版本、输入来源、对照条件、预期、实际、失败原因与复测动作。真实图像、录像和设备识别信息留在受控环境，仓库只接收可公开的汇总或可复现的合成反例。
