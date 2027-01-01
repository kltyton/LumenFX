# GPU 模拟开发指南

本页对应本地开发源码。随附资源包由调用方选择安装和触发。公开发行版的能力以其随附文档为准。升级前可查阅[迁移说明](../development/gpu-runtime-upgrade/migration.md)。

## 从 JSON 到屏幕

### 1. GPU Runtime

资源重载解析 `EffectDefinition`。每帧，CPU 更新发射时间、姿态和少量输入，判断各发射器能否进入 GPU 路径。模拟核处理出生、积分和死亡。启用物理后，计算核在积分前保存位置，在积分后解算，直接修改显存中的粒子记录。精灵和拖尾核构造顶点及间接绘制命令。常规播放无需逐粒子回读。导入的 Unity、Niagara、Effekseer 资产保留各自的执行限制和回调。

### 2. 不使用节点图

取 [物理示例](../../examples/gpu-physics-pack/README.md) 中的 `colliding_orbs.json`，保留文件中的顶层材质和发射器结构。替换发射器内相应字段即可调整弹性和碰撞窗口。下面是发射器片段。

```json
{
  "simulation_policy": "gpu_required",
  "gpu_physics": {
    "solver": "contact",
    "radius": 0.08,
    "range": 0.4,
    "world_radius": 3,
    "restitution": 0.42,
    "friction": 0.15,
    "iterations": 2
  }
}
```

旧资源无需增加字段。`auto` 沿用自适应路由，`gpu_preferred` 优先使用兼容的 GPU 路径，`cpu_compatible` 强制兼容路径，`gpu_required` 在设备或发射器不兼容时拒绝该发射器。指定 `gpu_physics` 即要求真实计算，不能同时指定 `cpu_compatible`。自定义顶点、首人称专用视图、特殊深度或复杂排序可能限制路由。检查运行日志和预热结果。

### 3. 模块和单位

每个发射器选择一种求解器，位置以方块计，时间以秒计。通用项包括 `max_speed`、`damping`、`wind`、`attraction`、`vortex`、`environment`。`range` 至少为两倍半径。`ballistic` 适用于单粒子运动与绑定几何。群体与液体使用一次邻域力更新。绳布、软体及网格使用 `iterations`。完整取值范围见 [JSON Schema](../../skills/lumenfx-vfx/references/gpu-physics.schema.json)，跨字段约束由 CLI 和 Java 加载器检查。

## 世界与求解器

### 4. Minecraft 世界数据

`world_radius` 为 0 时不读碰撞体，1–4 选取以发射器所在方块为中心的窗口。客户端读取已加载区块的方块碰撞形状，沿 X 合并连续包围盒，相同窗口在当帧复用。`entity_collisions` 另取实体包围盒。`environment` 控制场景风、天气和瞬态冲击的权重。世界输入使用世界空间。`ParticleFields` 能以不可变快照传入方向力、径向力、旋涡、阻力、磁力、冲击波和引力井。

### 5. GPU 碰撞

使用半径膨胀的 AABB，先排除不相交的运动范围，再沿上一帧至当前点扫掠，选最早接触，保留沿表面移动的余量。低速支撑接触抑制弹跳，外力仍能推动粒子。碰撞半径与绘制宽度分别设置。模组方块提供的碰撞形状可参与，纯渲染网格的凸檐、动画及透明区域不会自动成为碰撞面。宿主可提供相邻姿态的碰撞代理。相同局部坐标系中的两份 XYZ 数组按三角形共享索引，单位是方块，每个代理不超过 2,048 个三角形。

```java
var pending = SweptMesh.prepare(origin, previous, current, indices, workers);
// 在宿主更新时读取已完成的结果，保持原有力场和其他输入。
if (pending.isDone() && !pending.isCompletedExceptionally()) {
    handle.particleFields(fields.withCollider(pending.join()));
}
```

保存任务到下一次更新并按姿态序号丢弃陈旧结果。记录失败或取消，完整处理后释放任务引用。静止时传相同姿态，避免重复施加运动。LFSK 也可传 `SweptMesh.fromSkin(origin, previousUpload, currentUpload)`，两个上传实例共享同一资产，宿主负责更新与释放。

### 6. 粒子间物理

`contact` 将同一发射器内的活跃粒子写入空间哈希，检查相邻 27 格和完整格坐标。`neighbors` 限制邻居数及链表遍历。使用穿透修正、恢复系数和摩擦。密集堆叠有近似误差，原子插入顺序也可能改变入选邻居。不同发射器不会自动互撞。

### 7. 群体

`boids` 的 `strength`、`cohesion`、`alignment` 分别调分离、聚合、速度对齐。先在 `shoal` 降低 `max_speed`，再改变搜索范围。过密时先调整初始发射体积，否则邻居上限会主导结果。

### 8. 液体与浅水

`liquid` 第一遍估算紧支撑核密度，第二遍用压力、黏性和内聚力修正速度。`rest_density` 是目标核密度。`shallow_water` 在规则网格上传递水量和水平动量，`wave_drive` 给边界施加动量，波峰压缩产生的泡沫随流输运。带世界窗口时从中心采样水位和流速。[局部液面示例](../../examples/gpu-medium-pack/README.md) 提供液面重建与两相浮升。默认仍用精灵。当前未实现完整 FLIP 或海洋频谱。

### 9. 烟雾与火焰

`smoke`、`fire` 使用三维局部网格，输运浓度、热量与燃料，加入浮力和涡量约束。气体在正向面存储速度，按封闭边界求散度，执行两倍 `iterations` 的交替压力松弛，最后减去压力梯度。求解受稳定步长限制。提高分辨率时需同时评估时间尺度和显存。

### 10. 颗粒

`granular` 使用接触、切向摩擦和短程内聚。`sand` 与 `snowdrift` 可比较松散和黏聚。寿命结束后粒子消失，没有写入永久积雪层。

### 11. 实体粒子化

在模型完成动画、复用到下一实体前调用 `ModelPartCapture`。传入三角形、UV 和 ARGB 贴图，使用 `ParticleSurface.Binding` 选择跟随、消散、重组或变形。面积、顶点和边采样可选。动画帧使用 `buildLike(rest)` 保持面积累计分布。模型不可见部分、镜像、坐标和缩放需由接入者核对。自绘模型可直接向 Builder 提供三角形。示例不会隐藏实体。

### 12. 几何破碎

[Blender 扩展](../../tools/blender/README.md) 在游戏外切割并烘焙碎块。先检查封闭性、切面材质、帧率及兼容报告。运行时可播放转换后的网格或缓存。对封闭凸体也可使用[运行时破碎](../../examples/gpu-fragment-pack/README.md)，将异步切面和 GPU 碎块运动接入宿主的渲染管线。任意模型现场切割和完整刚体堆叠仍需开发。

### 13. 绳索、布料和软体

`rope` 使用相邻链段，`cloth` 使用二维网格，`soft_body` 使用三维晶格。约束迭代读取同一轮快照，按 `compliance` 和时间步计算长度修正。绳首或布料顶边随锚点移动。网格粒子数应与行宽、层数相符，按整组出生。绳和布可用 `bend`（0–1）限制隔点折叠，`pin_end` 可固定末端或底边。软体的 `volume`（0–1）按晶格单元中心的有向体积估计恢复压缩。三者都可设置 `self_collision: true`，用空间哈希排除拓扑相邻的点并修正近距离接触。邻居预算由 `neighbors` 限制。未实现撕裂、三角面连续自碰撞或严格体积守恒。

## 光照与材质

### 14. 动态彩色光

[灯光试验室](../../examples/gpu-lighting-pack/README.md) 的 `rgb_room` 使用已有灯光代理。用同机位空房间校对颜色混合，区分自发光、材质高光和实际投光。

### 15. 动态阴影

`flashlight` 通过聚光灯轮廓请求软阴影。遮挡物还要参与动态投影。阴影分辨率和灯数会影响预算，不能从点光参数推断已经启用了锥体投影。

### 16. 体积

局部聚光和场景高度雾可组合展示光束。`smoke` 和 `fire` 可通过非零 `resolution` 对三维浓度和热量做视线积分，使用方向散射与局部自遮蔽。[体积示例](../../examples/gpu-medium-pack/README.md) 说明参数和容量。尚缺任意灯多重散射和完整场景深度裁剪。

### 17. 表面

实体、方块的材质扩展分别位于 [实体包](../../examples/vanilla-entity-surfaces/README.md) 和 [方块包](../../examples/vanilla-block-surfaces/README.md)。材质参数、供水、表面历史状态和物理求解分别配置。仅有湿润着色不会产生新的水源。

## 接入与诊断

### 18. 事件

`EffectLinks` 由宿主持有，可从其他线程投递，拥有线程执行 `drain()`。订阅按优先级和过滤条件派发。设置队列、递归及每轮生成上限，观察 `rejected()`。使用 `collisions` 和 `transition` 转接已有 Unity 事件。关闭世界时关闭订阅及总线。普通 GPU 接触没有自动回读成 Java 事件。

让水流撞击方块时在 GPU 上产生水花，可直接使用 [impact_spray](../../examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/impact_spray.json)。在子发射器的 `gpu_physics` 内设置下面的字段。

```json
{"solver":"ballistic","on_event":{"source":"cascade","type":"collision","limit":48,"min_speed":1.3,"inherit_velocity":0.22}}
```

源与目标必须属于同一实例并使用世界空间。事件支持 `spawn`、`death` 和 `collision`。碰撞源要开启世界窗口。目标使用无定时发射的弹道精灵，最多 4,096 槽。每步每条路由最多接收 1–256 条，默认 64，超出预算或没有空槽时丢弃，避免覆盖存活粒子。允许一对多，禁止链式转发。

### 19. 时间与缓存

`EffectTimeline` 支持固定频率、延迟、循环、事件标记、单步和时间缩放。`snapshot`、`restore`、`seek` 管理播放时钟。`PoseHistory` 按维度记录姿态。回到历史帧还需恢复真实模拟缓存或重放输入，时钟本身不含 GPU 缓冲。

### 20. AI 外部创作

[创作技能](../../skills/lumenfx-vfx/SKILL.md) 说明本地资源、依赖与验证流程。图片和影片分析先记录可观察事件、时间、尺度与不确定性，再写参数和资源。源工程保留在外部，游戏不加载语言模型。

### 21. 外部工具

[图编辑器与 SDK](../../tools/graph/README.md) 编译可支持的类型化节点，提供 CLI 和预算。独立 Kernel 输出需显式接入消费者。 [glTF 转换](../../tools/gltf/README.md) 可输出静态姿态、动画缓存和蒙皮数据。`GpuSkinning` 接收矩阵或显存切片，产出顶点与附着点切片，调用方负责使用与关闭。通过 `GltfSkinAsset.restSurface().withSkin(instance)` 绑定对应拓扑，把 `ParticleSurface.Binding` 交给句柄。按发射器相对坐标更新关节。位置由 GPU 直接写进表面参数区，面积权重来自静止姿态。暂停时冻结，未暂停的零步长帧仍更新跟随位置。皮肤对象由宿主持有，关闭后绑定回退到静止姿态。请保留源工程和转换报告，检查未支持的扩展。

### 22. Java API 与迁移

由 `VfxEffects.spawn` 创建句柄，使用 `particleFields` 和 `particleSurfaces` 发布不可变输入，生命周期结束时释放。旧 `EmitterDefinition` 构造入口仍可用。手写定义可用 `withSimulation` 搭配 `GpuPhysics.defaults`。反射枚举 record 组件、持久化其位置或依赖旧字符串输出的代码需适配新字段。见 [完整绑定示例](../../examples/gpu-physics-pack/README.md)。

### 23. 联机同步

[同步示例](../../examples/gpu-physics-pack/sync.md) 通过宿主可靠有序通道传输开始、参数更新和停止。`VisualTracker` 管理可见范围和后加入，`VisualReceiver` 在客户端管理句柄。服务端只处理视觉事件，玩法状态由宿主裁定。宿主负责注册、握手、世界切换和关闭。

### 24. 性能与兼容

五个目标版本使用 Fabric，另有 1.20.1 Forge 及 1.21.1、26.1.2、26.2、26.3 NeoForge。旧目标使用 DirectGL，26.2/26.3 有 OpenGL 和 Vulkan 路径。检查设备 Compute、存储缓冲与间接绘制能力。首帧编译单独计时。先记录常态帧时间分位数、活动槽和场景碰撞窗口，再调粒子数、邻居上限、单元格和迭代。网格须保持完整拓扑。常驻粒子每槽 64 字节，物理工作区每槽 96 字节，此外还有渲染输出和参数。

[GpuPhysicsBudget](../../common/src/main/java/com/kltyton/lumenfx/api/client/physics/GpuPhysicsBudget.java) 控制客户端原生 JSON 物理。宿主在读入或更新自己的设置时调用一次。`configure` 的新值在下一批生效。切换到较低上限前，先考虑仍在播放的效果。超出硬上限的发射器可能中断，也可能不再收到事件。

|预设|物理槽|独立世界窗口|事件路由|
|---|---:|---:|---:|
|OFF|0|0|0|
|LOW|8,192|4|64|
|MEDIUM|32,768|8|256|
|HIGH（默认）|65,536|16|1,024|
|ULTRA|262,144|64|1,024|
|CUSTOM|由宿主给定，不能超过 ULTRA 各项上限|同左|同左|

```java
// 对当前客户端的普通 JSON 物理生效。限制全部烟雾的合计容量，禁用火焰解算。
var profile = GpuPhysicsBudget.custom(65536, 16, 128,
        Map.of(GpuPhysics.Solver.SMOKE, 4096, GpuPhysics.Solver.FIRE, 0));
GpuPhysicsBudget.configure(profile.adaptive(true));
// 恢复默认配置时调用 GpuPhysicsBudget.configure(GpuPhysicsBudget.HIGH)
```

`adaptive(true)` 按现有全局负载控制非网格粒子多粒出生的上限。压力持续高于 1.10 达半秒减 12.5 个百分点，低于 0.75 达两秒才恢复一级。下限 25%。既有全局预算仍可进一步限制发射。拓扑网格整组受理，活粒子不会被这一系数缩减。相同方块中心、半径和实体选项共用一次世界窗口，同一表面对象按身份复用。`close()` 请求停止发射，存活粒子仍可能占用预算。每批按声明的最大容量计费，不能用当下可见点数代替。

### 25. 已知上限

默认单批最多 65,536 个物理槽、16 个独立世界窗口，每窗口最多 512 个方块盒及 32 个实体盒。单个表面最多 16,384 个三角形、262,144 个纹素。预算针对计划的最大值预留。读取日志区分窗口截断、路由不兼容和设备失败。不要把编译通过、提交成功或某台显卡的计算耗时视为所有图形后端的画面和性能保证。

### 26. 提交与预算记录

平时无需开启。创建 `GpuPhysicsTrace.start(4096)` 后，宿主在多帧间持有返回的 `Capture`，从其他线程按序号读到 `latest()` 为止。`read(sequence)` 对未发布或已覆盖的槽返回 `null`。结束时 `close()`。只保留一个活动记录器，后启动的会替代原先的。`recordingNanos` 和 `worldScanNanos` 是主机时间，`trackedBytes` 是运行时跟踪的分配量。GPU 执行耗时与驻留量需另外采样。
