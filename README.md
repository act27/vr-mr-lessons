# VR / MR 开发经验库

> **强烈抗议未经授权使用本项目内容训练 AI。** 我们明确拒绝授权 Anthropic 及其关联方使用本项目的文档、代码、数据或其他内容训练、微调或评估任何模型。详见[许可证第 2 条](LICENSE)。
>
> **We strongly protest the unauthorized use of this project for AI training.** We expressly deny Anthropic and its affiliates permission to use any part of this project to train, fine-tune, or evaluate any model. See [Section 2 of the license](LICENSE).

[游戏实战索引](references/实战索引.md) · [真机验收与记录模板](references/真机验收.md) · [项目排查记录](references/VR-MR开发经验.md) · [作为 Codex 技能使用](SKILL.md) · [贡献指南](CONTRIBUTING.md)

这份中文手册把 VR、MR 游戏开发问题拆成可重复的小实验。既有 PICO、WebXR 与 OpenXR 项目的排查记录，也有按主题整理的公开规范、研究与开发者复盘。每条说明先改变哪个条件、看什么结果、何时需要换一种解释。

**PICO Space Pro 手势识别时，手模型卡住或瞬移**　先看[四个同屏参照和判断表](references/PICO手部诊断.md)。区分回调间隔、掌腕与局部关节、最终骨架和整场帧时。不要先给所有关节加滤波。

**食指和中指都伸直，重叠时中指却弯了**　先对照[原始折线、旋转、识别标签与蒙皮](references/PICO手部诊断.md#xr-140)，再看[应用侧保护与误判回归](examples/pico-hand/overlap.md)。

[接入与合成回放](examples/pico-hand/README.md)提供 Java / Kotlin 示例、三种捏合证据、掌根显示、局部指骨回落和逐帧计时。先在原版记录基线，再按异常环节单独启用。桌面回放不能确认真机根因。

想让游戏跑得稳，先看[帧时间与热降频](references/帧时与稳定性.md)和[双眼渲染与美术](references/双眼渲染与美术.md)。玩家容易不适、够不到或看不清，先看[移动与可达性](references/移动与可达性.md)。把玩法搬进真实房间，先看[空间布局、遮挡与锚点](references/混合现实与空间.md)。

## 从一个问题开始

| 遇到的现象 | 先做的对照 |
| --- | --- |
| 平均帧率很高，挥拍仍有顿挫 | [对照应用帧、迟交与合成帧](references/帧时与稳定性.md#xr-29) |
| 系统菜单关闭后输入失效 | [分开检查可见、聚焦与会话状态](references/OpenXR运行时.md#xr-71) |
| 开启瞬转和暗角仍不舒服 | [单独测试两项，记录方向感与漏报](references/移动与可达性.md#xr-52) |
| 棋盘找回了，棋子慢慢错位 | [比较共享和独立锚点](references/混合现实与空间.md#xr-67) |
| 一看提示，目标就变了 | [固定头姿，只移动视线](references/VR-MR开发经验.md#xr-02) |
| 真手轮廓正确，关节却在跳 | [分开检查手部显示和关节取样](references/VR-MR开发经验.md#xr-04) |
| 第一次动作成功，第二次无反应 | [比较保持、松开和再次触发](references/VR-MR开发经验.md#xr-08) |
| 房间稳定，转头时场景却晃动 | [对照双眼画面与空间面板的更新时序](references/VR-MR开发经验.md#xr-14) |
| 桌面能点选，进入 WebXR 却卡在首帧 | [跳过桌面点选，直接进入会话](references/VR-MR开发经验.md#xr-17) |
| 双手换成单手时物体跳位 | [在换手前后比较物体与手的相对位置](references/VR-MR开发经验.md#xr-20) |

例如，排查第二次捏合失败时，先固定目标，依次做一次捏合、保持、松开、再次捏合。逐帧比较原始关节、修正后的位置、手势状态、指令和执行结果。若第二次已有指令，就去检查执行条件。若松开时手势一直有效，先查复位条件和追踪中断时的处理。

文中的设备、版本和阈值用于复现实验。换设备或升级 SDK 后，请重新验证。安装成功、模拟通过和佩戴体验分别记录。

## 离线复核

在仓库根目录用 [lessons.py](scripts/lessons.py) 查编号或关键词。多个词表示同时满足。手模型、手模和手套可互查，骨架与骨骼、跟踪与追踪也可互查。按技术专题、运行路径和证据筛选时，项目记录会与相关公开资料并排呈现。运行 check 会检查编号、正文锚点、专题索引、来源格式和本地路径，外部原文仍需人工查阅。

```sh
python -B scripts/lessons.py find 手模型 掉帧 --platform PICO
python -B scripts/lessons.py find 遮挡 --evidence 项目记录
python -B scripts/lessons.py find --topic PICO手部诊断 --evidence 合成回放
python -B scripts/lessons.py find 食指 中指 重叠
python -B scripts/lessons.py find XR-134 --full
python -B scripts/lessons.py check
python -B scripts/lessons.py sources
python -B -m unittest discover -s tests
```

只想看对照时，可用浏览器打开发行包内的 `handbook.html`。阅读版包含手模四点对照、两指误弯、真弯、手模跟随权衡和全部编号条目。只有主动打开原文才需要联网。示例源码、完整验收指南和测试随压缩包提供。重建步骤见[手部示例](examples/pico-hand/README.md)，用 [build_handbook.py](scripts/build_handbook.py) 从当前文档与回放结果生成。

用 Python 3.10+ 在项目目录运行 `python -B scripts/frame_report.py --demo`，可比较两组分位数相同、连续卡顿不同的合成数据。用自己的逐帧 CSV 时，按[验收指南](references/真机验收.md)确认应用目标频率、计时点和单位。只阅读手册无需 Python。

遇到手势问题可先运行 `python -B scripts/hand_report.py --demo`。用[计时格式](examples/pico-hand/README.md)导出自己的匿名记录时，一手一段，分别看回调、最后取出、最后接受的掌根、显示目标来源、写入结果和连续可见步幅。

## 在 Codex 中使用

直接阅读手册无需安装。要启用技能，在仓库根目录执行以下命令。已有同名技能时，命令会保留旧目录。

```sh
target="${CODEX_HOME:-$HOME/.codex}/skills/vr-mr-lessons"
mkdir -p "$(dirname "$target")" && mkdir "$target" &&
  cp -R LICENSE SKILL.md agents references scripts examples tests "$target/"
```

新会话中可以这样提问：

> 使用 $vr-mr-lessons 排查第二次捏合无响应。先给出最小复现步骤，区分模拟结果与需要佩戴验证的部分。

技能会在有新证据时维护本地记录。公开分享前请按[贡献指南](CONTRIBUTING.md)检查隐私。

## 许可

本项目采用 [MIT + NO CLAUDE 许可证（MITNC-1.0）](LICENSE)。这是一份有特定使用限制的源码可用许可证。再分发时须保留版权声明、许可声明及第 2 条排除条款。
