# 霜、融水和雨珠

两个示例共用 LumenFX 的实体表面状态和内置湿润层，可分别使用。启用这个目录作为客户端资源包，选择需要的 JSON，把仓库内的 [SurfaceRig.java](../../tools/shaders/surface/SurfaceRig.java) 加入宿主模组的客户端代码。资源包负责材质响应，Java 示例负责随时间变化的水量和霜层。单独启用资源包不会触发降温或降雨。

## 接入

示例使用 Minecraft 26.x 和 LumenFX 客户端 API。实体表面策略 `config/lumenfx/entity-surfaces.json` 的 `DEFAULT` 允许已创作的目标，`OFF` 会关闭效果。无光影时可在 `config/lumenfx/native-pbr.json` 选择 `ON` 并启用 `entities`。若玩家使用 `AUTO`，宿主可按下面的方式申请原生 PBR，退出时撤销自己的请求。开启兼容的 Iris 光影后，库会让出原生材质通道。示例不修改玩家设置。

```java
import com.kltyton.lumenfx.api.client.surface.NativePbr;
import com.kltyton.lumenfx.examples.surface.SurfaceRig;
import net.minecraft.resources.Identifier;

// 在客户端世界加载时创建一次。正式接入使用宿主自己的标识符。
var owner = Identifier.parse("lfx_surface:example");
NativePbr.request(owner, true);
var rig = SurfaceRig.attach();

// 客户端世界每次模拟 tick 更新一次，每个实体只选一个入口。
rig.frostTick(golem.getUUID(), spellTicks < 100 ? -12f : 12f);
rig.rainTick(cow);

// 实体移出追踪范围时
rig.remove(golem.getUUID());
rig.remove(cow.getUUID());

// 离开世界时
rig.close();
NativePbr.request(owner, false);
```

所有回调在客户端主线程执行。不要在渲染回调或每个渲染通道重复推进模拟。一个世界只需一个提供器，以 UUID 定位实体，未追踪的实体直接沿用已有状态。已有水膜、浸水高度、反光增强和来自其他提供器的更高状态值会保留。

## 30 铁傀儡结霜与融化

使用 [frost.json](assets/lfx_surface/lumenfx/entity_surfaces/frost.json)。`spellTicks` 是宿主记录的法术持续刻数，20 刻约为一秒。前五秒持续冷却，在表面沉积霜层。转暖后霜层逐渐融成水珠，即使没有下雨也会留下水膜。继续传入正温，直到积水蒸发。温度是宿主传入的演示参数，负温提供结霜来源，正温推动融化，强度在正负 12 度处饱和。该简化模型不求解热传导或真实冰层厚度。

## 31 牛身上的雨珠和湿痕

使用 [rain.json](assets/lfx_surface/lumenfx/entity_surfaces/rain.json)。`rainTick(cow)` 查询包围盒顶端中心所在方块能否淋雨，并读取当地天气强度，未加载区块不主动请求生成。进入遮挡处后，停止供水和推进水珠相位。残留珠滴逐渐消退，湿痕消失得更慢。此入口采用原版单点天气判定，局部遮挡、屋檐碰撞和逐滴命中可由宿主计算后改用 `rainTick(cow.getUUID(), exposure)`，范围为 0 到 1。两种入口任选一个。

水珠与霜晶使用实体 UV，模型变形时跟随 UV 采样。重叠 UV 可能共享图案。示例控制实体表面的底色、法线和高光，不生成离开表面的世界水滴，也不替换原版雨粒子。GPU 负责纹理合成或逐片元求值，宿主每刻在 CPU 上更新每个目标的几个标量。

## 调整和检查

- 修改 JSON 的 `targets.entities` 并将对应实体交给示例即可更换目标。若其他资源包也匹配，检查双方的 `priority`。
- `max_darkening` 控制湿痕变暗幅度，`wet_smoothness_target` 控制水膜光滑度，`droplet_strength` 控制起伏，`droplet_speed` 控制流动速度。减小 `droplet_scale` 会让单个水珠更大。使用 `pixel_aligned` 可切换网格采样风格。
- 默认合成分辨率为 512。把 `resolution` 改为 256 可减少纹理合成像素数，逐片元路径的开销还取决于实体实际覆盖的屏幕面积。

在仓库根目录执行下面的离线检查。PowerShell 的 `$cp` 包含对应 Minecraft 26.x、运行依赖和已编译的 common 类，`$classes` 指向隔离的临时目录。Python 检查需要 NumPy、ModernGL 和独立 OpenGL 3.3 上下文。

```powershell
javac -proc:none -classpath "$cp" -d "$classes" tools/shaders/surface/SurfaceRig.java tools/shaders/surface/ValidateSurfacePack.java
java -classpath "$classes;$cp" com.kltyton.lumenfx.examples.surface.ValidateSurfacePack examples/gpu-surface-pack "$classes/states.json"
python -B tools/shaders/surface/check_surface.py "$classes/states.json"
python -B tools/shaders/surface/check_surface.py "$classes/states.json" --fragment
```

Java 检查调用实际资源解析器、状态注册接口和湿润层，按固定输入输出 11 组参数。默认 GPU 检查执行纹理合成着色器，`--fragment` 用独立片元程序调用材质库中的底色、法线和高光入口。两者都检查带有透明区域的测试面板、融水、水珠运动以及干燥后的逐通道恢复。检查不启动游戏，不验证实际天气、第三方光影注入、动画模型或相机画面。
