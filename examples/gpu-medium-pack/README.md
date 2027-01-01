# 局部液面与烟火体积

这是供宿主调用的外部资源包。加载后用 `VfxEffects.spawn` 播放下表中的 `lfx_lab` 效果。需要支持存储缓冲和间接绘制的计算后端。示例没有全局天气、方块替换或自动生成逻辑。

|名称|观察重点|
|---|---|
|[liquid_shell](assets/lfx_lab/lumenfx/effects/liquid_shell.json)|蓝色悬浮液团的连续轮廓、高光和背面遮挡|
|[two_phase](assets/lfx_lab/lumenfx/effects/two_phase.json)|橙色较轻相逐渐上浮。两种颜色由同一表面上的局部相占比驱动|
|[thermal_exchange](assets/lfx_lab/lumenfx/effects/thermal_exchange.json)|两个入口共用三相表。蓝色冷相先发射，橙色热相稍后进入，达到冷却阈值后转为青绿色|
|[lit_plume](assets/lfx_lab/lumenfx/effects/lit_plume.json)|烟与火共用观察网格。冷色方向光和暖色点光分别参与体积内遮光|
|[mist_volume](assets/lfx_lab/lumenfx/effects/mist_volume.json)|冷烟随流场扩散，浓度高处遮光更强|
|[ember_volume](assets/lfx_lab/lumenfx/effects/ember_volume.json)|观察热源、吸收和上升的烟柱|

## 参数

沿用世界空间 `sprite` 发射器和 `gpu_physics`，默认 `resolution=0` 保留原粒子画法。非零时计算核输出间接四边形，几何容量受同批 128 MiB 预算限制。

- `liquid` 取 8–48。`spacing` 是以方块为单位的格距，`iso` 是密度阈值。重建区以发射器为中心，最外一层保持为空。飞出范围的粒子不贡献区外表面。材质可选开启深度测试和写入，示例依靠最近面遮挡内部和背面。使用透明液体前先检查深度遮挡。
- `phase_fraction` 控制第二相的槽位比例，`density_ratio`、`tension`、`buoyancy` 控制相对质量、界面作用和浮升。`vUv.x` 在两相重建时携带交界处第二相的局部占比，普通贴图需另外设计坐标。这组旧参数不启用相变。
- `smoke`、`fire` 取 8–128。`resolution` 控制投影视线的采样预算，模拟网格仍由原有行宽及容量决定。`extinction` 控制吸收，`anisotropy` 控制散射方向。近距离可见分块，先增加投影精度再评估模拟分辨率。
- 液面扫描完整的 `resolution³` 个采样点，按穿过液面的边预留几何。烟火预留 `resolution²` 个四边形。每个实例向上对齐到 4 个面，每面 236 字节。飘带和重建几何共享 128 MiB，另计密度场、粒子和驱动分配。预算要包括停止发射后仍在消退的实例。

### 同一实例内的相互作用

- `interaction_group` 默认为 0。使用相同正整数的世界空间发射器在同一个特效实例内合作。`contact`、`boids`、`granular` 和 `liquid` 分别只和同一种求解器共享邻域。半径、范围、迭代数、介质和相表要匹配。重建还要求相同的材质名和排序。共享局部网格时各入口须使用相同的中心。
- `phases` 接受 1–16 项，`fraction` 总和为 1。用 `inlet_phase` 固定入口相编号（从 0 开始），省略时依比例分配。不要与旧的 `phase_fraction`、`density_ratio` 或顶层 `tension` 混用。`tint` 表示相的 RGB，透明度仍来自粒子。`vorticity` 控制涡量增强。
- 各相的 `density`、`viscosity`、`tension`、`temperature`、`heat_capacity`、`conductivity` 分别控制相对密度、黏性、界面力、初温、比热和导热。`heat_exchange` 控制与 `ambient_temperature` 的换热。配对填写 `heat_above` 和 `heat_to`，或 `cool_below` 和 `cool_to`。`latent_heat` 会推迟转变。每步最多跳转一次。粒子改变相态后按原始质量与新密度的比值参与压力和液面重建。不能把这些视觉参数当作工程标定材料常数。
- `smoke` 与 `fire` 可使用同一个正组号，最多四个同尺寸、同姿态、同光学设置的网格。各自推进，在视线积分时合成。`lights` 最多四项，`radius=0` 时 `position` 表示朝向光源的方向，正半径表示相对网格中心的点光。`shadow_steps` 控制介质自遮光步数。`history` 控制前帧权重，`edge_sensitivity` 大于 0 时先低分辨率积分再按边界上采样。用 `ParticleFields.withLights` 可对已开启此路径的资产逐帧换灯。

### 平滑液面与散射

- `thermal_exchange` 两个入口都设为 `surface_steps: 16`。此项仅适用于有重建网格的液体，范围为 0–32，同组取相同值。默认 0 沿用旧几何属性。非零时，[示例片元](assets/lfx_lab/shaders/core/liquid.fsh) 用 `effectCustom.xyz` 读取世界法线、`effectParticle.x` 读取以格计的局部厚度、`effectColor.rgb` 读取染色。厚度沿视线累积到首次离开液体或用完步数。缺少场景颜色时退回材质底色。
- `lit_plume` 的两层均设为 `scatter_steps: 3`。0 关闭，1–8 控制每个轴向的采样上限。它在视线的光学重心估算邻域间接光，遇到障碍格即停止。它与 `shadow_steps` 分别控制散射和直射光遮挡。

### 估算液面内存

设 `r = resolution`，`n = max_particles`，`T = floor(float32(iso) × 4096)`。无相变时几何上限为 `min(3r³, 6 × floor(32768n / T))` 个面。一个粒子的核权重累加不超过 32768 个定点计数，每个正密度采样点至少消耗 T 个计数，且最多邻接六条穿过液面的边。双相兼容路径的第二层只提供混合比例。多相颜色另占三个通道。含相变的表允许粒子体积变化，使用 Q7 和完整 `3r³` 面预算。阈值很低时仍以整个网格为上限。

两个 32³ 示例分别预留 39,012 和 34,616 个面（对齐后）。各四个同时存活时共需 69,504,832 字节，约 66.3 MiB。使用 `GpuPhysics.maxOutputQuads(n)` 取得含相变的对齐前上限，`quads` 保持原有的全网格语义。修改溅射核、定点比例或等值面提取方式时，需要同步更新上限证明、测试和两个离线预算器。
