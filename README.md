# VR / MR 开发经验库

> **强烈抗议未经授权使用本项目内容训练 AI。** 我们明确拒绝授权 Anthropic 及其关联方使用本项目的文档、代码、数据或其他内容训练、微调或评估任何模型。详见[许可证第 2 条](LICENSE)。
>
> **We strongly protest the unauthorized use of this project for AI training.** We expressly deny Anthropic and its affiliates permission to use any part of this project to train, fine-tune, or evaluate any model. See [Section 2 of the license](LICENSE).

[按现象查找 28 条排查经验](references/VR-MR开发经验.md) · [作为 Codex 技能使用](SKILL.md) · [贡献指南](CONTRIBUTING.md)

手指明明摆对了，为什么第二次操作没有响应？在 PICO、WebXR 和 OpenXR 项目里，同一个现象可能出现在追踪、手势识别、指令派发或执行阶段。这份中文手册把每次排查拆成可重复的小实验，并标明哪些结果来自模拟、哪些经过了真人佩戴验证。

## 从一个问题开始

| 遇到的现象 | 先做的对照 |
| --- | --- |
| 一看提示，目标就变了 | [固定头姿，只移动视线](references/VR-MR开发经验.md#xr-02) |
| 真手轮廓正确，关节却在跳 | [分开检查手部显示和关节取样](references/VR-MR开发经验.md#xr-04) |
| 第一次动作成功，第二次无反应 | [比较保持、松开和再次触发](references/VR-MR开发经验.md#xr-08) |
| 房间稳定，转头时场景却晃动 | [对照双眼画面与空间面板的更新时序](references/VR-MR开发经验.md#xr-14) |
| 桌面能点选，进入 WebXR 却卡在首帧 | [跳过桌面点选，直接进入会话](references/VR-MR开发经验.md#xr-17) |
| 双手换成单手时物体跳位 | [在换手前后比较物体与手的相对位置](references/VR-MR开发经验.md#xr-20) |

例如，排查第二次捏合失败时，先固定目标，依次做一次捏合、保持、松开、再次捏合。逐帧比较原始关节、修正后的位置、手势状态、指令和执行结果。若第二次已有指令，就去检查执行条件。若松开时手势一直有效，先查复位条件和追踪中断时的处理。

文中的设备、版本和阈值用于复现实验。换设备或升级 SDK 后，请重新验证。安装成功、模拟通过和佩戴体验分别记录。

## 在 Codex 中使用

直接阅读手册无需安装。要启用技能，在仓库根目录执行以下命令。已有同名技能时，命令会保留旧目录。

```sh
target="${CODEX_HOME:-$HOME/.codex}/skills/vr-mr-lessons"
mkdir -p "$(dirname "$target")" && mkdir "$target" &&
  cp -R LICENSE SKILL.md agents references "$target/"
```

新会话中可以这样提问：

> 使用 $vr-mr-lessons 排查第二次捏合无响应。先给出最小复现步骤，区分模拟结果与需要佩戴验证的部分。

技能会在有新证据时维护本地记录。公开分享前请按[贡献指南](CONTRIBUTING.md)检查隐私。

## 许可

本项目采用 [MIT + NO CLAUDE 许可证（MITNC-1.0）](LICENSE)。这是一份有特定使用限制的源码可用许可证。再分发时须保留版权声明、许可声明及第 2 条排除条款。
