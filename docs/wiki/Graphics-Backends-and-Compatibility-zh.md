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
    Explicit -->|否| ModCheck{是否安装了仅支持 OpenGL<br/>的渲染模组？（如 26.2 下的 Iris 1.11）}
    ModCheck -->|是| UseGL[自动选用 OpenGL 后端]
    ModCheck -->|否| DriverCheck{当前系统与显卡驱动<br/>是否支持 Vulkan？}
    DriverCheck -->|是| TryVK[默认选用 Vulkan 后端]
    TryVK -->|设备初始化成功| RunningVK[运行原生 Vulkan 特效管线]
    TryVK -->|初始化失败| FallbackGL[自动平滑回退至 OpenGL]
    DriverCheck -->|否| UseGL
```

### 核心行为保证

1. **支持时默认启用 Vulkan**：独立运行 Minecraft 26.2 / 26.3，或搭配 **Sodium** 及 `26.3` 下的 **Iris `1.12+`** 时，默认直接运行原生 Vulkan 特效管线。
2. **不可用时自动回退 OpenGL**：若系统无可用 Vulkan 驱动、Vulkan 设备创建失败，或安装了仅支持 OpenGL 的旧版光影模组（如 `26.2` 下的 **Iris `1.11.x`**），LumenFX 会自动切换至 OpenGL 特效管线，无需改配置或换 JAR。
3. **始终尊重用户显式偏好**：启动参数 `--graphicsBackend`、游戏内视频后端设置及原版启动崩溃恢复始终具有最高优先级。

---

## 原生 OpenGL 目标（1.20.1、1.21.1、26.1.2）— 统一 `LumenGpu` DirectGL 后端

Minecraft **1.20.1（Forge / Fabric）**、**1.21.1（NeoForge / Fabric）** 与 **26.1.2（NeoForge / Fabric）** 统一接入 `LumenGpu` 硬件抽象层，由专用 **DirectGL** 后端驱动（OpenGL 3.3+ / 4.3+，内置延迟 Pass 绑定、脏状态短路、FBO 绘制缓冲恢复、GL 状态隔离保护、扩展纹理单元支持与单 Mip 采样器处理）：提供内置 RGBA16F HDR 泛光、自定义 GLSL 330 Core 材质着色器、场景深度软粒子、全屏后处理与镜头震动、净室 `.fx` 资产兼容、纯 Java Effekseer（`.efkefc` / `.efk`）、Niagara GPU 零回读 SSBO 直出与 GPU Ribbon、GPU 驱动 JSON 粒子（支持 `-Dlumenfx.disableJsonGpu=true` 回退开关）、Nanite 簇级 LOD、3D 高斯泼溅、RVT、Groom 毛发、体积雾/贴花/动态光、3D OpenAL 空间音频、无锁工作窃取多线程模拟以及 Iris 实体动态 PBR 与天气浸湿管线。

---

## 核心渲染与伸缩架构（`0.4.7`）

- **Renderpearl 26.2 / 26.3、半透明实体后深度与折射捕获及 Vulkan OIT**：深度适配 Renderpearl 并集成顺序无关透明（OIT）合成，在半透明实体绘制后捕获不透明场景深度与折射场景色（避免折射特效误擦除半透明角色模型），不支持 Vulkan 或存在仅限 OpenGL 的光影模组时自动回退 OpenGL。
- **Iris 动态 `colortexN`、体积云/景深阶段规划与光影分析缓存**：通过 `IrisCompositeStagePlanner` 按当前光影包管线动态规划合成注入阶段（修复高空特效体积云遮挡与景深顺序问题），按颜色附件格式与合成阶段缓存光影源码分析结果（彻底避免 Photon 等光影在一帧内切换附件格式时反复解析着色器，实体材质全关时同样零开销），并协调线性 HDR 输出避免重复色调映射；同时面向 iterationRP、Photon、Complementary Reimagined、BSL 等 LabPBR 光影注入逐片元实体动态 PBR、随动水珠与外形法线管线。无光影环境下亦完善了半透明粒子共享场景深度快照时的附件与复制权限。
- **全量管线预热、提取与绘制解耦及批处理池化**：使用不可变冻结快照将每帧提取与绘制提交严格分离；进图预热覆盖全量 Niagara 定义、多渲染器 GPU 发射器、GPU 排序/场景采集网格、`Plane` 条带背面剔除变体与粒子点光源管线（`ParticleLightRenderer`），同时裁剪死变体并结合 `LumenShaderPipelineCache`、动态 4-MRT 按需开关与 GPU Batch 对象池降低冷启动与实战帧耗。
- **GPU Driven VFX、自适应模拟路由、刀光丝带扫描与实例级材质覆写**：通过 `AdaptiveSimulationRouter` 协同 CPU/GPU 模拟，支持 JSON 丝带 `CustomSideVector` / `setBladeSegment` Catmull–Rom 武器拖尾与零泄漏的实例级 `MaterialParametersOverride`，并由全局粒子预算（`LumenGlobalFxBudget`）与距离动态 LOD（`LumenDynamicLodPolicy`）协同控帧。
- **世界几何/环境缓存、移动参考系与 `/tick` 变速时钟**：缓存方块碰撞体与光照/环境采样并在方块变更时即时失效（`MinecraftWorldGeometryCache` / `MinecraftWorldEnvironmentSampler`），支持移动结构附着（`MovingReferenceFrame`），并通过 `VfxGameClock` 精确遵循 `/tick rate`、`/tick freeze` 与 `/tick step`。
- **跨库生态联动与独立预览视口**：提供零前置 6-DOF 骨骼/插槽附着接口（`VfxBoneSocketRegistry`）、离屏/UI 独立预览视口（`VfxViewportRenderer`）、AnimCue 服务端权威 `epoch` 关键帧事件同步以及专用服务端类加载隔离。
- **集中式显存 / GPU 资源池与 Vibrant Visuals**：统一池化顶点、索引、Uniform 与存储缓冲，减少每帧分配并在重载或切换世界时安全回收，同时支持解析 Bedrock/Minecraft PBR 纹理集（`VibrantTextureSetLoader` / `VibrantMaterialBridge`）。
- **可选运行时 JVM 调优参数**：
  - `-Dlumenfx.disableJsonGpu=true` — 禁用 JSON 粒子 GPU 路径并回退 CPU 模拟
  - `-Dlumenfx.disableNativeVm=true` — 禁用 Niagara VectorVM 原生 SIMD 加速核
  - `-Dlumenfx.maxWorkers=<N>` — 覆盖模拟工作线程池大小

---

## 可选模组兼容

Fabric 版需要对应 Minecraft 版本的 Fabric API。渲染优化、光影和动画模组均为可选。

| 模组 | 依赖类型 | 共装表现 |
| :--- | :---: | :--- |
| **Iris / Oculus** | 可选（Optional） | `26.3` 下兼容 **Iris `1.12+` 的 Vulkan 与 OpenGL 双后端**；`26.2` 下安装 Iris `1.11.x` 时自动选用 OpenGL 后端；全 10 个目标均支持场景颜色/深度/曝光合成与实体动态 PBR（Forge `1.20.1` 兼容 Oculus）。 |
| **Sodium** | 可选（Optional） | 兼容 `0.9.4+` 及旧版 API，同时支持 26.2 / 26.3 Vulkan 与 OpenGL 管线，完整保留区块深度与透明粒子合成。 |
| **GeckoLib（4.x / 5.x）** | 可选（Optional） | 保留原生回调接口语义（不做自动生成粒子）；回调中调用 `LumenFxKeyframeBridge.trigger(...)` 时自动启用 3D 定位点/骨骼姿态跟随与重置清理（详见 [[动画粒子关键帧集成\|GeckoLib-and-KBR-Keyframes-zh]]）。 |
| **KBR / KBR-Lite（KltytonBedrockRuntime）** | 可选（Optional） | 共享渲染兼容，并在 KBR 自动关键帧入口自动分流 LumenFX 与 KBR 暴雪/3D 粒子（避免 KBR 对非 KBR ID 报错，且不受 Mixin 顺序影响），并支持完整版 KBR 原生基岩动画回落。 |
| **PAL / PALMore（PlayerAnimationLibrary / MoreRotation）** | 可选（Optional） | 保留原生回调接口语义（不做自动生成粒子）；回调中调用 `LumenFxKeyframeBridge.trigger(...)` 时自动逐帧追踪玩家骨骼（含原生及 PALMore 3 轴 bend 变形）与动画停止清理。 |
| **合拍（AnimCue，`interactive_animation` 0.1.2+）** | 可选（Optional） | 遵循原版粒子 → KBR → LumenFX 优先级自动播放本地与联机服务端同步场景中的 LumenFX 关键帧，支持多参与者同名定位点隔离、骨骼/bend 3D 跟随与场景结束自动清理。 |
| **`.fx` 资产兼容** | 内置（零前置依赖） | 通过完全独立的净室 `.fx` NBT 解析与编译层（`com.kltyton.lumenfx.effect.asset.fx.*`）将 `.fx` 资产转换为 LumenFX 原生 IR 运行，全 10 个目标可用，不内置亦不依赖 Photon 或 LDLib2。 |

所有可选依赖均使用开放兼容版本范围声明，不锁死单一发行版本。
