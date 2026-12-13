using System.Buffers.Binary;
using System.Text;
using Newtonsoft.Json.Linq;

namespace LumenFx.Compiler.Unreal.Geometry.Cooked;

internal sealed record GlbPrimitiveData(
    int VertexCount,
    float[] Positions,
    float[] Normals,
    float[] Tangents,
    float[] BinormalSigns,
    float[]? Colors,
    IReadOnlyList<float[]> TextureCoordinates,
    int[] Indices);

/// <summary>Reads binary glTF 2.0 (.glb) mesh primitives with interleaved or packed buffer views.</summary>
internal static class GlbMeshReader
{
    private const uint GlbMagic = 0x46546C67; // "glTF"
    private const uint ChunkJson = 0x4E4F534A; // "JSON"
    private const uint ChunkBin = 0x004E4942;  // "BIN\0"
    private const int ComponentByte = 5120;
    private const int ComponentUnsignedByte = 5121;
    private const int ComponentShort = 5122;
    private const int ComponentUnsignedShort = 5123;
    private const int ComponentUnsignedInt = 5125;
    private const int ComponentFloat = 5126;

    internal static GlbPrimitiveData ReadFirstPrimitive(string path)
    {
        byte[] raw = File.ReadAllBytes(path);
        if (raw.Length < 20)
            throw new ConversionException($"Truncated GLB file: {path}");
        uint magic = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(0, 4));
        uint version = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(4, 4));
        uint totalLength = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(8, 4));
        if (magic != GlbMagic || version != 2 || totalLength > raw.Length)
            throw new ConversionException($"Invalid GLB header in {path}");

        JObject? document = null;
        ReadOnlyMemory<byte> binary = ReadOnlyMemory<byte>.Empty;
        int offset = 12;
        while (offset + 8 <= totalLength)
        {
            int chunkLength = checked((int)BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(offset, 4)));
            uint chunkType = BinaryPrimitives.ReadUInt32LittleEndian(raw.AsSpan(offset + 4, 4));
            offset += 8;
            if (chunkLength < 0 || offset + chunkLength > totalLength)
                throw new ConversionException($"Invalid GLB chunk bounds in {path}");
            if (chunkType == ChunkJson)
                document = JObject.Parse(Encoding.UTF8.GetString(raw, offset, chunkLength));
            else if (chunkType == ChunkBin)
                binary = new ReadOnlyMemory<byte>(raw, offset, chunkLength);
            offset += chunkLength;
        }
        if (document is null)
            throw new ConversionException($"Missing JSON chunk in GLB: {path}");
        if (binary.IsEmpty)
            throw new ConversionException($"Missing BIN chunk in GLB: {path}");

        JArray meshes = document["meshes"] as JArray
            ?? throw new ConversionException($"GLB contains no meshes: {path}");
        JArray primitives = meshes.FirstOrDefault()?["primitives"] as JArray
            ?? throw new ConversionException($"GLB mesh contains no primitives: {path}");
        JObject primitive = primitives.FirstOrDefault() as JObject
            ?? throw new ConversionException($"GLB primitive is invalid: {path}");
        JObject attributes = primitive["attributes"] as JObject
            ?? throw new ConversionException($"GLB primitive has no attributes: {path}");
        JArray accessors = document["accessors"] as JArray
            ?? throw new ConversionException($"GLB has no accessors: {path}");
        JArray bufferViews = document["bufferViews"] as JArray
            ?? throw new ConversionException($"GLB has no bufferViews: {path}");

        int positionIndex = attributes.Value<int?>("POSITION")
            ?? throw new ConversionException($"GLB primitive missing POSITION attribute: {path}");
        float[] gltfPositions = ReadFloats(accessors, bufferViews, binary.Span, positionIndex, 3, out int vertexCount);

        float[] gltfNormals = attributes.Value<int?>("NORMAL") is int normalIndex
            ? ReadFloats(accessors, bufferViews, binary.Span, normalIndex, 3, out int normalCount)
            : CreateDefaultNormals(vertexCount, out normalCount);
        if (normalCount != vertexCount)
            throw new ConversionException($"GLB NORMAL count {normalCount} does not match POSITION count {vertexCount}: {path}");

        float[] gltfTangents;
        float[] binormalSigns = new float[vertexCount];
        if (attributes.Value<int?>("TANGENT") is int tangentIndex)
        {
            float[] tangents4 = ReadFloats(accessors, bufferViews, binary.Span, tangentIndex, 4, out int tangentCount);
            if (tangentCount != vertexCount)
                throw new ConversionException($"GLB TANGENT count {tangentCount} does not match POSITION count {vertexCount}: {path}");
            gltfTangents = new float[checked(vertexCount * 3)];
            for (int i = 0; i < vertexCount; i++)
            {
                gltfTangents[i * 3 + 0] = tangents4[i * 4 + 0];
                gltfTangents[i * 3 + 1] = tangents4[i * 4 + 1];
                gltfTangents[i * 3 + 2] = tangents4[i * 4 + 2];
                float sign = tangents4[i * 4 + 3];
                binormalSigns[i] = sign < 0f ? -1f : 1f;
            }
        }
        else
        {
            gltfTangents = new float[checked(vertexCount * 3)];
            for (int i = 0; i < vertexCount; i++)
            {
                gltfTangents[i * 3 + 0] = 1f;
                binormalSigns[i] = 1f;
            }
        }

        float[]? colors = null;
        if (attributes.Value<int?>("COLOR_0") is int colorIndex)
        {
            JObject colorAccessor = (JObject)accessors[colorIndex];
            string colorType = colorAccessor.Value<string>("type") ?? "VEC4";
            int components = colorType == "VEC3" ? 3 : 4;
            float[] rawColor = ReadFloats(accessors, bufferViews, binary.Span, colorIndex, components, out int colorCount);
            if (colorCount != vertexCount)
                throw new ConversionException($"GLB COLOR_0 count {colorCount} does not match POSITION count {vertexCount}: {path}");
            if (components == 4)
            {
                colors = rawColor;
            }
            else
            {
                colors = new float[checked(vertexCount * 4)];
                for (int i = 0; i < vertexCount; i++)
                {
                    colors[i * 4 + 0] = rawColor[i * 3 + 0];
                    colors[i * 4 + 1] = rawColor[i * 3 + 1];
                    colors[i * 4 + 2] = rawColor[i * 3 + 2];
                    colors[i * 4 + 3] = 1f;
                }
            }
        }

        var uvs = new List<float[]>();
        for (int channel = 0; channel < 8; channel++)
        {
            if (attributes.Value<int?>("TEXCOORD_" + channel) is not int uvIndex) break;
            float[] uv = ReadFloats(accessors, bufferViews, binary.Span, uvIndex, 2, out int uvCount);
            if (uvCount != vertexCount)
                throw new ConversionException($"GLB TEXCOORD_{channel} count {uvCount} does not match POSITION count {vertexCount}: {path}");
            uvs.Add(uv);
        }

        int[] indices;
        if (primitive.Value<int?>("indices") is int indicesIndex)
        {
            indices = ReadIndices(accessors, bufferViews, binary.Span, indicesIndex);
        }
        else
        {
            indices = new int[vertexCount];
            for (int i = 0; i < vertexCount; i++) indices[i] = i;
        }

        return new GlbPrimitiveData(vertexCount, gltfPositions, gltfNormals, gltfTangents, binormalSigns, colors, uvs, indices);
    }

    private static float[] CreateDefaultNormals(int vertexCount, out int count)
    {
        count = vertexCount;
        float[] normals = new float[checked(vertexCount * 3)];
        for (int i = 0; i < vertexCount; i++) normals[i * 3 + 1] = 1f;
        return normals;
    }

    private static float[] ReadFloats(JArray accessors, JArray bufferViews, ReadOnlySpan<byte> bin,
        int accessorIndex, int expectedComponents, out int count)
    {
        JObject accessor = (JObject)accessors[accessorIndex];
        int bufferViewIndex = accessor.Value<int>("bufferView");
        JObject view = (JObject)bufferViews[bufferViewIndex];
        int componentType = accessor.Value<int>("componentType");
        bool normalized = accessor.Value<bool?>("normalized") ?? false;
        count = accessor.Value<int>("count");
        int baseOffset = (view.Value<int?>("byteOffset") ?? 0) + (accessor.Value<int?>("byteOffset") ?? 0);
        int componentSize = ComponentByteSize(componentType);
        int elementSize = checked(componentSize * expectedComponents);
        int stride = view.Value<int?>("byteStride") ?? elementSize;
        if (stride < elementSize)
            throw new ConversionException($"Invalid GLB bufferView byteStride {stride} < {elementSize}");
        float[] output = new float[checked(count * expectedComponents)];
        for (int i = 0; i < count; i++)
        {
            int elemOffset = checked(baseOffset + i * stride);
            for (int c = 0; c < expectedComponents; c++)
            {
                int pos = checked(elemOffset + c * componentSize);
                output[i * expectedComponents + c] = ReadScalarAsFloat(bin.Slice(pos, componentSize), componentType, normalized);
            }
        }
        return output;
    }

    private static int[] ReadIndices(JArray accessors, JArray bufferViews, ReadOnlySpan<byte> bin, int accessorIndex)
    {
        JObject accessor = (JObject)accessors[accessorIndex];
        int bufferViewIndex = accessor.Value<int>("bufferView");
        JObject view = (JObject)bufferViews[bufferViewIndex];
        int componentType = accessor.Value<int>("componentType");
        int count = accessor.Value<int>("count");
        int baseOffset = (view.Value<int?>("byteOffset") ?? 0) + (accessor.Value<int?>("byteOffset") ?? 0);
        int componentSize = ComponentByteSize(componentType);
        int stride = view.Value<int?>("byteStride") ?? componentSize;
        int[] indices = new int[count];
        for (int i = 0; i < count; i++)
        {
            int pos = checked(baseOffset + i * stride);
            indices[i] = componentType switch
            {
                ComponentUnsignedByte => bin[pos],
                ComponentUnsignedShort => BinaryPrimitives.ReadUInt16LittleEndian(bin.Slice(pos, 2)),
                ComponentUnsignedInt => checked((int)BinaryPrimitives.ReadUInt32LittleEndian(bin.Slice(pos, 4))),
                _ => throw new ConversionException($"Unsupported GLB index componentType {componentType}")
            };
        }
        return indices;
    }

    private static int ComponentByteSize(int componentType) => componentType switch
    {
        ComponentByte or ComponentUnsignedByte => 1,
        ComponentShort or ComponentUnsignedShort => 2,
        ComponentUnsignedInt or ComponentFloat => 4,
        _ => throw new ConversionException($"Unsupported GLB componentType {componentType}")
    };

    private static float ReadScalarAsFloat(ReadOnlySpan<byte> slice, int componentType, bool normalized) => componentType switch
    {
        ComponentFloat => BinaryPrimitives.ReadSingleLittleEndian(slice),
        ComponentUnsignedByte => normalized ? slice[0] / 255f : slice[0],
        ComponentByte => normalized ? Math.Max(((sbyte)slice[0]) / 127f, -1f) : (sbyte)slice[0],
        ComponentUnsignedShort => normalized
            ? BinaryPrimitives.ReadUInt16LittleEndian(slice) / 65535f
            : BinaryPrimitives.ReadUInt16LittleEndian(slice),
        ComponentShort => normalized
            ? Math.Max(BinaryPrimitives.ReadInt16LittleEndian(slice) / 32767f, -1f)
            : BinaryPrimitives.ReadInt16LittleEndian(slice),
        ComponentUnsignedInt => BinaryPrimitives.ReadUInt32LittleEndian(slice),
        _ => throw new ConversionException($"Unsupported GLB componentType {componentType}")
    };
}
