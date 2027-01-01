# 外部材质图的转换范围

选择工作流时，先确认手头有源图、可赋值的材质实例，还是已经烘焙好的贴图。下表按本地编译器入口归类。节点数只描述可到达的代码分支，不能据此推算整张图的转换成功率、画面一致性或运行性能。

| 来源 | 推荐入口 | 导出结果 | 需要额外提供的内容 |
|---|---|---|---|
| Unity Shader Graph | [导出说明](../../../tools/unity/ShaderGraph.md) · [节点清单](../../../tools/unity/ShaderGraphCoverage.md) | 按连接生成顶点和片元 GLSL、材质参数及采样器 | 对应的 Unity 材质、纹理和兼容的目标，部分节点需要宿主快照 |
| Unreal 材质图 | [Niagara 离线编译器](../../../tools/compiler/README.md) · [材质入口](../../../tools/compiler/Unreal/MaterialCompiler.cs) | 按所选材质排列生成 GLSL、纹理绑定和材质参数 | 包描述、函数和实例依赖、解码纹理、匹配的源引擎和平台信息 |
| Effekseer | [离线入口](../../../common/src/main/java/com/kltyton/lumenfx/effect/asset/effekseer/EffekseerConverterCli.java) · [资源解析](../../../common/src/main/java/com/kltyton/lumenfx/client/resource/effekseer/EffekseerResourceResolver.java) | 基础 JSON 及[离线材质图](../../../tools/graph/efk-material.mjs) | 显式绑定纹理、照明和数据流，依赖可读的 DATA 图 |
| Blender | [插件与烘焙选项](../../../tools/blender/README.md#距离场材质与体积) · [材质转换](../../../tools/blender/lumenfx_blender/material.py) | [可编辑粒子图](../../../tools/blender/README.md#导出可编辑的粒子材质图)、基础色与参数，或多通道纹理和网格预览着色器 | 活动的 Principled BSDF 表面，烘焙还需 Cycles 和有效 UV |
| glTF / GLB | [命令行工具](../../../tools/gltf/README.md) · [材质打包](../../../tools/gltf/pack.py) | 标准材质参数、Studio 光照着色器或[可编辑精灵图](../../../tools/gltf/README.md#导出可编辑的精灵材质图) | 选定材质变体、纹理和所需扩展，折射可读场景颜色 |

## Unity Shader Graph 17.6.0

导出时按活动色彩空间处理普通颜色与 HDR。使用材质属性覆盖默认值时也遵循同一规则。透明度不参与色彩转换。更改项目色彩空间后请重新导出。材质实例覆盖值的绑定方式见[导出指南](../../../tools/unity/ShaderGraph.md)。

[清单生成器](../../../tools/unity/Tests/node_inventory.py)以本地包的搜索菜单类型为分母，包含只在特定目标上显示的类型。204 个库节点中，141 个走普通表达式，36 个走专用转换或受限绑定，27 个需要显式宿主输入。另有 5 个上下文类型与 1 个隐藏的 Reflection Probe。黑板属性、子图资源和自定义插值器单列。清单中扫描的 586 份图与子图是源文件样本数，不代表已经成功编译或渲染了 586 份资产。

`NodeReference` 文件还包含四个搜索菜单清单以外的类型。`ExpressionNode` 可读取序列化的表达式提供者，按标量和 2–4 分量向量编译。[管线输入](../../../tools/unity/HostInputs.md#pipeline-buffers)为 `ExposureNode` 提供当前或上一帧曝光，为 `HDSceneColorNode` 提供颜色层级，为 `UniversalSampleBufferNode` 提供法线、运动或场景色。曝光、运动与历史层需要提供实际输入。

[编译入口](../../../tools/unity/Editor/LumenFxShaderGraphCompiler.cs)从有效输出端口逆向读取连接。资产还需通过目标、主输出块、顶点流、纹理和着色阶段检查。某个节点能生成表达式，仍可能因为源图依赖不支持的主输出而被拒绝。

- [宿主输入](../../../tools/unity/HostInputs.md)覆盖 13 个库节点。Custom Render Texture 使用指定前帧，Terrain 读取静态层，光照使用环境色、主光方向、SH 或光照贴图，变形使用顶点查表或蒙皮矩阵，XR 读取指定眼，虚拟纹理读取常驻层。隐藏反射探针可采样经纬展开图。导出包不会自动更新 Unity 场景、ECS、XR 设备或虚拟纹理页表。
- [UI Toolkit 快照](../../../tools/unity/UiSnapshots.md)提供另外 14 个库节点需要的绘制状态。它和其他宿主输入共用根图同名的 `.lfxhost.json`。修改了源场景或 UI 状态后应更新快照并重新导出。
- [Custom Function](../../../tools/unity/CustomFunctions.md)接受 String 和 File。[`CompileCustomFunction`](../../../tools/unity/Editor/LumenFxShaderGraphCustomFunctions.cs)解析端口和精度，使用本机编辑器安装的 DXC 编译到 SPIR-V，经检查后用 SPIRV-Cross 生成 GLSL 330，再绑定材质采样器。需要 Windows x64 上的相应离线工具，玩家无需安装 Unity。
- 自定义函数支持 1–4 分量数值和 2–4 阶方阵，矩阵按行占用输入或输出位置，合计上限分别为 24 和 8。未连接的矩阵取单位阵，连接需同阶。另支持 Texture2D、Sampler State、辅助函数和受限的文件包含。纹理数组或立方纹理端口、资源输出和任意额外全局资源超出这条桥接路径。支持按当前渲染管线选择条件分支、片元 `clip` 和可选的[主灯快照](../../../tools/unity/HostInputs.md#urp-main-light-for-custom-functions)。多管线图在 URP 与 Built-in Unlit 下跳过其他目标独有的自发光输入。禁止有副作用的写入、递归和编译后残留的动态循环。顶点采样需显式 LOD。具体预算见[限制说明](../../../tools/unity/CustomFunctions.md)。

## Unreal 的表达式、材质属性和静态选择

可编辑材质按源导出对象、输出编号和上下文递归编译。材质函数、实例、层和集合还需要可解析的依赖。缺少选中输入、循环连接和不支持的表达式会产生转换错误。顶点阶段不能直接读取屏幕颜色或计算屏幕导数。

| 实现 | 本地显式类名数 | 范围 |
|---|---:|---|
| [`MaterialCompiler.Node`](../../../tools/compiler/Unreal/MaterialCompiler.cs) | 203 | 数学、参数、纹理、噪声、坐标、粒子流、场景、材质函数、部分 Substrate 辅助表达式等 |
| [`TrySelectStaticSwitchInput`](../../../tools/compiler/Unreal/Graph/MaterialGraphRouting.cs) | 19 | 着色阶段、平台与质量等级、上一帧、虚拟纹理、采样器预算等分支选择 |
| [`AttributeNode`](../../../tools/compiler/Unreal/Attributes/MaterialAttributeCompilation.cs) | 20 | 构建、覆盖、混合、层、重路由、函数及按字段读取。与普通表达式重合 15 个 |

计数方法是分别截取上述方法中处理 `node.ClassName` 的 `switch`，提取引号内符合 `MaterialExpression[A-Za-z0-9_]+` 的类名。将 `or` 连接的别名逐个计入，同一类出现多次只记一次。三个集合的并集是 **227 个显式类名**。属性路径独有的五项是 MakeMaterialAttributes、SetMaterialAttributes、BlendMaterialAttributes、LegacyBlendMaterialAttributes 和 MaterialAttributeLayers。计数未遍历引擎安装目录，也未把其他专门的材质域编译器、着色器操作码或自定义函数内部指令算作节点。

可用[独立材质命令](../../../tools/compiler/README.md#命令)指定与 Niagara 相同的静态排列和 Custom 引用目录。对省略未连接输入的静态数组按序列化下标查找，缺项回到 Default。报告同时列出有效画质、特性级和着色路径。

静态选择只保留目标需要的输入。例如 Lightmass Replace 选择实时分支，Bindless Switch 选择默认分支。存在路径追踪或光线追踪选择节点，不能推出目标运行时执行了路径追踪或光线追踪。

[Unreal Custom 表达式](../../../tools/compiler/Unreal/Expressions/CustomMaterialCompilation.cs)读取自定义输入、附加输出、材质属性与采样绑定，经[专用 HLSL 翻译器](../../../tools/compiler/Unreal/Expressions/CustomHlslTranslator.cs)转换。纹理操作受类型和参数个数约束，例如三维纹理的 Gather 会被拒绝。含裁剪指令的表达式要求像素阶段。这里不能套用 Unity 的 HLSL 端口预算。失去编辑图的 cooked 材质另有[已编译 DXIL 像素路径](../../../tools/compiler/Unreal/Materials/Cooked/CookedDxilMaterialCompiler.cs)，要求匹配的着色器入口、排列和常量缓冲映射，不会恢复原节点图。

## Effekseer 自定义材质

[`EffekseerMaterialInspector`](../../../common/src/main/java/com/kltyton/lumenfx/effect/asset/effekseer/EffekseerMaterialInspector.java)检查 `EFKM` 文件头，读取可识别的 `PRM_` 参数块，记录照明与折射标志、两组自定义数据的数量、纹理和 uniform 名称。读取器对纹理条目和 uniform 条目分别设置 32 和 64 的读取上限。这是元数据读取上限，不能当成节点数或完整的资源绑定承诺。

[运行时映射器](../../../common/src/main/java/com/kltyton/lumenfx/effect/asset/effekseer/EffekseerEffectMapper.java)和[独立 JSON 写入器](../../../common/src/main/java/com/kltyton/lumenfx/effect/asset/effekseer/EffekseerStandaloneJsonWriter.java)在材质类型为 128 且索引有效时尝试读取伴随文件。实际写入的是 `lit` 和 `scene_color` 标记。颜色纹理可用时使用 `lumenfx:core/effect` 与 `Sampler0`，否则可走 `lumenfx:core/color`。该基础入口未执行节点。伴随材质读取失败时检查映射警告。折射标记本身不能还原源折射函数。

要按原图连线生成代码，使用 [bind-efkmat](../../../tools/graph/README.md#直接转换-effekseer-材质图)。离线编译器从 `DATA` 的输出节点反向求值，处理通道、数学、分支、时间、渐变、UV、纹理、透明度与自定义输入，并按需要生成面向镜头的照明、法线、屏幕折射、深度淡出和精灵顶点位移。仅导入连接到受支持输出的表达式，不执行 `GENE`。运行时仍只接收效果 JSON、纹理及必要的顶点程序。

若要保留导出的发射器和时序，同时用本地图重写普通精灵或拖尾的一个材质，可用 [bind-material](../../../tools/graph/README.md#为已有特效绑定材质图)。仅显式指定的槽会被替换。

## Blender 表面与烘焙

新增的粒子图入口将活动 Emission 或 Principled 的受支持分支导出为 `.lfxgraph`。可编辑的材质与精灵预览复用同一编译器。图像、渐变、混色、标量运算和 UV 保留连线。Principled 使用固定预览光源。只采当前帧，不会模拟 Blender 整套光照。

原有的网格基础路径只跟踪活动 Material Output 的 Surface。可直接读取 Principled BSDF 的常量、直接连接的基础色图像和同图 Alpha。程序输入、复杂坐标或其他表面连接会记录在 `materials.*.bake_required`。先查这项，再决定是否烘焙。

[Cycles 烘焙](../../../tools/blender/lumenfx_blender/bake.py)需要网格、可用且无重叠的渲染 UV 和各槽位的 Principled 表面。实例应先实现为几何。多通道模式将粗糙度、金属度、涂层权重、透射权重打包进 RGBA，另存切线空间法线、发光颜色和对应强度。与基础色和透明度合用，可在[网格预览着色器](../../../tools/blender/lumenfx_blender/studio.py)显示材质变化。该着色器使用固定方向光，透射近似为透明度变化。要读取游戏场景实现折射，需要替换目标片元着色器。烘焙保存求值结果，不会将 Blender 节点树带进游戏。

## glTF 材质扩展

`--material-mode core` 处理基础色、透明模式、剔除、采样器、常量发光和无光照材质。金属度和粗糙度作为参数传递。[`--material-mode studio`](../../../tools/gltf/studio.py)按网格生成着色器，支持 0–7 号 UV、逐贴图变换和每个材质最多 12 个不同纹理索引。默认使用固定方向光，也可选择场景里的方向灯节点。它不会替换游戏太阳或生成阴影。

只统计以 `KHR_materials_` 开头的扩展时，[`pack.py` 的基础集合](../../../tools/gltf/pack.py)包含 variants、unlit、emissive_strength 三项。Studio 的 `EXTENSIONS` 再加入 clearcoat、sheen、specular、anisotropy、ior、iridescence、transmission、volume、dispersion 九项。这是格式字段和材质模型的覆盖范围，不能与 Shader Graph 的节点类型数相加。所选路径遇到不支持的必需扩展会拒绝导入。

Studio 的光泽层有近似计算。普通透射和体积默认采用透明度与厚度衰减，`--scene-transmission` 才为相应玻璃启用场景读取。色散另需透射和体积扩展。需要随时间改变材质时，先核对[动画指针与姿态缓存](../../../tools/gltf/playback.md)所支持的属性和播放模式。
