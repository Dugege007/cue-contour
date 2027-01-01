# 电脑检查扫描录像

普通播放器可直接打开原片。要核对应用何时提交了标记、有没有匹配错帧或当前算法能否找回缺失的球，保留整包导出。全程在本机处理，生成的工作目录含原片和可选的声音，请勿放进公开仓库。

## 打开整包

用 Python 3.10 或更新版本，将 ffprobe 放入命令搜索路径。先把下载目录中的 ZIP 复制到电脑。下面的输出目录必须是新目录。

```sh
python -B scripts/review_capture.py input.zip --out review
```

打开 `review/index.html`，选择片段。使用支持逐帧回调和该视频编码的浏览器。原片只读，页面本身不联网。可切换声音，默认静音播放。先检查画面上的库鼻、球缘和号码，再看报告。

- **按源帧看 AR** 只使用存在匹配底图、绘制事件及图元的帧。录制相关状态来自应用提交，屏幕真正出光时间未知。普通录像没有开发诊断也可显示有效图元。
- **逐条显示事件** 显示应用提交与撤画的先后及相对时间，不能配对到底图的显示记录保持空白。仅原片模式没有此功能。
- `report.json` 区分视频样本、有曝光对应的样本、提交、可重绘、无视频和无标记帧。检查采集时间异常、陀螺仪缺口和编码残差。延迟仅为未校准的应用内差值。每片 `timeline.csv` 从 0 编号，播放器从 1 计数。
- 拒绝重复目录、未知主版本、越界路径、修改过的文件、无效图元、错误的帧顺序或超出容器量化误差的时间戳。失败时保留来源，放弃未完成的结果目录。摘要仅用于完整性检查。

## 用当前算法复算

自行构建时运行 `./gradlew :core:replayJar`，Windows 使用 `.\gradlew.bat :core:replayJar`。使用自己构建或已核对来源的工具，不能执行待检包里的程序。另需 Java 17 或更新版本和带 ffprobe 的 FFmpeg 6 或更新版本，HDR 还需要 zscale 与 tonemap。

```sh
python -B scripts/review_capture.py input.zip --out compare --rerun core/build/libs/cue-replay.jar --imu --numbers
python -B scripts/review_capture.py original.mp4 --movie --out visual --rerun core/build/libs/cue-replay.jar --profile STUDY
```

1. 每条原片从空会话开始解码，保留变帧率并再次核对真正送入复算器的时间。不会读取当年识别出来的球或台面姿态作初值。显式 `--movie` 会复制一份原片，不能据此恢复当时是否显示过 AR。未记录尺寸时按 STUDY 假设，另可指定 HUACAI。HLG、PQ 在此诊断流程中使用固定 Mobius 转至 BT.709，见报告的 `transfer` 和 `toSdr`，需与手机实际色调映射分别计分。
2. 重算默认只用视觉和可映射的原始内参。加 `--imu` 时，只有未发现错时的同源后摄、已知方向及时间有交集才尝试陀螺仪与重力。时序有问题整片回到纯视觉，有缺口的区间不积分。核对 `motion`、`gyroFrames`、`gravityFrames` 与 `lensFrames`。即使实际用到数据，仍需独立硬件同步测试。
3. 可关掉局部跟随用 `--whole-only` 生成对照，或单独用 `--refine` 试验近景球距。加 `--numbers` 对当前有可信轨迹的球做 [A 至 D 四组](BALL_NUMBER_RECOGNITION.md) 顺序计算，诊断值在 `rerun.jsonl`，不会把新的球号叠在当时提交的图上。电脑同步检查全部窗口，原片已压缩，开录前历史、手机任务调度与丢帧无法完整复现。
4. 在同一解码帧切换原画、现场与重算，可左右并排。若 `rawOnly` 为真，左侧为原片，现场覆盖未知。差异表 `difference.csv` 按样本计数，仅对双方球心互为唯一并在较小半径以内的点报告原分析像素差，未配对数量单列。未匹配、漏检和误检必须单独核对，数字相同不能证明准确。
5. 留存工具 SHA、台型、试验开关、原始包和工作目录。不同开关分别用新目录，禁止事后用未来帧改写现场提交。新的现场试拍按 [CC-043](tasks/CC-043.md) 分开开发与验收。
