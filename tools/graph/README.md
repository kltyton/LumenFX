# LumenFX 外部特效图

用本地浏览器或 JavaScript SDK 创作粒子、动画、程序分布和材质，导出 LumenFX 的 `format_version: 2` 效果或独立实体表面配置。工程、编辑器、缓存、编译器和着色器检查工具只在游戏外使用。已有 JSON 资源可以继续直接加载。

## 开始使用

在 `tools/graph` 下用 Node.js 22.15 或更高版本执行以下命令。工具使用 Node 内置模块，无需 npm 安装。

```sh
node cli.mjs serve
```

打开终端输出的本地地址。服务器只绑定到 127.0.0.1，只提供白名单中的前端资源和示例。工程通过浏览器文件选择器读取，修改后点击「保存工程」。关闭页面前请先保存。按 Ctrl+C 结束服务器。

- 初始工程 `examples/boids.lfxgraph` 用形状、随机速度、渐变和群体物理产生发光粒子。`examples/boids.json` 是它的预期编译输出。`examples/signal.lfxgraph` 把时钟和粒子属性接入发光、透明度两个端口，演示材质复用和灯光。左侧的示例菜单还提供[珠光与折射](examples/pearl.lfxgraph)、[场景透镜](examples/lens.lfxgraph)、公式材质 `iris`，以及一维波动 `wave`、二维涟漪 `pool` 和三维扩散 `diffusion` 这三张双缓冲计算图。切换示例后可以撤销。
- 在左侧按阶段、节点名、输出类型搜索。点击节点标题选择，拖动标题移动，在空白处拖动框选，Shift 追加或取消选择。点击「适应」按全图调整画布，按住 Shift 点击可聚焦选区，缩放范围为 35% 到 130%。创建节点时会尝试把所选输出接到类型匹配的空端口。手动连线时先点来源输出，再点目标输入。右边栏的 × 移除连接。
- Ctrl+A 全选，Ctrl+C / V 复制粘贴，Ctrl+D 原位复制并偏移，Delete 删除，Ctrl+Z / Y 撤销重做。撤销会同时恢复选区。保存选区为 `.lfxmodule` 可跨工程复用。导入时会重命名冲突节点，保留内部连线。边界上的连接要重新指定，避免误接同名节点。
- 右侧拖动预览可旋转镜头，滚轮改变缩放。可暂停、慢放、以 1/60 秒单步或拖动时间轴。粒子表最多显示 12 个位置和年龄。曲线和渐变可单击加点、右键删点、拖动位置和数值。单击已有关键点或用下拉框选择，再直接输入精确时间、数值和入出切线。插值作用于该点到下一点的区间。「全段平滑」按邻近斜率计算三次切线，在峰谷和平台处归零。渐变的棋盘格显示透明度。RGB 数字可高于 1，拾色器和屏幕预览只显示标准范围。
- 单击预览里的粒子或「状态抽样」中的一行可暂停并锁定该粒子。黄色虚线表示基础运动轨迹。拖动寿命滑块可观察位置、速度、颜色与宽度，点击「出生」或「末帧」可跳转。主时间轴允许越过其寿命边界。R 表示连续发射序号，B 表示爆发序号、循环编号及组内序号。修改工程会重新编译并取消跟踪。
- 输入端口可填字面量或引用。数值参数用 `{"param":"rate"}` 绑定，在「项目与公开参数」里定义分组、默认值及范围。这些参数在导出时求值。运行时改参仍由 LumenFX 原有 API 处理。
- 编译失败时仍可保存工程。诊断栏的「定位」能跳到有来源信息的节点和输入栏，包括嵌套子图中的成员。未使用的节点也可定位。预算项达到上限的 80% 时会显示占用量。展开底部编译分析查看排程、资源依赖和容量。
- 通过[场景操作轴](SCENE.md)移动灯光、体积、贴花和光斑。选中光斑后，可切到「旋转」拖动圆环，或切到「局部尺度」沿旋转后的三根轴调整大小。

## 共享子图

打开 [duet](examples/duet.lfxgraph)，选中紫色的 `high`。在右侧「共享定义」中选择 `beat`，把 `repeat` 从 5 改为 3。两个实例合计的发射标记会从 10 个减为 6 个。再把上方仅属于 `high` 的 `@speed` 改为 2，只有这一条轨道的时间会改变。展开「项目与公开参数」可按组修改工程默认值。

1. 选中一条相连的分支，输入可选英文标识符，再按 Ctrl+G。允许 1–16 个对外结果，不能包入场景、渲染、内核等最终输出。主输出保留节点 ID，其他结果通过原节点名连线。选区内的子图若有具名输出连到外部，新边界会自动转接这些线，遇到重名则加数字后缀。
2. 从左侧「共享子图」添加实例，或 Ctrl+D 复制当前实例。线端口使用原外部节点名，必须显式连接来源。`@参数名` 接收数值或 `{"param":"宿主参数名"}`，留空沿用子图默认值。选中定义内成员，在「改接定义内部连线」选择输入和来源，再按「应用至所有实例」。只有通过检查后才会改动工程，支持撤销。若只需修改当前实例，先点「展开」。
3. 选中一个紫色实例后点「保存子图定义」。文件包含这一层使用的全部下级定义。重新导入时自动重命名冲突的依赖，保留内部引用，外部输入仍须重新连接。每份工程最多 128 个定义，定义库和展开后的工程各最多 2048 个节点。允许嵌套 16 层，拒绝递归、循环引用和未声明的外部连接。

[chord](examples/chord.lfxgraph) 的 `Phrase` 调用 `Rhythm`。选择紫色的 `rhythm`，在共享定义中选 `score`，进入内层 `accent` 即可调整两个通道的触发阈值。主输出写作 `{"ref":"rhythm"}`，第二路写作 `{"ref":"rhythm","port":"echo"}`。`exports` 数组列出额外输出的内部节点 ID，不能与主输出重复。SDK 通过 `librarySpecs(doc.modules)` 获取各级端口和类型，`exportDefinition(doc,"Phrase")` 打包依赖，`importDefinition(otherDoc,bundle,"NewPhrase")` 返回新的 `modules` 和根定义端口 `spec`。编译分析中的 `instances[].nodes` 将嵌套路径映射到展平后的 ID。

在 chord 中框选 `rhythm` 和 `first` 组成 `Part`，外层主结果是发射器，第二路仍向 `second` 传递事件。定义中的 `"forwards":{"echo":{"ref":"rhythm","port":"echo"}}` 将嵌套实例的具名结果直接转接到外层。主结果、`exports` 和 `forwards` 合计至多 16 路。同一来源的同一端口只能转接一次，多处使用时共用该别名。

SDK 使用 `collapse(graph, ids, 'Branch').project` 创建子图，`describe(graph, node)` 读取实例端口，`expand(graph, {only:'实例ID'})` 解开指定实例。省略第二个参数展开整个工程。返回值的 `project` 是新工程，`instances` 记录每个内部节点展开后的 ID。编译报告也会保留该映射，定位到实例的错误路径形如 `instance.high.Chorus.fire`。运行时只接收原有资源格式。

用 `rewireDefinition(graph,'Phrase','echo','events',{ref:'score'})` 可将共享成员的输入改接到主输出，返回新工程。末参也可传具名连线、参数对象，或用 `undefined` 恢复有默认值的端口。SDK 会先校验定义库，再由调用者用 `compile` 校验完整工程。

### 跨工程提取

在画布上混选子图实例、普通节点或最终输出，点击「保存选区为模块」。要从某一层定义中只提取部分成员，先进入对应共享定义，再展开「提取内部选区」，按住 Ctrl 多选并保存。模块携带实际用到的下级定义和参数。每条跨入选区的连线会变成有类型的输入，同一来源的主输出和具名输出分别列出。打开模块时可选兼容来源，也可暂时留空。缺少必要输入的工程仍可保存，接好线后再编译。

例如在 chord 中单独提取 `first` 和 `second`，保留主节拍和回声两个输入。在目标工程提供发射器 `hatch` 以及带 `echo` 输出的 `rhythm`，将下面的绑定存为 `bindings.json`。

```json
{"hatch":"hatch","rhythm":"rhythm","rhythm_echo":{"ref":"rhythm","port":"echo"}}
```

```sh
node cli.mjs extract examples/chord.lfxgraph first,second > voices.lfxmodule
node cli.mjs insert examples/chord.lfxgraph voices.lfxmodule bindings.json > combined.lfxgraph
node cli.mjs extract examples/chord.lfxgraph score,echo Phrase > nested.lfxmodule
```

`insert` 会为重名节点生成新 ID。例中的两条新分支还要连到要驱动的输出。SDK 中对应 `extract(graph, ['score','echo'], {module:'Phrase'})` 和 `insert(graph, fragment, {bindings})`，返回的 `ids` 可用于定位新节点。缺失的下级定义不能靠目标工程中的同名定义补齐。

要从不同层或同一定义的不同实例取节点，在左侧「跨层选取」中按住 Ctrl 多选实例路径。比如 `node cli.mjs extract examples/chord.lfxgraph rhythm.score.accent,rhythm.echo,second` 会贯通两层调用，将内部曲线事件、回声和外部触发器抽成一个模块。SDK 也接受点分路径。只在临时副本中展开涉及的实例，各自保留实参和工程参数引用，完整选中的其他实例仍会携带定义。不要同时勾选整份实例和它的成员。

## 类型与阶段

「全部节点」下拉菜单可按粒子、材质、计算、物理、力场、体积、后处理、实体表面、事件、动画和程序生成筛选。同一工程可跨多个类别。执行 `node cli.mjs capabilities` 或从「创作规范」下载类型与阶段表，获取各类别的示例名、输出目标及节点列表。编译报告的 `coverage` 只统计连接到有效输出的分支。创作阶段表达依赖关系，实际 GPU 调度以 `plan.dispatches` 为准。

| 阶段 | 可用操作及运行时边界 |
| --- | --- |
| 系统创建与更新 | `system_clock` 统一开始延迟、周期和循环。`system_envelope` 将共享乘数烘焙到发射速率表达式，随归一化周期采样。每个发射器独立运行，无可写的全局共享状态。 |
| 发射器创建与更新 | `clocked_emitter` 引用共享时钟，普通 `emitter` 可单独设置时间。`distance_emit` 根据宿主移动距离额外发射，超过 `movement_threshold` 的单次位移按传送处理。可在「宿主移动与事件预览」中选择路径。 |
| 粒子出生、初始化与更新 | `shape`、`burst`、`trigger`、`initialize`、`motion`、`animate`、`physics` 等使用原生发射器属性。 |
| 模拟阶段 | 独立计算图由 Java 宿主显式分派。 |
| 碰撞与约束 | 在世界空间 `physics` 后连接 `world_contacts`。绳、布料或软体还可追加 `lattice_constraints`。同一参数在两个节点上显式设置为不同值会报告冲突。它们共享原生物理调度。 |
| 端口与采样事件 | `on_port` 绑定宿主提供的外部源别名，不能从效果名推断。`event_keys` 以秒、数量、概率三个值为一组，最多 256 组，输出可接 `trigger`。 |
| 事件与粒子死亡 | `on_event` 引用父发射器的渲染输出名称，选择出生、碰撞或死亡。死亡分支对应 `particle_death`，子池不能同时按速率、距离或标记发射。 |
| 渲染与后处理 | 输出材质、场景和表面资源。后处理组件需要宿主激活。 |

[loom](examples/loom.lfxgraph) 使用同一曲线驱动两组粒子，绳索一组额外使用距离发射、世界碰撞与两端固定。[smoke](examples/smoke.lfxgraph) 配置 64² 烟雾重建，可在 Volume 组修改消光与各向异性。阶段只支持表中映射，不接受任意脚本注入。

## 动画场景与事件

[相机、坐标轴与测距](SCENE.md) 支持直接移动场景节点并核对粒子与光源之间的距离。

打开 [chime](examples/chime.lfxgraph) 后选中时间轴上的 2.00 秒标记并跳转。检查粒子表中的任意一行，沿寿命滑块查看宽度怎样随波形变化。将公开参数 `rhythm` 改成 2 后，十个发射标记的时间缩短一半，最后一个从 2.15 秒提前到 1.075 秒。

- `timer` 按起点、间隔和次数生成标记，按包络缩放每次粒子数并取整。零数量的标记被略过。`remap_events` 先将时间除以速度，再加偏移，触发概率乘以 `chance`。`combine_events` 按时间合并，保留同一时刻的多个标记。
- `curve_events` 在曲线向上、向下或双向穿越阈值时生成标记。它将 Hermite 三次段的驻点与关键点加入均匀采样序列，再在各段用二分法定位，因此同一采样区间内先升后降的短脉冲可以产生两个标记。`event_window` 按左闭右开区间筛选，再按步长取样，可将窗口起点移到零。`jitter_events` 按种子改变时间与数量并重新排序。
- `sample_curve` 和 `sample_gradient` 分别按固定时间取数值和 RGBA。`remap_curve` 以独立时间曲线重采样标量轨道，可以倒放或暂停。时间输入限制在 0–1。
- `curve_keys`、`gradient_stops` 提供共享关键点，可连到多个轨道、包络或取样端口。`blend_curves` 在等间距时间点混合两条曲线，`blend_gradients` 在两组色标的全部时间上混合，合计不同时间不得超过 256 个。需要随寿命变化的标量或颜色时，分别连接 `curve.keys` 或 `gradient.stops`。
- `trigger` 把标记烘焙为发射器的 `bursts`。每条事件轨至多 256 个标记，时刻必须在发射器一个周期内。SDK 的 `markers(effect)` 加上发射延迟，列出前十秒内首周期的至多 512 个候选标记。实际出生还受概率、容量和循环控制。碰撞等实时触发使用下文的 `on_event`。
- `oscillator` 用正弦、三角或脉冲波生成标量曲线，可接入 `animate.size` 或 `flipbook.frame`。每周期至少四个采样区间，含端点至多 256 个关键帧。`flipbook` 只用于精灵。列数乘行数最多 65536，设置 `row = -1` 可遍历整张图集。粒子表显示图集格，负帧号也会回绕。SDK 可用 `atlasCell(emitter, frame)` 取行列。

[helix](examples/helix.lfxgraph) 用一组螺旋点和一组变换后的副本构成双螺旋。`distribute` 还能生成线段、圆环或球面点。`transform_points` 施加列主序矩阵，`splat_cloud` 沿点序列采样大小和颜色，写入原生 `splats`。每个效果连同独立 `splat` 最多 64 个光斑。运行时会为每个光斑创建发射器，大规模动态分布宜用粒子形状。

用 `path_points` 从扁平 XYZ 序列沿折线等距取样，闭合时首尾不会重复。`scatter_points` 在每个点附近按 XYZ 半径添加有种子的扰动。`axis_angle` 的角度单位为度，`compose_rotation` 先应用 `first` 再应用 `then`，`slerp` 取最短弧。`trs` 生成先缩放、再旋转、最后平移的列主序矩阵。这些操作在编译时求值。

`examples/impact.lfxgraph` 使用两个 `render` 节点。在水柱的 `physics` 上开启 `world_radius` 并连接第一个 `render`。将这个渲染输出连接到 `on_event.parent`。另建一个 `rate = 0` 的世界空间 `ballistic` 池，接 `on_event.source`，再接第二个 `render`。导出后 `on_event.source` 是父发射器的名字。选 `spawn`、`death` 或 `collision`，触发时再初始化子粒子。

[cascade](examples/cascade.lfxgraph) 导出为 `lfx_lab:relay`，与物理示例包的 `lfx_lab:cascade` 分开。它把碰撞、死亡和出生连成三层。雨滴撞击后产生飞溅，飞溅消失时产生雾，雾出生时带出亮点。根节点深度为 0，每个子池只接受一个上游，允许同源分支，整条链最多 8 条边。预览先按单步限额筛选，再传播至下一层。点「跟踪来源」或「跟踪子粒子」可检查具体粒子编号和事件层级。

单层事件用一次调度。多层事件先从深到浅处理死亡和碰撞，再从浅到深处理出生，跳过空层，同一次调度并行处理该层各目标。在「调度与缓冲依赖」查看分组和读写依赖。SDK 通过 `eventChain(effect.emitters).passes` 取得相同的顺序。

### 预览路径、触发与调度

编辑器对点、盒、球、半球、圆柱、圆锥、圆环、线段和盒棱分别取样。选择 [whorl](examples/whorl.lfxgraph) 的形状或力场节点，可以直接拖动轴修改半尺寸或力场中心。粒子检查器显示宽高、旋转和可选的四个自定义分量。种子按出生编号生成，随机序列与 GPU 各自独立。

打开 [loom](examples/loom.lfxgraph)，在「宿主移动与事件预览」选择水平往返、绕圈升降、传送断点、原地旋转或自定义路径。橙色方块表示宿主，带旋转的路径还会标出局部 +Z 方向。路径关键点为 `[秒,x,y,z]`，可追加四元数 `qx,qy,qz,qw`，再追加三轴缩放 `sx,sy,sz`。时间在 0–10 秒内严格递增。位置和缩放线性插值，旋转采用最短弧球面插值。按 60 Hz 累积平移距离，传送时清空余量。

例如 `[[0,0,0,0,0,0,0,1,1,1,1],[2,4,0,0,0,1,0,0,1,1,3]]` 在第 1 秒位于 (2,0,0)，将局部单位 +Z 映射到世界 +X 两格。用 `frame.host.pose(t)` 读取姿态，`hostDirection(pose,vector)` 计算向量。世界空间粒子出生时应用姿态，局部空间粒子随当前姿态更新。速度栏显示变换后的粒子速度，不含挂点自身运动。子发射器只对自己的初速应用变换，继承的世界速度保持原方向。路径保存在预览缓存里，不写入游戏资源。

打开 [impact](examples/impact.lfxgraph)，调整平面 Y 并点「跟踪来源」。将 `solid` 的 `restitution` 提高到 0.6，选择次序后按「定位碰撞」逐次查看反弹。点「跟踪子粒子」检查来源、触发门槛、继承速度与剩余寿命。轨迹的 `impacts` 记录每次接触的粒龄、法向入射速度、位置和反弹速度。事件中的 `impact` 从 1 开始，因门槛或单步限额被过滤的接触仍计入序号。

清空平面高度或传 `floor:null` 可关闭水平面，同时保留[三维碰撞场景](SCENE.md#三维碰撞场景)。世界空间中 `world_radius > 0` 的粒子即使没有事件连线也会碰撞。平面和三维场景同时开启时取最先接触的位置，按摩擦和恢复系数更新速度，继续计算到寿命或预览终点。阻力、力场和随寿命变化的力以最长 1/60 秒的步长重算。外部预览不读取实时世界，不模拟 GPU 空槽竞争。

事件和接触索引最多追踪 4096 个粒子、131072 个运动步及 16384 个候选路由，每粒子至多 32 次碰撞。场景层次包围盒遍历和变形接触迭代共用 200 万次查询额度。单个发射器的爆发查找最多检查 1024 个标记，包含概率未命中的标记。超出预算会提示预览不完整，部分轨迹可能停在最后一个有效采样点。

「保存当前帧 JSON」会导出外部预览快照。「导出时间段」按 1–60 帧每秒采样，保留起止时刻。批量取样可运行 `node cli.mjs preview examples/impact.lfxgraph options.json`，或把 `createParticlePreview(effect,assets,{path,floor})` 返回的函数传给 SDK 的 `previewCache(frame,times,{limit})`。每份缓存最多 601 个时刻，每个时刻至多 512 条，时刻数乘行数上限不得超过 16384。事件表独立列出十秒预览中最早的 1024 个触发，超过上限或索引不完整时 `eventsIncomplete` 为真。`source: "analytic"` 表示外部近似结果。

在「导出时间段」中点「审阅区间」可直接打开[场景缓存审阅](SCENE.md#场景缓存审阅)。支持双轨回放、查看逐粒子偏差和筛选接触点，可将帧、轨迹、外观动画或触发时序提取为新的可编辑工程。对应命令为 `inspect-preview`、`compare-previews`、`bake-preview`。

`event_keys.keys` 依次写入秒数、数量、概率三元组，每轨至多 256 组。点空白处添加标记，横向拖动改变时间，纵向拖动改变数量，Ctrl 或 ⌘ 将时间吸附到 60 Hz。可精确输入秒数、数量和概率，使用「同刻复制」保留同一时刻的不同概率。SDK 的 `editEventTrack(keys,index,marker)` 按时间排序后的序号编辑，返回新的 `keys` 和选中序号 `index`。传 `null` 删除，传末尾后一位序号新增。可经过 `remap_events` 后接到 `trigger.events`。

`on_port` 需要宿主提供事件。外部预览会列出未绑定的目标，保留同名本地发射器各自的行为。

```json
{"path":[[0,-1,0,0],[2,1,0,0]],"floor":-1,"times":[0,0.5,1,1.5,2],"limit":64}
```

「调度与缓冲依赖」按调度编号列出核函数、工作组、读写集合、外部输入、缓冲区首次和末次使用，以及写后读 RAW、读后写 WAR、写后写 WAW 依赖。SDK 的 `analyzeDispatches(dispatches)` 与 `report.plan.analysis` 使用同一算法。分析按声明的整个缓冲区保守估算，宿主还须处理绘制消费者、跨帧状态和设备屏障。

在 `physics` 上选择 `rope` 或 `cloth` 后，`pin_end` 会额外固定最后一行，`bend` 调节抗折程度。`soft_body` 用 `volume` 调节局部体积恢复。三者均可启用 `self_collision`。开启自碰撞会增加邻域查询及哈希调度，可在编译分析中检查。

### 连续液面与烟火体积

[双向相变](examples/condensation.lfxgraph) 在 `vaporize` 设置 `condense_phase` 为相表中的返回相，`-1` 保持单向汽化。`below` 为回流温度上限，`reserve` 为气格最小保留量。同一网格可有至多四个接收回流的液体池。最大保留量对整格生效，每池使用自己的返回相与温度阈值。外部事件 `on_port` 在离线预览中没有宿主供数，需在[宿主接口](../../docs/development/gpu-runtime-upgrade/media-and-lifecycle.md)上绑定相同的端口对象。

[蒸发示例](examples/evaporation.lfxgraph) 使用 88 个液滴槽和 512 个网格槽。`phase_table` 给液体配置相表，`vaporize.grid` 连接烟雾的 `render` 出口。它引用发射器名称，不读取画面。把公开参数 `temperature` 从 135 改为 90 可以对照 100 度的转变阈值。`volume_lights` 可添加至多四盏方向灯或有限半径点灯。外部粒子轨迹预览不求解热量与光输运。实际转移在游戏 GPU 上发生。

`physics` 支持 `interaction_group`、`open_faces`、`orient_grid`、`external_feed`、`history`、`edge_sensitivity`、`shadow_steps`、`scatter_steps` 和 `scatter_orders`。同组体积共用一次光线积分和一次重建。相同液面的各入口分别写密度。布料可选择 `cloth_surface` 和 `tear_ratio`。资源与限制见[物理接口](../../docs/development/gpu-runtime-upgrade/media-and-lifecycle.md)。


[medium](examples/medium.lfxgraph) 在世界空间精灵上开启液面重建。`physics.resolution` 为零时保留粒子绘制。液体分辨率为 8–48，烟和火为 8–128。用 `spacing` 控制液体网格间距，`iso` 控制液面等值阈值，`extinction` 和 `anisotropy` 调节体积光线步进。仅液体允许调整第二相比例、密度比、张力和浮力。

两相液面用 `channel` 的 `u` 读取第二相在当前位置的密度占比，范围 0–1。示例将其接入红蓝倍率，密度占比高的区域偏暖。液面使用 `alpha` 混合时可勾选 `material.depth_write`，减少背面穿透。`cloth_surface` 的 `alpha` 连续布面也可写深度。其他类型仍需关闭深度写入。切换为烟火前先关闭此选项，将 `phase_fraction`、`density_ratio`、`tension`、`buoyancy` 分别恢复为 0、1、0、0，并断开依赖两相密度的颜色输入。

编译报告的 `plan.media` 列出每个输出的面数和字节数。液体按 3r³ 条候选边和[粒子质量上界](../../examples/gpu-medium-pack/README.md)二者的较小值预留四边形，烟火各 r² 个。每个输出按四面向上对齐，每面 236 字节。重建和普通 GPU 飘带合计最多 128 MiB。单相液体每格 4 字节，第二相比例大于零时每格 8 字节。多个实例共用密度缓冲，取各实例所需字节数的最大值。仅烟火时保留最小 16 字节绑定。启用重建的图默认最多 65535 个工作组，明确设置的更低上限仍生效。

模拟、事件与普通绘制数据准备完成后，`LumenFXJsonMedium` 每组处理 64 项。液体依次清空网格、注入密度、提取等值面，基础烟火分派一次，高级体积组分两次，连续布面分派一次。浏览器仅展示基础粒子和预算，不计算重建后的液面与体积光照。组合多个实例时，可通过 `tools/assetkit` 的场景报告检查总几何开销。

### 实体表面配置

打开 [bronze](examples/bronze.lfxgraph)，拖动湿润度滑块，比较各项参数随湿润度的变化。橙线标记完全湿润时的目标值。此图表用预设平滑度和线性插值做参数对照，不读取实际法线、光照或模型。可用 `surfaceResponse(surface, 0.5)` 在外部脚本中得到同样的数据。

1. `surface_base` 从 24 个预设中选择材质。用 `normal_filter` 在连续采样和逐像素采样间切换，按需开启 `shape_normal_lighting`。
2. `surface_merge` 选择同一骨骼、骨骼链或全部连通块。`surface_wet` 配置水痕和表面响应。省略这两个节点时不主动启用对应功能。
3. 用 `surface_map` 逐个绑定法线、镜面、底色、连通法线、流向或分区贴图。连通法线要求开启平滑连通法线。同一槽只能赋值一次，外部贴图需另行加入资源包。
4. 用唯一的 `entity_surface` 输出指定实体 ID、优先级和分辨率。分辨率为 64 到 2048 之间的二次幂。每个工程输出一份表面配置，可用 `tools/assetkit` 将多份配置与效果合并到同一资源包。

### 后处理组件

打开 [dusk](examples/dusk.lfxgraph)，在右侧拖动分界线对照色卡，也可载入 16 MiB 以内的本地 PNG、JPEG 或 WebP。参考图只在当前页面预览，不写入工程或组件。切换到其他类型的图会清除参考图。

`grade` 调节 RGB 和整体伽马。关闭该节点的 `enabled` 可保留场景原有伽马。`optics` 设置暗角和边缘色散，`film_grain` 设置颗粒强度及尺寸。后两项均可跳过。`post_process` 决定混合权重和优先级，是此类图的唯一输出。预览按一个活动组件和固定颗粒种子计算，使用 sRGB 色卡，不包含其他活动组件或 HDR 映射。SDK 的 `postResponse(template)` 返回传给渲染阶段的参数，`previewPost(template, pixels, width, height)` 接受不超过 4,194,304 像素的 RGBA8 `Uint8ClampedArray`，保留透明度并返回新数组。

执行 `node cli.mjs emit examples/dusk.lfxgraph > dusk.post.json` 导出模板。Java 宿主按 [GraphPostProcess](examples/java/GraphPostProcess.java) 中的用法调用 `VfxComponents` 准备并激活组件。可复用准备结果，组件实例应在客户端线程创建。调用 `weight` 调整权重，结束时用 `close` 注销。模板由宿主主动加载，不能直接放入效果目录，因此 `build`、`bundle`、`resources` 都会拒绝它。

## 在粒子图里制作三维力场

用 [whorl](examples/whorl.lfxgraph) 演示上升涡旋。打开工程，拖到 1.7 秒，旋转预览检查上升方向。将公开参数 `spin` 改为负数会反转旋转方向，同时保留向上的分量。每次改值后重新编译。

1. 用 `field_source` 产生 `vortex`、`radial`、`directional`、`sink` 或 `shock_front`。轴会归一化。`position` 和 `radius` 的单位是方块，半径外的值为零。`shock_front` 是半径 80% 处最强的静态球壳。
2. `field_mix` 按 `a + factor × b` 合并。一个网格最多有 32 个独立源。`field_grid` 在 `min` 到 `max` 内的单元中心采样，三轴各 1–128 格。单个工程最多 32 个输出网格，合计 262,144 格。
3. 将网格接入 `sample_field.grid`，把粒子链接入 `source`。调节每轴强度、坐标频率、滚动和各轴平铺。编译器写入原生 `noise.mode = vector_field`，同一发射器不能再写 `noise`。粒子模拟核直接做三线性采样。需要随宿主实时改变的力，可另用运行时 `ParticleFields`。
4. 导出 ZIP 或目录。`assets/<命名空间>/lumenfx/vector_fields/<效果路径>/<网格节点小写名>.lfvf` 使用 LFVF v1，X 最快，每格为三个半精度分量和补零，共 8 字节。游戏上传为每格 16 字节。保持方块坐标轴顺序。

```sh
node cli.mjs check examples/whorl.lfxgraph
node cli.mjs bundle examples/whorl.lfxgraph ./whorl.zip
```

SDK 使用 `createParticlePreview(result.effect, result.assets)`。箭头表示第一个网格中间水平层的原始力，轨迹根据烘焙后的半精度值计算。默认宿主位于原点、缩放为 1，可用第三个参数指定姿态路径和碰撞平面。普通力场轨迹按 60 Hz 缓存，可向前或向后查看。边界按各轴配置重复或夹紧。外部预览不解析世界几何或宿主骨骼动画。

## 构建与自动化

```sh
node cli.mjs check examples/boids.lfxgraph
node cli.mjs capabilities
node cli.mjs expand examples/duet.lfxgraph
node cli.mjs emit examples/signal.lfxgraph
node cli.mjs resources examples/bronze.lfxgraph
node cli.mjs build examples/boids.lfxgraph ./example-pack
node cli.mjs bundle examples/boids.lfxgraph ./example-pack.zip
node cli.mjs registry
node cli.mjs functions
node cli.mjs schema
node cli.mjs docs
node --test tests/*.test.mjs
```

`check` 输出诊断报告。`expand` 检查工程并输出无子图的可编辑工程，保留公开参数。`emit` 输出效果 JSON、表面配置、后处理组件模板或独立计算图的内核清单。带有二进制资源的工程请用 `resources`，它返回 `effect` 或 `surface` 并在 `assets` 中按相对路径附带 Base64 编码的烘焙文件。普通效果可直接点击画布下方「导出资源包 ZIP」。带力场的工程从顶部导出 ZIP，表面图在湿润度滑块下方另有打包入口。

可选的离线界面测试使用已安装的 Playwright 与 Chromium。`node tests/material.browser.mjs` 需要 WebGL 2，覆盖透明像素的数据通道、场景色预览、槽位复原以及每个材质节点的创建与撤销。可通过 `LFX_BROWSER` 指定浏览器可执行文件，运行 `node tests/subgraph.browser.mjs`。可选分组参数为 `groups`、`library`、`keys`、`stages`、`frame`、`nested`、`rewire`、`events`、`range`、`anchors`。

`build` 向指定目录增量写入资源，保留既有 `pack.mcmeta`。同 ID 的资源在内容变化时会被替换，请使用目标资源包的工作目录。`bundle` 新建确定性的压缩包，不覆盖同名 ZIP。两种打包方式都生成包元信息、单个效果及关联的烘焙力场或一份实体表面配置。外部纹理要按报告中的 `dependencies` 另行提供。目标包路径由 `namespace:path` 映射为 `assets/namespace/lumenfx/effects/path.json` 或 `assets/namespace/lumenfx/entity_surfaces/path.json`。上述五个命令都可在末尾追加一个参数覆盖文件，例如内容为 `{"turn":3.5,"rate":42}` 的 JSON。

`registry`、`schema`、`docs` 分别输出机器可读节点表、JSON Schema 2020-12 和 Markdown 端口文档。Schema 负责基本结构，跨节点检查和资源约束以编译器为准。只将成功编译的 `effect` 或 `surface` 交给对应资源加载器。CLI 失败时向 stderr 写入诊断并以非零状态退出。

浏览器左边栏的「创作规范」可直接下载相同的节点表和 Schema。外部工具也可从 `sdk.mjs` 导入 `registry`、`schema()` 和 `formulaFunctions`。节点表包含阶段、输出类型、输入端口、默认值和边界。没有默认值的端口需要接线。

### SDK

```js
import {readFileSync} from 'node:fs';
import {createCompiler, extract, insert} from './sdk.mjs';

const graph = JSON.parse(readFileSync('examples/boids.lfxgraph', 'utf8'));
const compiler = createCompiler(8);
const {effect, report, path} = compiler.compile(graph, {
    overrides: {turn: 3.5},
    limits: {particles: 2048, groups: 256}
});
const module = extract(graph, ['flock', 'glow', 'shine']);
const copy = insert(graph, module, {bindings: {hatch: 'hatch'}});
console.log(path, report.plan, effect.emitters.length, copy.added);
```

在脚本里检查同一个样本时，可以从 SDK 导入 `createParticlePreview`。下例对上述群集工程进行时间采样。

```js
import {createParticlePreview} from './sdk.mjs';
const frame = createParticlePreview(effect);
const {track, state} = frame(1).at(-1);
console.log(track.id, track.born, track.life, state.position, track.at(2)?.color);
```

`frame(seconds)` 在 0 到 10 秒内返回最多 512 个抽样项。`track.at(seconds)` 在样本生命期外返回 `null`。预览按 60 Hz 积分变化的发射率，按确定性种子计算爆发概率，每个发射器每次最多检查 1024 个爆发机会。编号是预览中的出生标识，无法据此查询游戏里的 GPU 槽。使用力场的轨迹还会计算采样加速度与阻力，其他运动模块的预览存在简化。

`compile` 可直接调用。需要批量处理时，`createCompiler` 提供调用方独占的有界 LRU，按 JSON 工程、预设和预算匹配，返回独立结果。编辑器布局不会写入运行时资源。其他工具可以生成同一工程格式，也可只采用编译后的 JSON 及其引用的资源。模块在创作阶段展平，游戏无需解释模块或连线。

### 工程与执行边界

- v1 工程包含 `version`、`id`、`nodes`，以及可选的 `parameters`、`budget`。节点包含唯一 `id`、操作 `op`、可选坐标 `at` 和输入 `in`。引用写作 `{"ref":"nodeId"}`。位置、速度和时长分别使用方块、方块每秒和秒。曲线时间范围 0 到 1。矩阵按列存储，四元数顺序为 x、y、z、w。
- 按依赖进行拓扑排序和端口检查，禁止环及逆向阶段依赖。支持常量折叠、相同表达式和材质去重、移除不可达节点、累加恒定加速度、堆叠爆发。其余单写模块重复赋值会报错。所有 `render`、`light`、`volume`、`decal`、`splat` 都是输出。场景节点沿用运行时兼容表示，体积云、贴花和光斑使用运行时已有的精灵近似。
- `physics` 对接 `gpu_physics`。求解器支持 ballistic、contact、boids、liquid、granular、rope、cloth、soft_body、shallow_water、smoke、fire。可配置邻域、约束、阻力、风、吸引和涡流。碰撞采样要求世界空间，实体碰撞要求非零 `world_radius`。物理仅用于精灵与最多 256 槽的 GPU 飘带，要求设备支持运行时计算管线。
- 报告按满容量、单批次分析基础状态、求解临时存储、顶点流、分块、碰撞参数上界和各次调度。每条 `after` 指向前置调度的零起始索引，缓冲区读写列出主要依赖。实际屏障由运行时后端插入。报告不包含池扩容、设备对齐、其他路径和其他实例的开销。
- `channel` 与 `expression` 将已注册的时间、纹理、颜色、位置和粒子通道运算生成为原生材质片段。旧标量材质每个最多 64 个表达式。向量材质使用下方的独立预算。两者都禁止输入任意脚本文本。可用已有开发环境的 Java 类路径检查编译产物，其中应包含当前 LumenFX 类、游戏依赖、Gson、LWJGL 和 shaderc 原生库。

```sh
java --enable-native-access=ALL-UNNAMED -cp "<classpath>" ValidateMaterial.java examples/boids.json ./validation "<spirv-val>"
```

检查器要求一个尚未创建的输出目录。它调用实际的 LumenFX 片段包装器，以有雾和无雾两种宏组合通过 shaderc 编译，并调用本机 spirv-val 校验 OpenGL 4.5 语义。以 `#version 330` 开头的完整材质还会校验 Vulkan 1.2 语义。材质 SPIR-V 用于离线诊断。可在末尾追加缓存目录。命中缓存时会核对模块摘要并再做 spirv-val 校验。升级本机 shaderc 二进制时建议改用新的缓存目录。

### 向量材质与片元试片

在示例菜单打开 [pearl](examples/pearl.lfxgraph)，展开右侧「材质试片与逐节点取样」。试片把 UV 映射到一块方形区域。拖动秒数滑块，或点「取当前时间」读取粒子预览时钟。修改公开参数 `spin` 改变图案旋转速度，修改 `bump` 改变高光方向和 UV 扰动。白图也能看到程序着色，载入带纹理的图可以看到扭曲。此示例对同一张图片偏移采样。需要读取游戏场景色时，选择下方的 `lens`。

点击试片任意一点查看原始浮点 RGBA。在「中间值与片元行号」中点击节点，编辑器会定位对应的画布节点或子图成员。颜色读数含包装器增益。合成视图在棋盘背景上按透明度显示，RGB 视图忽略背景，透明度视图只显示 Alpha，原值视图不执行显示色彩变换。合成与 RGB 视图按线性值转 sRGB 显示。读数保留 HDR 范围，画布显示裁剪至 0–1。试片不模拟深度、场景雾、后处理或游戏帧缓冲的加法等混合操作。

| 端口或节点 | 用法 |
| --- | --- |
| `fragment`、`fragment2`、`fragment3`、`fragment4` | 标量和 2、3、4 分量的片元值。可填数值或等长数组。静态 `number`、`vec3`、`rgba` 能接入对应维度，片元量无法反向驱动发射器。 |
| `float2`、`float3`、`color_rgba`、`color_rgb` | 将标量组装为向量，合并或提取 RGB 和 Alpha。`split_uv`、`split_vector`、`split_color` 将单分量送入公式。 |
| `uv`、`world_position`、`vertex_data` | 读取包装器提供的两套 UV、`effectPosition`、顶点颜色、粒子与自定义四分量。具体数值由当前渲染器填充，未提供的通道不保证有有效数据。 |
| `uv_transform`、`uv_polar`、`uv_project`、`uv_warp` | 绕枢轴缩放、按角度旋转，再加静态偏移和每秒速率。也可转极坐标、投影到坐标平面或按向量 XY 偏移。 |
| `tex2d`、`transfer`、`luminance` | 在第 0 级读取选中的 `Sampler0` 至 `Sampler15`。支持 repeat、clamp、mirror，最近邻或显式双线性。`wrap` 控制横轴，纵轴 `wrap_y` 默认用 `inherit` 跟随横轴。可单独指定纵轴模式。选择 `srgb` 会在插值前将每个样本的 RGB 解码一次。法线与遮罩选 `raw`，已由驱动解码的颜色也应选 `raw`。色彩空间转换保留 Alpha，亮度按线性 RGB 加权。 |
| `vector_op`、`vector_metric` | 支持逐分量加减乘、缩放、混合、叉积、反射、归一化、点积、距离与长度。接近零的方向归一化后使用 +Z。 |
| `unpack_normal`、`blend_normal`、`facing` | 解包 RGB 法线或从 RG 重建正 Z，可翻转绿通道。叠加细节法线，按输入方向计算漫反射、半兰伯特或边缘光。方向必须与法线使用相同坐标系。这里不绑定游戏光源或自动生成切线空间。 |
| `view_direction` | 读取相机相对位置，求出表面朝向相机的单位向量。`world` 保留世界轴，`camera` 取相机右、上与二者叉乘形成的坐标轴。 |
| `refraction_offset`、`scene_color` | 用相机空间下的法线与视向计算折射前后的方向差。折射率 `ior` 限制为 1–3，`depth` 是 0–1 的视口偏移尺度。输出接入 `scene_color.offset`，零偏移读取当前位置。 |
| `surface_light` | 定向 GGX 高光、Schlick 菲涅耳、Smith 可见性和漫反射。须连接或填写 `view`、`light`。两者均从表面指向目标，与法线同坐标系。可调灯光强度和颜色、环境漫反射、粗糙度与金属度。粗糙度下限 0.1，保留底色 Alpha。 |
| `pattern` | 棋盘、条纹、网格、圆点、圆环、波形和周期性二维值噪声。图案坐标由 UV、重复次数和相位共同决定。 |
| `curve_at`、`gradient_at` | 由时间、遮罩或任意片元标量查表。沿用关键帧编辑器，支持直接编辑和复用 `curve_keys`、`gradient_stops`。标量支持常量、线性和带切线的三次插值，渐变按 RGBA 线性插值。区间外取端点。 |
| `color_mix`、`tint` | `over` 按直通 Alpha 将上层合成到下层，透明区域不除零。其余模式按四分量混合。着色节点独立控制颜色、亮度与透明度。 |

将颜色接到 `material.base`。默认 `multiply` 用原 UV 的纹理、顶点色和 base 相乘。`replace_texture` 仅乘顶点色，适合已经用 `tex2d` 读取纹理的图。`replace` 直接用 base。几何遮罩、脉冲、各色倍率和发光仍然生效。选用 `premultiplied` 时保持输入颜色为直通 Alpha，编译器在最后一步预乘一次，包装器再应用一次 `gain`。未接入向量节点且未指定 base 的旧工程保留原有标量代码与采样器行为。

#### 多贴图、定向光与场景折射

在材质属性里用 `texture` 设置 `Sampler0`，通过「绑定此槽」或 `samplers` 字典添加更多资源。例如 `{"Sampler1":"study:textures/normal.png","Sampler4":"study:textures/orm.png"}`。在 `tex2d.sampler` 选择对应名称，每个采样节点可单独配置坐标、过滤与颜色解码。槽位允许跳号。材质只会导出默认槽和有效表达式实际读取的额外槽。缺少绑定会定位到对应的 `tex2d`，多余绑定会在诊断中提示。场景色、默认槽和额外槽总计最多 16 个，仍受设备和管线可用采样单元限制。

打开 [lens](examples/lens.lfxgraph) 后，在「材质试片与逐节点取样」选择「使用示意背景」，或者在「场景色」槽载入本地照片。试片会把背景图片从 sRGB 转线性值，额外贴图则保留原始通道。逐个选择 `Sampler0`、`Sampler1` 分别替换底图和法线图。拖动时间可观察法线细节位移，调整 `depth` 观察背景扭曲，设 `ior=1` 可对照无偏移画面。在「顶点与镜头」填写 `{"position":[-0.4,0.1,-1.7]}` 可改变高光。此示例运行时只依赖库内白图和平面法线图，曲面由计算得到的法线形成。

增强材质通过完整的 `custom_glsl` 声明使用的资源。其余单槽图沿用片段包装器。读取场景色时，编译器写入 `scene_color: true`，运行时提供 `LfxSceneColor`、`EffectView` 和 `MaterialView`。片元用屏幕坐标和宿主方向读取当前渲染阶段的场景色副本，先对编码值做四点插值，再按曝光解码 RGB。此路径属于屏幕空间折射，视口外采用边缘值，无法看到遮挡物后方或后续才绘制的对象。`surface_light` 接收作者指定的灯光方向和辐射量，不查世界灯光表、阴影或网格切线。试片不抓取桌面或游戏画面。

`emitter` 和 `clocked_emitter` 的 `simulation_policy` 控制粒子模拟。选 `default` 时省略该字段，运行时对物理发射器使用 `gpu_required`，其他使用 `auto`。普通发射器读取场景色时，`auto` 保持兼容模拟，材质仍在 GPU 绘制。透镜示例显式选 `gpu_preferred`，允许宿主在计算不可用时退回兼容模拟。`gpu_required` 和所有 `gpu_physics` 发射器都要求 GPU。`cpu_compatible` 不能接入 GPU 物理。光束和超出 256 槽的飘带不支持强制 GPU 模拟。

显式策略与场景色发射器的估算路径列在 `plan.routes`。兼容模拟列入 `plan.separate`，不占解析模拟调度组。`gpu_candidate` 代表满足图内的静态条件，最终路径取决于设备和宿主运行状态。

浏览器在试片中选择的图片只影响预览。图片按 RGBA8 读取，第一行对应 v=0。支持 WebGL 2 时从非预乘位图直接读取四通道，避免 Canvas 2D 清空透明像素里的法线或遮罩。没有可用的 WebGL 2 上下文或超出设备尺寸时，回退到 Canvas 2D，含透明像素的槽会提示精度风险。读取器无法恢复文件本身或解码器已丢弃的数据。高位深与 HDR 精确对照请使用 SDK 浮点数组。图片在载入时读回一次，调整时间和曝光时只重建取样表。新材质图的默认底图与 `channel.texture_*` 共用一次显式双线性夹取，旧图试片对驱动过滤使用线性夹取近似。

```sh
node cli.mjs shade examples/lens.lfxgraph examples/lens-sample.json
node cli.mjs bundle examples/lens.lfxgraph lens.zip
node cli.mjs shade examples/pearl.lfxgraph examples/pearl-sample.json
node cli.mjs check examples/pearl.lfxgraph
node cli.mjs emit examples/pearl.lfxgraph > pearl.json
node cli.mjs bundle examples/pearl.lfxgraph pearl.zip
```

`shade` 接收可选采样文件。多材质时写明 `material`，时间单位为秒。顶点输入含 `color`、`custom`、`particle`、`position` 与 `uv1`。`texture` 由宽高与行优先的 RGBA 浮点样本构成，第一行对应 v=0，不自动翻转。单边上限 4096，总像素不超过 4194304，CLI 的 JSON 文件另受 4 MiB 限制。多纹理输入使用 `textures` 字典，键为槽名，值与 `texture` 相同。两种写法不可重复提供默认槽。试片内置库的白图和标准平面法线数值。旧单槽图缺外部纹理时以白图代替，返回 `fallback` 标志。多槽材质与场景材质缺少自定义图片时会报错。全部输入合计最多 16 Mi 像素。CLI 的 `overrides` 传给编译器。

[采样文件](examples/lens-sample.json) 另外指定了独立的 `scene` 背景。默认输入为线性 RGBA。若有捕获阶段的编码数值，可设置 `scene.encoding="capture"`，对应解码为 `max(rgb,0)^4 × 10 × exposure`。`exposure` 默认 1。`screen` 可指定屏幕取样位置，省略时试片用 UV 代替。`flipY` 控制宿主 Y 偏移方向。相机可用互相垂直的单位向量 `cameraRight`、`cameraUp` 定义。

#### 将明确选择的 PNG 一起导出

常规 ZIP 只保存材质引用，外部贴图由已安装的资源包提供。要自带贴图，在「材质贴图打包」中选择已引用的资源 ID，为每项指定 PNG，然后点「附带 PNG 导出 ZIP」。原图含元数据一并保留。请使用自己的命名空间并确认图片可以分发。在命令行也可以逐项显式传入文件。假设工程已引用 `study:textures/normal.png` 和 `study:textures/orm.png`，可运行如下命令。

```sh
node cli.mjs bundle-textures study.lfxgraph study.zip study:textures/normal.png=normal.png study:textures/orm.png=orm.png
```

SDK 通过 `materialTextures(result)` 列出有效引用，`attachTextures(result, {"study:textures/normal.png": bytes})` 接受原始 PNG 的 `Uint8Array` 并返回独立的打包结果。用 `archive` 或 `zip` 写出。报告的 `attachedTextures` 和 `externalTextures` 分别列出已打包与仍需外部提供的贴图。每张不超过 16 MiB、4096 边长和 4194304 像素，合计最多 64 张、32 MiB。导出检查 PNG 文件头、分块边界、CRC 和尺寸，不解压图像数据，不支持 APNG。

```js
import {readFileSync} from 'node:fs';
import {compile, createShader, materialSource, swatch} from './sdk.mjs';
const project = JSON.parse(readFileSync('examples/pearl.lfxgraph'));
const result = compile(project, {overrides:{spin:24}});
const shader = createShader(result, {material:'pearl', time:1.25});
const pixel = shader.at([0.3,0.6], true);
const source = materialSource(project, result, 'pearl', pixel.steps[0].line);
const {pixels} = swatch(result, {time:1.25}, 64, 64);
```

`shade(result, options)` 返回单点数据及中间值。重复采样可以复用 `createShader`，`at(uv)` 仅返回颜色。`swatch` 按像素中心采样，返回四通道 Float32Array，单边上限 512。片元行号从 `custom_glsl` 正文第 1 行起算，不计游戏包装器头部。`materialSource` 可从正文行号回到节点及子图成员。

共享材质子表达式只生成一次。每个向量材质最多 128 条有效中间指令、32 次显式读取、64 KiB 着色器正文，每条查表曲线或渐变最多 32 个关键点。时间在单精度下必须严格递增。双线性采样消耗四次读取。编译报告的 `plan.materials` 列出各材质实际用量，达到 80% 会提示定位。试片中间表示、布局和行号不会写入游戏资产。

本地已有 Java 开发类路径包含 GLFW、OpenGL、LWJGL、Gson、Minecraft 与 LumenFX 类时，可对可信示例做独立的离屏像素核对。探针用隐藏上下文和实际的片元包装器，逐通道核对浮点读回与 CPU 结果。只传入本仓库脚本生成的测试数据。

```sh
node --test tests/bitmap.test.mjs tests/material.test.mjs tests/material-view.test.mjs tests/lens.test.mjs tests/lens-view.test.mjs tests/lens-routes.test.mjs tests/texture-assets.test.mjs
node tests/material-fixtures.mjs > fixtures.json
java --enable-native-access=ALL-UNNAMED -cp "<classpath>" tests/MaterialPixelProbe.java fixtures.json
```

### 材质公式和计算图

`formula` 节点操作材质通道，`compute` 节点操作计算图中的标量。两者都有四个输入 `a`、`b`、`c`、`d`，支持 `pi`、带科学计数法的数值、括号、四则运算、负号和白名单函数。用 `node cli.mjs functions` 查询函数及参数数量。例子 `smooth(pulse(a * 7, -b * pi))` 会把半径和时钟转换成环状波。材质端可分别控制透明度、发光和红绿蓝三路倍率。

每条公式最多 512 个字符、192 个记号、24 层嵌套。解析器不接受赋值、脚本、循环和任意着色器源码。小于 1e-7 的绝对分母使除法结果为 0，负数开方返回 0，`smooth` 对应 `smoothstep(0, 1, x)`。公共计算结果在单个程序中只写一次。展开「编译分析」可查看生成的 GLSL。

独立计算图必须有且仅有一个 `kernel` 输出。它更新连续存放的 `vec4` 数组，最多 65536 项、每帧 1 到 8 步、每个内核最多 96 条标量指令，另受工程工作组预算限制。`read` 可读上一步的 `x/y/z/w`、`index`、`count`、`time`、`delta`、`seed`。分量可向前或向后采样最多 16 项，越界时取最近边界。每项只写自己的位置，非有限结果保留原值。相邻调度必须交换缓冲并保证前次写入可见。

#### 二维和三维邻域

[涟漪](examples/pool.lfxgraph) 每帧更新 21 × 21 个单元两次，读取上下左右四个相邻高度并保留速度。[扩散](examples/diffusion.lfxgraph) 每帧沿三个轴读取 6 个相邻单元。示例的扩散系数限制在 1/6 以下，对应单位间距的显式六邻域更新。它们是供宿主调用的计算图，加载资源包不会自行生成水面或烟雾。

- `kernel.count` 仍表示总单元数。`rows` 和 `layers` 分别是高度和深度，默认均为 1。宽度等于 `count / (rows × layers)`，必须整除。坐标从 0 起，线性编号为 `x + width × (y + height × z)`。所有单元共用原有的三个绑定和 64 线程工作组。
- 用 `read` 的 `cell_x`、`cell_y`、`cell_z`、`width`、`height`、`depth` 获取坐标和尺寸。`read.offset` 仍是线性下标偏移，可以跨行。需要空间边界时用 `grid_read`，指定 `slot` 为 `x/y/z/w` 之一，三个整数偏移 `dx/dy/dz` 各限 ±16。
- `edge` 默认 `clamp`，逐轴取最近边界。`wrap` 循环，`zero` 在任一轴越界时返回 0，`mirror` 对称延拓并重复端点。例如宽度为 5 时，横坐标 −2 分别对应 0、3、零值和 1。所有读取均来自上一个子步，不会读取同一子步中其他单元刚写入的值。
- 含空间采样或多行、多层的工程在内核和计划中给出 `grid: [width, height, depth]`。调用 `centerCell(kernel)` 可取得各轴长度除以二后分别向下取整的中心编号。8 × 8 × 6 网格初始脉冲位于编号 228。一维旧工程仍使用原来的清单及缓存。
- 在预览中放大切片，切换 XY、XZ、YZ，移动切片滑杆或输入单元编号。切换平面时选中的空间点不变。橙色为负、青色为正，颜色按当前切片绝对峰值缩放，跨帧比较请读右侧的原值。超过 328 行或列时一个像素保留覆盖范围内绝对值最大的带符号样本，精确定位请直接输入编号。

浏览器按 60 Hz 从中心脉冲起算，使用 CPU 参考解释器。一维图显示四条曲线和中央状态表，空间图显示正交切片和选中单元周围的线性编号。只缓存当前十秒的预览，拖动时间轴时分帧补算。超过 512 项或预览工作量上限的工程仍可编译。SDK 的 `stepKernel(reference, state, {time, delta, seed})` 接受 `compile` 返回的 `reference`、包含 `count × 4` 个数值的 Float32Array 和每个子步的秒数，完成 `steps` 个子步后返回新数组。

以下流程在本地编译并验证计算图，然后在独立的 OpenGL 4.3 上下文回读 60 帧的末态。Java 工具只应处理自己在可信目录中编译的输出，勿执行外部提供的未审核着色器清单。运行环境还需 GLFW 和 OpenGL 原生库。

```sh
node cli.mjs emit examples/wave.lfxgraph > wave.lfxkernel
java --enable-native-access=ALL-UNNAMED -cp "<classpath>" ValidateMaterial.java wave.lfxkernel ./wave-build "<spirv-val>" ./shader-cache
java --enable-native-access=ALL-UNNAMED -cp "<classpath>" CheckKernel.java wave.lfxkernel 60 ./gpu.json
node cli.mjs compare examples/wave.lfxgraph 60 ./gpu.json
```

#### 离线 GPU 帧缓存

从同一工程导出 `wave.lfxkernel`。需要检查中间帧时，给 `CheckKernel` 追加一个新文件名。只运行自己信任的本地编译结果。

```sh
java --enable-native-access=ALL-UNNAMED -cp "<classpath>" CheckKernel.java wave.lfxkernel 180 ./last.json ./wave.lfkc
node cli.mjs compare-cache examples/wave.lfxgraph ./wave.lfkc
```

在浏览器选择「计算 · 波动」后点击「打开 GPU 缓存」。播放、慢放、拖动和单步读取设备结果。「状态抽样」显示选中时间的中心元素及邻域。播放停在最后一帧，再点播放可从头开始。返回 CPU 预览或重新编译工程会释放已加载的缓存。载入失败保留上一次可用的回放。命令行报告所有帧的均方根误差、最大绝对误差、最差帧号和展平分量索引。除以 4 取整得到元素，余数对应 xyzw。对照开销上限为 2,500 万次元素指令。

`LFKC` v1 为小端序。起始六个 uint32 依次为魔数 `0x434b464c`、版本、元素数、每帧调度数、模拟帧数和帧率 60。随后写入 OpenGL 源码 UTF-8 的 32 字节 SHA-256、中心脉冲初始帧和每帧最后一次调度后的 `count × vec4` 浮点值，末尾为此前所有字节的 SHA-256。限制 600 帧、总计 32 MiB。工具核对源码、步数、长度、初值、有限数和完整性。摘要用于匹配和检查文件损坏，不能证明文件来源。浏览器不会执行缓存里的代码。

使用同一来源编译的 Vulkan SPIR-V 也可通过[跨设备逐帧核对](../shaders/README.md#compute-graph-replay)与该缓存对照。

此开关只在独立工具中逐帧同步回读。省略第四参数仍只读最后一帧。游戏不会为它安装读取探针。缓存覆盖独立计算图，不能恢复整个游戏世界、随机输入或任意物理求解器。


`compare` 计算所有分量相对 CPU 参考的最大绝对误差和均方根误差。不同硬件和数学函数会有浮点差异。比较命令不代替项目自行规定的误差阈值。修改过参数时，用已保存为相同取值的工程分别生成内核并作比较。

计算产物包含 OpenGL GLSL、OpenGL 4.5 和 Vulkan 1.2 环境的 SPIR-V。验证器还会用 LumenFX 的 `ShaderProgram` 检查绑定表。`examples/java/GraphDispatch.java` 展示开发者如何将同一版本的 `-gl.comp`、`-vk.spv`、`count` 和 `steps` 交给现有计算运行时。在渲染线程准备 16 字节的帧参数和两个独立的 `count × 16` 字节状态缓冲。由宿主决定初值、调度时机、结果用途和资源释放。这个例子直接使用渲染内部类，升级运行库时需要重新核对接口。游戏不会自动加载 `.lfxkernel`。计算图不能混入粒子图的资源包或越过 Java 宿主访问游戏数据。

### 快照采样

[facets](examples/facets.lfxgraph) 演示从三角面取点、取纹理颜色并写入光斑。`node cli.mjs bundle examples/facets.lfxgraph facets.zip` 只写运行时需要的结果。以下节点在外部编译时求值。游戏内场景发生改变时不会自动重新采样。

|输入|约定|
|---|---|
|`sample_mesh`、`point_at`|扁平 XYZ 顶点与从零开始的三角形索引。按面积加权抽取至多 64 点。相同种子可复现。|
|`sample_bone`|每个关节 16 个列主序元素。把给定局部点乘以选中的矩阵。|
|`sample_texture`|线性 RGBA 数据，归一化 UV，纹素中心位于半格处。支持最近邻和双线性，边缘夹紧。|
|`sample_sdf`|有符号距离，按原点、三轴采样间距与点坐标做三线性插值。越界报错。|
|`sample_entity`|从给定位置列表寻找半径内最近实体，等距取首项，空结果报错。|
|`sample_block`、`sample_environment`|整数区域原点，按格向下取整。前者读取非负调色板序号，后者每格依次存雨、雷、天空光、方块光，取值 0 到 1。|
|`component`、`seeded_random`|提取 XYZ 分量，或在指定上下界之间取可复现的标量。|

网格以 X 最快、Y 次之、Z 最慢排列，通道交错存储。单个采样列表上限 65,536 个数，活跃节点合计上限 262,144 个数。实时碰撞、动画附着和持续变化的力场需要宿主提供世界窗口、蒙皮或 `ParticleFields`。不要把玩家世界坐标、实体身份、私有贴图或整段骨骼缓存随工程一起发布。

## 实机调度记录

启动 `node cli.mjs serve` 后，点左侧「实机调度记录」。在新页面打开[宿主导出的单段 TSV](../assetkit/README.md#recording-submissions) 或此前保存的 LFTR。文件只在本机浏览器解析，不会加入工程或资源包。每次打开一段，最多 65,536 条提交、32 MiB。

- 选择 CPU 提交、世界采样、工作组、缓冲区或出生倍率等指标。图表按提交序号顺序排列，横轴没有按实际时间缩放。同一像素内保留峰谷。点图或拖动游标查看单条记录和相对于首条的秒数。
- 「定位峰值」跳至当前指标最大值。「下一处异常」在缺号、拒绝发射器、窗口截断和内存计数异常之间循环。主动调低出生倍率另计。环形缓冲覆盖了旧记录也会出现缺号。区间峰值取所选文件内的跟踪值，历史峰值由运行时负责累计。
- 可导出 JSON、CSV 和二进制 LFTR。JSON 中 `startedNanos` 为十进制字符串，避免 JavaScript 截断 64 位时间戳。CSV 对公式前缀加单引号。LFTR v1 使用小端序，头部为 ASCII `LFTR`、uint32 版本、uint32 记录数。每条按 TSV 表头顺序保存 19 个 int64 整数字段，再写 float64 出生倍率、uint8 截断标志、uint16 拒绝原因字节数和 UTF-8 文本，无填充。

这些值描述宿主提交和资源使用，无法从中恢复单粒子轨迹、着色器执行时间或操作系统驻留量。需要验证碰撞位置和事件时，另用相应的独立 GPU 探针。

### 当前限制

粒子预览在 CPU 上抽样至多 512 个基础粒子，简化了形状、随机、爆发、运动及颜色。场景缓存记录这部分抽样、宿主姿态、静态对象和碰撞代理，无法恢复游戏世界或完整 GPU 物理状态。游戏内的纹理、光照、设备物理和世界碰撞仍需另行验收。任意反馈状态、通用事件脚本、自由编写的多道后处理和其他编辑器原生工程解析尚未接入本工具。

## 为已有特效绑定材质图

离线命令 `node tools/graph/cli.mjs bind-material effect.json tools/graph/examples/lens.lfxgraph slots.json` 将修改后的完整 JSON 写到标准输出。用新文件接收，通过检查后再将它放进资源包。SDK 对应 `bindMaterials(effect, project, slots, options)`。源文件保持原样。下例给 Effekseer 转出的一号材质绑定镜片图，并用原颜色贴图替换图的默认白图。

```json
{"efk_mat_0":{"from":"lens","textures":{"Sampler0":"Sampler0"}}}
```

外层键是原材质名，`from` 指定图编译后的材质名，`textures` 的键是图的采样器，值是原材质的采样器。未映射时使用图的资源，法线贴图等资源需随包提供。只替换材质，保留原发射器、深度、剔除、混合操作、元数据及未绑定槽。v1、v2 输入均保留其格式版本。多槽绑定只在全部通过后返回。

此命令限使用 `core/effect` 或 `core/color` 的普通精灵及拖尾，混合模式需一致。网格、带自定义程序、特殊光照或软粒子等额外状态的材质，以及对场景色同时写深度的组合会报告具体槽位。要直接转换源文件中的 `.efkmat` 节点，请使用下面的专用入口。

## 直接转换 Effekseer 材质图

`node tools/graph/cli.mjs bind-efkmat effect.json source.efkmat settings.json [packdir]`

先从特效导出器得到普通的 `effect.json`，确认发射器引用的槽名。上面的命令保留原发射和时间设置，将替换指定槽后的完整 JSON 写到标准输出。输出请写入新文件，PNG 资源放在对应的命名空间内。对有 Color、Alpha、EdgeColor 和第一组自定义输入的图，`settings.json` 可以写为

```json
{
  "target": "efk_mat_0",
  "textures": {"Color":"demo:textures/color.png", "Alpha":"demo:textures/mask.png"},
  "parameters": {"EdgeColor":[2,0,0]},
  "customData1":[0.22,0,0,0]
}
```

- 使用源图实际引用的变量名。自定义数据可用四个常量，或在宿主已提供对应语义时显式选 `"effectCustom"`、`"effectParticle"`。局部时间、对象缩放和摄像机位置依赖显式输入。绑定到固定值后不会随源应用变化。
- 带光照的面向镜头精灵需要 `"light":{"Direction":[0,0,1],"Color":[1,1,1],"AmbientColor":[0.1,0.1,0.1]}`。法线使用摄像机基向量。折射需要 `"refractionDepth"`，大于 0 且至多 1，按当前场景色计算。噪声须显式选 `"noise":"native"`，随机序列有差异。深度淡出会请求场景深度。
- 连接 `WorldPositionOffset` 时加 `"vertex":{"id":"demo:effects/ink/deform","maximumDisplacement":2}` 并给出 `packdir`。位移及其正上界使用方块单位。该例同时写入 `assets/demo/shaders/effects/ink/deform.vsh`。已有不同内容时会拒绝覆盖。位移使用当前时钟，不生成历史位移。深度和顶点图要求可走兼容路径的普通精灵。对强制 GPU 模拟或物理发射器会拒绝转换。
- SDK 入口为 `readEfkm(bytes)`、`compileEfkm(doc,inputs)`、`bindEfkm(effect,bytes,settings)` 和 `bindEfkmPack(effect,bytes,settings)`。最后一种返回 `{effect,assets}`，包含额外顶点程序。读取 `DATA` 的图和连线，不执行 `GENE` 代码。未知的有效分支、成环、无绑定的资源和不兼容管线会给出位置。仅含运行时代码的材质不能经此入口还原。

## 打包图旁边的 PNG

[glTF 材质转图](../gltf/README.md#导出可编辑的精灵材质图)、[Blender 粒子图导出](../blender/README.md#导出可编辑的粒子材质图)或其他工具可把贴图放到图文件旁的 `assets/namespace/textures/...`。运行 `node tools/graph/cli.mjs bundle-local source.lfxgraph output.zip`。此模式只按已编译的活跃资源 ID 取 PNG，跳过内置白图和平面法线。不扫描其他文件。缺图、链接目录、格式错误和目标文件已存在都会失败。需要给每个 ID 自选来源时使用 `bundle-textures`。
