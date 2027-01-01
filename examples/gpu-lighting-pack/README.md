# 灯光试验室

这个可选资源包提供五个客户端效果。启用资源包后，由调用方在需要时创建相应的效果句柄。它不会替换世界渲染器、修改光影文件、注册物品或放置方块。

## 试拍顺序

先找一块空地，将试验室原点放在地面上方约 0.2 格。场地长约 8 格、深 6 格、高 4 格。相机放在局部 `(0, 1.6, 7)`，朝 `−Z` 看。每次只放一个房间，避免几何重叠。

| 资源 ID | 观察方法 | 调节位置 |
| --- | --- | --- |
| `lfx_lighting:rgb_room` | 三盏红、绿、蓝点光错峰起伏，观察白色台座和弧形表面上混色区域的移动。三灯默认不投影。 | `unity_renderer.lights` 中的 `color`、`intensity`、`radius` 和 `intensity_over_life.keys`。曲线时间为单个周期中的比例。 |
| `lfx_lighting:studio` | 无内置光源的同款房间。搭配手电筒或车灯，用立柱、隔板观察遮挡。 | `plaster.parameters` 前两项是金属度、平滑度。投影由 `primitive_lighting.casts_dynamic_shadow` 和几何材质控制。 |
| `lfx_lighting:flashlight` | 在灯头位置创建，随手或视线移动。灯头朝局部 `−Z`，沿台座边缘扫动可检查光锥和投影。 | 内外完整锥角为 19° 和 42°，半径 16 格。`profile.shadows` 请求软阴影，`shadow_resolution` 请求 512 像素。 |
| `lfx_lighting:shaft` | 试验室自带一盏斜射暖色聚光灯和一盏冷色补光。侧看光束，观察隔板与台座附近的体积散射。 | `render.fog.layers[0].density` 控制介质密度，`volume.scattering_distribution` 控制前向散射。灯的方向、半径和锥角控制照亮范围。 |
| `lfx_lighting:vehicle` | 把句柄绑到车身底部中心，车头朝局部 `−Z`。有两盏白色近光、两盏红色尾灯和一个世界空间排气口。移动车辆时旧尾气留在原处。 | `shape.unity.position` 是灯位或排气口偏移。尾气 `rate` 为每秒发射数，`lifetime` 以秒计。材质参数前两项控制扰动速度和强度。 |

房间网格和灯位为局部坐标，Y 轴朝上，每格对应一个单位。车灯前后轴距按灯位计算为 3.61 格。车身模型和控制逻辑由宿主提供。光照颜色使用线性 RGB，允许 HDR 强度。灯位使用内置的 `unity_renderer.lights.profile` 数据接口，无需 Unity，也不需要额外材质包。

## 客户端调用

以下示例使用 Minecraft 26.x 命名。资源加载完成后调用一次 `create`，保留返回的句柄。游戏每帧用插值后的灯头位置和视线方向调用 `aim`。车辆绑定只创建一次，每帧调用 `drive`，传入单调递增的秒数和车身旋转。

```java
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import com.kltyton.lumenfx.api.client.attachment.MovingStructureAttachment;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

final class LightingRig {
    static EffectHandle create(ClientLevel level, String name, Vec3 origin) {
        return VfxEffects.spawn(level, Identifier.fromNamespaceAndPath("lfx_lighting", name), origin, 31049L);
    }

    static void aim(EffectHandle lamp, Vec3 lens, Vec3 direction) {
        if (direction.lengthSqr() < 1e-10) return;
        var d = direction.normalize();
        var q = new Quaternionf().rotationTo(0, 0, -1, (float)d.x, (float)d.y, (float)d.z);
        lamp.setPose(new EffectHandle.Pose(lens, q.x, q.y, q.z, q.w, 1));
    }

    static MovingStructureAttachment vehicle(ClientLevel level, Vec3 chassis) {
        return VfxEffects.attachToMovingStructure(create(level, "vehicle", chassis), Vec3.ZERO);
    }

    static void drive(MovingStructureAttachment rig, Vec3 chassis, Quaternionf rotation, double seconds) {
        rig.updateTransform(chassis, rotation, 1, 1, 1, seconds);
    }
}
```

例如，用 `LightingRig.create(level, "studio", origin)` 放置空房间，再用 `LightingRig.create(level, "flashlight", lens)` 创建灯光。切换场景时对需要立即移除的房间或手电调用 `handle.invalidate()`。若希望让已发射粒子自然结束，调用 `handle.close()` 或 `rig.close()`。灯光锚点也会等当前 6 秒生命期结束才消失。关闭车辆所有效果时，可在关闭绑定前调用 `rig.handle().invalidate()`。

## 画质、依赖和边界

- 建议先用原生渲染路径查看试验室。示例使用 LumenFX 的线性场景捕获、受光表面和光照通道 1。接入第三方光影时，光影桥需要提供可用的深度和材质表面。没有这些缓冲时，地形、玩家或房间的受光结果可能缺失。不同光影的曝光和阴影表现也会变化。
- `shaft` 使用场景体积雾网格，雾在示例材质上合成。聚光灯在有限半径和锥角内贡献散射，介质本身采用场景高度雾，并没有用房间边界裁剪。低配可把 `grid_pixel_size` 从 16 增至 24，`grid_z` 从 48 降至 32。提高质量可分别试 12 和 64。网格越密，显存和每帧开销越高。
- 灯光锚点由 CPU 更新。表面着色、阴影和体积积分使用运行时图形管线。手电和体积示例请求软阴影，最终采样质量、分辨率和有效投射体取决于设备与宿主路径。需要减负可改用 `shadow_resolution: 256` 或 `shadows: "hard"`。关闭阴影请设 `shadows: "none"`，此时遮挡不会阻止光源穿过物体。
- 车辆默认关闭车灯阴影，适合多车场景。近景拍摄可给前灯的 `profile` 配置与手电相同的阴影字段。尾气采用实时扩散的透明粒子，默认每秒 21 个、上限 48 个。低配可改为 12 和 24。车灯、尾灯与尾气可分别移除，保留所需发射器。
- 房间网格由仓库里的 `tools/shaders/lighting/build_studio.py` 生成。重建时需要 Python、NumPy 和仓库自带的 LFMesh 编码器，使用资源包时无需安装这些工具。

## 检查灯光示例资源

使用带 Minecraft 26.x、游戏依赖和已编译 LumenFX common 类的开发类路径。以下 PowerShell 命令从仓库根目录执行，`$classes` 是独立测试类输出目录，`$cp` 是开发类路径字符串。

```powershell
javac -proc:none -classpath "$cp" -d "$classes" tools/shaders/lighting/ValidateLightingPack.java
java -classpath "$classes;$cp" com.kltyton.lumenfx.client.simulation.ValidateLightingPack examples/gpu-lighting-pack common/src/main/resources
```

检查器读取实际资源包，调用效果加载、场景光提交、视锥与通道筛选、网格和投影源收集，并验证体积雾着色器的两套二进制资源。每个灯光锚点在 20 Hz 下跨越两次循环，额外检查转向和尾气随动。检查不启动游戏，无法替代实际光影、画面和性能验收。
