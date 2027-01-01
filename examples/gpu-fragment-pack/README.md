# 局部破碎 · 陶板

`CeramicPanel.java` 是宿主模组的客户端示例。把 `assets/` 和 `pack.mcmeta` 当作资源包使用，在宿主中编译示例类。单独加载资源包不会触发破碎，也不会破坏世界方块。两个着色器提供固定正交机位，供预览检查切面和法线。接入世界时用宿主相机、矩阵、光照及材质管线替换预览管线。

## 调用顺序

1. 在工作线程池预热 `GpuFragments.precompile()`。调用 `CeramicPanel.prepare(workers)` 取得异步任务。宿主提供有界线程池，将完成结果移交给渲染线程，处理失败和取消。不要在渲染线程等待任务。
2. 设备初始化后在渲染线程检查 `GpuFragments.supported()`，不支持存储缓冲计算时保留完整宿主模型。调用 `GpuFragments.open()` 建立一个可共享的会话，通过 `CeramicPanel.install(gpu, panel)` 一次上传准备好的数据。此时用该实例接替宿主完整模型，避免两份几何体重叠。
3. 在渲染通道外按固定步长推进。首次冲击使用 `CeramicPanel.IMPULSE`，其后使用 `GpuFragments.Kick.NONE`。用宿主累积器决定每帧步数，建议每步 1/120 秒，最大 1/30 秒。传入的冲量只作用一个步长。返回 false 时实例已到期并回收，必须移除。
4. 在通道外调用 `prepareDraw()`，在通道内设置管线并提交。下例中 `beginPass()` 代表宿主创建的渲染通道。完成后由宿主提交命令。

```java
if (!instance.advance(1f / 120, kick)) return;
var draw = instance.prepareDraw();
try (var pass = beginPass()) {
    pass.setPipeline(CeramicPanel.PIPELINE);
    draw.submit(pass);
}
```

5. 可调用 `instance.reassemble(fraction)` 从当前姿态向绑定姿态靠拢，参数为 1 时精确复位。切换世界时关闭实例，在设备退出前关闭会话。已提交的缓冲通过设备围栏回收。不要自行关闭或跨更新缓存借用的 `Draw` 或 `poses()` 缓冲。

## 自定义

- 单位为方块，Y 向上。用 `ConvexSolid.box`、`ConvexSolid.fromMesh` 或带 UV 的 `Face` 构造闭合凸体。按外侧逆时针绕序，每条有向边必须有反向配对。凹体先在外部拆解，多个预制凸块可交给 `ConvexFracture.prefractured`。
- `ConvexFracture.cutAsync` 先裁出撞击点附近边长为两倍半径的区域，`FACETED` 会用种子生成额外斜切面。外部余料固定，活动区域二分，切面具有独立材质槽和投影 UV。示例的 22 块活动碎片与 14 块余料共占 36 个刚体槽。`recutAsync` 可再次切割某个绑定态部件，上传新实例后从绑定态开始，不继承在飞速度。
- `Settings` 控制重力、地面高度、恢复系数、摩擦、阻力、解锁冲量与寿命。正解锁阈值使碎片保持原位，足够强的局部冲量才会解锁。冲量单位为质量乘方块每秒。宿主可把方块碰撞形状快照转成局部空间的 `GpuFragments.Box` 列表，在上传时传入。
- `GpuFragments.FORMAT` 的第 0 号顶点流为非索引三角形，每个顶点占 48 字节。三个 float4 依次为局部位置与刚体编号、法线与材质槽、UV 与内切面标志及预留零值。`poses()` 提供每体四个 float4，依次为位置和状态、XYZW 四元数、线速度、角速度。
- 每实例最多 64 块（含余料）、32768 个三角形和 64 个静态盒。每会话最多 256 个实例，默认设备缓冲预算 64 MiB，含待围栏回收项。先检查 `reservedBytes()` 和 `pendingReleaseBytes()`，超限会拒绝上传。
- CPU 工作线程负责拓扑与质量属性。GPU 双缓冲求解姿态、接触和休眠，另一计算通道把顶点与法线写入兼作顶点流的缓冲。地板检测实际凸体支撑点，碎片间和静态盒用内切球近似，细长碎片可能穿插。高速薄壁接触没有连续碰撞保证。此接口用于客户端视觉模拟，不同步权威物理。

## 检查碎片几何与接触

在仓库根目录使用包含当前运行时类、Minecraft 26.2 映射类、DirectGL 适配层、LWJGL 与本机原生库及 shaderc 的开发类路径。下面的 Windows PowerShell 示例以 `$cp` 表示该类路径，`$out` 为已创建的独立输出目录。

```powershell
javac --release 17 -proc:none -encoding UTF-8 -cp "$cp" -d "$out" examples/gpu-fragment-pack/CeramicPanel.java tools/shaders/fragment/FragmentProbe.java
java --enable-native-access=ALL-UNNAMED -cp "$out;$cp" example.FragmentProbe examples/gpu-fragment-pack "$out"
```

探针在独立隐藏窗口中运行，输出着色器二进制和 `panel.png`、`broken.png`、`fallen.png`。只有离线检查执行缓冲回读。探针验证 DirectGL 计算与绘制，其他后端和游戏内渲染需另行验收。
