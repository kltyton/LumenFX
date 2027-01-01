# 0.5.0 可选模组接入

游戏侧只消费已有的模型、结构或回放数据。所有桥接按需探测，缺少依赖时仍可使用原模型、宿主提供者和正常的游戏时钟。关闭单项时给实际客户端增加 `-Dlumenfx.compat.<id>=false`，重启生效。可用 ID 是 `etf`、`emf`、`cpm`、`figura`、`create`、`flywheel`、`flashback` 和 `replaymod`。无需同时安装这些模组。接口无法链接或调用不兼容会记录日志并在当前会话停用对应桥接。

## 实体

- ETF 的变体纹理参与材质查询。保留原绘制和 ETF 发光层。单线程缓存只记录最近一个实体、帧和纹理组合，不持有世界。EMF 模型根的贴图覆盖进入实体表面查询。任意子部件的贴图可用下述采样显式读取。
- 在动画结束后传入模型根父节点到实体的矩阵和独立的双精度世界原点。路径相对根，以 `/` 分隔，先查子键，再查唯一的 EMF 自定义 ID。空路径采样根。祖先不可见、矩阵退化、阴影通道或层数超限返回空值。`Part.texture()` 返回沿途最后选定的贴图。
- `VfxBoneSocketRegistry.sample` 先询问宿主，未命中才查 `figura:Body/Arm` 或 `cpm:7` 这样的名字。前者读取已经加载的头像部件的世界矩阵，后者按非负元素 ID 累乘父链和当前身体朝向。路径与编号来自模型作者。这些名称不会触发模型下载。
- CPM 的标准身体根不包含所有自绘坐骑、睡姿和脚本偏移。可在模型绘制线程上用 `VfxModelAttachments.sampleCpm(player, elementId, actorOrigin, rootParentToActor)` 传入动画后的根父变换，接口在副本上累乘元素链。自定义根、变形后才生成的部件和额外贴图应由宿主在最终姿态处提供。避免把视图、投影或光影阴影矩阵传给模型接口。

```java
var tip = VfxModelAttachments.samplePart(root, "left_arm/nozzle", parentToActor, actorOrigin, baseTexture);
if (tip != null) {
    Vec3 point = tip.socket().worldPosition();
    Quaternionf rotation = tip.socket().worldRotation();
    // 将点、旋转和 tip.texture() 交给宿主的挂点或表面提供者。
}
```

## 移动结构

`VfxBoneSocketRegistry.sample(contraption, "create:0.5,1,0.5", partialTick)` 读取结构局部方块坐标的插值世界位姿。`PhysicsModInterop.collectFrame` 按范围采集移动刚体。每个结构只登记一个物理源。姿态和速度按 Create 接口取样，与 Flywheel 是否实例化绘制无关。速度单位为格每秒，角速度为弧度每秒，`velocityAt` 叠加转动分量。估算质量为每块 100 千克，只用于视觉响应。

局部碰撞盒组装成可复用的层次包围盒。射线转到结构局部，保持间隙，命中法线转回世界。盒数量超过 8192 或缺少简化碰撞时保留世界包围盒。该路径用于刚体查询，不能推断出整个结构的逐面表面网格。

Flywheel 宿主可在拥有实例的线程调用 `VfxModelAttachments.sampleFlywheel(context, instance, localAttachment)`。输入为顶层 `VisualizationContext` 和 `TransformedInstance`。已加过 `renderOrigin` 的变换请直接传给 `fromMatrix` 并指定相应原点。嵌套可视空间可传 `sampleFlywheel(topContext, instance, embeddingToOrigin, attachment)`。先在局部坐标计算父变换 × 实例姿态 × 挂点，最后加一次双精度世界原点。只向工作线程交付采样结果，勿跨线程保存活动实例。

## 回放和导出

选择顺序是显式时钟、Flashback 当前回放服务器、ReplayMod 当前播放会话、游戏。绝对时间以秒表示。读取 Flashback 含小数的刻数或 ReplayMod 毫秒数，无需再乘播放速度。暂停由播放头停留表达。下例中的 `playhead` 由宿主维护，`session` 在一次回放期间保持同一对象。

```java
AutoCloseable binding = VfxReplay.bind(() -> new VfxReplay.Sample(
        session, playhead.seconds(), playhead.paused(), playhead.seekEpoch()));
// 播放或导出期间保持注册。在会话的 finally 块中调用 binding.close()。
```

显式源返回空值时允许自动选择。重复注册会抛错。切换会话、倒退、跳进超过一秒、暂停中拖动或代际变化会清理旧帧特效与历史。短距离向前跳转和连续播放无法仅靠时间戳区分，自定义时钟请递增 `seekEpoch`，使用内置时钟的宿主可以在跳转时调用 `VfxReplay.notifySeek()`，无需替换播放源。需要重建历史特效时由宿主重新播放事件或恢复缓存。没有录制随机种子、事件和外部输入时，无法保证逐帧重建。

## 核对第三方接口

从仓库根目录以 JDK 25 运行 `java tools/interop/CheckPublicApi.java <第三方文件.jar> ...`。将 Flywheel 内嵌 JAR 单独作为输入。工具仅读取类文件的公开成员，检查通过不代表所有实际模型及回放均已实测。核对用的发行文件及其来源见[来源记录](third-party-sources.md#可选模组接口)。
