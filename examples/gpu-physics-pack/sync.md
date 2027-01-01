# 在多人世界同步视觉事件

宿主模组负责注册服务端到客户端的可靠、有序通道，以及登录时协商协议版本。不要向未协商的玩家发送数据。LumenFX 不会自动注册网络消息。服务端只需引用 `com.kltyton.lumenfx.api.sync`，无需加载渲染类。客户端入口放在宿主的客户端代码中。

## 服务端

下面的 `send` 是宿主提供的 `BiConsumer<UUID, byte[]>`。每个服务器创建一个跟踪器，在服务端线程按游戏刻驱动。示例中的 `demo:trail` 要替换为已安装的效果 ID。

```java
var tracker = new VisualTracker<UUID>(send);
tracker.tick(gameTime);
tracker.track(playerId, "minecraft:overworld", px, py, pz);
var anchor = new VisualSync.Anchor(x, y, z, entityId, "hand");
tracker.play(new VisualSync.Start(17L, "demo:trail", "minecraft:overworld",
        anchor, gameTime, 200, 1234L, true, Map.of("User.Gain", .7f)), 48);
tracker.update(new VisualSync.Update(17L, Map.of("User.Gain", .9f)));
```

- 每刻先调用 `tick(gameTime)`，再按需调用 `track` 更新玩家位置和维度。实体移动时调用 `move(17L, x, y, z)` 更新可见范围。实例 ID 由宿主分配，使用独立的正整数。固定位置用 `VisualSync.Anchor.at(x, y, z)`。
- `persistent=true` 时，后加入及重新进入者收到原始时间、种子、当前锚点和最近参数。设为 `false` 时只发给开始时可见的玩家。离开范围或切换维度会收到停止消息。参数是完整快照，省略的键恢复为资源默认值。
- 手动结束调用 `stop(17L)`。实体卸载或跨维度前调用 `unload(dimension, entityId)`，下线调用 `disconnect(playerId)`，关服前调用 `close()`。到期时双方按相同截止刻回收。不要把客户端发来的数据直接转发到此接口。

## 客户端

每个连接、每个世界创建一个接收器。仅在客户端线程调用。下例 `resolveBone` 是宿主提供的 `VisualReceiver.Attachment`，按实体 ID 和骨骼名返回当前世界空间 `EffectHandle.Pose`，目标缺失时返回 `null`。不需要骨骼时锚点骨名留空，传入 `(id, bone) -> null` 即可使用实体位置。

```java
var rule = new VisualReceiver.Rule(4, 200,
        Map.of("User.Gain", new VisualReceiver.Range(0, 1)), Set.of("hand"), false);
var receiver = VisualReceiver.forLevel(level, "minecraft:overworld",
        Map.of("demo:trail", rule), 64, resolveBone);
receiver.tick(level.getGameTime());
boolean accepted = receiver.accept(payload);
```

每刻调用 `tick` 更新姿态与生命周期。切换世界、断线时关闭接收器。宿主应在分配接收缓冲前限制消息至 `VisualSync.MAX_BYTES`（2048 字节），捕获畸形协议抛出的 `IllegalArgumentException` 并丢弃。合法但不符合本地策略时返回 `false`，包括过期、未来时间、维度不符、骨骼缺失和超预算。请使用同步的游戏时间，在实体就绪后投递开始事件。被拒绝的事件不会自动补发。

本地规则决定允许的效果、骨骼、标量范围、最大时长和开销。示例预算 64、每实例 4，允许同时占用 16 份，停止发射后存活的粒子仍占预算直到句柄失效。每刻最多 64 个开始或更新请求，停止独立处理。每个接收器最多 256 个存活或收尾实例。单消息最多 16 个标量，最长 72,000 刻。服务端每个跟踪器最多 1,024 个观察者和 1,024 个实例，半径最大 512 格。宿主应按实际负载限制可见实例，避免集中发送超过客户端上限的快照。

同步传输控制事件，不逐粒同步。普通效果从本地开始模拟，只补偿剩余寿命。兼容的 Niagara 独立系统或模拟缓存可将规则末项设为 `true`，通过期望年龄追赶最多一秒。自定义 `Spawner` 可读取完整已过刻数。不同设备上的粒子轨迹不保证逐帧一致，碰撞伤害及其他玩法判定需由服务器独立处理。
