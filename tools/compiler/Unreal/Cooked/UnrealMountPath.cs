using System.Text.RegularExpressions;

namespace LumenFx.Compiler.Unreal.Cooked;

/// <summary>
/// Generic Unreal Engine virtual mount-path normalization for cooked assets.
/// Maps any project/plugin content path (/Project/Plugins/Plugin/Content/..., /Project/Content/..., /Engine/Content/...)
/// to its canonical UE mount path (/Plugin/..., /Game/..., /Engine/...) without hardcoding any project name.
/// </summary>
internal static partial class UnrealMountPath
{
    internal static string StripClassPrefix(string value)
    {
        if (string.IsNullOrWhiteSpace(value)) return "";
        string trimmed = value.Trim();
        int quote = trimmed.IndexOf('\'');
        if (quote >= 0 && trimmed.EndsWith('\''))
            return trimmed[(quote + 1)..^1];
        return trimmed;
    }

    internal static string ToMountPackagePath(string packagePath)
    {
        if (string.IsNullOrWhiteSpace(packagePath)) return "";
        string normalized = packagePath.Replace('\\', '/').Trim();
        if (!normalized.StartsWith('/')) normalized = "/" + normalized;

        // /<AnyProject>/Plugins/<PluginName>/Content/<SubPath> -> /<PluginName>/<SubPath>
        Match plugin = PluginContentRegex().Match(normalized);
        if (plugin.Success)
            return "/" + plugin.Groups[1].Value + "/" + plugin.Groups[2].Value;

        // /Engine/Content/<SubPath> -> /Engine/<SubPath>
        if (normalized.StartsWith("/Engine/Content/", StringComparison.OrdinalIgnoreCase))
            return "/Engine/" + normalized["/Engine/Content/".Length..];

        // /<AnyProject>/Content/<SubPath> -> /Game/<SubPath> (excluding /Script/)
        Match game = ProjectContentRegex().Match(normalized);
        if (game.Success && !string.Equals(game.Groups[1].Value, "Script", StringComparison.OrdinalIgnoreCase))
            return "/Game/" + game.Groups[2].Value;

        return normalized;
    }

    internal static IEnumerable<string> CandidateKeys(string objectPath, string packageOrPakPath, string assetName)
    {
        string cleanedObject = StripClassPrefix(objectPath);
        if (!string.IsNullOrEmpty(cleanedObject))
        {
            yield return cleanedObject;
            string packagePart = cleanedObject.Split('.')[0];
            if (!string.IsNullOrEmpty(packagePart))
            {
                yield return packagePart;
                string mounted = ToMountPackagePath(packagePart);
                yield return mounted;
                if (!string.IsNullOrEmpty(assetName))
                    yield return mounted + "." + assetName;
            }
        }

        if (!string.IsNullOrEmpty(packageOrPakPath))
        {
            string normalized = packageOrPakPath.Replace('\\', '/');
            if (normalized.EndsWith(".uasset", StringComparison.OrdinalIgnoreCase))
                normalized = normalized[..^".uasset".Length];
            if (!normalized.StartsWith('/')) normalized = "/" + normalized;
            yield return normalized;
            string mounted = ToMountPackagePath(normalized);
            yield return mounted;
            if (!string.IsNullOrEmpty(assetName))
                yield return mounted + "." + assetName;
        }

        if (!string.IsNullOrEmpty(assetName))
            yield return assetName;
    }

    [GeneratedRegex(@"^/[^/]+/Plugins/([^/]+)/Content/(.+)$", RegexOptions.IgnoreCase)]
    private static partial Regex PluginContentRegex();

    [GeneratedRegex(@"^/([^/]+)/Content/(.+)$", RegexOptions.IgnoreCase)]
    private static partial Regex ProjectContentRegex();
}
