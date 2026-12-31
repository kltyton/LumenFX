using System.Collections.Concurrent;
using System.Diagnostics;
using System.Security.Cryptography;

namespace LumenFx.Compiler.Unreal.Materials.Cooked;

/// <summary>
/// Resolves Windows MAX_PATH (&gt;260 chars) cooked DXIL files and lazily disassembles binary .dxil shaders
/// to cached LLVM IR (.dxil.ll) via dxc -dumpbin when offline disassembly was missing or truncated.
/// </summary>
internal static class CookedDxilDisassembler
{
    private static readonly ConcurrentDictionary<string, string> DisassembledCache = new(StringComparer.OrdinalIgnoreCase);
    private static readonly Lazy<string?> ResolvedDxcExecutable = new(LocateDxcExecutable);

    internal static string ToLongPath(string path)
    {
        if (string.IsNullOrWhiteSpace(path)) return path;
        if (!OperatingSystem.IsWindows()) return path;
        if (path.StartsWith(@"\\?\", StringComparison.Ordinal)) return path;
        string full = Path.GetFullPath(path);
        if (full.Length < 248) return full;
        if (full.StartsWith(@"\\", StringComparison.Ordinal))
            return @"\\?\UNC\" + full[2..];
        return @"\\?\" + full;
    }

    internal static bool PathExists(string? path)
    {
        if (string.IsNullOrWhiteSpace(path)) return false;
        try
        {
            if (File.Exists(ToLongPath(path))) return true;
            if (path.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase))
                return File.Exists(ToLongPath(path[..^".ll".Length]));
            return false;
        }
        catch
        {
            return false;
        }
    }

    internal static string EnsureDxilLlPath(string shaderPath)
    {
        if (string.IsNullOrWhiteSpace(shaderPath))
            throw new FileNotFoundException("Cooked material DXIL path is empty.");

        string longPath = ToLongPath(shaderPath);
        if (shaderPath.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase)
            || shaderPath.EndsWith(".ll", StringComparison.OrdinalIgnoreCase))
        {
            if (File.Exists(longPath)) return longPath;
            string siblingDxil = shaderPath.EndsWith(".dxil.ll", StringComparison.OrdinalIgnoreCase)
                ? shaderPath[..^".ll".Length]
                : shaderPath;
            if (!siblingDxil.EndsWith(".dxil", StringComparison.OrdinalIgnoreCase) || !PathExists(siblingDxil))
                throw new FileNotFoundException($"Cooked material DXIL IR not found: {shaderPath}", shaderPath);
            shaderPath = siblingDxil;
            longPath = ToLongPath(shaderPath);
        }

        if (!shaderPath.EndsWith(".dxil", StringComparison.OrdinalIgnoreCase))
        {
            if (File.Exists(longPath)) return longPath;
            throw new FileNotFoundException($"Cooked material DXIL file not found: {shaderPath}", shaderPath);
        }

        // Prefer an existing non-empty sibling .dxil.ll if one is already present on disk.
        string directLl = longPath + ".ll";
        if (File.Exists(directLl) && new FileInfo(directLl).Length > 0)
            return directLl;

        if (!File.Exists(longPath))
            throw new FileNotFoundException($"Cooked material DXIL binary not found: {shaderPath}", shaderPath);

        return DisassembledCache.GetOrAdd(longPath, DisassembleToCache);
    }

    private static string DisassembleToCache(string longDxilPath)
    {
        byte[] dxilBytes = File.ReadAllBytes(longDxilPath);
        string hash = Convert.ToHexString(SHA256.HashData(dxilBytes))[..24].ToLowerInvariant();

        string? envCache = Environment.GetEnvironmentVariable("LFX_DXIL_CACHE_DIR");
        string cacheRoot = !string.IsNullOrWhiteSpace(envCache)
            ? Path.GetFullPath(envCache)
            : Path.Combine(Path.GetTempPath(), "lfx_dxil_cache");
        Directory.CreateDirectory(cacheRoot);

        string cachedLl = Path.Combine(cacheRoot, hash + ".dxil.ll");
        if (File.Exists(cachedLl) && new FileInfo(cachedLl).Length > 0)
            return cachedLl;

        string? dxcPath = ResolvedDxcExecutable.Value;
        if (string.IsNullOrWhiteSpace(dxcPath))
        {
            throw new ConversionException(
                $"Cannot disassemble cooked DXIL binary '{longDxilPath}' because no .dxil.ll exists and dxc.exe was not found " +
                "(set LFX_DXC_PATH or install Windows 10/11 SDK).");
        }

        string shortDxil = Path.Combine(cacheRoot, $"{hash}.{Environment.ProcessId}.{Environment.CurrentManagedThreadId}.dxil");
        string tempLl = Path.Combine(cacheRoot, $"{hash}.{Environment.ProcessId}.{Environment.CurrentManagedThreadId}.dxil.ll");
        try
        {
            File.WriteAllBytes(shortDxil, dxilBytes);
            var psi = new ProcessStartInfo
            {
                FileName = dxcPath,
                Arguments = $"-dumpbin \"{shortDxil}\"",
                UseShellExecute = false,
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                CreateNoWindow = true
            };
            using Process proc = Process.Start(psi)
                ?? throw new ConversionException($"Failed to launch dxc executable '{dxcPath}' for '{longDxilPath}'.");
            string stdout = proc.StandardOutput.ReadToEnd();
            string stderr = proc.StandardError.ReadToEnd();
            proc.WaitForExit();
            if (proc.ExitCode != 0 || string.IsNullOrWhiteSpace(stdout) || !stdout.Contains("define void @", StringComparison.Ordinal))
            {
                throw new ConversionException(
                    $"dxc -dumpbin failed (exit={proc.ExitCode}) for '{longDxilPath}': {stderr.Trim()}");
            }
            File.WriteAllText(tempLl, stdout);
            File.Move(tempLl, cachedLl, overwrite: true);
            return cachedLl;
        }
        finally
        {
            try { if (File.Exists(shortDxil)) File.Delete(shortDxil); } catch { }
            try { if (File.Exists(tempLl)) File.Delete(tempLl); } catch { }
        }
    }

    private static string? LocateDxcExecutable()
    {
        string? envPath = Environment.GetEnvironmentVariable("LFX_DXC_PATH");
        if (!string.IsNullOrWhiteSpace(envPath) && File.Exists(envPath))
            return Path.GetFullPath(envPath);

        string exeName = OperatingSystem.IsWindows() ? "dxc.exe" : "dxc";
        string? pathEnv = Environment.GetEnvironmentVariable("PATH");
        if (!string.IsNullOrWhiteSpace(pathEnv))
        {
            foreach (string dir in pathEnv.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries))
            {
                try
                {
                    string candidate = Path.Combine(dir, exeName);
                    if (File.Exists(candidate)) return Path.GetFullPath(candidate);
                }
                catch { }
            }
        }

        if (OperatingSystem.IsWindows())
        {
            string kitsBin = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86),
                "Windows Kits", "10", "bin");
            if (Directory.Exists(kitsBin))
            {
                string? found = Directory.EnumerateDirectories(kitsBin)
                    .OrderByDescending(d => Path.GetFileName(d), StringComparer.OrdinalIgnoreCase)
                    .Select(d => Path.Combine(d, "x64", "dxc.exe"))
                    .FirstOrDefault(File.Exists);
                if (found is not null) return found;
            }
        }
        return null;
    }
}
