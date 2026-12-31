using System.Buffers.Binary;
using System.Globalization;
using System.Numerics;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using LumenFx.Compiler.Unreal;
using LumenFx.Compiler.Unreal.TextureSource;

namespace LumenFx.Compiler.Output;

public static partial class ResourcePackage
{
    private const uint EncodedTextureMagic = 0x5254464cu;
    private const float MaxHalfFinite = 65504f;
    private static readonly Regex HdrResolutionRegex = new(@"^-Y\s+(\d+)\s+\+X\s+(\d+)$", RegexOptions.Compiled);

    /// <summary>Converts an equirectangular Radiance RGBE HDR image into a 6-face linear FloatRGBA cubemap (.lfts + .lftex.json + LFTR v3 .lftx).</summary>
    private static string WriteHdrCubemap(string path, TextureSettings settings, string ns, string root,
        Dictionary<string, byte[]> files)
    {
        if (!Path.GetExtension(path).Equals(".hdr", StringComparison.OrdinalIgnoreCase))
            throw new ConversionException($"Cooked cubemap texture requires a Radiance .hdr source: {path}");

        byte[] hdrBytes = File.ReadAllBytes(path);
        (int srcWidth, int srcHeight, float[] srcRgb) = DecodeRadianceHdr(hdrBytes, path);

        int requestedFace = Math.Max(1, Math.Max(srcWidth / 4, srcHeight / 2));
        int faceSize = (int)Math.Clamp(BitOperations.RoundUpToPowerOf2((uint)requestedFace), 16u, 1024u);
        int mipCount = 1 + BitOperations.Log2((uint)faceSize);

        float[][] faceMips = RenderCubemapFaces(srcRgb, srcWidth, srcHeight, faceSize);
        var encodedMips = new List<byte[]>(mipCount);
        int size = faceSize;
        for (int level = 0; level < mipCount; level++)
        {
            encodedMips.Add(EncodeCubemapHalfRgba(faceMips, size));
            if (size > 1)
            {
                int next = Math.Max(1, size >> 1);
                for (int face = 0; face < 6; face++)
                    faceMips[face] = DownsampleFaceRgb(faceMips[face], size, next);
                size = next;
            }
        }

        byte[] basePixels = encodedMips[0];
        var surface = new UnrealTextureDelta.Surface(0, faceSize, faceSize, 6, "TSF_RGBA16F");
        var image = new TextureSourceReader.Image(basePixels, [new TextureSourceReader.Level(0, 0, 0, surface)]);
        TextureSettings cubeSettings = settings with
        {
            Width = faceSize,
            Height = faceSize,
            Srgb = false,
            MipMode = TextureMipMode.SimpleAverage,
            Sharpen = 0,
            KernelSize = 2,
            MipGenSetting = "TMGS_SimpleAverage",
            Compression = "TC_HDR",
            MinMagFilter = TextureFilterMode.Linear,
            MipFilter = TextureFilterMode.Linear,
            MaxAnisotropy = 1,
            AddressX = TextureAddressMode.Clamp,
            AddressY = TextureAddressMode.Clamp,
            CookedFormat = "PF_FloatRGBA",
            CookedPlatformMips = true,
            SourceMips = 1,
            SourcePixelFormat = "TSF_RGBA16F",
            CookedTextureSource = true,
            CookedCube = true
        };

        string metadataResource = WriteNativeImage(image, cubeSettings, root, ns, files,
            NativeSourceTextureKind.CookedTextureCube, null, settings.AssetPath);

        string metadataLocation = root + ".lftex.json";
        byte[] metadataDigest = SHA256.HashData(files[metadataLocation]);
        byte[] encodedStream = BuildEncodedCubemapV3(metadataDigest, faceSize, encodedMips);
        string mipLocation = root + ".lftx";
        if (files.TryGetValue(mipLocation, out byte[]? existingMip) && !existingMip.AsSpan().SequenceEqual(encodedStream))
            throw new ConversionException($"Encoded cubemap texture output collision: {mipLocation}");
        files[mipLocation] = encodedStream;
        return metadataResource;
    }

    private static byte[] BuildEncodedCubemapV3(byte[] metadataDigest, int faceSize, IReadOnlyList<byte[]> mips)
    {
        ReadOnlySpan<byte> format = "PF_FloatRGBA"u8;
        int totalBytes = 4 + 4 + 32 + 4 + 4 + format.Length + 4 * 4;
        for (int i = 0; i < mips.Count; i++)
            totalBytes += 12 + mips[i].Length;

        byte[] output = new byte[totalBytes];
        int offset = 0;
        BinaryPrimitives.WriteUInt32LittleEndian(output.AsSpan(offset, 4), EncodedTextureMagic); offset += 4;
        BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), 3); offset += 4;
        metadataDigest.CopyTo(output, offset); offset += 32;
        BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), mips.Count); offset += 4;
        BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), format.Length); offset += 4;
        format.CopyTo(output.AsSpan(offset, format.Length)); offset += format.Length;
        BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), 0); offset += 4; // linear (non-sRGB)
        BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), 1); offset += 4; // min/mag: LINEAR
        BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), 1); offset += 4; // mip: LINEAR
        BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), 1); offset += 4; // maxAnisotropy: 1

        for (int level = 0; level < mips.Count; level++)
        {
            int size = Math.Max(1, faceSize >> level);
            byte[] levelBytes = mips[level];
            BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), size); offset += 4;
            BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), size); offset += 4;
            BinaryPrimitives.WriteInt32LittleEndian(output.AsSpan(offset, 4), levelBytes.Length); offset += 4;
            levelBytes.CopyTo(output, offset); offset += levelBytes.Length;
        }
        return output;
    }

    private static float[][] RenderCubemapFaces(float[] srcRgb, int srcWidth, int srcHeight, int faceSize)
    {
        var faces = new float[6][];
        float invSize = 1f / faceSize;
        float invTwoPi = 1f / (2f * MathF.PI);
        float invPi = 1f / MathF.PI;

        for (int face = 0; face < 6; face++)
        {
            var dst = new float[faceSize * faceSize * 3];
            for (int y = 0; y < faceSize; y++)
            {
                float v = (y + 0.5f) * invSize * 2f - 1f;
                int rowOffset = y * faceSize * 3;
                for (int x = 0; x < faceSize; x++)
                {
                    float u = (x + 0.5f) * invSize * 2f - 1f;
                    (float dx, float dy, float dz) = face switch
                    {
                        0 => (1f, -v, -u),  // +X
                        1 => (-1f, -v, u),  // -X
                        2 => (u, 1f, v),    // +Y
                        3 => (u, -1f, -v),  // -Y
                        4 => (u, -v, 1f),   // +Z
                        _ => (-u, -v, -1f)  // -Z
                    };
                    float invLen = 1f / MathF.Sqrt(dx * dx + dy * dy + dz * dz);
                    dx *= invLen; dy *= invLen; dz *= invLen;

                    // Unreal Z-up long-lat convention: azimuth around +Z, zenith at +Z (t = 0).
                    float s = 0.5f + MathF.Atan2(dy, dx) * invTwoPi;
                    float t = MathF.Acos(Math.Clamp(dz, -1f, 1f)) * invPi;
                    SampleEquirectBilinear(srcRgb, srcWidth, srcHeight, s, t, dst.AsSpan(rowOffset + x * 3, 3));
                }
            }
            faces[face] = dst;
        }
        return faces;
    }

    private static void SampleEquirectBilinear(float[] rgb, int width, int height, float s, float t, Span<float> dst)
    {
        float fx = s * width - 0.5f;
        float fy = Math.Clamp(t * height - 0.5f, 0f, Math.Max(0, height - 1));
        int x0 = (int)MathF.Floor(fx);
        int y0 = (int)MathF.Floor(fy);
        float tx = fx - x0;
        float ty = fy - y0;

        int sx0 = ((x0 % width) + width) % width;
        int sx1 = (sx0 + 1) % width;
        int sy0 = Math.Clamp(y0, 0, height - 1);
        int sy1 = Math.Clamp(y0 + 1, 0, height - 1);

        int i00 = (sy0 * width + sx0) * 3;
        int i10 = (sy0 * width + sx1) * 3;
        int i01 = (sy1 * width + sx0) * 3;
        int i11 = (sy1 * width + sx1) * 3;

        float w00 = (1f - tx) * (1f - ty);
        float w10 = tx * (1f - ty);
        float w01 = (1f - tx) * ty;
        float w11 = tx * ty;

        dst[0] = rgb[i00] * w00 + rgb[i10] * w10 + rgb[i01] * w01 + rgb[i11] * w11;
        dst[1] = rgb[i00 + 1] * w00 + rgb[i10 + 1] * w10 + rgb[i01 + 1] * w01 + rgb[i11 + 1] * w11;
        dst[2] = rgb[i00 + 2] * w00 + rgb[i10 + 2] * w10 + rgb[i01 + 2] * w01 + rgb[i11 + 2] * w11;
    }

    private static float[] DownsampleFaceRgb(float[] src, int srcSize, int dstSize)
    {
        var dst = new float[dstSize * dstSize * 3];
        for (int y = 0; y < dstSize; y++)
        {
            int sy0 = Math.Min(srcSize - 1, y * 2);
            int sy1 = Math.Min(srcSize - 1, sy0 + 1);
            for (int x = 0; x < dstSize; x++)
            {
                int sx0 = Math.Min(srcSize - 1, x * 2);
                int sx1 = Math.Min(srcSize - 1, sx0 + 1);
                int i00 = (sy0 * srcSize + sx0) * 3;
                int i10 = (sy0 * srcSize + sx1) * 3;
                int i01 = (sy1 * srcSize + sx0) * 3;
                int i11 = (sy1 * srcSize + sx1) * 3;
                int o = (y * dstSize + x) * 3;
                dst[o] = 0.25f * (src[i00] + src[i10] + src[i01] + src[i11]);
                dst[o + 1] = 0.25f * (src[i00 + 1] + src[i10 + 1] + src[i01 + 1] + src[i11 + 1]);
                dst[o + 2] = 0.25f * (src[i00 + 2] + src[i10 + 2] + src[i01 + 2] + src[i11 + 2]);
            }
        }
        return dst;
    }

    private static byte[] EncodeCubemapHalfRgba(float[][] faces, int size)
    {
        int pixelsPerFace = size * size;
        var output = new byte[pixelsPerFace * 6 * 8];
        ushort oneHalf = BitConverter.HalfToUInt16Bits((Half)1f);
        int dstOffset = 0;
        for (int face = 0; face < 6; face++)
        {
            float[] rgb = faces[face];
            for (int p = 0; p < pixelsPerFace; p++)
            {
                int i = p * 3;
                BinaryPrimitives.WriteUInt16LittleEndian(output.AsSpan(dstOffset, 2), ToHalfBits(rgb[i]));
                BinaryPrimitives.WriteUInt16LittleEndian(output.AsSpan(dstOffset + 2, 2), ToHalfBits(rgb[i + 1]));
                BinaryPrimitives.WriteUInt16LittleEndian(output.AsSpan(dstOffset + 4, 2), ToHalfBits(rgb[i + 2]));
                BinaryPrimitives.WriteUInt16LittleEndian(output.AsSpan(dstOffset + 6, 2), oneHalf);
                dstOffset += 8;
            }
        }
        return output;
    }

    private static ushort ToHalfBits(float value)
    {
        float clamped = float.IsFinite(value) ? Math.Clamp(value, -MaxHalfFinite, MaxHalfFinite) : 0f;
        return BitConverter.HalfToUInt16Bits((Half)clamped);
    }

    private static (int Width, int Height, float[] Rgb) DecodeRadianceHdr(byte[] data, string path)
    {
        int pos = 0;
        string ReadLine()
        {
            int start = pos;
            while (pos < data.Length && data[pos] != (byte)'\n') pos++;
            if (pos >= data.Length) throw new ConversionException($"Truncated Radiance HDR header: {path}");
            int end = pos > start && data[pos - 1] == (byte)'\r' ? pos - 1 : pos;
            pos++;
            return Encoding.ASCII.GetString(data, start, end - start);
        }

        string magic = ReadLine();
        if (!magic.StartsWith("#?RADIANCE", StringComparison.Ordinal) && !magic.StartsWith("#?RGBE", StringComparison.Ordinal))
            throw new ConversionException($"Unsupported Radiance HDR signature '{magic}': {path}");

        bool rgbeFormat = false;
        while (true)
        {
            string line = ReadLine();
            if (line.Length == 0) break;
            if (line.Equals("FORMAT=32-bit_rle_rgbe", StringComparison.Ordinal)) rgbeFormat = true;
            else if (line.StartsWith("FORMAT=", StringComparison.Ordinal))
                throw new ConversionException($"Unsupported Radiance HDR format '{line}': {path}");
        }
        if (!rgbeFormat)
            throw new ConversionException($"Radiance HDR missing FORMAT=32-bit_rle_rgbe: {path}");

        string resolution = ReadLine().Trim();
        Match match = HdrResolutionRegex.Match(resolution);
        if (!match.Success)
            throw new ConversionException($"Unsupported Radiance HDR resolution '{resolution}': {path}");
        int height = int.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture);
        int width = int.Parse(match.Groups[2].Value, CultureInfo.InvariantCulture);
        if (width < 1 || height < 1)
            throw new ConversionException($"Invalid Radiance HDR dimensions {width}x{height}: {path}");

        var rgb = new float[checked(width * height * 3)];
        var scanline = new byte[width * 4];
        for (int y = 0; y < height; y++)
        {
            if (pos + 4 > data.Length) throw new ConversionException($"Truncated Radiance HDR scanline {y}: {path}");
            if (width >= 8 && width <= 0x7fff && data[pos] == 2 && data[pos + 1] == 2
                && ((data[pos + 2] << 8) | data[pos + 3]) == width)
            {
                pos += 4;
                for (int c = 0; c < 4; c++)
                {
                    int x = 0;
                    while (x < width)
                    {
                        if (pos >= data.Length) throw new ConversionException($"Truncated Radiance HDR RLE data: {path}");
                        int code = data[pos++];
                        if (code > 128)
                        {
                            int count = code - 128;
                            if (count == 0 || x + count > width || pos >= data.Length)
                                throw new ConversionException($"Invalid Radiance HDR RLE run: {path}");
                            byte value = data[pos++];
                            for (int k = 0; k < count; k++) scanline[c * width + x++] = value;
                        }
                        else
                        {
                            int count = code;
                            if (count == 0 || x + count > width || pos + count > data.Length)
                                throw new ConversionException($"Invalid Radiance HDR literal run: {path}");
                            Buffer.BlockCopy(data, pos, scanline, c * width + x, count);
                            pos += count;
                            x += count;
                        }
                    }
                }
                int rowOffset = y * width * 3;
                for (int x = 0; x < width; x++)
                    WriteRgbePixel(scanline[x], scanline[width + x], scanline[2 * width + x], scanline[3 * width + x], rgb, rowOffset + x * 3);
            }
            else
            {
                // Uncompressed or legacy-RLE scanline.
                int x = 0, rshift = 0;
                int rowOffset = y * width * 3;
                while (x < width)
                {
                    if (pos + 4 > data.Length) throw new ConversionException($"Truncated Radiance HDR raw scanline {y}: {path}");
                    byte r = data[pos++], g = data[pos++], b = data[pos++], e = data[pos++];
                    if (r == 1 && g == 1 && b == 1)
                    {
                        if (x == 0) throw new ConversionException($"Invalid legacy Radiance HDR RLE run: {path}");
                        int count = e << rshift;
                        int prev = rowOffset + (x - 1) * 3;
                        for (int k = 0; k < count && x < width; k++, x++)
                        {
                            int o = rowOffset + x * 3;
                            rgb[o] = rgb[prev]; rgb[o + 1] = rgb[prev + 1]; rgb[o + 2] = rgb[prev + 2];
                        }
                        rshift += 8;
                    }
                    else
                    {
                        WriteRgbePixel(r, g, b, e, rgb, rowOffset + x * 3);
                        x++;
                        rshift = 0;
                    }
                }
            }
        }
        return (width, height, rgb);
    }

    private static void WriteRgbePixel(byte r, byte g, byte b, byte e, float[] rgb, int offset)
    {
        if (e == 0)
        {
            rgb[offset] = 0f; rgb[offset + 1] = 0f; rgb[offset + 2] = 0f;
            return;
        }
        float scale = MathF.ScaleB(1f, e - 136);
        rgb[offset] = (r + 0.5f) * scale;
        rgb[offset + 1] = (g + 0.5f) * scale;
        rgb[offset + 2] = (b + 0.5f) * scale;
    }
}
