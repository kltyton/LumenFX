# 运动特效

把这个目录作为资源包启用。将仓库内 `tools/shaders/motion/MotionRig.java` 加入宿主模组的客户端源码，按下面的示例绑定。代码使用 Minecraft 26.x 映射、JOML 和 LumenFX 的公开 API。资源包本身不注册武器、载具或游戏事件。空间单位是格，时间单位是秒，Y 轴朝上。

## 创建与更新

每把武器、每道闪电、每个轮胎及每个喷口各保留一个绑定。创建一次，在所属客户端线程上更新。切换世界或移除对象时，对每个绑定调用 `close()` 让旧粒子自然消散。以下数值是演示参数，宿主提供关节、接地点、速度和车身变换。

```java
import com.kltyton.lumenfx.examples.motion.MotionRig;
import com.kltyton.lumenfx.api.client.attachment.MovingReferenceFrame;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

// 初始化
var spawn = MotionRig.in(level);
var blade = new MotionRig.Blade(spawn, 43L, new Vec3(0, .25, 0), new Vec3(0, 1.25, 0), -.25f);
var arc = new MotionRig.Arc(spawn, 23L, 9);
var tyre = new MotionRig.Wheel(spawn, 71L);
var jet = new MotionRig.Jet(spawn, 94L);

// 每次动画求值后
if (swinging) blade.sample(wielder, "weapon", partialTick);
else blade.close();
if (striking) arc.update(start, target, elapsedSeconds, .28);
else arc.close();
tyre.update(bottom, velocity, MotionRig.contact(level, bottom));
var chassis = MovingReferenceFrame.stationary(chassisPosition, chassisRotation);
jet.update(chassis, new Vec3(0, .64, 1.9), new Quaternionf(), .75f, 6);
```

- **27 骨骼刀光**使用 `lfx_motion:blade`。动画模组须向 `VfxBoneSocketRegistry` 注册最终姿态提供器，或直接向 `blade.sample(socketTransform)` 传入最终骨骼姿态。根、尖偏移先乘骨骼各轴缩放，再旋转、平移至世界。示例中刀柄枢轴在可见刀刃根部之前四分之一刃长。相邻姿态的转角须小于 180°。插槽缺失时中止，不连接到实体原点。调整 `lifetime` 改变余光时长，低配可将 `subdivisions` 从 3 降至 1，`rate` 从 84 降至 48。
- **28 多段闪电**使用 `lfx_motion:arc`。相邻两段共享端点，首尾跟随起点和目标。种子控制摆动相位，最后一项 `.28` 控制轴线外的扰动半径。实际半径不超过总长的四分之一。每段占用一个持久句柄，建议远景 4 段、近景 9 至 16 段，范围 2 至 32。材质 `parameters` 分别控制亮芯位置、锐度、晕光量和亮度。
- **33 轮胎扬尘与水花**使用 `lfx_motion:dust` 和 `lfx_motion:splash`。轮底上下各探测 0.04 格，按碰撞形状和水面高度区分悬空、接地和涉水。未加载区块不产生效果。可直接传入车辆物理系统的 `Contact`。车速低于 0.22 格每秒时停止发射。尘和水花按行驶距离产生，改变路面后已发射的粒子仍在世界中运动。将 `distance_spacing` 加倍即可减半密度。默认所有干燥支撑面都有尘土，石板等硬质路面是否起尘由宿主决定。水花使用带重力的粒子轨迹，没有水体反作用。
- **34 喷气尾焰与热扭曲**使用 `lfx_motion:jet` 和 `lfx_motion:heat`。喷口沿局部 +Z 喷出，火芯随车身运动，热空气离开喷口后保留世界轨迹。油门范围 0 到 1，折射幅度范围 0 到 16 像素。片元从场景颜色副本读取偏移后的背景，第三方渲染路径须能提供有效场景副本。低配可将主焰 `rate` 从 148 降至 76，折射幅度设为 0 时停止热空气发射，等旧热空气消散后该效果不再请求场景复制。启动时即设为 0 可完全省去这一层。

刀刃双端曲面与闪电端点由 CPU 生成。尘、水花和主焰可走普通 JSON GPU 模拟，实际路由受设备和预算控制。折射层使用 CPU 更新精灵，在 GPU 片元中读取场景。无须 Unity、Unreal、外部模型或额外材质包。

## 检查运动轨迹与折射

在仓库根目录运行。PowerShell 变量 `$cp` 为含 Minecraft 26.x、依赖和已编译 common 类的开发类路径，`$classes` 为临时输出目录。Python 检查需要 NumPy、ModernGL 和独立 OpenGL 4.3 上下文。

```powershell
javac -proc:none -classpath "$cp" -d "$classes" tools/shaders/motion/MotionRig.java tools/shaders/motion/ValidateMotionPack.java
java -classpath "$classes;$cp" com.kltyton.lumenfx.client.simulation.ValidateMotionPack examples/gpu-motion-pack common/src/main/resources
python -B tools/shaders/motion/check_refraction.py
```

Java 检查器读取六个资源，检查实际网格流中的刀根、刀尖和闪电接点，测试台阶、含水形状、轮胎状态切换、喷口方向及场景复制请求。可在命令末尾指定 `blade-arc`、`contact`、`wheel` 或 `jet`。独立 GPU 检查用运行时的场景复制着色器和示例折射着色器，检查线性与 sRGB 路径、画面翻转、背景变化、时间变化以及零强度。检查不启动游戏，不覆盖实际载具、实体动画提供器或第三方光影。
