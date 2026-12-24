# OpenXR 1.1 帧循环、空间和输入

[返回专题索引](实战索引.md) · [原有项目记录](VR-MR开发经验.md)

适用于自行驱动 OpenXR 的应用或插件。引擎已经托管会话时，在其回调、插件与跟踪日志里查同样的状态，不从玩法脚本再启动第二套帧循环。下文的 API 契约以链接的 Khronos 手册为准，玩法处理均是建议。

> 2026-12-24 查阅。外部资料说明机制与适用范围。以下对照是建议实验，未在本仓库进行头显实测。

<a id="xr-71"></a>

### XR-71 打开系统菜单后还能看到游戏，却无法继续操作

按事件顺序记 READY、SYNCHRONIZED、VISIBLE、FOCUSED 与会话是否运行。READY 时按规范开始会话。VISIBLE 可能只有显示，没有输入焦点。非聚焦调用 xrSyncActions 会得到 XR_SESSION_NOT_FOCUSED，动作不活跃。把游戏暂停、输入资格和继续交帧拆开。

让玩家按住道具时进入系统界面，返回仍按住，再松开。按玩法选择接续持有或安全取消，不能把失焦直接解释为主动投掷。收到 STOPPING 退出帧循环并结束会话。另验 LOSS_PENDING 的销毁与重建，不复用旧句柄。

依据　[Khronos · 会话状态](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrSessionState.html) · [Khronos · 动作同步](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrSyncActions.html)

<a id="xr-72"></a>

### XR-72 不可见时省掉整个帧循环，恢复后卡死

对运行中、正常成功的帧保留 xrWaitFrame → xrBeginFrame → xrEndFrame。shouldRender 为假时可跳过取得图像和重型绘制，提交零层。不要在 begin 之后因跟踪无效直接返回，漏掉正常路径的 end。停止或运行时错误按各自状态处理，不能机械重试。

用可控桩依次返回真、假、假、真，比较每帧 begin/end 配对、提交层数、GPU 活动和恢复后的第一张有效图。多线程按帧号核对，下一次 wait 可能在等待前一次 begin。阻塞本身并不能证明算力不足。

依据　[Khronos · shouldRender](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrFrameState.html) · [Khronos · 开帧](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrBeginFrame.html) · [Khronos · 节拍](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrWaitFrame.html)

<a id="xr-73"></a>

### XR-73 多线程渲染中头动正常，手里的物体却拖后一帧

在标准单预测帧路径，用 xrWaitFrame 的 predictedDisplayTime 作为目标显示时间。按帧号绑定目标时间、空间、各视图姿态和用于显示的手部定位，再核对 xrEndFrame 的 displayTime 与实际绘制。线程间传不可混写的帧快照。采集时刻、模拟时间和预测显示时间分别保留。

让头与手同向和反向移动，再固定其一。用本地回放仅错开一帧显示姿态，看是否重现同类相对偏差。真实按下时刻与碰撞判定另记，避免用预测视觉姿态提前发令。XrTime 不与其他时钟的裸数值直接相减。

依据　[Khronos · 显示时间预测](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrWaitFrame.html) · [Khronos · 定位视图](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrLocateViews.html) · [Khronos · 提交时间](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrFrameEndInfo.html)

<a id="xr-74"></a>

### XR-74 返回成功但位置不再跟手，恢复时飞出很远

xrLocateSpace 的返回码、位置有效、方向有效、位置跟踪、方向跟踪分别检查。VALID 仍置位而 TRACKED 清除时，可能是推断或最后已知值。位置无效时不要读该位置，即使缓存恰好非零。另查基准空间与请求时刻。

分别模拟仅位置失效、仅方向失效、两者都失效和重新跟踪，再测数值有效但未直接跟踪的状态。只剩方向时可保留方向指示。只剩位置时停用依赖朝向的射线。缺少任务必需的有效分量时暂停精确接触。重获先重建位移和速度基准，跨缺口不累加冲量。握持是否接续与显示策略分开验。

依据　[Khronos · 定位与丢失跟踪](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrLocateSpace.html) · [Khronos · 视图状态](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrViewState.html)

<a id="xr-75"></a>

### XR-75 系统回中后世界跳两次，旧目标留在身后

记录参考空间类型、事件到达时刻、changeTime、poseValid 与应用自己的原点偏移。参考空间改变按定位查询时间是否达到 changeTime 生效，不能按收到事件的 CPU 时刻给所有排队帧同时补偿。

用无额外偏移的合成例验证方向。若新原点在旧空间沿 X 正向 1 m 且无旋转，固定物原 X=3 m，则新 X=2 m。使用新原点在旧空间的逆变换保世界位置；若玩法本来就应跟随回中，另定策略。poseValid 为假时重新定位，不编造补偿。检查引擎是否已处理。

依据　[Khronos · 参考空间变更事件](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrEventDataReferenceSpaceChangePending.html)

<a id="xr-76"></a>

### XR-76 交换链等待超时后，偶发黑屏或读到上一眼图像

分别记录每条交换链的 acquire 索引、wait 结果、写入与提交、release 次序。xrWaitSwapchainImage 的 XR_TIMEOUT_EXPIRED 能通过 XR_SUCCEEDED 判断，但此时图像还不可写。下一次 wait 仍在等同一张图，不能把超时当作可渲染并释放。

用桩制造一次超时再成功，核对等待最早取得但未成功等待的图像，只有成功后按图形绑定要求提交写入再释放。颜色、深度与多层各自维护状态。区分交换链图像索引与数组视图层。无已释放图像时不能引用该链交层。

依据　[Khronos · 等待与超时](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrWaitSwapchainImage.html) · [Khronos · 释放](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrReleaseSwapchainImage.html) · [Khronos · 提交层](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrEndFrame.html)

<a id="xr-77"></a>

### XR-77 单眼比例失真、近处左右重影或只显示半幅

从实际视图配置与 xrLocateViews 输出取得数量，核对视图状态、每个 pose、非对称 FOV、图像矩形和数组层。保留与投影层空间一致的姿态。不要硬编码左眼对称镜像到右眼、固定瞳距或固定眼图排列。

在近、中、远放十字标及不对称边框，按视图给角落不同标识。先看每眼独立输出，再比最终合成。若独立输出正确，查提交的 pose、fov、subImage 与实际渲染的一致性。若只有后处理错，回到 [XR-40](双眼渲染与美术.md#xr-40)。

依据　[Khronos · 视图定位](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrLocateViews.html) · [Khronos · 投影视图](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrCompositionLayerProjectionView.html)

<a id="xr-78"></a>

### XR-78 透明图层出现暗边，清屏透明却看不到环境

先枚举当前系统与视图配置支持的环境混合模式，核对实际提交模式和厂商透视层。再查层顺序、是否使用源 alpha、纹理颜色是否已预乘以及对应标志。应用内画布透明不自动启用环境透视。

以同一线性空间的红色半透明像素为例，预乘存 (0.5,0,0,0.5)，非预乘存 (1,0,0,0.5)，分别配套测试黑、白背景和完全透明边。只在边缘发黑时查重复乘 alpha、纹理滤波与颜色空间。不要把环境混合和图层间混合当成同一开关。

依据　[Khronos · 环境混合](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrEnumerateEnvironmentBlendModes.html) · [Khronos · 图层透明标志](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrCompositionLayerFlagBits.html)

<a id="xr-79"></a>

### XR-79 新增菜单绑定后，另一只手原来能用的扳机失效

按意图建立动作，按左右子路径与交互配置汇总建议绑定。同一个 profile 多次成功调用 xrSuggestInteractionProfileBindings，后一次会替换前一次。比对最终完整集合、当前激活动作集和每手的活动状态。运行时报告的 profile 可能是映射结果。

按住一手，另一手短按，再换手和切菜单。记录每次同步的 isActive、currentState、changedSinceLastSync 与 lastChangeTime。按同步边沿发一次命令，多个游戏子步不能重复消费。前后状态相同不能证明中间没有快速按放。分别验证 grip 挂点、aim 射线和用户改键。

依据　[Khronos · 建议绑定](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrSuggestInteractionProfileBindings.html) · [Khronos · 当前映射](https://registry.khronos.org/OpenXR/specs/1.1/man/html/xrGetCurrentInteractionProfile.html) · [Khronos · 布尔动作](https://registry.khronos.org/OpenXR/specs/1.1/man/html/XrActionStateBoolean.html) · [Epic OpenXR · 动作与姿态](https://dev.epicgames.com/documentation/en-us/unreal-engine/openxr-input-in-unreal-engine)
