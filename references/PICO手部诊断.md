# PICO Space Pro 手势识别与手模型卡住、瞬移

[返回专题索引](实战索引.md) · [原有项目记录](VR-MR开发经验.md) · [接入示例与回放结果](../examples/pico-hand/README.md) · [匿名计时工具](../scripts/hand_report.py)

**玩家现象（2026-12-24，PICO Space Pro / PICO Spatial SDK，具体构建待补）**　做手势时场景内的手模型有时卡住，随后瞬移。尚不清楚其他物体是否同卡。低频检测与遮挡都只是候选，还需检查回调阻塞、整手被单点否决、动画覆盖、空间变化与应用长帧。以下 API 按 6.3.4 核对，不假定用户所用版本或检测频率。

**两指伸直却显示中指弯曲**　先做[伸直、真弯、前后互换](#xr-139)，再[分辨位置、旋转、手势与手模](#xr-140)。[应用侧处理](#xr-141)只影响中指相关判断。[系统算法与可改范围](#xr-142)另列。

## 第一轮只加观测，不先调滤波

在独立测试构建里，同一画面留四个参照。A 是由应用单调时钟驱动的匀速指针，B 是按原始掌根更新的小球，C 是食指尖原始点，D 是最终蒙皮手。B、C 和 D 用同一次空间换算。原始点无有效数据就变成空心提示或隐藏，不能跳到原点。另用一盏状态灯显示“可确认、保持、未知、已取消”。只保留匿名时差与计数。

| 第一处异常 | 优先区分 | 反证或下一步 |
| --- | --- | --- |
| A、B、C、D 一起停 | 应用更新、主线程阻塞、GPU 或合成迟交 | 看应用回调间隔与运行时。头动平滑也可能是合成器重投影 |
| A 匀速，B、C 同时阶梯移动 | 数据到达稀疏、队列、只在固定物理步刷新 | 分开数到达、主线程读取和骨架写入，不能直接叫传感器掉帧 |
| B 连续，C 突跳，D 整手定住 | 局部关节异常触发整帧退出 | 只屏蔽一枚非任务指尖，掌腕和其他手指应继续 |
| B、C 连续，D 卡住 | 蒙皮目标、姿态覆盖、脏标记、主线程写入 | 用纯合成旋转绕过追踪，比较动画前后 |
| D 连续，握物或光标独跳 | 交互点、所有权、错误发令或物理更新 | 对照原始捏合、持有者、实体和计分 |
| 仅恢复时跳远或抛出物体 | 跨缺口测速、旧空间、旧目标或过期队列 | 复位差分与预测，恢复不能发出补偿性命令 |

先在均匀照明下把单手放在自然可见区，依次静止、慢移、匀速横移、急停、反向、侧手、捏合保持、明确张开再捏。然后分别改变一个条件：手挡手、手出视野、近处物体遮挡、背景明暗、渲染负载、系统失焦。左右手互换。不要用控制端发出的 release 代替遮挡，旧模拟案例见 [XR-08](VR-MR开发经验.md#xr-08)。

**验收优先级**　先禁止误触发、误抛和旧目标复活，再比较可见冻结、重获跳距、到可操作的等待、贴手误差和急停过冲。必须同时记隐藏时长、漏抓、明确松手延迟和整场帧时，防止靠长时间藏手、强平滑或一直锁住道具换取表面流畅。

> 2026-12-24 查阅。外部资料说明机制与适用范围。以下对照是建议实验，未在本仓库进行头显实测。

<a id="xr-127"></a>

### XR-127 手看起来像低帧率，怎么知道慢在哪一层

以同一单调时钟记到达回调、发布快照、场景取走、写最终骨架和应用帧。分别统计每秒到达包数、每手有效包数、不同源序号数、消费数、骨架写入数和对应间隔 p50/p95/max。逐帧轮询 latestData 只是在读最新值。回调序号只能证明收到一次交付，不能证明相机曝光或推理了一次。

遇到手模型掉帧、卡住再瞬移，先看本节前的四点对照。将同一帧的最后取出、最后接受和当前显示目标来源分开记录，另记是否写入骨架。异常包可以已取出却被拒绝，保持时也可能仍显示更早的目标。见[计时示例](../examples/pico-hand/README.md)。

6.3.4 的 HandTrackingData 构造签名含 timestamp，公开属性表并未给出可直接依赖的取值与时钟约定。先核对实际包。如无可验证的源时间戳，用回调入口采样 elapsedRealtimeNanos，称作“到达间隔”和“到达后年龄”。静止时连续相同姿态不等于缺帧，移动时重复姿态也只是线索。不要把延迟到达的历史包算成新鲜测量。

依据　[PICO 6.3.4 · DataProvider](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking/-data-provider/index.html) · [PICO · 手部数据字段](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-tracking-data/index.html) · [Android · 单调时钟](https://developer.android.com/reference/android/os/SystemClock)

<a id="xr-128"></a>

### XR-128 回调持续到达，手却停一下再快速追上

onProvideData 在非主线程执行，不能在此直接改实体或组件。只做有界的必要字段复制与计时，完整发布一帧不可被覆盖的快照。主线程的视觉更新取最新可用快照，跳过中间过时姿态。用原子引用交换不可变包，或使用有明确读写所有权的缓冲。切勿让渲染读到新掌根配旧指尖。

视觉可丢旧帧，按下和松开不能只看最后一帧。按顺序在单一识别器上消费足够的可靠样本，把带会话、手别、目标版本、序号和时刻的边沿交给游戏线程。队列溢出或太旧时取消并要求重新确认，别在恢复帧补放指令。测慢消费者、日志洪峰和同一帧内的快速捏放。

依据　[PICO · 回调线程约束](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking/-data-provider/-data-listener/on-provide-data.html) · [PICO · 逐帧骨骼动画](https://developer.picoxr.com/document/spatial-sdk/procedural-skeletal-animation/)

<a id="xr-129"></a>

### XR-129 一枚指尖出错，整只手甚至另一只手都冻住

左右手、掌腕根、各指链和任务所需点分开判断。PICO 6.3.4 公开 HandJoint 给出 index、全局位置（米）和旋转，没有逐关节置信度字段可直接假设。检查缺手、非有限数、四元数模长、极端骨长变化和局部突跳，标作应用推断的可疑样本。可疑不等同于 SDK 漏检。

以右食指捏合为例，左手缺失不应提前退出整个更新。小指可疑只保留小指相对父骨的局部旋转，掌根与其他指链继续。食指尖异常时暂停依赖其几何的判定，不能补一枚虚拟点当强证据。分别注入全手无效、单指异常、仅转腕与真实快速张手，统计误拒。

试验要区分单手为空、单点无效、仍有坐标但估计偏离。后两种仅是应用侧故障注入方式。设备可能持续输出推断值，也可能没有缺失任何关节点。不能仅凭缺失与否判断遮挡。

依据　[PICO · 双手和 26 关节](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-tracking-provider/index.html) · [PICO · HandJoint](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-joint/index.html) · [PICO · 按名称读取关节](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-pose/index.html)

<a id="xr-130"></a>

### XR-130 原始腕球顺滑，手套某一帧突然回到绑定姿态

核对 SkeletonPoseComponent 是否在 findSkinnedMeshEntity() 找到的蒙皮实体上，按运行时名称与顺序建映射，换模型后失效旧映射。先禁用内置动画，用时钟驱动一根指骨周期转动，排除传感器。然后恢复内置动画，逐次比较动画写入前、后和最终画面。

按 PICO 文档在主线程调用骨架 API。叠加动画时试在 AnimationEvents.PostSystemUpdate 读取当帧结果，只覆盖要控制的通道，再批量写入。不要同帧让两套系统都写掌腕。记录写入次数与耗时，检查是否只在手势类别改变时才刷新。早期模拟证据在 [XR-24](VR-MR开发经验.md#xr-24)。

依据　[PICO · 蒙皮对象、批量写入与动画时机](https://developer.picoxr.com/document/spatial-sdk/procedural-skeletal-animation/) · [PICO · 工作线程限制](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking/-data-provider/-data-listener/on-provide-data.html)

<a id="xr-131"></a>

### XR-131 转腕或回中就甩飞，静止时手形却全对

追踪数据按当前 Stage 理解，进入 ECS 前解决空间转换。固定手模型根，依次测试仅平移、仅旋转、移动父节点和系统回中。若所有点随头重复偏移，查是否已经是 Stage 数据却又乘了一次头姿。核对米与模型单位、左右手轴向、绑定姿势与应用自己的缩放。

若目标要求局部骨变换，先将父子变换置于同一坐标，列向量约定下用父全局逆乘子全局，再按模型绑定轴做重定向。不要把全局关节平移逐级叠加。旋转插值取同半球并归一化，q 与 −q 表示同一方向。改变空间、模型或来源后重建差分，不跨空间滤波。

依据　[PICO · Stage 追踪坐标](https://developer.picoxr.com/document/spatial-sdk/instructions-on-data-provider/) · [PICO · 空间转换](https://developer.picoxr.com/document/spatial-sdk/convert-coordinate-space/) · [PICO · 全局关节](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-joint/index.html)

<a id="xr-132"></a>

### XR-132 数据稳定但比渲染稀疏，掌根匀速移动出现台阶

先固定同一输入序列比三组：直接保持最新值、延后小段时间在有效样本间插值、仅对显示掌根短时外推。插值要真实缓冲前后两点，会增加延迟。外推只用同一连续时段的可信速度，按样本间隔、绝对时间、距离三者限幅。采样已预测或时间含义不明时，先跑零预测对照。

渲染每帧更新，识别只消费新的可靠测量。外推过期后停止，不沿上一速度一直飞。不要同时预测掌根、指尖、挂件各一次。对比匀速最大单帧位移、停手过冲、快速反向、触碰边缘和重获跳距。若跳变来自积压，先修 [XR-128](#xr-128)。

依据　[PICO · 数据入口](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking/-data-provider/index.html) · [Casiez 等 · 抖动与滞后权衡](https://gery.casiez.net/1euro/) · [Meta · 手部恢复设计](https://developers.meta.com/vr/design/hands-limitations-mitigations/)

<a id="xr-133"></a>

### XR-133 减少抖动后拖手，急停时手还在向前滑

分开量静止散布、慢速启程、匀速跟随、急停超越和反向恢复。先关掉叠加在关节、光标、抓取物上的多重平滑。一阶滤波按真实时间步计算系数，避免固定每帧 lerp 系数在不同帧率下改变手感。对 1€ Filter 先把 β 设为零，调整最小截止频率，观察静止与慢移。测试快速移动时逐步增大 β，对比跟随滞后和噪声。米和毫米的参数不能混用。

慢动偏移若一直积累，检查先扣死区再平滑造成的偏置。外推与平滑分别开关，同时比较错位和抖动。对精细触碰、写字和格挡，记录第一次可见响应及实际接触时刻，预测不能改变碰撞与命中资格。

Warburton 等用高速摄影对齐真实和虚拟控制器，发现起动段和预测已生效的运动段有不同的延迟。这个实验支持把动作分段测量。研究对象为其他设备的控制器，不能直接拿来估算 PICO 裸手延迟。

依据　[1€ Filter · 作者调参建议](https://gery.casiez.net/1euro/) · [Meta · 手部输入限制](https://developers.meta.com/vr/design/hands-limitations-mitigations/) · [Warburton 等 · 动作分段测量](https://link.springer.com/article/10.3758/s13428-022-01983-5)

<a id="xr-134"></a>

### XR-134 短暂遮挡后手从旧位置冲到新位置，还把道具甩出去

从最后可信时刻计算丢失年龄。短缺口允许保留局部指姿，显示可有限跟随，手势层进入未知。超出视觉时限逐渐淡出或转弱提示，业务层按玩法安全取消或暂停，不能拿超时当张手。明确松开才可正常释放。丢失与重获之间的差不能用作抛掷速度或扫掠轨迹。

同手同空间小偏差可短暂向新姿态收敛。大偏差先隔离孤立尖峰，确认新位置后在不可见状态重定位再显现，不让可见手横穿桌面。确认远处重获后清除旧抓取、速度和扫掠起点，不能由淡出时长决定是否取消。换手、重置和目标失效时同样阻止旧指令。测最慢恢复和隐藏时间，不能让手一直消失。

2026-12-24 合成反例。30 Hz 输入漏两次，最近可靠掌根到下一次交付相差 100 ms，移动 80 mm。90 Hz 显示、7 ms 跟随、零预测时，单帧最大修正 63.64 mm。只在恢复期限制速度与单帧位移后为 13.33 mm，代价是回到 3 mm 误差内从 22.22 ms 变为 55.56 ms。两组不透明度一致。它改善了这条轨迹的跳距，无法消除缺数据期间的停顿，也不能证明真机根因。测试另覆盖追赶中明确松手、阻止新抓和持续追不上的回退。见[回放与边界](../examples/pico-hand/README.md)。

依据　[Meta · 丢失与重获](https://developers.meta.com/vr/design/hands-limitations-mitigations/) · [PICO · 左右手可空](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-tracking-data/index.html)

<a id="xr-135"></a>

### XR-135 捏合值在临界点反复跳，同一动作触发多次

HandPinch 可空，isReady 是捏合数据是否就绪，pinchValue 是 0 到 1 的强度。不要把 null、未就绪、任务所需关节点缺失或重复读取视为零。用可靠张开重新武装，进入握合和退出使用不同门槛。按实际时间验证候选，持续确认需有新可靠样本支持，回调长间断要中断累计。

记录每种竞争动作的首次响应、漏发、误发、连发和误保持。比较系统信号、几何和联合路径，在轻捏、握拳、并指、手指交叉、双手遮挡和松开重捏时分别验。用掌宽归一化几何时只用稳定有效尺度，不在每次侧手时跳换比例。不要把来自同一骨架的量当成独立投票。

依据　[PICO · 就绪和强度](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-pinch/index.html) · [PICO · 可空字段](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-tracking-data/index.html) · [Meta · 手势可用性](https://developers.meta.com/vr/design/hands-limitations-mitigations/)

<a id="xr-136"></a>

### XR-136 重获时仍捏着，旧动作被重复确认或道具掉下去

区分“已持有”和“可开始新动作”。短失效只冻结开始资格，原持有者、物品与动作代次都相同才允许接续。恢复闭合不生成按下。丢失过久时显式取消并清空速度，直到可靠张开后再允许下一次确认。已删除或换主的物体不能因旧快照重新关联。

依次测空手闭合进入、持有后关节点缺失、闭合恢复、明确张开、再捏、长失效后闭合恢复、长按切后台。分别数 press、release、cancel、实际命中和所有权变化。若设计依赖松手投掷，恢复后样本不足时只安全放置，不重放缺口前速度。

依据　[Meta · 恢复时避免黏住与重复动作](https://developers.meta.com/vr/design/hands-limitations-mitigations/) · [PICO · 启停与数据状态](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking/-data-provider/index.html)

<a id="xr-137"></a>

### XR-137 正面亮处顺，侧手、交叉或靠近身体时失效

保留固定的轻量场景，分手别比较手掌正对、侧转、单手挡另一只、部分移出视野、深浅背景与正常可用的不同照明。每组用同样的张开、轻捏、保持、松开。再保持环境不变只增加渲染负载。记录整手缺失、局部几何异常、数据未就绪、队列年龄和帧时各自的分母。

环境相关且应用帧稳时，先把高频动作移回易追踪范围，给可恢复提示、间接输入或手柄替代。若相同手势在任何环境都随大场景变差，先查调度与骨架耗时。Meta 的相机限制仅用于提出对照，不据此宣称 PICO 某个光照阈值或盲区。

依据　[Meta · 遮挡与环境假设](https://developers.meta.com/vr/documentation/unity/unity-handtracking-troubleshooting-limitations/) · [PICO · 空间手部追踪](https://developer.picoxr.com/zh/document/spatial-sdk/hand-tracking/)

<a id="xr-138"></a>

### XR-138 退出再进后手迟钝，或第一帧突然抓住东西

核对 Full Space、运行时手部权限、supportState、state、start 结果和第一包有效数据。PICO 的 dataFlow 无回放。不要一边把 latestData 当新样本，一边又用 listener 和 Flow 对同一次更新发令。按文档 start 与 stop 配对，包括曾返回 PENDING 的启动。

记录订阅代次。退出时取消订阅，重置两手资格、平滑、队列和持有关系，旧回调只允许被丢弃。把恢复时已经闭手作为单独反例，等明确打开后再允许新抓。测拒绝授权、退后台、快速重进、重载模型以及单手先返回。

依据　[PICO 6.3.4 · 生命周期与热流](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking/-data-provider/index.html) · [PICO · 空间与权限](https://developer.picoxr.com/zh/document/spatial-sdk/hand-tracking/) · [PICO · 手部提供方](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-tracking-provider/index.html)

<a id="xr-139"></a>

### XR-139 食指和中指都伸直，前后重叠时中指却被判弯曲

2026-12-24 收到 PICO Space Pro / PICO Spatial SDK 的反馈。玩家报告当时两指均伸直，沿视线方向食指在前、中指在后，看到中指被识别为弯曲。尚缺同步关节与画面对照。还不知道错误最先出现在 SDK 关节位置、旋转、应用手势标签还是最后画面。这个现象可在每帧都有新数据时发生，和 [XR-127](#xr-127) 的交付稀疏分开测。

同一组可见线索可能同时允许“中指藏在后面”和“中指弯向掌心”等多种解。若系统输出其中一套三维骨架，隐藏点也可能连续、有坐标而且骨长合理。Ye 与 Kim 的深度图研究讨论了这种多解性。Meta 另有估计未见部分的说明。两者都不能证明 PICO 使用哪种网络、历史帧或哪条手形先验。玩家眼前重叠也不代表所有跟踪摄像头都被挡住。

保持手形不变，缓慢转腕做“分开 → 食指在前重叠 → 分开”，另测中指在前、真弯中指、重叠中弯曲后仍保持、只动头不动手。左右手分别记误弯次数/伸直试次、误判持续时间、主动弯指漏判/真实弯指试次，以及分开到能操作的等待。保持相同照明和场景负载。

依据　[Ye 与 Kim · 自遮挡与多解](https://www.ecva.net/papers/eccv_2018/papers_ECCV/html/Qi_Ye_Occlusion-aware_Hand_Pose_ECCV_2018_paper.php) · [Meta · 部分关节不可见时的估计](https://developers.meta.com/vr/design/hands-limitations-mitigations/) · [PICO · 双手位姿](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-tracking-provider/index.html)

<a id="xr-140"></a>

### XR-140 区分原始中指弯曲、旋转错误、手势误判和手模映射错误

测试层同时显示同一交付序号的四项。第一项把中指 PROXIMAL、INTERMEDIATE、DISTAL、TIP 依次连线。第二项显示各关节局部轴。第三项显示识别标签与触发边沿。第四项显示最后的蒙皮手。另以食指同名关节作对照。只看角度曲线或抓取结果无法判断错误发生在哪一层。

沿根到尖取三段向量，用 atan2(叉积长度, 点积) 求相邻方向的转角，直线约为 0°。先排除关节点缺失、非有限值和零长骨段，核对长度与单位，再分别看近端、远端指间关节（PIP、DIP）。两角之和只表示链条偏折幅度，指根掌指关节（MCP）单独屈曲、外展、反向伸展与扭转要另验。整只手刚体旋转时，内部转角应稳定。

连线已弯，先在最小场景复现 SDK 输出并检查取点。线直但原始旋转不合，保留两者差异，别强行用一条轴反推完整朝向。两者正常而标签弯，查阈值、空间与状态残留。原始证据和标签都对而手模弯，查名称、父子、绑定轴和动画覆盖。用[单指校准与批量写入](../examples/pico-hand/README.md)隔离。

依据　[PICO · 关节字段](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-joint/index.html) · [PICO · 关节名称](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-joint/-index/index.html) · [PICO · 蒙皮与动画时序](https://developer.picoxr.com/document/spatial-sdk/procedural-skeletal-animation/)

<a id="xr-141"></a>

### XR-141 遮挡时怎样保住手形，又不把真的弯指改成伸直

只对需要中指的任务启用重叠风险检查。把可信的同刻观察点与两个指链放在同一空间，比较中指上多条视线与更靠前的食指骨段的横向距离。指根到 PIP 的中点也要检查。错误弯下去的指尖可能已经移出遮挡区，只比指尖会漏判。进入和退出用不同距离。头部中心只是代理视点，视点不同步、手朝镜头或两指交叉都可能误报。

有风险时把依赖中指的判断标为未知，不能自动把“双指”变成“单指”，也不凭它触发或松开。显示只短暂保留中指相对父骨的可信旋转，超时回到经校准的自然姿态。掌根、其他手指和不依赖中指的捏合继续。清晰区连续新样本确认后允许接续，真弯也必须能恢复。正常屈伸跨过识别阈值时，视觉连续写入。

[回放](../tests/PicoMiddleReplay.java)在 54 组合成试验的 648 个重叠样本中，向 540 个注入了等骨长的错误弯曲。648 个均被标为未知，未放行弯指，也没有确认伸直。这会延后对真实弯指的判断，不能推算设备误判率。若玩法需要重叠期间分辨两指，优先改成可区分的动作、提供等价操作或保留当前可逆选择，不让玩家一直张手等待。

依据　[PICO · HandJoint](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-joint/index.html) · [手部姿态估计研究](https://www.ecva.net/papers/eccv_2018/papers_ECCV/html/Qi_Ye_Occlusion-aware_Hand_Pose_ECCV_2018_paper.php) · [Meta · 手势设计](https://developers.meta.com/vr/design/hands-gesture-design/)

<a id="xr-142"></a>

### XR-142 能修改系统手追算法吗，如何划清应用可控制的范围

按 2026-12-24 查到的 PICO Spatial SDK 6.3.4 公共接口，HandTrackingProvider 提供每手 26 个关节的位姿，HandJoint 公开索引、米制全局位置和四元数旋转。未查到这些接口暴露每关节的实测或推断标志、置信度或替换设备端手追估计器的入口。系统捏合是否就绪不能证明中指可见。升级后重新查原文与实际依赖。

PICO 的公开仓库提供示例工程。在查阅范围内未发现 Space Pro 系统手部估计器的官方源码、权重或可替换接口。应用可在取得数据后增加质量判断、手势状态机、模型重定向和回退。保留原始输出的独立对照。若关闭所有修正后原始手骨仍误弯，记录系统与 SDK 构建、视角、正反例和匿名计数，再决定是否反馈。

依据　[PICO · HandTrackingProvider](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-tracking-provider/index.html) · [PICO · HandJoint](https://developer.picoxr.com/spatial-api/6.3.4/trackingpack/tracking/com.pico.spatial.tracking.hand/-hand-joint/index.html) · [官方代码仓库](https://github.com/Pico-Developer) · [Spatial 示例范围](https://github.com/Pico-Developer/PICO-Spatial-SDK-Samples/blob/main/README_zh.md)
