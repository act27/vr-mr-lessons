# WebXR、Three.js 与浏览器生命周期

[返回专题索引](实战索引.md) · [原有项目记录](VR-MR开发经验.md)

先给每次会话一个代号，分开记录请求、取得空间、收到首帧、首个有效姿态、交互和结束。WebXR 模块支持度随浏览器与设备而变，按能力探测。直接拾取精灵导致首帧异常的个案见 [XR-17](VR-MR开发经验.md#xr-17)。

> 2026-12-24 查阅。外部资料说明机制与适用范围。以下对照是建议实验，未在本仓库进行头显实测。

<a id="xr-80"></a>

### XR-80 桌面可预览，头显上进入按钮拒绝或消失

先核对安全上下文、navigator.xr、目标模式和 isSessionSupported，再在用户主动点击时立即请求会话。对照顶层页面与嵌入页，排查父页 Permissions-Policy 和 iframe 的 xr-spatial-tracking 授权。不要在点击后先等待漫长下载。

先用玩法最低所需特性启动，再逐一加回参考空间、手部或命中检测。requiredFeatures 缺失可让请求失败，optionalFeatures 要检查实际启用结果并准备替代路径。区分不支持、权限拒绝、已在会话中与激活过期，保留可理解的原因和用户主动重试。

依据　[W3C · WebXR Device API](https://www.w3.org/TR/webxr/) · [MDN · requestSession](https://developer.mozilla.org/en-US/docs/Web/API/XRSystem/requestSession) · [MDN · 权限策略](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Permissions-Policy/xr-spatial-tracking)

<a id="xr-81"></a>

### XR-81 进入后游戏双倍速，退出再进时每次越来越快

记录每个 XR 动画帧执行几次逻辑更新、绘制几次视图、接收几次输入。原生模式由 XRSession.requestAnimationFrame 驱动，Three.js 托管路径优先用 renderer.setAnimationLoop。检查桌面循环是否仍在更新同一状态。逻辑通常每帧一次，每视图绘制独立执行。

连续进入、系统结束、应用主动结束、重复进入。结束时撤销本次监听和请求，失效旧会话回调，确保只恢复一条桌面循环。暂停后重建时间基准，不用整段后台时长追赶物理。若只有某一眼速度快，查绘制函数是否顺带更新了动画。

依据　[MDN · 会话启停](https://developer.mozilla.org/en-US/docs/Web/API/WebXR_Device_API/Startup_and_shutdown) · [Three.js · 动画循环](https://threejs.org/docs/pages/WebGLRenderer.html) · [W3C · 会话帧](https://www.w3.org/TR/webxr/)

<a id="xr-82"></a>

### XR-82 事件里能读控制器姿态，读头部视图却报错

WebXR 输入事件携带的 frame 可能对应历史时间，不能在这种帧上调用 getViewerPose。需要当时的射线时，在事件处理函数内对目标射线空间调用 `getPose`，检查返回值并复制所需结果。头部视图在当前 XR 动画帧获取，检查返回是否为空。不要把旧 frame 留到异步回调后再读。

用静态目标与快速横移目标对照事件时刻和下一绘制帧命中。若设计要求按点击时刻判定，还要保留对应的目标状态。基础 XRWebGLLayer 路径按 pose.views 遍历，用 getViewport(view) 取得各视口，不假定画布左右等分。

依据　[W3C · XRInputSourceEvent 与 XRFrame](https://www.w3.org/TR/webxr/) · [MDN · getViewport](https://developer.mozilla.org/en-US/docs/Web/API/XRWebGLLayer/getViewport)

<a id="xr-83"></a>

### XR-83 控制器掉线后物品被当作主动投出

记录输入源对象、更换事件、selectstart、select、selectend 与来源是否仍有效。selectend 也会在动作中断连时触发。把清理按下态与确认成功分离，点击用成功事件，持续抓取则明确区分正常释放、取消和断连。不要在 select 与 selectend 各结算一次。

对照热插拔、握住时系统中断、切换手柄与裸手、同一槽位换来源。Three.js 的 getController 对应目标射线，getControllerGrip 用于持有挂点，不能假定所有源都有 grip。按来源和能力判定，别把索引 0 永久认作右手。

依据　[W3C · 输入源断连](https://www.w3.org/TR/webxr/) · [MDN · 输入来源](https://developer.mozilla.org/en-US/docs/Web/API/WebXR_Device_API/Inputs) · [Three.js · WebXRManager](https://threejs.org/docs/pages/WebXRManager.html)

<a id="xr-84"></a>

### XR-84 裸手关节齐全，遮挡时仍有看似可信的捏合

发起会话时按需要请求 hand-tracking，检查当前输入源是否提供 hand。按标准关节名取样，批量读取检查返回值及各值有效性。规范允许某些关节由实现模拟，部分手被遮挡时也可能整手姿态不可用。齐全数据不能证明每点均为真实观测。

回放可用、全无效、恢复仍闭合、明确松开、再次捏合。无效时丢弃旧缓冲区的发令资格，分开记录外观保持与指令。若同一捏合还产生系统 select，指定单一业务入口，检查一次动作只计一次。

依据　[W3C · Hand Input 模块](https://www.w3.org/TR/webxr-hand-input-1/) · [W3C · 主动作事件](https://www.w3.org/TR/webxr/)

<a id="xr-85"></a>

### XR-85 放置光标停在旧桌面，回中后还可在旧位置确认

WebXR Hit Test 可用时，为当前会话和所选空间创建命中源，逐帧读取结果。把预览、可确认、已放置分开。无结果或姿态无效时撤销确认资格。点击前核对候选仍属于当前空间与有效表面，永久放置另外核实锚点能力。

测试从桌面移向空处、referenceSpace 的 reset、结束后重进与旧异步请求晚到。若 reset 提供可用变换，先用已知点核对方向再迁移内容，否则重新定位。取消闲置命中源，别让上一会话的预览复活。

依据　[W3C · Hit Test 模块](https://www.w3.org/TR/webxr-hit-test-1/) · [MDN · 空间重置](https://developer.mozilla.org/en-US/docs/Web/API/XRReferenceSpace/reset_event)

<a id="xr-86"></a>

### XR-86 系统键盘或浏览器面板关闭后，倒计时已结束

分别记录文档可见性、会话 visibilityState、输入事件和 XR 帧到达。visible-blurred 可能仍显示内容，但输入与节奏已改变。将计时策略写清，单机可暂停挑战并取消未确认操作，联网对局则重取权威进度。

对比短暂系统遮挡、hidden、会话 end 与恢复，检查长按、音频、物理累积和首帧时间差。恢复时等当前有效姿态与新输入。若只能重新申请会话，提供显式入口，不自动反复拉起权限。

依据　[W3C · 会话可见性](https://www.w3.org/TR/webxr/) · [MDN · 生命周期](https://developer.mozilla.org/en-US/docs/Web/API/WebXR_Device_API/Startup_and_shutdown)

<a id="xr-87"></a>

### XR-87 WebGL 调试截图拖慢一局，恢复上下文后纹理全黑

先关闭持续截图、逐帧 getError 和同步 readPixels。分别比较 GPU 工作、CPU 等待、截图频率与长帧。确需读取时先缩小区域、降低频率，支持时采用异步读回并标明结果属于哪一帧。未完成的结果不能当当前命中。

把上下文丢失单独做成一项回归。恢复后旧的纹理、缓冲等对象已无效，由引擎或应用按所有权重建，重查 XR 图层与会话状态。用测试环境触发丢失与恢复，核对首个可见帧、输入订阅数和重新进入。

依据　[MDN · WebGL 开销](https://developer.mozilla.org/en-US/docs/Web/API/WebGL_API/WebGL_best_practices) · [MDN · 上下文恢复](https://developer.mozilla.org/en-US/docs/Web/API/HTMLCanvasElement/webglcontextrestored_event)
