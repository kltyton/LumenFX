# 从 0.4.9 迁移到开发版

本指南面向从源码构建的开发版。已有资源请先保留原始工程，按下列顺序选择需要的功能。

## 变更摘要

- 原生 JSON 精灵和拖尾支持可选 GPU 物理、局部世界采样、力场、接触、群体、颗粒、局部水体、烟火和格点约束。同实例可用 GPU 事件触发最多八级子发射器。旧单层资源保持一次调度。
- 表面输入可来自三角形、模型部件或动态蒙皮。新增姿态历史、时钟和宿主视觉同步工具。
- 复用相同世界窗口和表面数据，提供容量分档、分求解器上限和可选自适应。修复槽重复使用、宽工作组索引、光束端点残留和零步长跟随。统一浅水和烟火历史数据的半精度舍入，原资源和缓冲布局保持兼容。
- 增加外部图、Blender 扩展、glTF 离线转换、合包与预算验证、运行时目录导出。示例与创作工具独立于游戏 JAR。

- 自选交互组、跟随碰撞窗口、液转气、布面断边、体积变换和场景遮光。刚体支持高速接触和连接组唤醒。glTF 增加变拓扑序列及聚光锥动画导出。
- 扩展外部图的跨层提取、三维碰撞预览、相表、体积灯和蒸发路由。图输出继续走普通资源加载器。

## 迁移顺序

1. 保留现有 JSON、Java 构造入口与引擎导入资源，先用原宿主和旧资源回归。未配置 `gpu_physics` 的资源继续使用已有策略。若按反射读取记录组件，需核对新增组件与顺序。
2. 用 [物理样例](../../../examples/gpu-physics-pack/README.md) 验证一个效果，再按 [模拟指南](../../wiki/GPU-Runtime-zh.md) 选择 `simulation_policy`。物理要求设备和发射器都符合计算路径。不支持的场景要提供明确的兼容资源，禁止把计算失败标成成功。
3. 对需跟随姿态的表面，每帧更新相应的局部关节变换。复用不可变几何，关闭实例时释放宿主持有的蒙皮资源。给事件目标预留寿命结束前所需的空槽。
4. 客户端默认 HIGH，自适应默认关闭。新增预算只针对原生 JSON 物理。宿主按需调用 `GpuPhysicsBudget.configure`。调低上限前，使用 [并发估算](../../../tools/assetkit/README.md) 同时计入旧实例的尾迹和独立世界窗口。
5. 保存编辑源文件，外部打包只带运行时资源。使用同一目标生成的接口目录核对工具和运行时。加载前检查引用、警告和转换报告。需要即时运行和烘焙回放的资产分开测试。服务端不要引用客户端渲染类型。

6. 新的 `GpuPhysics.Medium` 保留旧构造入口，默认分辨率零。先按[液面示例](../../../examples/gpu-medium-pack/README.md)测算几何预算。两相材质的 U 是浓度。普通精灵和烟火不能借用液面材质的深度写入特例。
7. `SweptMesh` 与 `ParticleSurface` 各有独立的三角形上限。高模请提供碰撞代理，动画停止时提交相同前后姿态。`fromSkin` 借用宿主实例，释放后不会继续碰撞。`GpuPhysicsTrace` 仅在需要记录的区间打开。
8. [凸体切割](../../../examples/gpu-fragment-pack/README.md) 与 [外部后处理图](../../../tools/graph/README.md) 均需宿主明确接入。不要将工具、测试入口或示例项目加入运行时依赖。

9. 为稀疏液面估算内存时，改用 `Medium.maxOutputQuads`，按四个面向上对齐。需要遍历所有单元时继续使用 `quads`。第三方预算器若继续采用全网格上限，可能过早拒绝多实例。
10. 接入[运行记录导出](../../../tools/assetkit/README.md#recording-submissions)时将文件写入交给宿主 I/O 执行器。诊断数据按需采集，未启用时不增加回读和文件操作。

11. 已有 `session.upload(asset)` 与 LFSK 文件不变。需要形态键时，参照 [LFM1 接入示例](../../../tools/gltf/playback.md#animate-morph-targets)，导出时显式选择节点并加 `--morph-targets`。运行时在更新关节前调用 `sampleMorph`。只改权重时，调用 `setMorphWeights` 后取 `surface()` 即可。无骨架网格使用节点世界矩阵，不要重复叠加父变换。

12. 新增物理字段默认关闭。旧的两相资源可原样使用，更换 `phases` 时移除旧比例、密度比及顶层界面张力。按 `GpuPhysics.maxOutputQuads(n)` 估算含相变的几何上限。已有 `ParticleFields` 构造入口保留，更新碰撞体、灯或事件时用 `withCollider`、`withLights` 和 `withEvents` 保留其他绑定。
13. 使用带切线的形态资产、蒙皮实例或自定义实例属性时，转换端与运行端须同步采用支持新格式的版本。接入示例和限制见[物理与宿主接口](media-and-lifecycle.md)。

14. 原三参数 `GpuDynamics.Vapor` 构造函数继续单向转移。需要回流时用第四参数 `GpuDynamics.Condensation`，同一个气体目标可连接一至四个回流池，保留量取各池最大值。跨实例事件用 `ParticleFields.withEventPorts` 绑定。见[物理接口](media-and-lifecycle.md)。
15. 旧的 `GpuFragments.upload` 调用继续使用球代理。要精确到网格面，请显式传入 `TriangleContacts.DEFAULT` 并在工作线程先检查候选面数。见[接入示例](../../../examples/gpu-fracture/TriangleImpact.java)。

有关兼容性，请参阅[渲染与模拟架构](architecture.md)、[材质图转换范围](material-graphs.md)和[可选模组接入](interop.md)。
