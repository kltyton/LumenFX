# LumenFX for Blender

这是 Blender 5.3 起的外部创作扩展。它从当前视图层读取选中对象的求值结果，直接写出 Minecraft 资源包。扩展不安装到游戏里，无需单独安装 Python 包。

## 安装与导出

从仓库根目录执行以下命令。将 `OUT` 换成已有的工作目录，按需将 `blender` 换为 Blender 可执行文件。

```shell
blender --background --factory-startup --command extension build --source-dir tools/blender/lumenfx_blender --output-dir OUT
blender --background --factory-startup --command extension validate OUT/lumenfx_blender-0.1.0.zip
```

1. 在 Blender 偏好设置的扩展菜单使用 **Install from Disk**，选择上面生成的扩展 ZIP，启用 LumenFX。
2. 在对象模式选择网格或集合实例。可从 **Add → LumenFX Block and Player Guides** 添加 1 m 方块与 0.6 × 0.6 × 1.8 m 角色参照。**LumenFX Surface Distribution Preview** 在当前活动网格上按三角形面积散布十字标记，按 F9 可调整数量与种子。预览是静态分布参考，游戏中会重新采样。辅助对象不导出，可撤销。
3. 从 **File → Export → LumenFX Resource Pack** 选择输出 ZIP 路径，设置资源 ID，例如 `demo:wind/petals`。先打开 **Check selection without writing** 可只做检查。选项可保存为 Blender 操作预设。
4. 将导出的资源包 ZIP 放到客户端的资源包目录并启用。发射器模式可通过现有 API 播放该 ID，骨骼与体积模式由宿主绑定数据。相邻的 `.lumenfx-report.json` 是创作端报告，含依赖项及 SHA-256、采样变换、兼容性警告、材质与可选源属性。报告可能含制作工程对象名称，按需保留在工作目录。

`Mesh particles` 输出带材质段的 LFMesh 3。分布模式从三角面、三角边或面角发射精灵。边包括三角化后的内部边，UV 缝可能有重复角点。点云使用顶点遍历。源坐标按 (X, Z, −Y) 转为游戏坐标，再乘 Blender 的米制比例及 **Blocks per metre**。**Active object** 固定使用开始导出时活动对象的逆矩阵，可保留后续动画的相对位移。

将轴对齐网格的点域三维向量属性命名为 `lumenfx_field`，再与一个或多个发射对象一同选择，可将向量场以 LFVF 1 绑定到同一帧的所有发射器上。每轴 2–128 个等距采样中心，维度可以不同。每个中心只能有一个点，不得缺采样。向量随物体的线性变换进入方块空间。该网格仅作为场数据，不生成可见粒子。

## Geometry Nodes、曲线与点云

### 曲线转带状或管状网格

选择贝塞尔曲线、毛发曲线对象或输出曲线组件的 Geometry Nodes 对象，导出时选择 **Curve profiles**。可在时间轴对控制点、物体变换和节点输入打关键帧。开启 **Bake scene frame range** 后，扩展逐次复制当前求值曲线，在临时场景中用 Blender 的 Resample Curve 和 Curve to Mesh 生成 LFMesh，再为各采样设置开始时间和持续时间。

- **Ribbon** 沿曲线框架生成双面带。**Tube** 使用 3–32 边圆形截面，开放端封口。沿线取样数由 **Samples per strand** 控制，闭环也按同一数量重采样。
- **Width in local units** 是对象局部空间的带宽或管径，随物体变换缩放。开启 **Multiply by curve radius** 后再乘曲线各点的半径。毛发半径往往很小，先关闭此项检查尺寸。
- 每个对象每帧最多 50 万个面角，每包至多 256 个对象与帧的组合。已有倒角导致曲线组件消失时请直接使用 **Mesh particles**。实例需先实体化。混合输出中的其他组件应另行导出。
- 这种带子固定在三维空间，游戏里不会自动朝向相机。它适合预制光带、线缆和毛发轨迹。需要展开 UV、程序纹理或距离场时，请在原工程的副本完成曲线转网格和 UV 展开，再使用网格烘焙。

### 从命名属性创建粒子

在 Geometry Nodes 中用 **Mesh to Points** 或 **Distribute Points on Faces** 得到点云，通过 **Store Named Attribute** 保留点域属性。也可直接选择没有面的网格。导出时启用 **Map point attributes**，填写实际属性名。空白表示跳过该通道。以下示例把对象局部的速度转换为游戏每秒位移，并保留每个点自己的方向与透明度。

```python
import bpy
bpy.ops.export_scene.lumenfx(filepath=bpy.path.abspath("//sparks.zip"),
    effect_id="demo:sparks", point_state=True, point_velocity="wind",
    point_radius="radius", point_color="ink", point_lifetime="life", attributes=True)
```

| 入口 | 需要的点域数据 | 写入游戏资源 |
| --- | --- | --- |
| Velocity | Vector，局部单位每秒 | 线性变换后，单位方向写入 LFMesh 法线，模长写入 `start_speed` |
| Radius | Float，正半径 | 两倍半径写入 `width` 与 `height`。非等比变换使用保持体积的等效比例 |
| Tint | Color 或 Byte Color | 线性 RGBA 顶点色。未指定时点云沿用 Color 或首个颜色层 |
| Lifetime | Float，正秒数 | 静态粒子使用该寿命。动画采样时，在下一采样起点或片段结束时截断 |

单次点云发射按顶点顺序遍历。相同速度大小、直径和寿命的点共用发射器。三项按单精度值分组，颜色和方向不同仍可合批。若分组过多，先在节点中对标量分档，或缩短片段。动画会重复创建采样快照。已经烘焙好位置且无需帧内运动时，速度字段留空，避免额外位移。粒子球半径与碰撞设置需单独配置。

### 查看转换结果

伴随报告的 `sources` 按选中对象列出几何节点组、连接至活动输出的节点类型、形态键、可见模拟修改器及可识别的缓存状态。`outputs` 列出实际输出类别。集合实例的明细按求值对象保存在 `frames[].objects`。节点列表用于排查来源，嵌套组可能包含未选中的条件分支。节点图本身留在 Blender 工程。

`compatibility` 汇总输出资源类别、采样方式、未转换项及仍需烘焙的材质通道。点属性分组见每一帧对象的 `points_mapping` 或 `vertices_mapping`。启用 **Source attributes** 后还会记录每个源点所属的组号与点域属性。动画布料或软体缓存标为 `live` 时，请在 Blender 先烘焙，再按步长导出。缓存状态为 `unknown` 时需在来源工程检查。

## GPU 骨骼与粒子表面

选中一个有 Armature 修改器、相对形态键或两者兼有的网格，骨架可一起选中。使用 **GPU armature and shape keys**，开启 **Bake scene frame range**，按需要调大采样间隔。每个采样保留关节矩阵和可选的形态键权重。约束、父子运动与骨架整体移动会反映到矩阵里。关闭动画时只保存当前姿态。

例如输入 `demo:flag`，在 `assets/demo/lumenfx/` 下得到以下数据。

| 路径 | 使用方式 |
| --- | --- |
| `skins/flag.lfskin` | 原生 LFSK 1，包含绑定顶点、拆分法线、三角形、权重、逆绑定矩阵和初始姿态。关节编号对应报告的 `skin.joints` |
| `meshes/flag.lfmesh` | 绑定姿态 LFMesh 3，保留活动顶点色、UV 与材质段，三角形顺序和镜像绕序与 LFSK 一致 |
| `skins/flag.lfpose` | [宿主读取示例](examples/BlenderPoseClip.java)使用的 LFP1 姿态缓存。游戏端没有自动注册此格式或创建特效 |
| `skins/flag.lfmorph` | 选中带形态键的网格时额外写出 LFM2。包含逐面角的位置、法线及切线增量，采样权重与姿态缓存同步。键名按导出顺序见报告 `skin.morph.keys` |

在资源准备线程中限制输入大小，读取上述三个文件。示例中的 `poseInput` 为输入流，`skinBytes` 和 `meshBytes` 是字节数组，`id` 是该资源的标识。

```java
var clip = BlenderPoseClip.read(poseInput, skinBytes, meshBytes);
var mesh = StaticMeshGeometryLoader.load(meshBytes, id);
var source = ParticleSurface.builder().mesh(mesh, 1, slot -> true).build();
GpuSkinning.precompile();
```

渲染线程上先检查 `GpuSkinning.supported()`。在渲染通道外创建并持有下面的对象，整个动作期间只上传一次姿态缓存。对同一动作的多个实例可复用 `resident`。

```java
var gpu = GpuSkinning.open();
var resident = clip.upload();
var instance = gpu.upload(clip.asset());
var binding = new ParticleSurface.Binding(source.withSkin(instance), ParticleSurface.Motion.FOLLOW, 0);
handle.particleSurfaces(Map.of("dust", binding));
// 每次更换采样帧，在粒子更新前调用
resident.update(instance, elapsedSeconds % clip.durationSeconds());
```

将 `dust` 替换为现有发射器名。需要其他绑定时一并传入。停止后先解除绑定，再依次关闭实例、姿态缓存与 GPU 会话。显存有限时可省去 `clip.upload()`，改为 `clip.update(instance, elapsedSeconds)`，每次仅上传当前关节矩阵。两条路径都采用保持前一采样的方式，时间超界时夹到首尾。粒子分布权重依据绑定表面积，蒙皮更新位置，纹理可用 `ParticleSurface.Builder.texture` 另行提供。

使用形态键时，资源准备线程额外调用 `GltfMorphAsset.read(morphInput, clip.asset())` 和 `GpuSkinning.precompileMorph()`。将返回的形态资源传入 `gpu.uploadMorphed(morph, List.of())` 创建实例。每次更新姿态前调用 `instance.sampleMorph(t)`，随后调用 `resident.update(instance, t)`，两者使用相同的循环内时间。也可以用 `setMorphWeights(float[])` 覆盖动画权重。希望粒子按变形后的面积分布时，在更新前调用 `instance.setDynamicAreaSampling(true)`。

只有形态键时，导出器用单个关节记录对象运动。支持链式相对键、顶点组遮罩及静音键。关闭 **Show Only Shape Key**。形态键与骨骼同时存在时先变形再蒙皮，按完整时长均匀采样，步长除不尽时会读取子帧。中间帧使用法线及切线线性增量，曲面光照可能与 Blender 重新计算的结果有差异。

每个网格最多 50 万个面角，关节数上限 65536，每个面角 1–64 个非零权重。粒子表面额外限制为 16384 个非退化三角形，必须保留全部材质段。最多采样 256 帧，矩阵数据最多 64 MiB，相对键最多 64 个且增量平面最多 64 MiB，同时受所选预算限制。保持网格相对骨架的变换不变。存在绝对形态键、切线手性翻转、分段弯曲骨、保体积蒙皮、包络、无权重面角或其他修改器时，请改用 **Mesh particles** 烘焙最终表面。

LFP1 为小端序，依次存储四字节标记 `LFP1`、采样数与关节数（各 uint32）、步长与总秒数（各 float64）、LFSK 与 LFMesh 的 SHA-256（各 32 字节）。余下按采样和关节顺序排列方块空间的列主序 4×4 float32 矩阵。示例会校验绑定资源、长度、初始姿态与仿射变换。

## 动画力场与碰撞代理

在对象模式选择 Blender 力场和作为碰撞面的网格，使用 **Particle fields and swept colliders**。可以只选力场或只选碰撞面。启用 **Bake scene frame range** 后，导出器逐帧读取位置、方向、强度、形态键及修改器求值结果。无需先把形变转成刚体。每帧合并至多 32 个场和 2048 个碰撞三角形，最多 6144 个顶点、256 个采样。网格保持首帧的三角剖分。顶点编号与多边形拓扑必须稳定，重网格等操作请另做低模碰撞代理。实例请先实体化。

| Blender 输入 | 运行时含义 |
| --- | --- |
| Wind、Force、Vortex、Drag、Magnetic | 依次对应定向、径向、旋涡、线性阻力和磁力。朝向取变换后的局部 +Z。Drag 使用 Linear，其他场读取 Strength |
| Sphere、Tube、Cone | 对应球、圆柱和圆锥。Maximum Distance 用作半径或轴向半长，有径向上限时单独用作半径。没有上限的场由 **Unbounded field radius** 限定 |
| 网格、布料、软体、形态键或已烘焙刚体 | 按求值后的顶点坐标形成连续两次采样间的三角形扫掠面，支持移动锚点。不会在游戏中启动 Blender 求解器 |

力场强度与衰减指数按游戏参数解释，不能复现 Blender 的所有单位、噪声、吸收、单侧与二次阻力。带场的对象仅作为力场。采用场景单位和导出比例，数据只保存局部坐标。校验时请看报告中的 `physics`、`unsupported` 与采样时间。

例如 `demo:fan` 会生成 `assets/demo/lumenfx/physics/fan.lfpc`。宿主使用 [BlenderPhysicsClip.java](examples/BlenderPhysicsClip.java) 读取它。给目标效果配置世界空间的 `gpu_physics` 发射器，例如 `local_space: false`、`simulation_policy: "gpu_required"`、`gpu_physics: {"solver":"ballistic","radius":0.025}`。普通局部空间发射器不消费宿主场。此模式只输出绑定数据，不会自动播放效果。

```java
// 在资源准备线程读取，流由调用者关闭
var clip = BlenderPhysicsClip.read(input);
// 在有界工作线程池准备下一次模拟的不可变快照
var pending = clip.prepare(previousOrigin, origin, previousSeconds, seconds, workers);
// 由宿主按模拟步序号发布已完成的结果，切换世界或回放跳转时丢弃旧任务
if (pending.isDone()) handle.particleFields(pending.join());
// 解除绑定时调用 handle.particleFields(ParticleFields.EMPTY)
```

时间以秒为单位，首尾夹取，场和采样位置在帧间线性插值。遇到循环边界、瞬移或暂停时把前后锚点和时间设为同一值，防止错误的长距离扫掠。同一快照可以供多个句柄共享，绑定会替换整个快照，其他自定义场需由宿主合并。运行时每次模拟前应提供对应两时刻的快照，不能反复使用上一帧仍在运动的碰撞体。

LPC1 为小端字节序。头部依次为四字节标记 `LPC1`、采样数、力场数、顶点数、索引数（各 uint32）、采样步长和总秒数（各 float64）。每个场使用两个 uint8 保存上表中从 1 开始的种类与形状编号，随后是 uint32 三角形索引。每帧先保存所有场的中心 XYZ、轴 XYZ、半径、半长、强度和衰减指数，再保存全部顶点 XYZ，均为 float32。

## 破碎与碎片动画实验

选中一个网格对象，移动时间轴到破裂起始帧，再用 **Add → LumenFX Fracture and Bake**。建议先用封闭凸体试 6 块、36 帧。操作读取当前帧的修改器求值结果，切面采用平面法线、投影 UV 和独立材质槽。默认使用凸体切割。开放曲面、体积不守恒的切割和超过 64 块的结果会报告错误。不同分区方法的输入如下。

| Partition | 输入与结果 |
| --- | --- |
| Voronoi | 默认单个封闭凸体。按体积分布生成种子，按种子间的等距平面切割并封口 |
| Grid | 默认单个封闭凸体。沿世界 XYZ 轴等分包围盒，只保留有体积的交集 |
| Loose parts | 同一网格内互不相连的封闭凸体。每个外壳独立保留，适合装甲或零件。可在副本上先用 Blender 的 Join 合并多个对象 |
| Material sectors | 单材质凸壳整块保留。混合材质的凸壳按同一材质槽、共面且连通的面片分区，各区边界连到体心生成闭合实体。同一材质在不同平面上可能得到多块。凹面片请先拆成凸区 |
| 3D cursor impact | 在场景内放置 3D 光标，以米设置球形撞击范围。只对与球相交的格子执行二次 Voronoi 切割，其他格子作为固定凸包参与碰撞。开启 **Irregular hit boundary** 可把初始网格换成不规则 Voronoi 区域。接触一个格子会激活整个格子，球半径不能精确限定裂纹边缘 |

**Exact solid intersections** 可在 Voronoi、Grid 和 3D cursor impact 中启用，对应 `exact=True`。输入须为单个连通、封闭、无自交的流形，允许凹槽和贯通孔。Blender 求出每个分区与原物体的布尔交集，再按连通性分离。一个分区可能得到多块，也可能完全为空。撞击球完全落在孔里时不会激活碎片。种子只从实体内部选取，过薄的形状可能采样失败，可改用 Grid。每次操作最多 192 次布尔求交、64 块碎片，逐次检查体积相对误差不超过 0.01%。可见几何保留孔洞，Bullet 接触仍按每块的凸包估算。凹槽附近可能发生提前接触。

**Cut levels** 可设为 1–3。每多一级，每块可动碎片再以两个 Voronoi 区域细分。**Sibling break impulse** 大于零时，同级子树依次通过最近碎片相连，建立超过阈值后断开的 Bullet 固定约束。冲量来自一次径向力场，局部撞击则根据光标至物体中心的方向和距离衰减设置初速度与自旋。**Reverse clip for reassembly** 会反放烘焙结果。导出重组片段时，选用能整除总帧数减一的采样步长，确保包含最后的拼合帧。

每块碎片保留层级路径、固定标记、源材质槽（混合槽或未按材质分区时为 −1）、体积和质量。导出报告中的 `inertia_kg_m2` 是均匀密度下绕质心的 3×3 惯性张量，沿 Blender 局部 XYZ 轴按行展开。报告依据封闭网格的四面体积分计算，Bullet 求解时自行估算凸包惯性。分区和约束都由外部工具预先计算，游戏播放的是离线网格动画。

碎片在临时场景内使用 Blender Bullet 的凸包刚体和水平碰撞面模拟，质量按密度与体积计算，最低为 0.001 kg。动画写入新集合中每块碎片的位置和四元数关键帧，原场景的刚体世界和时间范围保持不变。模拟不包含用户场景的其他碰撞体。默认保留源对象可见，检查时可勾选 **Hide source in viewport**。这只影响视口，渲染前还需按实际需要设置源对象的可渲染性。

保持碎片选中，导出时选择 **Mesh particles**，启用动画与 **Use fragment clip when selected**。导出器使用碎片起止帧，默认每个碎片的每个采样生成一个定时发射器。乘积超过 256 时可启用合批、增加采样步长或分批导出。若用 **Surface distribution**，则会按碎片表面分布输出精灵。结果是离线采样的动画，游戏里不会重新解算碰撞或按玩家输入改变裂纹。

**Batch fragment meshes by frame** 对应 `batch_fragments=True`。同一采样帧的碎片共用一个发射器和一份网格。合批保持三角形顺序，只拼接相邻的同材质段。报告的 `batch` 字段记录每个碎片的面角、索引起点和数量，`surface` 指向共享发射器。两份蓝釉陶板示例均使用此方式，36 帧每 3 帧取样，共 12 个发射器。

启用条件为打开动画，选择同一 UV 层数的纯碎片网格，每帧至多 64 块，关闭距离场。混入额外粒子或需要独立碎片控制时请使用默认导出。合批会让静止碎片在不同帧的网格中重复存储。用报告中的 `bytes` 和 `emitters` 对照两种模式，再决定是否使用。材质段可能仍需分次绘制。

下面的实验在独立 Blender 后台进程中创建一个上釉陶石，导出 7 块 × 32 帧的 `experiment:fracture/ceramic`、可编辑的 `ceramic.blend` 和三张 Blender 预览。输出目录应为空，去掉 `--render` 即跳过预览。

```shell
blender --background --factory-startup --python-exit-code 1 --python tools/blender/examples/fracture.py -- OUT --render
```

### 带孔拱框

[拱框示例](examples/arch.py) 从一个带贯通孔的双材质网格开始，在右上方施加局部撞击。青釉、深色内缘和裸露陶土各用一个槽。示例保留可编辑的 `arch.blend`，另导出 `experiment:fracture/arch`，32 帧每两帧采样一次，共 16 个发射器。输出目录须已存在。

```shell
blender --background --factory-startup --python-exit-code 1 --python tools/blender/examples/arch.py -- OUT --render
```

### 局部撞击与重组

以下示例从同一块蓝釉陶板生成两种破口。每条命令都保存可编辑的 Blender 工程、独立资源包、报告及四帧预览。第一条用 5 × 1 × 3 格子，中心一格打成 6 块，播放 ID 为 `experiment:fracture/slab`。第二条用 12 个初始 Voronoi 区域，播放 ID 为 `experiment:fracture/ceramic_impact`。

```shell
blender --background --factory-startup --python-exit-code 1 --python tools/blender/examples/impact.py -- OUT --render
blender --background --factory-startup --python-exit-code 1 --python tools/blender/examples/impact.py -- OUT --irregular --render
```

在已启用扩展的 Blender 中选中一个凸体，可按以下方式制作有断裂阈值的两级碎片并反向重组。第一层沿 X 切成两块，第二层各自生成两个子块。提高阈值会使子块更难分离。

```python
import bpy
bpy.ops.object.lumenfx_fracture(method="GRID", grid=(2, 1, 1), levels=2,
                               bond=20, frames=31, reassemble=True, hide_source=True)
bpy.ops.export_scene.lumenfx(filepath=bpy.path.abspath("//reassemble.zip"),
                            effect_id="demo:reassemble", animation=True, step=2)
```

### 冰晶雕像与玻璃

两个原创场景演示如何把多个凸体放入同一个 Bullet 刚体世界。每条命令从独立的出厂场景运行，输出可编辑的 `.blend`、资源包 ZIP、依赖报告及四张 Cycles 预览图。移除 `--render` 可跳过预览。

```shell
blender --background --factory-startup --python-exit-code 1 --python tools/blender/examples/ice_and_glass.py -- OUT ice_owl --render
blender --background --factory-startup --python-exit-code 1 --python tools/blender/examples/ice_and_glass.py -- OUT glass --render
```

| 资源包及播放 ID | 制作方式 | 发射器预算 |
| --- | --- | --- |
| `ice_owl.zip` · `experiment:fracture/ice_owl` | 刻面冰鸮的头部和躯干各切为三个 Voronoi 单元，耳、翼、眼和喙分别保留为独立凸体。沿雕像质心向外散开 | 13 块 × 18 次采样，234 个 |
| `glass.zip` · `experiment:fracture/glass` | 以偏离中心的撞击点划出放射裂纹，再加四条横裂纹。把每片轮廓挤出成有厚度的闭合棱柱，单独着色断边并赋予前后速度与自旋 | 12 块 × 21 次采样，252 个 |

把表中需要的 ZIP 作为客户端资源包启用，使用宿主模组已有的特效播放接口传入对应 ID。播放原点位于模拟地面的中心，原尺寸为每米一方块。两件物体起始时悬在地面上方。场景中的地面、灯和相机仅作 Blender 预览。要修改动画，可打开对应工程，编辑碎片关键帧，选中所有碎片后按 **Mesh particles**、动画开启、采样步长 2 重新导出。

这两个实验以 30 帧每秒模拟。第一帧是拼合形态，第二帧用运动学位姿指定初速度和自旋，第三帧交给 Bullet 求解。每秒导出 15 次采样。玻璃从第一帧就有预切断边，不会根据玩家攻击位置动态生成裂纹。导出使用带透明度的颜色和独立材质段，渲染时不计算真实玻璃折射。场景中物体的密度和尺寸用于示范质量分配。

## 距离场、材质与体积

**Bake signed mesh distance** 会在效果包中增加 LFDF 1 文件与显式的网格清单。启用后，网格采样 API 可以从该资源取得有符号距离。先焊接缝隙，检查法线方向并确保物体封闭。导出器按扫描线交点奇偶性确定内部，用 Blender 的 BVH 计算最近三角面距离。负值在内部。低、中、高档在最长轴上分别取 29、57、85 个采样点，生成三个层级的 8³ R8 砖块，相邻砖块复用边缘。细薄部件、自相交面和小于体素的空腔可能失真。这个选项不会自动为所有场景对象开启碰撞。

**Cycles color and opacity** 可在 128–2048 像素之间选择。选中带有效、无重叠渲染 UV 的网格，确保每个槽位都接有 Principled BSDF。扩展在独立临时场景中对求值副本执行无光照烘焙，将程序节点的基础色和透明度编码成 RGBA PNG。原节点、选择、渲染引擎和对象保持不变。每帧每对象的材质图像合计最多 1600 万像素。先将实例实体化。需要原场景中其他对象、摄像机或光照的节点在隔离场景中可能得到不同的结果。

**Cycles surface channels** 在 Mesh particles 模式选择烘焙分辨率后可启用。逐帧对每个材质槽输出以下四张 PNG 和一个预览片段着色器。每对象每帧最多 4194304 个采样像素，多个槽合计计算。相同贴图跨帧复用。参数来自连接到 Cycles 输出的 Principled BSDF，动画中的关键帧、程序遮罩和形态键可一起导出。

| 纹理接口 | 数据 |
| --- | --- |
| `Sampler0` | sRGB 基础色，线性透明度 |
| `LfxChannels` | RGBA 依次是线性粗糙度、金属度、涂层权重、透射权重 |
| `LfxNormal` | 切线空间法线，已按 LFMesh 的 V 坐标翻转绿色通道 |
| `LfxEmission` | 线性发光 RGB。乘材质参数第二项还原该帧强度，保留大于 1 的发光值 |

配套着色器使用固定方向的布光，透射近似为透明度变化，适合快速检查材质层和动画。宿主可以保留贴图、替换 `fragment_shader` 接入自己的场景光照与折射。预览不包含场景反射、真实透射或完整的 Cycles 光照。默认导出仍使用原有基础色模式。

**Sparse volume asset** 是独立的数据导出模式。选择一个文件型 OpenVDB 体积，或已有缓存的 Mantaflow 气体域。需要单精度、背景值为零的 `density` 网格，`flame` 可选，它们必须共享线性坐标系。OpenVDB 路径使用 Blender 安装自带的 `openvdb` Python 模块。自适应和噪声升采样气体域请先另存为 OpenVDB。序列需保持采样尺寸一致。低、中、高档限制每轴最多 64、128、192 个体素，同时检查磁盘数据和运行时展开图集的体积。

体积模式输出 `assets/<namespace>/lumenfx/sparse_volumes/<path>.lfst`。这是单级 RG16F 稀疏体积，R 存密度，G 存火焰，16³ 数据页各带一圈临近体素。请在已有的体积材质或稀疏体积数据接口中引用该 ID 并控制帧索引。包内没有自动生成的播放效果、火焰着色器或模拟器。

## 兼容性与烘焙

| 类别 | 处理方式 | 限制 |
| --- | --- | --- |
| A 原生资源 | 静态网格、表面与点发射、LFVF、活动颜色层、UV、拆分法线、切线、镜像绕序、材质段 | 支持直接连接的单幅基础色图像或常量。默认特效着色器不重现完整 Principled BSDF |
| B 求值采样 | 变形器、骨骼与形态键结果、集合实例、倒角曲线、Geometry Nodes 的网格和点云、传统发射粒子位置、关键帧或驱动的材质值 | 每个对象与采样帧生成定时发射器，无帧间插值。传统粒子导出当前存活位置及发射网格，速度与出生帧可写入报告 |
| B 已有缓存 | 先在 Blender 烘焙布料、刚体、软体、破碎、约束或液体，再导出可求值的最终网格 | 不导出求解器。若液体只有模拟域边框，请先生成并检查表面网格 |
| B 离线资源 | 封闭网格 SDF、基础色与透明度节点、文件型 OpenVDB 和固定域气体缓存 | 体积只导出密度与火焰，需额外绑定材质 |
| A/B 宿主物理 | Wind、Force、Vortex、Drag、Magnetic 和稳定拓扑碰撞代理 | 需要 LPC1 宿主适配与世界空间 GPU 物理发射器 |
| B 曲线截面 | 贝塞尔曲线、毛发曲线和 Geometry Nodes 曲线组件 | 临时场景内按弧长重采样，生成带状或管状网格。传统毛发粒子系统需先转换为曲线 |
| C 需另行处理 | 自定义光照模型、任意节点图语义、游戏专用动态拖尾与光束 | 未支持的力场可转换成规则采样网格 |

默认模式将粗糙度和金属度写入材质参数的后两项，自发光强度取近似值。要保留随 UV 变化的法线、透射、涂层和发光，请启用 **Cycles surface channels**。其他未转换的连线见报告的 `materials.*.bake_required`。相机和灯光默认仅记录求值变换及焦距或能量与颜色。开启 **Source attributes** 会附带顶点组、常见属性及选中骨架姿态，可能显著增大报告。它们不会被写入游戏包。动画保留当前帧及子帧，按场景帧率和步长采样。建议先在时间轴检查已烘焙的结果。

## 动画点光与聚光灯

选择点光源或聚光灯，切换 **Mesh particles** 并开启 **Scene lights**。允许只选灯，也可以同时选网格。开启 **Bake scene frame range** 后会采样灯光的父级和约束变换、线性 RGB、功率、曝光、自定义截止距离及锥角。每个连续不变的亮灯区间使用一个原生发射器。暗帧不生成灯，后续亮起时间不变。片段只播放一次，与网格合计最多 256 个发射器。检查报告的 `lights.emitters` 和每帧的 `scene_light` 可核对合并结果。

- 强度取功率 × 2 的曝光次方 × **Intensity per watt**，默认系数为 0.08。未指定自定义截止距离时使用 **Fallback range**，默认 8 方块。光度与衰减为近似值。
- 聚光灯沿局部负 Z 轴发射。外角按完整宽度限制在 1–179 度，内角取外角 × (1 − Blend)。**Shadow request** 默认为关闭。选择硬阴影或软阴影时，只有在 Blender 中开启阴影的灯才提交阴影请求，能否绘制仍取决于运行时和场景预算。
- 太阳光和面光保留在报告里。色温、节点网络和光源实体外形不会转成场景灯。灯光不随粒子向量场运动。

每个效果最多 256 个发射器。低、中、高档分别限制资源原始体积为 32、96、256 MiB，单次采样的精灵数量为 256、1024、4096。超过预算会报错，请缩小帧范围、减少实例或拆分特效。相同资源按内容去重。重复导出仍会求值与编码，输出内容一致时保留已有文件和时间戳。

## 脚本与验证

在已启用扩展的 Blender Python 中，可直接调用同一个操作。

```python
import bpy
bpy.ops.export_scene.lumenfx(filepath=bpy.path.abspath("//petals.zip"),
                            effect_id="demo:wind/petals", mode="Triangle",
                            animation=True, step=2, quality="MEDIUM")
```

下列测试应放在独立后台进程中运行。它使用出厂场景，创建测试对象并写入指定目录。测试会主动制造一次零缩放错误，检查异常后的帧恢复，最后应打印 `LumenFX Blender smoke PASS`。

```shell
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/smoke.py -- OUT
blender --background --factory-startup --threads 1 --python-exit-code 1 --python tools/blender/tests/nodes.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/bake.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/surface.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/physics.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/volume.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/fracture.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/partition.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/batched.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/bonds.py
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/skin.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/shapes.py -- OUT
blender --background --factory-startup --python-exit-code 1 --python tools/blender/tests/lights.py -- OUT
```

`skin.py` 输出 `arm.zip` 与独立的 Blender 求值参考 `expected.bin`，并检查两类不兼容修改器的报错与帧恢复。将 `examples/BlenderPoseClip.java` 和 `tests/BlenderSkinCheck.java` 随 Minecraft 26.2 的 common 类、DirectGL 后端、LWJGL 及其原生库编译到独立测试目录，运行 `example.BlenderSkinCheck OUT`。测试逐帧核对 GPU 顶点、两种上传方式、粒子源位置与保留的 UV 和颜色。GPU 回读仅用于独立测试。宿主示例 `BlenderPoseClip.java` 和 `BlenderPhysicsClip.java` 使用 MIT 许可。

使用同一类路径编译 `examples/BlenderPhysicsClip.java`、`tests/BlenderPhysicsCheck.java`、`tests/BlenderSurfaceCheck.java`。运行 `example.BlenderPhysicsCheck OUT` 检查力场、移动锚点、形态键扫掠、句柄销毁和损坏数据。运行 `example.BlenderSurfaceCheck OUT/studio.zip` 用 OpenGL 4.5 隐藏窗口与测试顶点着色器绘制实际打包的四张贴图，核对两帧发光差异。它不包含游戏渲染路径。

另有两个面向 Minecraft 26.2 的 Java 契约测试。用已编译的 common 类、Minecraft 与对应依赖组成测试类路径，将 `tests/DistanceFieldCheck.java` 和 `tests/VolumeCheck.java` 编译到隔离目录。分别以 `OUT/sdf.zip` 和 `OUT/volume.zip` 为参数运行 `com.kltyton.lumenfx.client.render.niagara.gpu.scene.DistanceFieldCheck` 和 `VolumeCheck`。前者通过现有场景采样器检查距离与符号，后者用 Minecraft 资源管理器和 LFST 加载器检查两页图集的 RG16F 值及边界。

`shapes.py` 生成无骨架和带骨架两组形态键，并独立求值参考顶点。将 `tests/BlenderShapeCheck.java` 与 `examples/BlenderPoseClip.java`、`../gltf/tests/MorphProbe.java` 一起编译，执行 `com.kltyton.lumenfx.client.render.gpu.skinning.BlenderShapeCheck OUT` 验证逐帧顶点、法线和切线。`lights.py` 的输出由 `tests/BlenderLightCheck.java` 读取，执行 `com.kltyton.lumenfx.client.simulation.BlenderLightCheck OUT` 检查每个时间步的光源数、方向、颜色、半径、阴影请求及片段结束时的释放。

扩展及测试使用 GPL-3.0-or-later。与其他离线工具共用的 `lfmesh.py` 和 `punctual.py` 是独立的 MIT 编码器，无 Blender 引用。扩展通过 Blender 自带的 bpy 和 NumPy 运行，不捆绑 Minecraft 运行时或第三方二进制。扩展打包参见 [Blender 官方扩展指南](https://docs.blender.org/manual/en/5.3/advanced/extensions/getting_started.html)。

## 导出可编辑的粒子材质图

在文件的导出菜单选择 **LumenFX Particle Shader Graph (.lfxgraph)**。选择活动对象的材质槽，在所需帧导出。只遍历活动 Material Output 连接的 Surface，创建可编辑的精灵预览和材质。原有的 ZIP 导出入口仍用于模型、动画和烘焙。导出的 `.lfxgraph` 可用[外部图编辑器](../graph/README.md)修改。纹理保存在同目录的 `assets/<命名空间>/textures/vfx/...`。保留两者的相对位置。

```sh
node tools/graph/cli.mjs check OUT/particle.lfxgraph
node tools/graph/cli.mjs bundle-local OUT/particle.lfxgraph OUT/particle.zip
```

- Emission 转为自发光颜色与强度。Principled 读取基础色、Alpha、粗糙度、金属度、切线法线、发光颜色及强度。用面向镜头的精灵、固定主光和环境光预览。BSDF 的细节与场景照明有近似，导出时刻的标量和颜色不携带 F-Curve。
- 支持 RGB、Value、UV、Mapping 的二维点变换、Separate XYZ 的 X/Y、平面 Image Texture、线性 RGB Color Ramp、RGB to BW、重定向、部分 Math 与 Mix。贴图以 RGBA8 保存，颜色在线性空间处理。V 轴翻转在映射前后成对完成。相同图像节点的颜色与透明度复用一次采样。
- 贴图像素最多 4,194,304，单边最多 4,096。每张 PNG 最多 16 MiB，合计最多 32 MiB。材质至多 16 个采样器、32 次取样和 128 个指令。未实现的连接、体积、位移及额外涂层会报告来源。复杂表面可改用 Cycles 通道烘焙。脚本入口为 `bpy.ops.export_scene.lumenfx_graph(filepath=..., effect_id=...)`，见[后台用例](tests/shader_graph.py)。
