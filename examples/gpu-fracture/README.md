# 贯穿孔窗框与可断连接

[窗框几何示例](PiercedFrame.java) 由宿主客户端调用。只依赖 LumenFX 的公开 API，可以沿用[陶板预览](../gpu-fragment-pack/README.md)的管线、绘制和释放流程。示例没有自注册物品，不会修改世界。

- `layered(workers)` 在窗框厚度方向切两次，每个切口有外环和内环。后层固定，中层连接后层，前层连接中层。第一步施加 `PiercedFrame.HIT`，之后传入 `GpuFragments.Kick.NONE`。前层连接的阈值低于中层。
- `arms()` 先取上半段，再横切开口朝下的两根柱子。返回负半空间内独立的两个连通分量，方便宿主分配不同质量或连接。该同步调用也应放在工作线程。
- `local(workers)` 对右侧立柱及相邻横梁做局部破碎，命中区域之外的余料固定。改用 `ConvexFracture.Profile.FACETED` 可对命中区域增加斜裁面。
- `repair()` 修补一块边长 0.2 方块的面板，返回焊接、翻转与补洞计数以及修复后的壳。
- `splitFront(layers, workers)` 在前层飞出时准备第二次破碎。只要旧实例仍存活，就可在渲染线程安装。

```java
var pending = PiercedFrame.layered(workers);
// 把完成的 CPU 快照交回宿主渲染线程，不在渲染线程等待任务。
pending.thenAcceptAsync(data -> {
    if (!GpuFragments.supported()) return;
    var instance = session.upload(data, GpuFragments.Settings.DEFAULT, List.of());
    // 宿主保存 instance，在渲染通道外推进并 prepareDraw()，在通道内 draw.submit(pass)。
    host.install(instance, PiercedFrame.HIT);
}, renderExecutor).exceptionally(error -> {
    host.report(error); // 失败时继续显示未破碎模型。
    return null;
});
```

其中 `session`、`workers`、`renderExecutor` 和 `host` 由宿主提供。设备支持时才在渲染线程创建 `GpuFragments.open()` 会话。世界切换后丢弃过期异步结果，实例到期自动回收，也可以主动关闭。先关闭实例，再关闭共享会话。完整复位用 `reassemble(1)`。

## 输入契约与失败处理

- 坐标使用局部方块单位，Y 向上。调用 `ClosedSolid.fromMesh(mesh, blocksPerUnit, density)` 导入已加载的 LFMesh，或用 `ClosedSolid.components(faces, density)` 拆分独立材料体。单个材料体（可带内腔）可直接用 `ClosedSolid.of`。旧的 `ConvexSolid` 与 `ConvexFracture` 入口仍适合已知凸体。
- 输入须为外侧逆时针、位置精确焊接、无自交的闭合流形。允许凹体、贯穿孔和封闭空腔。内腔的法线指向空腔，空腔中的独立实体再反转一次绕序。输入面需为简单平面多边形，凹面先按原 UV 三角化。UV 允许在同一位置分离。拓扑检查会拒绝开口、重边、顶点处相接的分离扇区、错误绕序和退化质量属性。不会自动修复自交、相切或相交的壳、布尔重叠或微小焊缝。`PiercedFrame.hollowCase()` 展示了切开密封空腔的输入。
- `section(solid, normal, offset, slot)` 的平面方程为 `dot(normal.unit(), p) = offset`。两侧各自按半边邻接分组。补面保留边界细分，在平面内推进三角形前沿，避免跨孔扇形填充。两侧切面共用位置与投影 UV，绕序相反，`interior=true`。沿切面相切时一侧为空，穿过分叉顶点、数值病态或工作超限会报告异常。宿主可略微移动切面或改用预破碎资产。
- `SolidFracture.cutAsync` 的 `pieces` 是活动碎块数下限，一刀可能分离多个子块。用 `PreparedFragments.fragments()` 读取通用结果，`parts()` 仅接受原凸体数据。静态重切 `recutAsync` 保留原有的绑定姿态语义，需先用 `withBonds(List.of())` 移除连接，再按新编号构建。运动中的碎块使用下文的 `recutMovingAsync`。
- 一个局部输入三角化后最多 4096 个面、64 个闭合壳，单次拓扑检查最多 16384 条有向边。每个截面最多 512 条边界段和 800 万次候选检查。实例总计最多 64 体、32768 个三角形、64 个静态障碍盒。任一部分超出预算会拒绝该次准备，建议复杂资产直接在外部预切。

## 可选的拓扑修复

严格导入不会替作者自动修改网格。对已知存在焊缝、小开口或错误绕序的资产，可以在工作线程显式调用修复器。

```java
var options = new SolidRepair.Options(0.00005, 0.29, 4, 1, 2);
var report = SolidRepair.fromMesh(mesh, blocksPerUnit, density, options);
var cut = SolidFracture.cut(report.solids(), impact);
```

五个参数依次为位置焊接距离、单孔最大直径、单孔最大边数、允许补洞数量和补面材质槽。尺寸以局部方块计。距离为 0 时仅使用精确位置，数量为 0 时禁止补洞。焊接容差最多 0.1 方块，每个开口最多 64 边、直径最多 2 方块，每次最多补 32 个。建议容差远小于最薄的几何细节。输入为自建面列表时使用 `SolidRepair.repair(faces, density, options)`。

修复会保留各角点的原 UV，统一相邻面绕序，再按嵌套深度调整空腔法线。只有不分叉的简单平面开口可生成补面，使用局部平面 UV 和 `interior=true`。闭合的贯穿孔没有裸边，不会被填充。模棱两可的焊点、压扁的面、非流形边、不可定向的壳、非平面洞和超预算输入会被拒绝。修复结束后仍走严格导入检查。该操作不支持自交布尔修复或自动拆分 T 形接缝。

## 在运动中重切

以 `layered` 的前层为例，宿主在渲染线程取出 `live.prepared()`，交给 `PiercedFrame.splitFront`。首次切割后，命中点与半径仍按原始绑定空间给出。宿主应在渲染线程检查准备任务与当前实例是否仍匹配。

```java
var source = live.prepared();
PiercedFrame.splitFront(source, workers).thenAcceptAsync(cut -> {
    if (host.current() != live) return;
    host.setCurrent(live.replace(cut));
}, renderExecutor).exceptionally(error -> {
    host.report(error);
    return null;
});
```

`replace` 接收 `SolidFracture.recutMovingAsync(source, index, impact, workers)` 生成的配方，直接在 GPU 上读取安装当帧的姿态。子体继承原旋转和角速度，质心速度取原线速度加上角速度与旋转后质心偏移量的叉积。所有余料均保持动态，以保留切割瞬间的线动量和角动量。原主体上的连接随切割断开，其余连接自动重编号。其他碎块的姿态、静态碰撞盒、实例寿命和设置沿用。后续步进仍受速度上限、碰撞、阻力和其他外力影响。

重切只接受可动主体。准备期间旧实例可继续绘制，替换时新旧两套缓冲须同时满足会话上限。新实例上传或调度失败会保留旧实例，成功后旧实例自动进入围栏回收。失效的世界、过期对象和已经替换的实例由宿主丢弃待安装结果。

## 刚体与连接

`withContactBudget(1..16)` 在工作线程为各刚体生成内部近似球。原凸体路径默认一个内切球，通用路径默认最多八个。一般闭合体从不同表面片沿内法线增长相切球，用其余面的距离限制尺寸，避免把空洞内的质心当作实体。增加近似球能覆盖更多细节，同时会增加候选对数量。

GPU 在同一工作组中预测所有碎块受冲量、重力和阻尼影响后的运动，沿运动路径做包围球粗筛。两个近似球用相对运动求初次接触时间。可动体只交换双方都选中的首次碰撞冲量，避免一条旧轨迹影响后方多个碎块。静态障碍盒按球心至盒的最近距离保守推进，早于碎块碰撞的墙会阻挡冲量。接触后计算反弹、摩擦和偏心力矩。已重叠时仍用最深接触修正穿插，地面按实际顶点支撑。

`withBonds(List<Bond>)` 接收单父无环森林，固定体只能作为根。连接参数依次为父编号、子编号、断裂冲量和强度。带连接的实例会将每次 `advance` 拆成最多四个子步，每子步不超过 1/120 秒，外部冲量仅在第一子步施加。无连接的实例仍只调度一次运动计算。为避免读回，已经全部断开的森林仍沿用上传时的步进预算。

每子步在自由运动和接触后追加一次并行 Jacobi 约束求解。两侧在同一世界锚点计算相反的冲量与力矩，动态子体可反向牵引动态父体，固定根与未解锁的根保持静止。强度按相连边数分摊，邻接应力每子步传播一层并乘 0.6。连接达到阈值后断开，完整重组 `reassemble(1)` 会恢复连接。

解算后按仍然相连的部件统一计时。有支撑、固定根或零重力时，连接组持续稳定 0.45 秒即可休眠。局部冲击会唤醒整组。断裂后两侧分开计时，运动中重切也会唤醒被切主体原来的连接组，避免失去支撑的部件继续悬空。无连接的接触堆叠不组成这种休眠组。

GPU 姿态四个向量依次保存位置与休眠状态、XYZW 四元数、线速度与连接断开标志、角速度与传播应力。位置的第四分量小于零表示固定或尚未解锁，达到 0.45 表示休眠。

### 两个可运行的接触示例

[SweptContacts.java](SweptContacts.java) 提供两套独立输入。宿主在工作线程准备 `fixture`，回到渲染线程后上传，障碍盒本身由宿主绘制。

```java
var fixture = SweptContacts.thinWall();
// 以下在渲染线程执行。session 与 live 由宿主管理。
var live = session.upload(fixture.data(), fixture.settings(), fixture.obstacles());
if (live.advance(1f / 30, fixture.impulse())) {
    var draw = live.prepareDraw();
    // 渲染通道内按前述流程提交 draw。
}
```

1. `thinWall()` 从 X = −1 向正方向发射边长 0.16 的小块，初速为每秒 90 格。障碍盒只有 0.008 格厚。首次推进后质心应在 X ≈ −1.12，速度约为每秒 −45 格。后续帧传 `Kick.NONE`。
2. `suspended()` 固定顶部并悬挂两个活动块。先以每次 1/30 秒推进约 3 秒，传 `Kick.NONE`。静止后对末端施加一次 `fixture.impulse()`，两个活动块一起醒来。

### 精度边界

这些近似计算适用于客户端视觉。每个子步最多处理一次新的碎块对碰撞和三次盒碰撞，每个球对盒最多保守推进十次。达到盒碰撞上限就停止这一子步的剩余位移。旋转偏心球按起止位置之间的弦近似。薄边、尖角、快速旋转、同一步连环碰撞和密集堆叠仍可能出现穿插或提前停下，长链或极端质量比也可能放大形变。需要更高精度时建议以 1/120 秒或更短固定步长推进。该接口不提供权威物理或通用关节求解。

## 可选的逐三角形接触

[TriangleImpact.java](TriangleImpact.java) 展示横杆末端撞到小挡块的情况。两次上传共用一个准备结果，分别使用三参数和四参数的 `upload`。前者使用内切球，横杆会漏过偏离中心的挡块。后者检查真实三角面，横杆减速并开始旋转。

```java
// 在工作线程执行。首次使用前可以预编译独立的三角接触着色器。
GpuFragments.precompileTriangles();
var data = TriangleImpact.prepare();
var kick = TriangleImpact.launch(data);
long pairs = TriangleContacts.candidatePairs(data);

// 把 data 和 kick 交回渲染线程，沿用原来的绘制与释放流程。
var live = session.upload(data, TriangleImpact.SETTINGS, List.of(), TriangleImpact.CONTACTS);
live.advance(1f / 30, kick);
// 之后使用 Kick.NONE。对照组仅去掉 upload 的第四个参数。
```

该选项直接读取绑定姿态的渲染网格，与球模式共用运动预测、冲量、固定根、可断连接、休眠、重组和运动中重切。运行时按当前姿态变换三角面，用面法向、边叉积及共面时的平面内分离轴判断接触。平移取分离轴上的进入时间，旋转根据两侧角速度和三角形半径保守推进，并在每个候选时刻重新计算方向。面接触按裁剪后的重叠面积取受力中心，共线接触按重叠长度加权，其余情况使用边交点与最近点。闭合体的完整包裹检查使用有向立体角，贯穿孔与封闭空腔可保持为空。

### 开放薄片

已三角化的开放网格可使用 `TriangleShell.fromMesh(mesh, blocksPerUnit, surfaceDensity)`，也可直接构造。下例把一个单三角形挡片加入已有碎块集合。两侧都能发生碰撞，绘制时的背面剔除由宿主管线决定。

```java
var sheet = new TriangleShell(List.of(new Face(List.of(
        new Corner(new Point(0, 0, -1), 0, 0),
        new Corner(new Point(0, 2,  0), .5, 1),
        new Corner(new Point(0, 0,  1), 1, 0)), 1, false)), 2);
var mixed = SolidFracture.prefractured(List.of(
        data.fragments().get(0), new PreparedFragments.Fragment(sheet, true)));
TriangleContacts.DEFAULT.validate(mixed);
// 在渲染线程上传。
var stopped = session.upload(mixed, TriangleImpact.SETTINGS, List.of(), TriangleContacts.DEFAULT);
```

`Point`、`Face`、`Corner` 均为 `ConvexSolid` 的嵌套类型。把 `fixed` 改为 `false` 可让薄片自由运动。薄片的密度为每平方格质量，质量、质心与惯量按三角形面积积分，体积为零。允许分离面和不同绕序，重叠面与重复面会分别贡献质量。开放面不推断内部，也不能使用实体重切或内切球模式。体积切割请使用 `ClosedSolid`。

### 预算与精度边界

- 默认每实例最多 16,384 个候选三角形对。用 `new TriangleContacts(maxTrianglePairs)` 指定 1 至 65,536 的预算，每体最多 512 个三角形。`candidatePairs` 在空间粗筛前累加所有体对的面数乘积，跳过固定体之间的组合，计入未来可能断开的连接。动态体的两个端点可各求解一次。先在工作线程调用 `validate` 检查预算，上传和重切安装时会再次核对，超限抛出异常，安装失败时原实例仍可用。
- 开启三角接触后，静态 `GpuFragments.Box` 参与运动三角面和盒的连续检测，开放薄片也可以撞击盒。基于十三条分离轴、转动界与面片裁剪估计接触位置和力矩。`candidateBoxPairs` 单独估算动态面和静态盒的组合数量。默认模式沿用球对盒，地面继续按支撑点计算。
- 每个三角形对最多推进 20 次。初始穿插时，凸体最多根据前 32 个相交面片对细化分离方向，凹体与开放面使用局部投影估计。每对刚体只保留一个合并接触斑，每子步只处理一次新的碎块对碰撞。高速旋转、极小面片、近乎平行的边、深穿透和多点同时冲击仍会受迭代上限与浮点精度影响。建议只对需要面级接触的局部效果开启。
