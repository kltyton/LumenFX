#if LUMENFX_HLSL_WORKER && !UNITY_EDITOR
// Standalone helper compiled by the exporter using the installed Unity C# compiler.
// No project HLSL is ever compiled into this executable. Do not ship Unity's native DLLs.
using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;

internal static class LumenFxShaderGraphHlslWorker
{
    private const string Cross = "spirv-cross-c-shared.dll";
    private const int Budget = 512 * 1024;

    private static int Main(string[] args)
    {
        if (args.Length != 4) return 2;
        try
        {
            foreach (string dll in new[] { "dxcompiler.dll", Cross })
                if (LoadLibraryExW(Path.Combine(args[0], dll), IntPtr.Zero, 0x1100) == IntPtr.Zero)
                    throw new InvalidOperationException("Cannot load installed Unity tool " + dll + " (" + Marshal.GetLastWin32Error() + ")");
            byte[] input = File.ReadAllBytes(args[1]);
            if (input.Length > Budget) throw new InvalidDataException("HLSL input exceeds limit");
            byte[] binary = Compile(input);
            CheckInstructions(binary, args[3] == "vertex");
            File.WriteAllText(args[2], Translate(binary), new UTF8Encoding(false));
            return 0;
        }
        catch (Exception error)
        {
            var message = error.Message;
            File.WriteAllText(args[2], message.Substring(0, Math.Min(8192, message.Length)), new UTF8Encoding(false));
            return 1;
        }
    }

    [DllImport("kernel32", ExactSpelling = true, CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr LoadLibraryExW(string path, IntPtr file, uint flags);
    [DllImport("dxcompiler.dll", ExactSpelling = true)]
    private static extern int DxcCreateInstance(ref Guid clsid, ref Guid iid, out IntPtr compiler);

    [StructLayout(LayoutKind.Sequential)]
    private struct DxcBuffer { public IntPtr Data; public UIntPtr Size; public uint Encoding; }

    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate int CompileFn(IntPtr self, ref DxcBuffer source, IntPtr arguments, uint count, IntPtr include,
        ref Guid iid, out IntPtr result);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate int BlobFn(IntPtr self, out IntPtr result);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate int StatusFn(IntPtr self, out int status);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate IntPtr PointerFn(IntPtr self);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate UIntPtr SizeFn(IntPtr self);

    private static T Method<T>(IntPtr obj, int index) where T : class
    {
        if (obj == IntPtr.Zero) throw new InvalidOperationException("DXC did not return a result");
        IntPtr fn = Marshal.ReadIntPtr(Marshal.ReadIntPtr(obj), checked(index * IntPtr.Size));
        return (T)(object)Marshal.GetDelegateForFunctionPointer(fn, typeof(T));
    }

    private static byte[] Blob(IntPtr result, int slot)
    {
        IntPtr blob;
        Marshal.ThrowExceptionForHR(Method<BlobFn>(result, slot)(result, out blob));
        if (blob == IntPtr.Zero) return new byte[0];
        try
        {
            ulong bytes = Method<SizeFn>(blob, 4)(blob).ToUInt64();
            if (bytes > Budget) throw new InvalidDataException("DXC output exceeds limit");
            byte[] data = new byte[(int)bytes];
            if (data.Length != 0) Marshal.Copy(Method<PointerFn>(blob, 3)(blob), data, 0, data.Length);
            return data;
        }
        finally { Marshal.Release(blob); }
    }

    private static byte[] Compile(byte[] input)
    {
        var clsid = new Guid("73e22d93-e6ce-47f3-b5bf-f0664f39c1b0");
        var compilerId = new Guid("228b4687-5a6a-4730-900c-9702b2203f54");
        var resultId = new Guid("58346cda-dde7-4497-9461-6f87af5e0659");
        IntPtr compiler, result = IntPtr.Zero;
        Marshal.ThrowExceptionForHR(DxcCreateInstance(ref clsid, ref compilerId, out compiler));
        string[] args = { "-spirv", "-T", "ps_6_0", "-E", "LfxEntry", "-O3", "-WX", "-HV", "2021" };
        IntPtr[] strings = Array.ConvertAll(args, Marshal.StringToHGlobalUni);
        var source = GCHandle.Alloc(input, GCHandleType.Pinned);
        var argv = GCHandle.Alloc(strings, GCHandleType.Pinned);
        try
        {
            var buffer = new DxcBuffer { Data = source.AddrOfPinnedObject(), Size = (UIntPtr)input.Length, Encoding = 65001 };
            // A null include handler prevents DXC accessing the project or host file system.
            Marshal.ThrowExceptionForHR(Method<CompileFn>(compiler, 3)(compiler, ref buffer, argv.AddrOfPinnedObject(),
                (uint)strings.Length, IntPtr.Zero, ref resultId, out result));
            int status;
            Marshal.ThrowExceptionForHR(Method<StatusFn>(result, 3)(result, out status));
            if (status < 0) throw new InvalidDataException("DXC: " + Encoding.UTF8.GetString(Blob(result, 5)).TrimEnd(new[] { '\0' }));
            return Blob(result, 4);
        }
        finally
        {
            if (result != IntPtr.Zero) Marshal.Release(result);
            Marshal.Release(compiler);
            argv.Free();
            source.Free();
            foreach (IntPtr item in strings) Marshal.FreeHGlobal(item);
        }
    }

    // The PS signature is an intermediate transport for both stages. Only pure, inlineable
    // arithmetic and sampled images are accepted. Validate the actual optimized instructions,
    // including instructions in helper functions, before removing the intermediate IO.
    private static void CheckInstructions(byte[] data, bool vertex)
    {
        if (data.Length < 20 || data.Length % 4 != 0 || BitConverter.ToUInt32(data, 0) != 0x07230203)
            throw new InvalidDataException("DXC did not emit a valid SPIR-V header");
        int count = 0;
        var names = new Dictionary<int, string>();
        var sets = new Dictionary<int, int>();
        var bindings = new Dictionary<int, int>();
        for (int pos = 20; pos < data.Length;)
        {
            int op = BitConverter.ToUInt16(data, pos), size = BitConverter.ToUInt16(data, pos + 2) * 4;
            if (size == 0 || size > data.Length - pos || ++count > 8192)
                throw new InvalidDataException("Invalid or oversized SPIR-V instruction stream");
            if (op == 5 && size >= 12) // OpName
                names[BitConverter.ToInt32(data, pos + 4)] = Encoding.UTF8.GetString(data, pos + 8, size - 8).TrimEnd(new[] { '\0' });
            if (op == 71 && size >= 16) // OpDecorate
            {
                int decoration = BitConverter.ToInt32(data, pos + 8);
                if (decoration == 33 || decoration == 34)
                    (decoration == 33 ? bindings : sets)[BitConverter.ToInt32(data, pos + 4)] = BitConverter.ToInt32(data, pos + 12);
            }
            if (op == 59) // OpVariable
            {
                int storage = BitConverter.ToInt32(data, pos + 12);
                if (storage != 0 && storage != 1 && storage != 3 && storage != 7)
                    throw new InvalidDataException("Unbound global buffer or storage class " + storage);
                if (storage == 0)
                {
                    // A file-level Texture2D can get an automatic binding that collides with a
                    // legitimate port. Only our generated resources may enter the combined map.
                    int id = BitConverter.ToInt32(data, pos + 8);
                    int set, binding;
                    string name;
                    if (!names.TryGetValue(id, out name) || !sets.TryGetValue(id, out set) || !bindings.TryGetValue(id, out binding)
                        || (set != 0 && set != 1) || binding < 0 || binding >= 24 || name != (set == 0 ? "LfxT" : "LfxS") + binding)
                        throw new InvalidDataException("Unbound HLSL resource '" + name + "'. Expose textures and samplers as graph input ports.");
                }
            }
            if (op == 1) throw new InvalidDataException("Undefined shader value. Initialize all local variables and outputs.");
            if (op == 246 || (vertex && op == 252) || op == 99 || op == 57 || (op >= 224 && op <= 242) || op == 4416 || op == 5380)
                throw new InvalidDataException("Unsupported loop, call, discard, atomic or storage operation " + op);
            if (vertex && ((op >= 207 && op <= 215) || op == 87 || op == 89 || op == 91 || op == 93 || op == 105 || op == 96 || op == 97))
                throw new InvalidDataException("Vertex functions cannot use derivatives or implicit LOD. Use SampleLevel / SAMPLE_TEXTURE2D_LOD.");
            pos += size;
        }
    }

    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_context_create(out IntPtr ctx);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern void spvc_context_destroy(IntPtr ctx);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern IntPtr spvc_context_get_last_error_string(IntPtr ctx);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_context_parse_spirv(IntPtr ctx, byte[] words, UIntPtr count, out IntPtr ir);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_context_create_compiler(IntPtr ctx, int backend, IntPtr ir, int capture, out IntPtr compiler);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_compiler_create_compiler_options(IntPtr compiler, out IntPtr options);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_compiler_options_set_uint(IntPtr options, uint key, uint value);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_compiler_options_set_bool(IntPtr options, uint key, byte value);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_compiler_install_compiler_options(IntPtr compiler, IntPtr options);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_compiler_build_combined_image_samplers(IntPtr compiler);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_compiler_get_combined_image_samplers(IntPtr compiler, out IntPtr samplers, out UIntPtr count);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern uint spvc_compiler_get_decoration(IntPtr compiler, uint id, int decoration);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern void spvc_compiler_set_name(IntPtr compiler, uint id, string name);
    [DllImport(Cross, CallingConvention = CallingConvention.Cdecl)] private static extern int spvc_compiler_compile(IntPtr compiler, out IntPtr glsl);

    private static string Translate(byte[] data)
    {
        IntPtr ctx;
        if (spvc_context_create(out ctx) != 0) throw new InvalidOperationException("SPIRV-Cross could not initialize");
        try
        {
            Action<int> check = status =>
            {
                if (status != 0) throw new InvalidDataException("SPIRV-Cross: " + Marshal.PtrToStringAnsi(spvc_context_get_last_error_string(ctx)));
            };
            IntPtr ir, compiler, options, samplers, glsl;
            UIntPtr count;
            check(spvc_context_parse_spirv(ctx, data, (UIntPtr)(data.Length / 4), out ir));
            check(spvc_context_create_compiler(ctx, 1, ir, 1, out compiler));
            check(spvc_compiler_create_compiler_options(compiler, out options));
            check(spvc_compiler_options_set_uint(options, 0x2000008, 330)); // GLSL desktop version
            check(spvc_compiler_options_set_bool(options, 0x2000007, 0)); // no 420pack extension
            check(spvc_compiler_install_compiler_options(compiler, options));
            check(spvc_compiler_build_combined_image_samplers(compiler));
            check(spvc_compiler_get_combined_image_samplers(compiler, out samplers, out count));
            if (count.ToUInt64() > 16) throw new InvalidDataException("More than 16 joined samplers");
            for (int i = 0; i < (int)count.ToUInt64(); i++)
            {
                uint id = (uint)Marshal.ReadInt32(samplers, i * 12);
                uint tex = (uint)Marshal.ReadInt32(samplers, i * 12 + 4);
                uint sampler = (uint)Marshal.ReadInt32(samplers, i * 12 + 8);
                uint texIndex = spvc_compiler_get_decoration(compiler, tex, 33); // Binding
                uint samplerIndex = spvc_compiler_get_decoration(compiler, sampler, 33);
                spvc_compiler_set_name(compiler, id, "lfxT" + texIndex + "S" + samplerIndex);
            }
            check(spvc_compiler_compile(compiler, out glsl));
            string text = Marshal.PtrToStringAnsi(glsl);
            if (string.IsNullOrEmpty(text) || text.Length > Budget) throw new InvalidDataException("Invalid or oversized GLSL output");
            return text;
        }
        finally { spvc_context_destroy(ctx); }
    }
}
#endif
