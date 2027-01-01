# 来源与许可边界

运行时沿用 LWJGL、Shaderc、Gson 和 Minecraft API。引擎许可见 [LICENSE](../../../LICENSE) 和 [NOTICE](../../../NOTICE)。离线编译工具与运行时分开打包。

新增独立的 tools/graph、tools/gltf 和 tools/blender。离线测试使用 ModernGL，未引入游戏依赖。Blender 扩展的发布许可单列在扩展清单中。

- [Blender 扩展清单](../../../tools/blender/lumenfx_blender/blender_manifest.toml) 标明 Blender 5.3 及 GPL-3.0-or-later，依赖官方 Python API 和宿主自带功能。扩展独立分发，运行时不含插件代码。
- [glTF 工具](../../../tools/gltf/README.md) 按 Khronos glTF 2.0 设计，离线工具复用仓库内 LFMesh 编码，使用 NumPy、Pillow 及可选外部解码器。启用压缩格式前核对本机解码器和待分发资产权利。未新增运行时原生解码依赖。
- 图工具为独立的 JavaScript 模块，CLI 使用 Node 内置模块。AssetKit 使用 Python 标准库与已有验证器，不把编译器或示例塞进运行库。OpenGL 和 SPIR-V 检查工具仅用于测试。
- 示例使用程序化几何与 LumenFX 资源。Unreal 工具的分发边界见项目许可说明。

- [Blender 5.3 Python API](https://docs.blender.org/api/5.3/) 和 [Khronos glTF 2.0](https://registry.khronos.org/glTF/specs/2.0/glTF-2.0.html) 是工具的公共接口参考。LFSK、LFM1、姿态缓存及 GPU 路由为本地实现。导出器对外部解码器的调用不会把该解码器附加到运行库。各自的授权仍由安装和分发方核对。
- 跨后端数值探针使用可选 Python `vulkan` 1.3.275.1 绑定（发行元数据标注 Apache 许可）、CFFI、NumPy 和 ModernGL。仅在外部验证环境使用，未将这些依赖复制到项目或游戏制品中。
- 实例变换与方向性高光遵循 Khronos 的 [EXT_mesh_gpu_instancing](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Vendor/EXT_mesh_gpu_instancing/README.md) 和 [KHR_materials_anisotropy](https://github.com/KhronosGroup/glTF/blob/main/extensions/2.0/Khronos/KHR_materials_anisotropy/README.md) 公开规范。使用本地姿态格式、坐标约定及 Studio 光照模型独立实现。
- [非凸体预破碎](../../../tools/blender/lumenfx_blender/solid.py) 调用 Blender 自带的 Boolean 修改器、BMesh 和 BVH。离线接触求解使用该宿主自带的 Bullet。扩展包不另附布尔库或物理引擎。

## 新增代码边界

非凸壳分组、平面补面、多相和体积内核、异步读回、外部图及 glTF 格式扩展使用库内实现和已有依赖。详见[接入说明](media-and-lifecycle.md)。

外部 Blender 扩展和编译工具不随模组加载。

## 可选模组接口

下表记录开发时核对的第三方发行样本，不限制玩家可用的版本。适配层使用可选的公开成员。游戏 JAR 未嵌入这些模组。检查器位于 [tools/interop](../../../tools/interop/CheckPublicApi.java)。

|来源|核对样本|用途|
|---|---|---|
|[ETF](https://github.com/Traben-0/Entity_Texture_Features) 与 [EMF](https://github.com/Traben-0/Entity_Model_Features)|7.2.11 与 3.3.17，Fabric 26.2|纹理选择、发光、部件覆盖和名称|
|[Custom Player Models](https://github.com/tom5454/CustomPlayerModels) 与 [Figura](https://docs.figuramc.org/globals/Models)|0.6.28a Fabric 26.2 与 0.1.6 Fabric 1.21.1|已加载玩家模型、层级、姿态|
|[Create](https://github.com/Creators-of-Create/Create)、[Fabric 版](https://github.com/Fabricators-of-Create/Create) 与 [Flywheel](https://github.com/Engine-Room/Flywheel)|6.0.10 NeoForge 1.21.1、6.0.8.1 Fabric 1.20.1，内嵌 Flywheel 1.0.6 与 1.0.5|结构局部坐标、两类碰撞表示、实例姿态|
|[Flashback](https://github.com/Moulberry/Flashback) 与 [ReplayMod](https://www.replaymod.com/docs/)|0.43.6 与 2.6.28，分别取 Fabric 26.2 文件|回放时间、暂停和会话|

Unity 创作端使用本地 Shader Graph 17.6.0 元数据及 [Custom Function 契约](https://docs.unity3d.com/Packages/com.unity.shadergraph@17.0/manual/Custom-Function-Node.html)。[编译路径和工具要求](../../../tools/unity/CustomFunctions.md)单列。Unity 的编译器、包示例和工具二进制不随运行时分发。

## Effekseer 材质

依据 [Material Editor](https://effekseer.github.io/Help_Tool/en/MaterialToolReference/index.html) 与本机只读测试输入核对材质语义。测试数据取自 [ResourceData 的 samples](https://github.com/effekseer/ResourceData/tree/446ed7ab17ffee65738aa470fff0dec3a7ee17e8/samples) 和 [TestData 的 Effects](https://github.com/effekseer/TestData/tree/64a378a791dab39ebaaba491fa44fad3ee865035/Effects)。仓库不收录这些测试资产，未引入其可执行代码。图编译只解析结构化输入，不加载作者附带的着色器代码。
