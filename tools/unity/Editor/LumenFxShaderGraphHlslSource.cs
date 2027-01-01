#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using UnityEditor;
using PackageInfo = UnityEditor.PackageManager.PackageInfo;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private sealed class HlslSource
        {
            private static readonly UTF8Encoding Utf8 = new UTF8Encoding(false, true);
            private readonly HashSet<string> stack = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            private readonly HashSet<string> once = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            private readonly StringBuilder dependencies = new StringBuilder();
            private int files, total;
            private readonly string precision;
            public bool UsesClip { get; private set; }

            public HlslSource(string precision) { this.precision = precision; }
            public string Dependencies => dependencies.ToString();

            public string Body(string text, string graph)
            {
                if (string.IsNullOrWhiteSpace(text)) throw new InvalidDataException("Missing Custom Function body");
                return Expand(text, string.IsNullOrEmpty(graph) ? "Graph.shadergraph" : graph.Replace('\\', '/'), true);
            }

            public string FileSource(string reference)
            {
                if (Guid.TryParseExact(reference, "N", out _))
                {
                    string path = AssetDatabase.GUIDToAssetPath(reference);
                    if (string.IsNullOrEmpty(path)) throw new FileNotFoundException("Custom Function GUID not found: " + reference);
                    reference = path;
                }
                return Include(reference, null);
            }

            private static string Canonical(string reference, string parent)
            {
                if (string.IsNullOrWhiteSpace(reference) || reference.Length > 512 ||
                    reference.IndexOfAny(new[] { ':', '\0', '"', '\r', '\n', '<', '>', '*', '?', '|' }) >= 0)
                    throw new InvalidDataException("Invalid HLSL include path: " + reference);
                string path = reference.Replace('\\', '/');
                if (path.StartsWith("/", StringComparison.Ordinal))
                    throw new InvalidDataException("Absolute include path rejected: " + path);
                bool rooted = path.StartsWith("Assets/", StringComparison.Ordinal) || path.StartsWith("Packages/", StringComparison.Ordinal);
                if (!rooted && parent != null) path = parent.Substring(0, parent.LastIndexOf('/') + 1) + path;
                bool package = path.StartsWith("Packages/", StringComparison.Ordinal);
                if (!package && !path.StartsWith("Assets/", StringComparison.Ordinal))
                    throw new InvalidDataException("Includes must stay under Assets/ or Packages/: " + path);
                var parts = new List<string>();
                foreach (string item in path.Split('/'))
                {
                    if (item == ".") continue;
                    if (item == "..")
                    {
                        if (parts.Count <= (package ? 2 : 1)) throw new InvalidDataException("Include escapes its root: " + path);
                        parts.RemoveAt(parts.Count - 1);
                        continue;
                    }
                    if (item.Length == 0 || item.EndsWith(".", StringComparison.Ordinal) || item.Trim() != item)
                        throw new InvalidDataException("Invalid include component: " + item);
                    parts.Add(item);
                }
                string result = string.Join("/", parts);
                switch (Path.GetExtension(result).ToLowerInvariant())
                {
                    case ".hlsl": case ".cginc": case ".cg": return result;
                    default: throw new InvalidDataException("Unsupported HLSL include extension: " + result);
                }
            }

            private static string PhysicalPath(string path)
            {
                string root, relative;
                if (path.StartsWith("Packages/", StringComparison.Ordinal))
                {
                    var package = PackageInfo.FindForAssetPath(path);
                    if (package == null || !path.StartsWith("Packages/" + package.name + "/", StringComparison.Ordinal))
                        throw new FileNotFoundException("Unknown Unity package in include: " + path);
                    root = package.resolvedPath;
                    relative = path.Substring("Packages/".Length + package.name.Length + 1);
                }
                else
                {
                    root = Path.GetFullPath("Assets");
                    relative = path.Substring("Assets/".Length);
                }
                string resolved = Path.GetFullPath(root);
                if ((File.GetAttributes(resolved) & FileAttributes.ReparsePoint) != 0)
                    throw new InvalidDataException("HLSL root is a link: " + path);
                foreach (string part in relative.Split('/'))
                {
                    resolved = Path.Combine(resolved, part);
                    if ((File.GetAttributes(resolved) & FileAttributes.ReparsePoint) != 0)
                        throw new InvalidDataException("HLSL include follows a link: " + path);
                }
                return resolved;
            }

            // Only extract the flag requested by the graph. Never import the HDRP library
            // or guess the project setting from the pipeline name.
            public static string PipelineDefines(CompileContext ctx, string source)
            {
                if (!ctx.CustomPipeline.Contains("UNITY_HEADER_HD_INCLUDED")
                    || !source.Contains("SHADEROPTIONS_PRE_EXPOSITION")) return ctx.CustomPipeline;
                if (ctx.HdrpPreExposure == null)
                {
                    const string config = "com.unity.render-pipelines.high-definition-config/Runtime/ShaderConfig.cs.hlsl";
#if LUMENFX_PACKAGE_PROBE
                    string path = Path.Combine(HlslTools.InstalledEditor, "Resources/PackageManager/BuiltInPackages", config);
#else
                    string path = PhysicalPath("Packages/" + config);
#endif
                    using var file = File.OpenRead(path);
                    if (file.Length > 131072) throw new InvalidDataException("HDRP shader configuration exceeds 128 KiB");
                    using var reader = new StreamReader(file, Utf8);
                    ctx.HdrpPreExposure = ParsePreExposure(reader.ReadToEnd());
                }
                return ctx.CustomPipeline + ctx.HdrpPreExposure;
            }

            public static string ParsePreExposure(string config)
            {
                const string symbol = "SHADEROPTIONS_PRE_EXPOSITION";
                bool comment = false;
                string flag = null;
                using var reader = new StringReader(config);
                string line;
                while ((line = reader.ReadLine()) != null)
                {
                    line = WithoutComments(line, ref comment).Trim();
                    if (!line.StartsWith("#", StringComparison.Ordinal) || Directive(line, out var arg) != "define")
                        continue;
                    if (!Regex.IsMatch(arg, @"^SHADEROPTIONS_PRE_EXPOSITION\b")) continue;
                    var value = Regex.Match(arg, @"^SHADEROPTIONS_PRE_EXPOSITION\s+(?:([01])|\(\s*([01])\s*\))$");
                    if (flag != null || !value.Success)
                        throw new InvalidDataException("Expected a single literal HDRP " + symbol + " flag");
                    flag = value.Groups[1].Value + value.Groups[2].Value;
                }
                if (flag == null || comment) throw new InvalidDataException("Missing HDRP " + symbol + " in ShaderConfig.cs.hlsl");
                return "#define " + symbol + " " + flag + "\n";
            }

            private string Include(string reference, string parent)
            {
                string path = Canonical(reference, parent);
                if (once.Contains(path)) return "";
                if (stack.Count >= 12 || ++files > 32) throw new InvalidDataException("HLSL include budget exceeded at " + path);
                if (!stack.Add(path)) throw new InvalidDataException("Cyclic HLSL include at " + path);
                try
                {
                    using (var stream = File.OpenRead(PhysicalPath(path)))
                    {
                        if (stream.Length > 128 * 1024) throw new InvalidDataException("HLSL file exceeds 128 KiB: " + path);
                        using (var reader = new StreamReader(stream, Utf8, false))
                            return Expand(reader.ReadToEnd().TrimStart(new[] { '\uFEFF' }), path, false);
                    }
                }
                finally { stack.Remove(path); }
            }

            private static string Directive(string line, out string arg)
            {
                string rest = line.Substring(1).TrimStart();
                int end = 0;
                while (end < rest.Length && (char.IsLetter(rest[end]) || rest[end] == '_')) end++;
                arg = rest.Substring(end).Trim();
                return rest.Substring(0, end);
            }

            // Let DXC evaluate conditional expressions, while still checking every source line,
            // including inactive branches. Exclude continuations, comments, expansion and quoting.
            private static void CheckCondition(string arg)
            {
                if (arg.Length == 0 || arg.Length > 512)
                    throw new InvalidDataException("Expected a bounded preprocessor condition");
                int depth = 0;
                foreach (char c in arg)
                {
                    if (c == '(' && ++depth > 16 || c == ')' && --depth < 0)
                        throw new InvalidDataException("Invalid preprocessor condition nesting");
                    if (!(c >= 'A' && c <= 'Z') && !(c >= 'a' && c <= 'z') && !(c >= '0' && c <= '9')
                        && "_ ()!<>=&|+-*%\t".IndexOf(c) < 0)
                        throw new InvalidDataException("Invalid preprocessor condition token");
                }
                if (depth != 0) throw new InvalidDataException("Unbalanced preprocessor condition");
            }

            private static string WithoutComments(string line, ref bool block)
            {
                var result = new StringBuilder(line.Length);
                bool quoted = false;
                for (int i = 0; i < line.Length; i++)
                {
                    char c = line[i], next = i + 1 < line.Length ? line[i + 1] : '\0';
                    if (block)
                    {
                        if (c == '*' && next == '/') { i++; block = false; }
                        result.Append(' ');
                    }
                    else if (!quoted && c == '/' && next == '/') break;
                    else if (!quoted && c == '/' && next == '*') { block = true; result.Append(' '); i++; }
                    else
                    {
                        if (c == '"') quoted = !quoted;
                        result.Append(c);
                    }
                }
                return result.ToString();
            }

            private void CheckTokens(string line)
            {
                if (line.Contains("#") || line.Contains("\"") || line.Contains("\\") || line.Contains("[["))
                    throw new InvalidDataException("Unsupported HLSL token or explicit binding attribute");
                for (int i = 0; i < line.Length; i++)
                {
                    if (!char.IsLetter(line[i]) && line[i] != '_') continue;
                    int start = i++;
                    while (i < line.Length && (char.IsLetterOrDigit(line[i]) || line[i] == '_')) i++;
                    string token = line.Substring(start, i-- - start);
                    if (token.StartsWith("RW", StringComparison.Ordinal) || token.StartsWith("Interlocked", StringComparison.Ordinal) ||
                        token.StartsWith("Wave", StringComparison.Ordinal) || token.StartsWith("Lfx", StringComparison.Ordinal))
                        throw new InvalidDataException("Unsupported or reserved HLSL identifier " + token);
                    switch (token)
                    {
                        case "cbuffer": case "tbuffer": case "register": case "groupshared": case "globallycoherent":
                        case "AppendStructuredBuffer": case "ConsumeStructuredBuffer": case "StructuredBuffer": case "ByteAddressBuffer":
                        case "clip":
                            UsesClip = true;
                            break;
                        case "discard": case "while": case "do": case "asm": case "vk":
                            throw new InvalidDataException("Unsupported side effect, resource or control flow: " + token);
                    }
                }
            }

            private string Expand(string text, string path, bool body)
            {
                if ((total += Utf8.GetByteCount(text)) > 256 * 1024 || text.IndexOf('\0') >= 0)
                    throw new InvalidDataException("Invalid or oversized HLSL source: " + path);
                if (path.IndexOfAny(new[] { '"', '\r', '\n' }) >= 0) throw new InvalidDataException("Invalid graph path");
                using (var hash = SHA256.Create())
                    dependencies.Append(path).Append(':').Append(BitConverter.ToString(hash.ComputeHash(Utf8.GetBytes(text)))).Append('\n');
                var result = new StringBuilder().Append("#line 1 \"").Append(path).Append("\"\n");
                bool comment = false;
                int number = 0, guards = 0;
                using (var reader = new StringReader(text))
                {
                    string line;
                    while ((line = reader.ReadLine()) != null)
                    {
                        number++;
                        try
                        {
                            line = WithoutComments(line, ref comment).Replace("$precision", precision);
                            string trimmed = line.Trim();
                            if (trimmed.StartsWith("#", StringComparison.Ordinal))
                            {
                                string directive = Directive(trimmed, out string arg);
                                switch (directive)
                                {
                                    case "pragma":
                                        if (body || arg != "once") throw new InvalidDataException("Only file-level #pragma once is supported");
                                        once.Add(path);
                                        line = "";
                                        break;
                                    case "include":
                                        if (body || arg.Length < 3 || arg[0] != '"' || arg[arg.Length - 1] != '"')
                                            throw new InvalidDataException("Use a literal quoted #include in File mode");
                                        result.Append(Include(arg.Substring(1, arg.Length - 2), path));
                                        line = "#line " + (number + 1) + " \"" + path + "\"";
                                        break;
                                    case "if":
                                        if (++guards > 16) throw new InvalidDataException("Too many nested conditions");
                                        CheckCondition(arg);
                                        break;
                                    case "elif":
                                        if (guards == 0) throw new InvalidDataException("Unexpected #elif");
                                        CheckCondition(arg);
                                        break;
                                    case "ifndef": case "ifdef":
                                        if (!CustomSymbol(arg) || ++guards > 16) throw new InvalidDataException("Invalid include guard");
                                        break;
                                    case "else":
                                        if (arg.Length != 0 || guards == 0) throw new InvalidDataException("Unexpected #else");
                                        break;
                                    case "endif":
                                        if (arg.Length != 0 || --guards < 0) throw new InvalidDataException("Unexpected #endif");
                                        break;
                                    case "define":
                                        if (!CustomSymbol(arg)) throw new InvalidDataException("Only valueless include guard definitions are supported");
                                        break;
                                    default: throw new InvalidDataException("Unsupported #" + directive + " directive");
                                }
                            }
                            else CheckTokens(line);
                            result.Append(line).Append('\n');
                        }
                        catch (Exception ex) when (ex is IOException || ex is InvalidDataException || ex is UnauthorizedAccessException)
                        {
                            throw new InvalidDataException(path + "(" + number + "): " + ex.Message, ex);
                        }
                    }
                }
                if (comment || guards != 0) throw new InvalidDataException(path + ": unterminated comment or include guard");
                return result.ToString();
            }
        }
    }
}
#endif
