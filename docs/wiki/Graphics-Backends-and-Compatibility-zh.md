<p align="right">
  <a href="Graphics-Backends-and-Compatibility">English</a> | <strong>简体中文</strong>
</p>

# 图形后端与模组兼容说明

## 单一统一 JAR 交付

LumenFX 对每个 Minecraft 版本与加载器仅发布**单一统一 JAR**。玩家与整合包作者无需区分“Vulkan 专用版”或“OpenGL 专用版”。

---

## 动态图形后端自动判定（Minecraft 26.2 & 26.3）

在 **Minecraft 26.2 与 26.3**（NeoForge 与 Fabric）启动时，LumenFX 会动态检测运行环境并自动选择最佳图形后端：

```mermaid
flowchart TD
    Start[启动 Minecraft 26.2 / 26.3] --> Explicit{用户是否显式指定<br/>--graphicsBackend 或<br/>游戏内图形后端设置？}
    Explicit -->|是| Respect[严格尊重用户设置与<br/>原版崩溃恢复策略]
    Explicit -->|否| ModCheck{是否安装了仅支持 OpenGL<br/>的渲染模组？（如 Iris）}
    ModCheck -->|是| UseGL[自动选用 OpenGL 后端]
    ModCheck -->|否| DriverCheck{当前系统与显卡驱动<br/>是否支持 Vulkan？}
    DriverCheck -->|是| TryVK[默认选用 Vulkan 后端]
    TryVK -->|设备初始化成功| RunningVK[运行原生 Vulkan 特效管线]
    TryVK -->|初始化失败| FallbackGL[自动平滑回退至 OpenGL]
    DriverCheck -->|否| UseGL
```

### 核心行为保证

1. **支持时默认启用 Vulkan**：纯独立运行 Minecraft 26.2/26.3 或与支持 Vulkan 的渲染优化模组（如 **Sodium**）共装时，默认自动运行原生 Vulkan 特效管线。
2. **不可用时自动无缝回退 OpenGL**：若系统无可用 Vulkan 驱动、Vulkan 设备创建失败，或检测到仅支持 OpenGL 的光影模组（如 **Iris**），LumenFX 会自动切换至 OpenGL 特效管线，无需修改配置或更换模组文件。
3. **始终尊重用户显式偏好**：启动参数 `--graphicsBackend`、游戏内视频后端设置及原版启动崩溃恢复始终具有最高优先级。

---

## 原生 OpenGL 目标（1.20.1、1.21.1、26.1.2）— 统一 `LumenGpu` DirectGL 后端

Minecraft **1.20.1（Forge / Fabric）**、**1.21.1（NeoForge / Fabric）** 与 **26.1.2（NeoForge / Fabric）** 统一接入 `LumenGpu` 硬件抽象层，由专用 **DirectGL** 后端驱动（OpenGL 3.3+ / 4.3+，内置延迟 Pass 绑定、FBO 绘制缓冲恢复、GL 状态隔离保护与单 Mip 采样器处理）：提供内置 RGBA16F HDR 泛光、自定义 GLSL 330 Core 材质着色器、场景深度软粒子、完整 Photon `.fx` 时间线/力场/碰撞/子发射器、纯 Java Effekseer（`.efkefc` / `.efk`）、Niagara GPU 零回读 SSBO 直出与 GPU Ribbon、GPU 驱动 JSON 粒子（支持 `-Dlumenfx.disableJsonGpu=true` 回退开关）、Nanite 簇级 LOD、3D 高斯泼溅、RVT、Groom 毛发、体积雾/贴花/动态光、3D OpenAL 空间音频以及无锁工作窃取多线程模拟。

---

## 核心渲染与伸缩架构（`0.4.0`）

- **Renderpearl 26.2 / 26.3 与原版 Vulkan OIT**：深度适配 Renderpearl 并集成顺序无关透明（OIT）合成，不支持 Vulkan 或存在仅限 OpenGL 的光影模组时自动回退 OpenGL。
- **渲染提取与绘制解耦及 Shader / Pipeline 缓存**：将每帧快照提取与后端绘制提交解耦，并缓存已编译的着色器、管线与 Uniform 布局。
- **GPU Driven VFX、GPU Ribbon、粒子预算与动态 LOD**：符合条件的 JSON v1 精灵与丝带直接由 GPU 计算与 Indirect Draw 驱动，并由全局粒子预算（`LumenGlobalFxBudget`）与距离动态 LOD（`LumenDynamicLodPolicy`）协同控帧。
- **集中式显存 / GPU 资源池**：统一池化顶点、索引、Uniform 与存储缓冲，减少每帧分配并在重载或切换世界时安全回收。
- **Vibrant Visuals（`.texture_set.json`）与地形碰撞桥接**：支持解析 PBR 纹理集（`VibrantTextureSetLoader` / `VibrantMaterialBridge`）及 Minecraft 方块地形碰撞查询。
- **可选运行时 JVM 调优参数**：
  - `-Dlumenfx.disableJsonGpu=true` — 禁用 JSON 粒子 GPU 路径并回退 CPU 模拟
  - `-Dlumenfx.disableNativeVm=true` — 禁用 Niagara VectorVM 原生 SIMD 加速核
  - `-Dlumenfx.maxWorkers=<N>` — 覆盖模拟工作线程池大小

---

## 可选模组兼容

Fabric 版需要对应 Minecraft 版本的 Fabric API。LDLib2、KilaGraph、渲染优化、光影和动画模组均为可选。

| 模组 | 依赖类型 | 共装表现 |
| :--- | :---: | :--- |
| **Iris** | 可选（Optional） | 26.2 与 26.3 下自动选择 OpenGL 后端，并将场景颜色、深度与曝光与活动光影包正确合成。 |
| **Sodium** | 可选（Optional） | 同时兼容 26.2 / 26.3 Vulkan 与 OpenGL 管线，完整保留区块深度与透明粒子合成。 |
| **GeckoLib（4.x / 5.x）** | 可选（Optional） | 保留原生回调接口语义（不做自动生成粒子）；回调中调用 `LumenFxKeyframeBridge.trigger(...)` 时自动启用 3D 定位点/骨骼姿态跟随与重置清理（详见 [[动画粒子关键帧集成\|GeckoLib-and-KBR-Keyframes-zh]]）。 |
| **KBR / KBR-Lite（KltytonBedrockRuntime）** | 可选（Optional） | 共享渲染兼容，并在 KBR 自动关键帧入口自动分流 LumenFX 与 KBR 暴雪/3D 粒子（避免 KBR 对非 KBR ID 报错，且不受 Mixin 顺序影响），并支持完整版 KBR 原生基岩动画回落。 |
| **PAL / PALMore（PlayerAnimationLibrary / MoreRotation）** | 可选（Optional） | 保留原生回调接口语义（不做自动生成粒子）；回调中调用 `LumenFxKeyframeBridge.trigger(...)` 时自动逐帧追踪玩家骨骼（含原生及 PALMore 3 轴 bend 变形）与动画停止清理。 |
| **合拍（AnimCue，`interactive_animation` 0.1.2+）** | 可选（Optional） | 遵循原版粒子 → KBR → LumenFX 优先级自动播放本地与联机服务端同步场景中的 LumenFX 关键帧，支持多参与者同名定位点隔离、骨骼/bend 3D 跟随与场景结束自动清理。 |
| **KilaGraph** | 可选（NeoForge 26.2） | 当环境中同时安装了 `kilagraph` 与 `ldlib2` 时，自动通过软兼容桥接启用 Photon `.fx` 着色器图材质；未安装时完全零依赖。 |

所有可选依赖均使用开放兼容版本范围声明，不锁死单一发行版本。
