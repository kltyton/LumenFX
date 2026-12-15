<p align="right">
  <a href="Licensing">English</a> | <strong>简体中文</strong>
</p>

# 开源许可说明

**LumenFX 是一款独立原创、基于 MIT 许可证开源的 Minecraft 跨引擎粒子特效运行库。**

---

## 开源许可明细

当前仓库各组成部分均遵循各自对应的开源协议（同步见根目录 [`NOTICE`](https://github.com/kltyton/LumenFX/blob/main/NOTICE)）：

1. **LumenFX 原创代码、资产与离线创作工具**
   - 版权所有 © 2026 kltyton
   - 许可协议：**[MIT License](https://github.com/kltyton/LumenFX/blob/main/LICENSE)**

2. **Unreal Engine 着色器兼容组件**
   - 涉及文件：`tools/shaders/shared/compat/*.ush`、`NiagaraMeshSceneSource.java`、`NiagaraIndexSort.java`
   - 版权所有：Epic Games, Inc. All Rights Reserved.
   - 许可协议：**Unreal Engine EULA**

3. **Niagara 离线编译器第三方依赖**
   - 详见 `tools/compiler/licenses/`：
     - `@threenative/raw-unreal`（MIT）
     - Forsyth 顶点缓存优化（Public Domain）
     - MikkTSpace（zlib-style）
     - `K4os.Compression.LZ4`（MIT）

### 使用 LumenFX 创作的内容

使用 LumenFX 的 JSON 格式、离线导出工具或公开 Java API 制作出的粒子特效、资源包、着色器、网格模型与附属模组均归创作者本人所有，创作者可自由选择任意分发与许可方式。

---

## 项目历史、致歉与独立性说明

本项目最早起源于对 **[Photon](https://github.com/Low-Drag-MC/Photon)**（作者：KilaBash / Low-Drag-MC）的代码分叉，在早期版本中曾直接修改、引用并分发过 Photon 的部分源码与资产。在最初的推进过程中，我们在开源规范与版权尊重上犯下了多处严重错误，在此公开承认并承担全部责任：

1. **未经沟通与许可即行分叉与二创**：早期版本在未与 Photon 作者沟通、未获明确许可的情况下，直接基于 Photon 源码进行了二次修改与分发。
2. **仓库缺失 Fork 来源标识**：建库时未通过 GitHub Fork 机制保留上游仓库关联与来源标识。
3. **包名归属不当**：曾将修改后的 Photon 源码类直接移入本项目自有包路径（`com.kltyton.lumenfx`）之下。
4. **开源协议变更冲突**：在仓库仍包含 Photon 衍生代码期间，贸然将整个仓库的许可协议变更为 MIT，与上游原有许可条款相冲突。

在收到 Photon 作者的严肃警告与提醒后，我们第一时间正视问题并进行了彻底整改：完整移除了仓库与发行产物中全部与 Photon、LDLib2 及 KilaGraph 相关的源码、着色器、测试与演示资产，并对受影响的全部子系统完成了独立重写。

**我们刻意保留了本仓库完整的 Git 提交历史，而不做任何抹除或重写**——既是对过往错误的坦诚担责与公开警示，提醒后来者遵守开源规范，也时刻警醒自己切勿重蹈覆辙。在此再次向 Photon 作者及社区致以诚挚歉意。自当前独立重构版本起，**LumenFX 已作为一款完全独立的模组发布，与 Photon 模组不再存在任何代码、资产或归属关系。**
