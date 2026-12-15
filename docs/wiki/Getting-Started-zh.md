<p align="right">
  <a href="Getting-Started">English</a> | <strong>简体中文</strong>
</p>

# 快速入门与 API 指南

## 安装方式（玩家与整合包）

1. 下载与你当前 Minecraft 版本及模组加载器（NeoForge、Fabric 或 Forge）对应的单一统一 LumenFX JAR 文件。
2. 将 JAR 文件放入 `.minecraft/mods` 目录。
3. 使用 Fabric 时，安装与 Minecraft 版本匹配的 Fabric API。`1.20.1`、`1.21.1`、`26.1.2`、`26.2` 与 `26.3` 的最低 Fabric API 版本依次为 `0.92.11`、`0.116.15`、`0.155.3`、`0.161.0` 与 `0.164.0`。
4. 启动游戏。Iris / Oculus、Sodium、GeckoLib、KBR、PAL 与合拍（AnimCue）均为可选软兼容模组。

如需体验**实体动态 PBR 与表面水效**：
- **实体材质**：安装 **Iris（Forge `1.20.1` 使用 Oculus）** 与支持实体材质的光影（如 iterationRP、Photon 光影、Complementary Reimagined、BSL），在资源包菜单启用内置的 **「LumenFX · 原版实体材质」** 或独立 **「原版方块基础材质」**。通用湿态默认关闭，可在 `config/lumenfx/entity-surfaces.json` 中调整并按 `F3+T` 热重载。
- **下雨积水与客户端扩展**：想要开箱即用的真实降雨、地面积水、淋湿水珠和屋檐滴水，可以直接装配套附属模组 **[落雨 (Luoyu)](https://github.com/kltyton/Luoyu)**。其他模组也可以通过 `EntitySurfaceOverlays` 与 `WorldSurfaceOverlay` 接入自定义表面状态或世界覆盖层，详见 [实体动态 PBR 指南](Entity-Dynamic-PBR-Surface-zh.md)。

> 在 **Minecraft 26.2 与 26.3** 上，没有“Vulkan 版”与“OpenGL 版”之分。单一统一 JAR 会在环境支持时自动使用 Vulkan，在需要时自动回退至 OpenGL。

---

## 支持目标与 Maven 坐标（`0.4.7` 全目标同步）

全部 10 个目标均使用 Maven 组 `com.kltyton.lumenfx`，可通过 [Sighs Maven](https://maven.sighs.cc/repository/maven-public/) 查询各构件已发布的版本。

| Minecraft 版本 | 加载器 | Artifact ID | 版本 | Java 版本 | 图形后端策略 |
| :---: | :---: | :--- | :---: | :---: | :--- |
| **26.3** | NeoForge | `lumenfx-neoforge-26.3` | `0.4.7` | Java 25 | 动态 Vulkan 优先（Renderpearl + OIT）/ OpenGL 自动回退 |
| **26.3** | Fabric | `lumenfx-fabric-26.3` | `0.4.7` | Java 25 | 动态 Vulkan 优先（Renderpearl + OIT）/ OpenGL 自动回退 |
| **26.2** | NeoForge | `lumenfx-neoforge-26.2` | `0.4.7` | Java 25 | 动态 Vulkan 优先（Renderpearl + OIT）/ OpenGL 自动回退 |
| **26.2** | Fabric | `lumenfx-fabric-26.2` | `0.4.7` | Java 25 | 动态 Vulkan 优先（Renderpearl + OIT）/ OpenGL 自动回退 |
| **26.1.2** | NeoForge | `lumenfx-neoforge-26.1.2` | `0.4.7` | Java 25 | 统一 `LumenGpu` DirectGL（原生 OpenGL） |
| **26.1.2** | Fabric | `lumenfx-fabric-26.1.2` | `0.4.7` | Java 25 | 统一 `LumenGpu` DirectGL（原生 OpenGL） |
| **1.21.1** | NeoForge | `lumenfx-neoforge-1.21.1` | `0.4.7` | Java 21 | 统一 `LumenGpu` DirectGL（原生 OpenGL） |
| **1.21.1** | Fabric | `lumenfx-fabric-1.21.1` | `0.4.7` | Java 21 | 统一 `LumenGpu` DirectGL（原生 OpenGL） |
| **1.20.1** | Forge | `lumenfx-forge-1.20.1` | `0.4.7` | Java 17 | 统一 `LumenGpu` DirectGL（原生 OpenGL） |
| **1.20.1** | Fabric | `lumenfx-fabric-1.20.1` | `0.4.7` | Java 17 | 统一 `LumenGpu` DirectGL（原生 OpenGL） |

---

## Gradle 接入配置（模组开发者）

### NeoForge / Forge（`build.gradle`）

```groovy
repositories {
    maven {
        name = 'Sighs Maven'
        url = uri('https://maven.sighs.cc/repository/maven-public/')
    }
}

dependencies {
    implementation 'com.kltyton.lumenfx:lumenfx-neoforge-26.2:0.4.7'
    // 可选：通过 jarJar 将 LumenFX 内嵌进你的模组
    // jarJar('com.kltyton.lumenfx:lumenfx-neoforge-26.2:[0.4.7,)')
}
```

### Fabric（`build.gradle`）

```groovy
repositories {
    maven {
        name = 'Sighs Maven'
        url = uri('https://maven.sighs.cc/repository/maven-public/')
    }
}

dependencies {
    modImplementation 'com.kltyton.lumenfx:lumenfx-fabric-26.2:0.4.7'
}
```

---

## Java 客户端 API 快速上手

所有受支持的特效格式（LumenFX JSON、Effekseer `.efkefc` / `.efk`、独立 `.fx` NBT 档案、Unity 导出资源与 UE Niagara 编译资源 / `.uasset`）共用同一客户端入口：`com.kltyton.lumenfx.api.client.VfxEffects`。面向需要动态输入或触发器的 Effekseer 特效，可使用 `com.kltyton.lumenfx.api.client.effekseer.EffekseerEffects`（`spawn`、`setDynamicInput`、`sendTrigger`）；实体动态 PBR 策略与法线烘焙接口位于 `com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays`，镜头震动与模型材质槽位覆写接口分别位于 `VfxCameraShakes` 与 `MaterialSlotOverlays`。

### 生成特效实例

```java
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier; // 1.20.1 / 1.21.1 使用 ResourceLocation
import net.minecraft.world.phys.Vec3;

if (VfxEffects.hasEffect(Identifier.parse("my_mod:magic/rune_stream"))) {
    EffectHandle handle = VfxEffects.spawn(
            clientLevel,
            Identifier.parse("my_mod:magic/rune_stream"),
            new Vec3(x, y, z),
            seed
    );
}
```

### 更新位置、姿态、颜色与光束终点

```java
// 更新世界坐标位置
handle.moveTo(new Vec3(nextX, nextY, nextZ));

// 更新完整姿态：世界位置、归一化旋转四元数与整体缩放
handle.setPose(new EffectHandle.Pose(position, rotationQuat, 1.0f));

// 设置实例级 RGBA 颜色乘数
handle.setColor(1.0f, 0.85f, 0.4f, 1.0f);

// 设置光束（BEAM）渲染器的世界终点坐标
handle.setBeamEnd(targetWorldPos);

// 双端点刀光扫掠（在刀根与刀尖之间按 Catmull-Rom 样条生成严丝合缝的双边缘网格，v=0..1）
handle.setBladeSegment(bladeBaseWorldPos, bladeTipWorldPos);
// handle.clearBladeSegment(); // 恢复默认姿态驱动丝带模式

// 实例级覆盖普通 JSON 材质的 MaterialParameters（vec4），多个实例可共享同一套自定义 GLSL 着色器
handle.setMaterialParameters(1.0f, 0.35f, 0.9f, 0.25f);
// handle.clearMaterialParameters();

// 面向需要宿主速度的 Niagara 特效，在同一步发布姿态、宿主位置与速度
handle.setPoseAndActorPosition(pose, actorPos, velocity);
```

### GPU 预热、移动结构附着、世界环境采样与跨库 SPI

```java
// 可选主动预热 JSON GPU Compute 引擎（资源重载与首帧也会自动预热）
VfxEffects.prewarmGpuEngine();

// 采样 Minecraft 世界光照、群系色调、风场、降水与水下介质信息
var env = VfxEffects.sampleWorldEnvironment(clientLevel, worldPos);

// 将特效附着到载具/移动结构，自动继承线速度与角速度
var attachment = new com.kltyton.lumenfx.api.client.attachment.MovingStructureAttachment(handle, localOffset);
attachment.updateTransform(framePosition, frameRotation, 1.0f, 1.0f, 1.0f, worldTimeSeconds);

// 注册零硬依赖骨骼/Socket 姿态提供器，供动画运行时提供最终世界姿态
com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry.registerProvider(
        "my_anim_runtime", 100, (entity, socketName, partialTick) -> sampleSocket(entity, socketName, partialTick));

// 面向 UI 3D 视口离屏预览特效并查询后端能力
var viewport = new com.kltyton.lumenfx.api.client.viewport.VfxViewportRenderer();
var caps = com.kltyton.lumenfx.api.client.viewport.VfxViewportRenderer.queryCapabilities();

// 查询只读性能遥测与运行时能力标识
var telemetry = com.kltyton.lumenfx.api.client.LumenFxDiagnostics.snapshot();
```

### 渲染器附着点跟踪

如果特效位置由实体渲染器或方块实体渲染器在渲染阶段更新（而非每个客户端 tick 更新）：

```java
handle.trackRenderSamples(); // 在 spawn 后调用一次即可
```

启用后，当附着目标离开视野或停止提交渲染样本时，新粒子发射会自动暂停，而已经出生的粒子会继续自然播放至寿命结束。

### 生命周期与自动清理

- **`handle.isAlive()`**：特效自然结束、手动关闭并排空，或因切换维度 / 资源重载（`F3+T`）而失效时返回 `false`。
- **`handle.close()`**：立即停止新粒子发射，允许已有粒子与拖尾平滑播放完毕后再回收资源。
- **切换世界与资源重载**：切换客户端世界时自动清理旧实例；按 `F3+T` 重载资源包时原子发布全新不可变定义并安全释放旧管线。
