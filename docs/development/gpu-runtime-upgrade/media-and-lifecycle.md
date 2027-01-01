# 局部物理、几何与宿主接口

旧资源无需补字段。示例保留在仓库的 `examples`，由宿主选择加载。游戏内部没有编辑器或自动示范内容。

## 物理与介质

[局部介质示例](../../../examples/gpu-medium-pack/README.md) 包含热交换、分相和多灯烟火的完整 JSON。[字段表](../../../skills/lumenfx-vfx/references/gpu-physics.schema.json) 对应 `GpuPhysics.withDynamics`。

|数据|作用与边界|
|---|---|
|邻域|批次按实例和非零组号建立链表，把每个入口的连续槽段组合成一个前缀表。GPU 哈希桶定位到原有工作区。未提供共享对象时按实例隔离。分组不会绕过每批预算或邻居上限。|
|多相|出生时确定初始质量，随粒子保存相编号、温度和体积比。密度阶段与力阶段之间使用只读快照。相变保存相对质量，根据潜热及新相热容量计算转变后的温度。重建用四通道定点场，带相变时用 Q7，固定体积用 Q12。邻居配对成功后同时记入等量反向热通量，邻域截断会改变导热速度。定点精度、外部换热和温度限幅仍影响总能量。|
|液面|启用液面重建后，`surface_steps` 可选 1–32，默认 0 保留原路径。同组入口须一致。向共享顶点输出法线、相占比和沿视线的局部厚度，宿主材质可选读场景颜色。|
|绳布|`tear_ratio` 默认 0，启用范围为 1.01–100。伸长超过该倍数后移除对应边和跨越它的抗弯约束。断边可再次发生粒子接触，开启 `self_collision` 才有此响应。绳带在断边和槽位环回处切段。`cloth_surface` 为每格两个三角形生成纹理坐标及法线，缺失相关节点或连接后按三角形剔除。同时启用 `self_collision` 和 `cloth_surface` 时，用与绘制相同的断边规则，扫掠顶点与非邻接运动三角面。6–1,024 槽的完整矩形布面会复用节点数据的空闲分量，按连续八个格点写入扫掠边界。大网格与零散尾行使用角点邻域。只启用自碰撞时保持点接触。不会编辑宿主模型。|
|烟火|基础路径不分配光线历史。高级路径按介质中心、视点和透明度重心投回前一帧，拒绝越界、遮挡深度和透明度突变。每组双页历史上限 `32 × resolution²` 字节。设备重建、成员变化和存储迁移使历史失效。每条主视线至多 96 步，每灯每步最多 32 个介质阴影采样。`scatter_steps` 默认为 0，1–8 表示从光学重心沿六个方向各采样的最大步数，用 `scatter_orders` 选择 1–4 级间接贡献。增加灯数或步数会提高成本。|

## 几何和创作

[运行时切割](../../../examples/gpu-fracture/README.md) 的 `SolidFracture.cutAsync` 接收宿主执行器。预处理拆分平面凹多边形，按有向边构造闭合壳。相互包含的壳用立体角确定归属，内腔从体积、质量和惯量中扣除。切面跨越孔洞时按边界补三角面。`GpuFragments` 负责后续运动、接触和可断连接。拓扑修改留在工作线程，逐帧求解留在 GPU。运动重切使用 `recutMovingAsync` 准备新拓扑，交给 `GpuFragments.Instance.replace` 替换并继承运动。

[glTF 播放](../../../tools/gltf/playback.md) 保留 LFM1、LFI1。带切线的形态面使用 LFM2，蒙皮实例使用 LFI2，LFA1 传递自定义属性。宿主显式选择实例、时钟和自定义属性语义。需要按变形后三角面积采样时调用 `setDynamicAreaSampling(true)`，上限为 16,384 个三角形，每次重建增加两次计算调度。`GpuSkinning.uploadBatch` 合并共用姿态时钟与形态权重的连续实例。`GltfInstanceAsset.particleSurface` 以相同的实例范围准备发射表面。

[外部图工具](../../../tools/graph/README.md) 支持具名多输出子图、嵌套编辑、依赖导入和预览缓存。静态调度分析以缓冲区为单位。离线事件和碰撞预览是近似值。

## 挂点的世界姿态

GeckoLib 5 的骨骼和定位点使用 `inverse(preRender) × current` 的方向基，位置沿用世界坐标回调。GeckoLib 4 已提供世界矩阵。两条路径都略过阴影阶段的姿态写入，主视图仍可在同一帧更新。接入方自行保留方向补偿时，应核对是否重复消除了相机变换。

跟踪发射器缺少当前姿态时暂停新生粒子，生命周期继续推进。恢复时不跨空档插值，也不重放错过的区间爆发。起始零步已经登记的首次爆发可在首周期内等到新姿态。显式停止后，已发射的粒子按剩余寿命退出。

## 共享与转移

资源以 `interaction_group` 声明同实例邻域。液体、颗粒、群体及普通接触可混用，半径、查询范围及实际迭代步数必须一致。液体和群体每次求解一步。液体同组还须匹配相表与重建设置。跨特效接触需给所有参与者传入**同一个** `ParticleDomain` 对象，且数字与各自 JSON 一致。分开创建两个同号对象仍然隔离。限同批次、同一世界。共享物理邻域不会跨实例合并液面或传播事件。

```java
var domain = new ParticleDomain(3);
first.particleFields(first.particleFields().withDomain(domain));
second.particleFields(second.particleFields().withDomain(domain).withWindowCenter(destination));
```

`destination` 是世界坐标的 `Vec3`。宿主跟踪目标时按需替换。传回 `null` 恢复跟随发射器。采样仍限已经加载的区块，不加载远处地形。

`vapor` 在液体达到指定相后向同实例中具名的烟火网格转移。先映射到目标局部单元，在 GPU 上以 Q16 预留可用密度，成功才回收源槽，再合并密度和热量。每个源最多尝试 16 次，满格、失活、被裁剪、尺度无效和越界均保留液滴。`external_feed` 关闭网格自身供料，网格仍要由足够的出生槽初始化。`open_faces` 位 0–5 依次表示 −X、+X、−Y、+Y、−Z、+Z，浅水不能开 Y 口。

烟火可按组共用体积积分，每组至多四份相容场。`orient_grid` 使用发射器旋转与缩放。单个轴对齐且无缩放的场直接取样。合并或变换时由每个场的八角求包围范围，GPU 在各自格点内取样。设置 `world_radius`、启用高级积分且 `shadow_steps` 非零时，按已有碰撞盒计算每个非空格的逐灯遮挡位，点光按光源距离裁剪。不会在光照阶段额外扫描世界。

高级体积按视线逐点求直射与自发光，间接光沿射线按空隙分段，在各段非自发光部分的光学质心求值。最多保留四段，超额内容并入尾段。全分辨率下，内部邻格共享四条射线预乘颜色的平均值。启用边缘感知上采样时，按每个共享顶点的深度、光程和密度估计筛选。两种模式都对擦过外轮廓的视线输出零透明覆盖。近乎平行的视线用穿过体积的线段中点估算边界覆盖，过渡范围至多一个格距。此步骤只影响显示，不改模拟质量。可见面相接的棱按同一顺序混合所有相邻面的采样，视点位于体积内部时保留各退出面。体积材质接收的是积分结果。纹理 UV 在每个面片上重复，避免给烟雾指定精灵圆形遮罩。

提供 `ParticleFields.withCollider` 的 `SweptMesh` 时，高级积分还会沿光线查询当前姿态的三角面。面按双面处理，有限光段不会被灯后方的面遮挡。此路径只需正的 `shadow_steps`，无需打开方块窗口。

### 从气体恢复液滴

在液体 `gpu_physics` 中声明下列字段。完整资源见[相变示例](../../../examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/condensation.json)。

```json
"vapor": {
  "target": "steam", "phase": 1, "density": 0.2,
  "condense": {"phase": 0, "below": 82, "reserve": 0.012}
}
```

相索引从零开始，返回相必须与汽化相不同。一个目标可连接至多四个接收回流的液体池。每个活跃气格按轮换优先级逐池计算，按各池的 `below` 判断温度。扣除所有池的最大 `reserve` 后还够一滴时，每步可为每个池恢复至多一个本池汽化槽。先读取已有气体，再提交本步新增的气体，避免同一步内往返。恢复的液滴从当前格的位置和速度出发，沿用原质量，按返回相重算体积与色调。温度或库存不合格时不扣账。高并发下哪个槽先获得回流没有固定顺序。省略 `condense` 仍然只汽化。

### 跨特效事件

两个同世界、同批提交的 `EffectHandle` 可用同一个端口对象连接。`pool` 是发布者的发射器名，`demo:source` 是订阅者资源声明的别名。

```java
var port = new ParticleEventPorts.Port();
first.particleFields(first.particleFields().withEventPorts(ParticleEventPorts.publish("pool", port)));
second.particleFields(second.particleFields().withEventPorts(ParticleEventPorts.subscribe("demo:source", port)));
```

订阅端在无定时发射的世界空间弹道精灵池中设置 `"on_event":{"source":"demo:source","external":true,"type":"spawn","limit":32}`。多端口用构造函数一次传入输出表和输入表。一个对象只许一个发布者，可有多个订阅者。同名不同对象仍然隔离。缺席、重复、循环和超过八跳的依赖会被拒绝，可从 `SubmissionList.rejectedEventRoutes()` 观察。端口在 GPU 内转发，无需订阅 CPU 读回。若使用 `collision`，发布者须能生成碰撞事件。

## 从 GPU 接收事件

`on_event` 允许同实例最多八级，拒绝回路、缺失来源及无碰撞窗口的接触触发器。宿主可另行订阅普通 JSON 粒子求解器（弹道到软体）的出生、死亡和世界接触事件。网格求解器不作为通知源。子池先记录死亡和接触，路由结束后再记录出生，避免覆盖旧槽。没有订阅就没有额外调度、围栏或读回。

```java
var events = new GpuParticleEvents(256, GpuPhysics.Trigger.COLLISION);
handle.particleFields(handle.particleFields().withEvents(events));

// 在一个消费线程上取走就绪记录，允许跨帧延迟。
for (var event = events.poll(); event != null; event = events.poll()) {
    Vec3 world = event.position();
    float approachSpeed = event.speed();
}

// 结束订阅时保留同一句柄上的其他外部场。
handle.particleFields(handle.particleFields().withEvents(null));
events.close();
```

一次提交最多 64 个发射器，每个最多 32 条记录。每批路由前后各可提交一次，按需分配最多十二页暂存，含公共工作区合计上限 846 KiB。按序零超时轮询，全部在途时再检查一次，未就绪则计数并跳过，不等待。`droppedEvents()` 统计队列或单个工作组超额的记录。`skippedEmitterFrames()` 统计读回页占满、名额不足等整批跳过。记录使用提交时的浮动原点，还原为世界坐标。事件顺序受线程调度影响，仅用于视觉反馈。不要用它裁决命中、伤害或世界状态。

## 连接与内存

- 在服务端线程用 `new VisualTracker<>(transport, 32)` 将每位观察者的新建和更新合计限制在每刻 32 条。待发的同 ID 更新合并为最新参数，停止优先。每刻推进 `tick`，换世界并重建客户端接收器后调用 `rejoin`，离线调用 `disconnect`。普通移动用 `track`。
- 客户端可用 `receiver.admissionGrace(10)` 为尚未到达的实体、骨骼或时间基准等待最多十刻，期间计入预算。默认 0 即时拒绝。已激活实例失去挂点后仍会退出。每个连接和世界独立持有接收器。
- `GpuMemoryTimeline.start(7200, 1000)` 开启一个全局环形记录，约可保留两小时的秒级样本。`latest()` 返回序号，`read(sequence)` 对尚未写入或已被覆盖的样本返回空。用完调用 `close()`。JSON 缓冲和缓存统计可能重叠，禁止直接相加。驱动驻留量需另行观察。
- 无绘制提交时仍推进维护。常规、升高、高压、临界四档空闲阈值依次是 240、120、60、8 帧。历史与暂存归还资源池后遵守池的回收策略。活跃租约、仍在飞行的事件读回页不因空闲计时被覆盖。
