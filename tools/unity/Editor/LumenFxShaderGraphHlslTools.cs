#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.CompilerServices;
using System.Security.Cryptography;
using System.Text;
using UnityEditor;
using PackageInfo = UnityEditor.PackageManager.PackageInfo;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        // Domain-local cache only. A project checkout cannot plant a previously compiled shader or executable.
        private static class HlslTools
        {
            private static readonly object Gate = new object();
            private static readonly Dictionary<string, string> Cache = new Dictionary<string, string>(StringComparer.Ordinal);
            private static int cacheSize;
            private static string directory, worker, version;
#if LUMENFX_HLSL_TESTS
            internal static string InstalledEditor;
            private static string EditorData => InstalledEditor;
#else
            private static string EditorData => EditorApplication.applicationContentsPath;
#endif

            private static string WorkerSource([CallerFilePath] string current = "")
            {
                const string filename = "LumenFxShaderGraphHlslWorker.cs";
                string adjacent = Path.GetFullPath(Path.Combine(Path.GetDirectoryName(current), filename));
                if (File.Exists(adjacent)) return adjacent;
                // Some UPM installations map compiler source locations to virtual Packages/ paths.
                var package = PackageInfo.FindForAssembly(typeof(LumenFxShaderGraphCompiler).Assembly);
                return package == null ? adjacent : Path.Combine(package.resolvedPath, "Editor", filename);
            }

            private static string Hash(Stream stream)
            {
                using (var sha = SHA256.Create())
                    return BitConverter.ToString(sha.ComputeHash(stream)).Replace("-", "").ToLowerInvariant();
            }

            private static string FileHash(string file)
            {
                using (Stream stream = File.OpenRead(file)) return Hash(stream);
            }

            private static string Quote(string value)
            {
                if (value.IndexOfAny(new[] { '"', '\r', '\n' }) >= 0) throw new InvalidDataException("Invalid Unity tool path");
                return "\"" + value + "\"";
            }

            private static int Run(string program, string args, int timeout)
            {
                var start = new ProcessStartInfo(program, args)
                {
                    WorkingDirectory = directory, UseShellExecute = false, CreateNoWindow = true,
                    RedirectStandardOutput = true, RedirectStandardError = true
                };
                using (var proc = new Process { StartInfo = start })
                {
                    var messages = new StringBuilder();
                    DataReceivedEventHandler log = (sender, line) =>
                    {
                        if (line.Data == null) return;
                        lock (messages)
                            if (messages.Length < 4096) messages.AppendLine(line.Data);
                    };
                    proc.OutputDataReceived += log;
                    proc.ErrorDataReceived += log;
                    proc.Start();
                    proc.BeginOutputReadLine();
                    proc.BeginErrorReadLine();
                    var timer = Stopwatch.StartNew();
                    while (!proc.WaitForExit(50))
                    {
                        proc.Refresh();
                        if (proc.HasExited) break;
                        bool outOfTime = timer.ElapsedMilliseconds >= timeout;
                        if (!outOfTime && proc.PrivateMemorySize64 <= 512L * 1024 * 1024) continue;
                        if (!proc.HasExited) proc.Kill();
                        throw new TimeoutException(outOfTime
                            ? "Shader tool exceeded " + timeout + " ms" : "Shader tool exceeded 512 MiB of private memory");
                    }
                    proc.WaitForExit();
                    if (proc.ExitCode != 0 && messages.Length > 0)
                        throw new InvalidDataException("Shader tool failed: " + messages.ToString().Trim());
                    return proc.ExitCode;
                }
            }

            private static void Initialize()
            {
                if (worker != null) return;
                if (Environment.OSVersion.Platform != PlatformID.Win32NT || !Environment.Is64BitOperatingSystem)
                    throw new PlatformNotSupportedException("Custom Function export requires a Windows x64 Unity Editor with DXC and SPIRV-Cross.");
                string monoRoot = Path.Combine(EditorData, "MonoBleedingEdge");
                string mono = Path.Combine(monoRoot, "bin", "mono.exe");
                string csc = Path.Combine(monoRoot, "lib", "mono", "4.5", "csc.exe");
                string tools = Path.Combine(EditorData, "Tools");
                string source = WorkerSource();
                string dxc = Path.Combine(tools, "dxcompiler.dll"), cross = Path.Combine(tools, "spirv-cross-c-shared.dll");
                foreach (string path in new[] { mono, csc, source, dxc, cross })
                    if (!File.Exists(path)) throw new FileNotFoundException("Missing Shader Graph offline tool: " + path);
                if (directory == null)
                {
                    directory = Path.Combine(Path.GetTempPath(), "LumenFx-Hlsl-" + Guid.NewGuid().ToString("N"));
                    Directory.CreateDirectory(directory);
                    AppDomain.CurrentDomain.DomainUnload += Cleanup;
                    AppDomain.CurrentDomain.ProcessExit += Cleanup;
                }
                version = "cf4/" + FileHash(source) + FileHash(dxc) + FileHash(cross);
                string exe = Path.Combine(directory, "HlslWorker.exe");
                int code = Run(mono, Quote(csc) + " /nologo /target:exe /platform:x64 /define:LUMENFX_HLSL_WORKER /out:" +
                    Quote(exe) + " " + Quote(source), 15000);
                if (code != 0 || !File.Exists(exe)) throw new InvalidOperationException("Could not build isolated HLSL converter: exit " + code);
                worker = exe;
            }

            private static void Cleanup(object sender, EventArgs args)
            {
                try
                {
                    if (worker != null) File.Delete(worker);
                    if (directory != null && Directory.Exists(directory)) Directory.Delete(directory, false);
                }
                catch (IOException error) { Trace.TraceWarning("HLSL worker cleanup: " + error.Message); }
                catch (UnauthorizedAccessException error) { Trace.TraceWarning("HLSL worker cleanup: " + error.Message); }
            }

            internal static string Convert(string source, string ports, bool vertex, out string key)
            {
                if (Encoding.UTF8.GetByteCount(source) > 512 * 1024)
                    throw new InvalidDataException("Generated Custom Function HLSL exceeds 512 KiB");
                lock (Gate)
                {
                    Initialize();
                    string stage = vertex ? "vertex" : "fragment";
                    using (var stream = new MemoryStream(Encoding.UTF8.GetBytes(version + "\n" + stage + "\n" + ports + "\n" + source)))
                        key = Hash(stream);
                    if (Cache.TryGetValue(key, out string cached)) return cached;
                    string src = Path.Combine(directory, key + ".hlsl"), dst = Path.Combine(directory, key + ".glsl");
                    try
                    {
                        File.WriteAllText(src, source, new UTF8Encoding(false));
                        int status = Run(worker, Quote(Path.Combine(EditorData, "Tools")) + " " + Quote(src) + " " + Quote(dst) + " " + stage, 8000);
                        if (!File.Exists(dst) || new FileInfo(dst).Length > 512 * 1024)
                            throw new InvalidDataException("HLSL converter returned no usable result (exit " + status + ")");
                        string output = File.ReadAllText(dst);
                        if (status != 0) throw new InvalidDataException(output);
                        if (Cache.Count >= 64 || cacheSize + output.Length > 2 * 1024 * 1024)
                        {
                            Cache.Clear();
                            cacheSize = 0;
                        }
                        cacheSize += output.Length;
                        Cache.Add(key, output);
                        return output;
                    }
                    finally
                    {
                        File.Delete(src);
                        File.Delete(dst);
                    }
                }
            }
        }
    }
}
#endif
