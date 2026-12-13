# 在 UE 材质编辑器制作 Minecraft 实体表面

可以直接在 Unreal Editor 的材质图或 Material Instance 里调整纹理、遮罩和参数。Epic 的 glTF 导出器会匹配可表达的输入，也可以把需要计算的输入烘成贴图。LumenFX 读取烘焙结果，实体的灯光、视角、雨滴与涉水状态仍由 Minecraft 在每帧计算。[Epic 的 glTF 材质导出说明](https://dev.epicgames.com/documentation/en-us/unreal-engine/how-the-gltf-exporter-handles-unreal-engine-content)

1. 用实体的 UV0 排好粗糙度、金属度、环境遮蔽和切线空间法线。在 UE 内容浏览器中选择自己的材质或材质实例，导出 **glTF 2.0 文本文件（.gltf）** 和 PNG 贴图。启用材质输入烘焙和法线格式转换，关闭纹理坐标变换。依赖顶点颜色或网格位置的效果需要用相应网格进行烘焙。保存材质图，在 UE 中修改后可再次导出。
2. 在 LumenFX 仓库里运行下面的命令。需要 Python 3、Pillow 和 NumPy；目标资源包应已有 `pack.mcmeta`。把两个示例资源 ID 换成你的命名空间和渲染器实际使用的纹理。

```powershell
python tools/unreal/entity_materials/import_baked_material.py Bag.gltf --pack MyPack --id mymod:courier/bag --texture mymod:textures/entity/courier/bag.png --preset waxed_canvas --porosity 0.18
```

3. 导入器生成实体配置、法线/AO 图和镜面图。重载资源包，用相同机位分别观察原绘、干燥和浸湿。更新同名导入时加入 `--replace`。多材质导出通过 `--material` 指定名称。 [导入器](../../tools/unreal/entity_materials/import_baked_material.py) · [实体材质与 API](Entity-Dynamic-PBR-Surface-zh.md)

| 烘焙输入 | Minecraft 中的结果 |
| --- | --- |
| Base Color、透明度 | 实体继续使用当前皮肤的颜色和透明度，可随玩家更换资源包。 |
| 粗糙度、金属度 | 粗糙度反相写入 LabPBR 感知光滑度。金属遮罩以 0.5 分界，`--metal copper` 等选项可指定金属种类。 |
| 法线、环境遮蔽 | 使用切线法线的 XY，转换 glTF 的绿色通道约定，将 AO 写入法线图蓝通道。 |
| 折射率、镜面强度 | 换算为非金属表面的正入射反射率。 |
| 清漆、清漆粗糙度、各向异性 | 导出文件提供相应扩展中的常量时，写入实体配置的独立材质参数。 |

该入口面向静态 UV 材质输入。逐像素清漆参数、独立材质 UV 通道和未映射的导出扩展会给出具体提示。原材质的时间动画、场景采样、复杂 Substrate 分层和后处理需要在目标渲染器里单独实现。有关物理输入、UE 材质分层和目标贴图的通道定义，可查阅 [Material Inputs](https://dev.epicgames.com/documentation/en-us/unreal-engine/material-inputs-in-unreal-engine)、[Substrate](https://dev.epicgames.com/documentation/unreal-engine/overview-of-substrate-materials-in-unreal-engine) 和 [LabPBR](https://shaderlabs.org/wiki/LabPBR_Material_Standard)。
