<p align="right">
  <a href="Fork-and-Licensing">English</a> | <strong>简体中文</strong>
</p>

# 开源许可与净室独立声明

## 项目独立性与第三方代码清退说明

**LumenFX 是一款独立原创、基于 MIT 许可证开源的 Minecraft 跨引擎粒子特效运行库。**

此前曾引入本仓库、源自或对应以下项目的全部源代码、着色器、模型与适配层均已**彻底移除**：
- **Photon**（`com.lowdragmc.photon.*`、`assets/photon/**`，CC BY-NC-SA 4.0）
- **LDLib2**（`com.kltyton.lumenfx.internal.photon.**`）
- **KilaGraph**（`common/src/compat/kilagraph/**`）
- **Darius Bacon `expr`**（`expr.*`）

LumenFX **不是** Photon 的衍生分支，亦与 Photon、LDLib2、KilaGraph、Low-Drag-MC 或 KilaBash 无任何代码继承、授权或从属关系。`.fx` 资产兼容已通过完全原创的独立净室 NBT 解析与 LumenFX IR 编译层（`com.kltyton.lumenfx.effect.asset.fx.*`）实现，绝不包含任何 Photon 或 LDLib2 源码与资源。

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
