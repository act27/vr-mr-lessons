# PICO 手部输入与手模型连续性示例

[先看四点诊断](../../references/PICO手部诊断.md) · [回放测试](../../tests/HandReplay.java) · [PICO 发布包测试](../../tests/Pico634Replay.java) · [计时分析](../../scripts/hand_report.py) · [食指挡住中指的专项处理](overlap.md)

这是一份包含 Java 核心与 Kotlin 接入层的参考实现。先仅接计时，再逐个启用改动。2026-12-24 在桌面 JVM 编译独立核心，并用 PICO Spatial SDK 6.3.4 发布包的真实类型注入合成数据。**未连接用户游戏、PICO OS 运行时或头显。** 不能据此判定哪台头显的实际追踪频率或宣称已修复真机卡顿。

## 先跑什么

在项目根目录，Python 3.10+ 可以直接查看故障注入结果。

```sh
python -B scripts/hand_report.py --demo
python -B scripts/hand_report.py hand.csv --json
```

有 JDK 17 时，以下 PowerShell 命令将测试类编译到独立临时目录。核心不依赖 PICO 或 Android。

```powershell
$out = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
$src = Get-ChildItem -LiteralPath examples/pico-hand/src/hands -Filter *.java
javac --release 8 -encoding UTF-8 -d $out $src.FullName tests/HandReplay.java
if ($LASTEXITCODE -eq 0) { java -cp $out HandReplay }
```

[官方依赖配置](https://developer.picoxr.com/document/spatial-sdk/project-structure-and-dependency-configuration/)中采用 6.3.4 BOM。示例核心在 `src/hands`，PICO 专用代码在 `pico634/hands`。在测试分支引入两目录下的 Java 源文件及需要的 Kotlin 适配器，保持 `package hands`。不用给游戏增加测试类。独立验证可令环境变量 `PICO634_CP` 指向该版本 tracking、foundation、core AAR 各自的 classes.jar 和 Kotlin stdlib 2.0.0 JAR 组成的类路径，Windows 用分号分隔。仓库不分发这些第三方文件。

```powershell
$adapter = Get-ChildItem -LiteralPath examples/pico-hand/pico634/hands -Filter *.java
$cp = "$out;$env:PICO634_CP"
javac --release 8 -encoding UTF-8 -cp $cp -d $out $adapter.FullName tests/Pico634Replay.java tests/PicoMiddleReplay.java tests/HandContinuityReplay.java
if ($LASTEXITCODE -eq 0) { java -cp $cp Pico634Replay }
if ($LASTEXITCODE -eq 0) { java -cp $cp HandContinuityReplay }
if ($LASTEXITCODE -eq 0) { java -cp $cp PicoMiddleReplay }
```

可选 Kotlin 2.0.0 验证和离线手册生成。依次完成前两段编译后，继续使用相同的 $out 和 $cp。给生成器的类路径只放可信的本地文件。离线页包含所有编号经验及合成曲线，不含设备数据、SDK 或外部脚本。输出须使用新文件名。

```powershell
$ksrc = Get-ChildItem -LiteralPath examples/pico-hand/pico634/hands -Filter *.kt
$kout = Join-Path $out 'kotlin'
kotlinc -jvm-target 1.8 -no-stdlib -no-reflect -classpath $cp -d $kout $ksrc.FullName tests/PicoSkinReplay.kt
if ($LASTEXITCODE -eq 0) { java -cp "$kout;$cp" hands.PicoSkinReplayKt }
# 以下仅需两段 Java 编译完成。重跑两套回放，通过后才生成离线页。
python -B scripts/build_handbook.py --classpath $cp (Join-Path $out 'handbook.html')
```

## 哪一段解决哪类问题

| 现象 | 先试 | 不应改变的部分 |
| --- | --- | --- |
| 不知道整场还是手在停 | 只接 [HandTrace](src/hands/HandTrace.java)，保留旧显示 | 游戏规则和画质 |
| 数据新、取到却很旧 | [PicoHandInput](pico634/hands/PicoHandInput.java) → [HandInbox](src/hands/HandInbox.java) | 合理时限内的按下和松开边沿 |
| 掌根位置几乎不变，转腕却让手模跳动 | [PalmOrientation](src/hands/PalmOrientation.java) 单独比较掌心转角与滞后 | 真实旋转、投掷、瞄准和碰撞 |
| 一个手指异常就整手冻结 | [LocalRotations](src/hands/LocalRotations.java) 分骨保留和回落 | 其他手指、另一只手和掌根 |
| 食指遮挡后中指被判弯曲 | [原始关节、标签与模型分流](overlap.md) → [PicoMiddleGuard](pico634/hands/PicoMiddleGuard.java) | 与中指无关的操作和正常清晰屈伸 |
| 关节位置正确，最终手形错误 | [PicoFingerRig](pico634/hands/PicoFingerRig.java) → [PicoFingerSink](pico634/hands/PicoFingerSink.kt) → [PicoSkinWriter](pico634/hands/PicoSkinWriter.kt) | 未控制的动画通道和原骨长 |
| 掌根匀速移动有阶梯 | [PalmPresentation](src/hands/PalmPresentation.java) 先零预测，后试受限预测 | 真实碰撞、发令、投掷速度 |
| 误抓、误松、重获重复触发 | [PicoPinchEvidence](pico634/hands/PicoPinchEvidence.java) → [PinchGate](src/hands/PinchGate.java) | 模型继续按帧显示 |
| 缺包、过期、切场景互相干扰 | [PicoHandDriver](pico634/hands/PicoHandDriver.java) 统一消费和超时 | 当前目标与持有权由游戏最终核验 |

### 接线顺序

1. Full Space 且手部权限可用后，由现有会话管理者持有 [HandTrackingProvider](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-tracking-provider/index.html)。同一提供方管理左右手，左右手各有一套 inbox、listener、driver、gate、palm、骨架和可选 trace。回中、换源、失焦或换模型时退出旧代次，解除监听，安全取消，由原负责人配对启停，避免同一提供方启动两次。
2. [onProvideData](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking/-data-provider/-data-listener/on-provide-data.html) 只复制原始字段，不直接修改实体。临时槽由 HandJoint.Index 定位，带每次交付的本地序号。缺失槽用 NaN 仅在私有数组表示。不要把它传回 SDK 的 Vector3。6.3.4 桌面构造测试中该类型拒绝 NaN。
3. 在一条场景主线程路径每帧调用一次 `driver.frame(allowPrediction)`，不管本帧是否收到手部数据。优先选择能在同一帧完成最终姿态写入的时机。若宿主的动画回调会停，超时与离场取消仍应由活跃的场景生命周期处理。不要在两个回调重复推进同一帧。
4. 在 `Sink.measured` 中只用实测包更新运动历史和可信骨骼目标，不渲染中间包。continuous 为假时清掉差分、投掷窗口与扫掠起点。首个恢复样本只建基准。该标志是保守的速度历史资格，不能用它决定是否显示整只手。 在 `Sink.interrupted` 中清空局部判断历史，不要把中断当成主动松开。
5. 在 `Sink.edge` 核验手别、焦点、当前手与目标是否可见、目标是否仍有效、所有权、动作版本和误触保护。PRESS 只能请求操作，RELEASE 也要另查是否有足够的连续速度证据，CANCEL 无冲量，绝不能走主动投掷。未获准的请求不产生伤害、得分或成功反馈。
6. 在 `Sink.draw` 每帧提交最新一次显示。opacity 为零时隐藏或使用经过实测的替代提示，重定位时绝不让旧碰撞体扫向新位置。透明材质可能引入额外渲染和排序成本，若选择直接隐藏，记录隐藏与重新出现的时长。模型显示不应反向驱动输入。

```kotlin
// 接线片段，参数、provider、sink 和生命周期由游戏提供。
val clock = PicoHandInput.Clock { android.os.SystemClock.elapsedRealtimeNanos() }
val inbox = HandInbox(queueCapacity)
val listener = PicoHandInput(isLeft, clock, inbox, traceOrNull)
val driver = PicoHandDriver(inbox, clock, evidence, mode, gate, palm,
    maxQueueNs, velocityGapNs, sink)
provider.addListener(listener)
// 场景线程每帧调用 driver.frame(allowPrediction)
// 退出时在该线程执行以下两行，旧 listener 不得重绑到新 inbox。
provider.removeListener(listener)
driver.retire()
```

### 模型必须按自己的骨架接入

[关节位置与旋转是全局量](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-joint/index.html)。stage 数组每关节七项为米制 xyz 与 xyzw，索引用 `PicoHandInput.offset(HandJoint.Index.PALM)` 等查询。确认实际模型采用掌心根还是手腕根，另做握点偏移和 [Stage 到实体的转换](https://developer.picoxr.com/document/spatial-sdk/convert-coordinate-space/)。PalmPresentation 仅处理掌根平移。转腕可单独试验 [PalmOrientation](src/hands/PalmOrientation.java)。可用[指骨重定向和蒙皮批量写入](overlap.md)处理手指。掌根旋转到模型的映射、绑定轴、握点偏移和网格材质仍要按实际资源校准。

- 构建时缓存运行时关节名称到模型的映射及绑定姿态。用掌根坐标轴、单指屈曲与握拳校正父子顺序、局部轴、左右手镜像与手模单位。骨长用绑定骨架或校准结果，不能把 26 个世界位置逐个塞进局部平移。
- 目标要求父骨局部旋转时，先把父子旋转换到相同基准，计算父旋转逆乘子旋转，再校正模型绑定轴。对有效的局部四元数调用 `LocalRotations.observe`。父子任一点不可信时跳过受影响项，同一新包不能反复刷新年龄。每帧用同一私有数组调用 `render`。它做同半球归一化线性插值，保留局部目标一段时间，超时向中性姿态回落。不会辨认未知的绑定轴或替代约束求解器。
- [最终蒙皮写入](https://developer.picoxr.com/document/spatial-sdk/procedural-skeletal-animation/)在主线程进行。以 `findSkinnedMeshEntity()` 的结果为目标，叠加内置动画时优先核对 `AnimationEvents.PostSystemUpdate`。同一帧只批量写一次当前目标通道，保留未控制通道。不要给绑定实体和每一根骨都重复加同一个掌根偏移。

## 捏合怎么标定

先取得同手在多个可信中立姿态的尺度中位数，例如食指与小指掌指关节间距。另量拇、食指末端两节各自从 distal 到 tip 的距离。三者均为米。弱光、侧手和遮挡不能重写基准。用张开、普通捏合、轻捏、自然握拳、指向和双手交叉分别建立正反例，预留不同参与者或不同轮次复核，避免反复调到仅能识别一段轨迹。

| PicoPinchEvidence 模式 | 可用条件与权衡 |
| --- | --- |
| SYSTEM | 只用掌根和 [HandPinch 的 isReady 与强度](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-pinch/index.html)。不检查指长，可能接受与几何冲突的状态 |
| GEOMETRY | 需掌根、拇食指尖及各自 distal。末节长度超出校准容差则未知。指距除以稳定手宽，低于闭合门槛确认闭合，高于张开门槛确认张开 |
| REQUIRE_BOTH | 两者缺一或明显相反就未知。一个处在中间带时只保持，不启动。会增加漏触或延迟松开风险，单测长时间处于中间带的情况 |

三种模式都要求可用掌根，本例只面向近手捏取。没有标定时先单独使用 PinchGate 处理系统信号，不要编造几何参数。模式在一次动作内固定。相同来源的信号并非独立传感器。局部骨长检查不能检测整只手同步偏移或一根手指整体平移。

驱动示例把离散状态编码为 0、0.5、1、NaN，给 PinchGate 的门槛应满足 `0 ≤ open < 0.5 < closed ≤ 1`。独立传入系统连续强度时改用该强度的标定值。张开后才允许第一次新抓。按下和松开确认时间为正时，至少要有两个可靠样本。30 Hz 等间隔输入下，12 ms 的确认设置可能要等约 33 ms 才有下一点，60 Hz 时约等 17 ms。候选期间遇到未知必须重新确认。失焦、换目标和重置由宿主取消旧业务关系。 中间带过久也会清除资格并安全取消。部分按压属于有效游戏输入时，应另设连续动作策略，避免因为保守的二值门槛中断正常交互。

## 不采集原始轨迹的计时方法

每只手、每次会话、每个短实验独立记录。用同一单调时钟创建 `HandTrace(startNs, capacity)`。容量按“回调次数 + 帧数 + 手势边沿数”留余量。先仅把 trace 接到原实现，避免更换算法后才开始测基线。

- **sample**　每次回调一次，即使该手为空。PicoHandInput 默认记录的 root_ok 与 tips_ok 只检查掌与拇食指尖位置是否存在且有限。ready 是系统捏合就绪，三者彼此独立。
- **相邻位置对照**　给 PicoHandInput 传入 trace 时，CSV 会增加 `palm_same,index_same,middle_same` 三列。它们逐一比较相邻两次交付的掌根、食指尖、中指尖全局 xyz。1 表示三个分量均相等，0 表示有变化，首次、任一点缺失或非样本行留空。关节点缺失时中断该点的比较。只在监听器内存中保留上一组坐标，CSV 不含坐标。关闭 trace 后不比较。手动调用原来的五参数 sample 仍可用下面的九列格式。
- **frame**　在每个应用帧的同一阶段、完成写入尝试后调用 `trace.frame(nowNs, palm, wrote, visible, stepMm)`。即使没有新交付或跳过写入也要记。wrote 是最终骨架写入是否成功，visible 是应用期望的可见状态。stepMm 是同一空间内相邻可见帧的最终掌根位移长度，没法比较时传 Float.NaN。它们无法证明合成器最终显示了什么。
- **edge**　在消费边沿时调用 `trace.edge(clock.nowNs(), seq, edge)`。按下和松开要能追溯到本段已交付的序号。无对应交付的超时取消用 −1。另外统计实际获准的业务结果。连续两帧相同序号可能完全正常。首次记录来源的年龄偏高时，联查排队、异常包隔离和显示保持。主线程的帧时刻可能晚于取包时刻，期间又到新包会让 older_than_latest 增加，不足以证明队列阻塞。
- **导出**　停止后调用 `finish()`，返回 false 说明缓冲溢出，此段作废。成功后在非渲染线程用 `writeCsv(writer)` 导出到获准的本地位置，Writer 由调用方关闭。正式包关闭探针，做开关对照。不要公开真实记录。所需上报结果限必要的匿名汇总。

**同一帧里的三个序号**　`Sink.draw` 的最后一个参数和新版 frame 的 `seq` 都指最后接受的掌根。CSV 另加 `processed_seq,display_seq,display_mode`。序号未知用 −1。JSON 的 `palm_path` 给出三种来源年龄及路径计数，`max_step_context.palm_path` 保留最大步幅当帧的具体编号。

| 观察位置 | 含义 | 220 ms 的异常包回放 |
| --- | --- | --- |
| processed_seq | 最后取出，包括被拒绝或整批过期。溢出时末包未知 | 22，距今 5 ms |
| seq | 最后通过掌根检查。通过不保证手势、指骨或业务操作获准 | 21，距今 10 ms |
| display_seq | 最近参与当前显示目标的交付。隐藏时未知，混合姿态没有唯一年龄 | 20，距今 20 ms |
| display_mode | FOLLOW 跟随、PREDICT 预测、CATCH_UP 追赶、HOLD 保持、FADE 淡出、HIDDEN 隐藏 | HOLD，仍停在旧目标 |

用 `java -cp $cp Pico634Replay --path-trace` 复现这段合成输入。显示目标与骨架写入、实际可见性分别记录。手指单独保持或回落时，掌根来源不能代表每根手指。

旧接线 `trace.frame(nowNs, usedSeq, wrote, visible, stepMm)` 仍可生成下面的九列格式，也支持带相邻位置对照的旧记录。旧数据只按调用者填写的来源统计，无法还原上述三条路径。同一段只用一种 frame 接口。

```csv
time_ns,event,seq,root_ok,tips_ok,ready,wrote,visible,step_mm
0,sample,0,1,1,1,,,
11000000,frame,0,,,,1,1,
22000000,frame,0,,,,1,1,3.2
33000000,sample,1,1,0,0,,,
34000000,frame,1,,,,0,1,0
```

脚本按相对时刻排序。报告的 Hz 用各类首末事件间的间隔数除以时长。另列应用帧窗口内含首尾的最长间隔，防止最后一次断流被忽略。间隔与年龄按最近秩统计。跳距只算连续可见且有步幅的帧，必须一起看隐藏占比。相邻两次 frame 的时间戳不足以证明游戏画面是否在合成器内重复。

**定位卡住后的第一大步**　报告会对齐首次出现的最大可见步幅和此前的应用帧、骨架写入、记录来源。JSON 的 `max_step_context` 还给出是否沿用同一包，以及从上次写入后到当前帧的各类交付计数。同一时刻按先交付再处理帧统计。没有上次写入时相应字段为 null。它只定位可疑时间窗，快速挥手也可能是最大步幅。

运行 `--demo`，在 433.33 ms 看见 50 mm 跳变。与上一应用帧相隔 11.11 ms，与上一次写入相隔 111.11 ms，中间连续 9 帧没写。这段时间交付了 4 次，掌根可用 4 次、指尖可用 1 次。此例刻意让指尖缺失跳过整手写入。真机遇到相似记录，先查部分关节点缺失时提前返回的代码，再对照场景帧时和系统工具。

**回调快但位置不变**　看 `position_repeats` 的可比对数、完全重复对数、最长重复时长及结束时刻，另看最大步幅的显示目标来源（旧格式只知道记录来源）和它之前的重复时长。以 [SDK 合成探针](../../tests/Pico634Replay.java) 的 `--trace` 为例，每 10 ms 交付一次，掌根连续 30 ms 不变后跳了 40 mm，食指尖每次变化，中指尖因缺失一次只有 4 对可比。相同位置也可能是静止、量化或只转腕。极小噪声会打破相等，重复时长更不代表相机或识别帧率。对照主动慢移和静止两段，勿用重复标记阻断手势。

## 本次合成回放的结果与未解决取舍

以下数据只描述 [HandReplay](../../tests/HandReplay.java) 的已知轨迹。0.48 m/s 一维匀速平移、突停、反向。输入和渲染时钟理想且无传感器延迟。原始列直接保持最近样本。其余列使用 7 ms 跟随时间常数、2 mm 样本间噪声底、14 mm 最大预测位移、至少两段同向运动。仅改变最大预测时间。下表为 30 Hz 输入、90 Hz 渲染、同相位，单位 mm。

| 显示方案 | 匀速最大步幅 ↓ | 匀速平均绝对误差 ↓ | 停手最大越界 ↓ | 反向后 100 ms 内最大误差 ↓ |
| --- | ---: | ---: | ---: | ---: |
| 保持最近样本 | 16.00 | 5.25 | 0.00 | 10.67 |
| 平滑，零预测 | 12.84 | 6.64 | 0.00 | 10.80 |
| 预测上限 6 ms | 10.62 | 4.74 | 2.65 | 13.31 |
| 预测上限 12 ms | 8.47 | 2.97 | 5.36 | 16.03 |
| 预测上限 18 ms | 6.63 | 2.03 | 7.67 | 18.34 |

**对玩家意味着什么**　单纯平滑也能减小步幅，却可能更拖手。靠近细小按钮、精密拼装、快速反向和停手时，先对照无预测。普通挥动若更在意匀速台阶，再试小上限。测试接触瞬间关闭预测时是否发生回拉。不要只按匀速结果选最大档。

- 在静止点叠加 ±0.8 mm 交替噪声，交付序号逐包递增，零预测和 18 ms 预测上限的显示 RMS 都为 0.679 mm。同向每包移动 1 mm 也不触发预测。把输入换为 0.36 m/s 匀速运动，两档显示位置最大相差 5.8557 mm。故意把交付号写成 0、3、6 时差值为零，说明跳号会清空速度。早期记录中的 1.123 mm 本次未重建，不用于前后对比。
- 测试矩阵含 30、45、60 Hz 输入 × 72、90、120 Hz 显示 × 两种相位 × 四种预测上限，共 72 组。另测单帧大跳、确认远处恢复、单指异常、四元数符号、长时间缺失、连续按住与队列溢出。模拟突跳时先淡出再重定位会产生短时隐藏，真实玩家是否接受仍要测。
- [Pico634Replay](../../tests/Pico634Replay.java) 用 SDK 值类型检查关节乱序、同名关节冲突与恢复、少一关节、单手为空、就绪状态、快速捏放、过期队列和旧会话回调。另用三种比例的合成包检查异常骨长和冲突证据。能构造少点列表不说明设备一定这样表达遮挡。未执行系统追踪服务、真实动画回调、GPU 蒙皮或设备佩戴测试。
- [双指重叠专项回归](overlap.md)含 54 组正反例、78 对错位与分开对照、自然屈指、转腕和 Kotlin 集成检查。未知率、恢复等待和误发分列。

### 缺两次输入，恢复时怎样少跳一点

先只对[掌根显示](src/hands/PalmPresentation.java)做开关对照。默认七参数构造保留原有跟随行为。第八项可选 Recovery，四个参数依次是视为缺口的间隔、最大追赶速度、每帧最大位移和追赶时限。时间用秒，位置用米。下面是可复现反例，不能直接当成真机推荐值。

```java
PalmPresentation.Recovery limits = new PalmPresentation.Recovery(.050, 1.2, .015, .130);
PalmPresentation palm = new PalmPresentation(0, 0, .070, .055, .160, .007, .002, limits);
```

30 Hz 输入在 200 ms 最后一次可靠，跳过两次交付，300 ms 时恢复。掌根已移动 80 mm 后保持不动。两组均关闭预测，跟随时间常数 7 ms。统计从第一次重新得到有效输入的显示帧，到进入 3 mm 误差内所需的时间。

| 显示频率 | 原最大步幅 → 限速后 mm | 原耗时 → 限速后 ms | 两组最低不透明度 |
| --- | ---: | ---: | ---: |
| 72 Hz | 69.00 → 15.00 | 13.89 → 69.44 | 60.6% |
| 90 Hz | 63.64 → 13.33 | 22.22 → 55.56 | 65.7% |
| 120 Hz | 55.67 → 10.00 | 16.67 → 66.67 | 60.6% |

恢复限速只在发生缺口时生效。正常移动不套用每帧 15 mm 的上限。持续追不上的反例会退出追赶，淡出、重定位、重新显现。反向、旧速度丢弃、急停、小偏差、超时隐藏都要测。不能拿更低的不透明度换取指标。首个场景帧可能只有初始化，完全隐藏时不要统计跨越隐藏区间的跳距。

**远处重获不能带走旧道具**　示例在掌根偏移超过 160 mm 时先隔离一包，要求相邻两包在连续性时限内指向附近位置。确认后清空运动历史，旧抓取只发一次 CANCEL，新抓要先可靠张开。手模未消失时先淡出，已隐藏时可直接重新对齐。代价是远处重获可能多等一次交付。距离和超时均为实验值。

[Pico634Replay](../../tests/Pico634Replay.java) 对照 90、140、190 ms 缺口，10 和 300 mm 位移，张开或闭合，以及 55 和 110 ms 淡出，共 24 组。最后可靠交付在 200 ms，远处 340 ms 再现、350 ms 确认，两种淡出都在 350 ms 取消。近处 140 ms 缺口可保留持有或正常松开，190 ms 缺口在 380 ms 已超时。宿主仍需核验当前可见性、目标和持有权。

另测快速反向。实际位移 150 mm，即使上一帧的预测让显示差超过 160 mm，仍应保留持有，直至明确张开。[连续性压力回放](../../tests/HandContinuityReplay.java) 用固定随机种子生成 10 万个场景帧，包含停更、积压、队列溢出和异常跳点。四种淡出时长分别开关预测，逐帧核对事件、持有资格、接受序号和速度历史。它检查相同输入下的行为一致性，不能估算玩家实际误抓率。

[驱动层](pico634/hands/PicoHandDriver.java) 在追赶期间不允许新的捏合按下，原有持有仍可凭可靠张开松手，但不得用缺口前速度投掷。自定义中指动作要在宿主里同样检查 isCatchingUp、当前可见性和目标。交互层不要把视觉位置回写为实测位置。显示延迟造成碰撞错位时，宁可撤回限速或替换视觉反馈。

[HandReplay](../../tests/HandReplay.java) 还测显式无效、应用更新长帧和持续高速逃离上限。[Pico634Replay](../../tests/Pico634Replay.java) 验证追赶中松手、闭合不补抓、多包位移积累过大时先隔离动作。这些测试不覆盖应用主线程本身停顿时缺少的显示帧。

### 只转腕时，掌根几乎没动，指尖却跳了一截

掌根位移为零也要量相邻姿态夹角。对归一化四元数 q₁、q₂，角度用 `2 × acos(min(1, abs(dot(q₁, q₂))))`，结果是弧度。距转轴 r 的点仅因刚体旋转 θ 产生的位移为 `2r × sin(θ/2)`。先用掌心上的固定标记隔离刚体旋转，再看手指局部屈伸。计时文件的 step_mm 仅含平移，不能说明转腕流畅。

[转腕示例](src/hands/PalmOrientation.java) 用全局 xyzw 做最短弧球面插值，不外推旋转。可选参数依次为跟随时间常数（秒）、角速度上限（度/秒）、每帧转角上限（度）、大跳需下一包复核的门槛（度）、旧目标保留与复核间隔的上限（纳秒）。[Kotlin 联合测试](../../tests/PicoSkinReplay.kt) 展示同一条场景路径的接入。

```kotlin
// 每手独立的示例值，坐标在同一 Stage，时钟与平移相同。
val wrist = PalmOrientation(.007, 720.0, 10.0, 75.0, 125_000_000L)
val stageRotation = FloatArray(4)
val k = PicoHandInput.offset(HandJoint.Index.PALM) + 3
// 在 sample 中，仅在有实际测量时调用。还需检查自己的 PALM 否决位。
wrist.observe(packet.seq, packet.arrivalNs, packet.rootOk, packet.stage, k)
// 在 present 中，每帧调用一次。不可直接将 Stage 四元数赋给本地骨骼。
val usable = wrist.render(nowNs, palm.opacity() > 0, stageRotation)
// 在 breakHistory 中清掉待复核的突变。
wrist.interrupt()
```

render 返回 false 时不能把输出数组当成新姿态。没有可信掌心旋转时改用无需朝向的定位提示，平移与独立输入仍能继续。只有确实隐藏整手时才传入 visible=false，允许下次显现时直接对齐。回中与换源后重建。不要为保护中指暂停转腕，不能拿平滑后的掌根去计算指骨相对旋转。

[合成回放](../../tests/HandReplay.java) 固定掌根，30 Hz 输入漏两包后出现 60° 转角并保持，四元数正负号交替。直接采用新姿态一帧转 60°，距转轴 100 mm 的点移动 100 mm，立即对齐。开上述限制后实测如下。计时从恢复首个显示帧算起。

| 显示频率 | 最大单帧转角 | 半径 100 mm 处最大步幅 | 跟到 2° 内 |
| --- | ---: | ---: | ---: |
| 72 Hz | 10° | 17.43 mm | 69.44 ms |
| 90 Hz | 8° | 13.95 mm | 77.78 ms |
| 120 Hz | 6° | 10.47 mm | 75.00 ms |

与平移缺口限速不同，此转角限制在正常运动中也生效。高速运动可能出现积累滞后。residualDeg 只表示与已接受目标的夹角，不能替代真手误差。测试挥拍、转把、反向和指向。若持续跟不上或动作与画面脱节，停用这项限制或切换提示，勿让玩家靠等待完成瞄准。

### 上机前的否决条件

出现重复确认、主动松手长时间不生效、恢复自动抓取、物体被抛出、手穿越空间命中或明显隐藏增加时，先撤回引起退化的单项改动。分别比较冷启动、连续几局、左右手、坐姿和站姿。用 [真机验收记录](../../references/真机验收.md) 同时记玩家意图、任务成功、可见卡顿、手势延迟和热机帧时。未获许可不采集或外发任何原始手眼与房间数据。
