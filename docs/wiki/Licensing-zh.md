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
