#if UNITY_EDITOR
using System;
using System.Collections.Generic;
using System.IO;
using UnityEditor;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private sealed class Subgraph
        {
            public string Path, Guid;
            public Subgraph Parent;
            public Doc Output;
        }

        private sealed partial class CompileContext
        {
            public string RootGraphPath;
            public readonly Dictionary<string, Subgraph> GraphOwners = new Dictionary<string, Subgraph>();
            public readonly Dictionary<string, Subgraph> GraphInstances = new Dictionary<string, Subgraph>();
            public readonly Dictionary<string, (Doc Owner, int Port)> GraphInputs = new Dictionary<string, (Doc, int)>();
            public readonly Dictionary<string, string> GraphSources = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            public long GraphSourceBytes;
#if LUMENFX_NODE_PROBE
            public Func<string, string> ProbeSubgraphPath;
#endif
        }

        private static Expr CompileSubgraph(CompileContext ctx, Doc node, int port)
        {
            string instance = GetString(node, "m_ObjectId");
            try
            {
                if (!ctx.GraphInstances.TryGetValue(instance, out var graph))
                {
                    graph = LoadSubgraph(ctx, node, instance);
                    ctx.GraphInstances.Add(instance, graph);
                }
                var slot = FindSlot(ctx, graph.Output, port);
                if (slot == null)
                    return NodeError(ctx, node, port, "Missing subgraph output in " + graph.Path + ". Refresh the instance.");
                return SubgraphValue(ctx, graph.Output, port, slot);
            }
            catch (Exception e) when (e is IOException || e is InvalidDataException || e is FormatException ||
                                      e is ArgumentException || e is UnauthorizedAccessException || e is InvalidOperationException)
            {
                return NodeError(ctx, node, port, "Subgraph dependency failed. " + e.Message);
            }
        }

        private static Subgraph LoadSubgraph(CompileContext ctx, Doc node, string instance)
        {
            var refs = LumenFxJson.ReadDocuments(GetString(node, "m_SerializedSubGraph"));
            if (refs.Count != 1 || !refs[0].TryGetValue("subGraph", out object sub) || !(sub is Doc data) ||
                !Guid.TryParseExact(GetString(data, "guid"), "N", out Guid guid))
                throw new InvalidDataException("Re-link this instance to a .shadersubgraph asset.");
            string key = guid.ToString("N");
            string path;
#if LUMENFX_NODE_PROBE
            if (ctx.ProbeSubgraphPath != null) path = ctx.ProbeSubgraphPath(key);
            else
#endif
            path = AssetDatabase.GUIDToAssetPath(key);
            if (string.IsNullOrEmpty(path) || !path.EndsWith(".shadersubgraph", StringComparison.OrdinalIgnoreCase) || !File.Exists(path))
                throw new InvalidDataException("Missing .shadersubgraph for GUID " + key + ". Re-import this dependency.");
            ctx.RootGraphPath ??= ctx.SourcePath;
            ctx.GraphOwners.TryGetValue(instance, out var parent);
            int depth = 1;
            for (var ancestor = parent; ancestor != null; ancestor = ancestor.Parent)
            {
                if (ancestor.Guid == key) throw new InvalidDataException("Cyclic subgraph dependency: " + path);
                if (++depth > 24) throw new InvalidDataException("Subgraph nesting exceeds 24 levels.");
            }
            if (!ctx.GraphSources.TryGetValue(key, out string source))
            {
                if (ctx.GraphSources.Count >= 256 || (ctx.GraphSourceBytes += new FileInfo(path).Length) > 64L * 1024 * 1024)
                    throw new InvalidDataException("Subgraph dependency budget exceeds 256 files or 64 MiB.");
                source = File.ReadAllText(path);
                ctx.GraphSources.Add(key, source);
            }
            var docs = LumenFxJson.ReadDocuments(source);
            if (ctx.ObjectsById.Count + docs.Count > 100000)
                throw new InvalidDataException("Expanded subgraphs exceed 100,000 objects.");
            var graph = new Subgraph { Guid = key, Path = path, Parent = parent };
            // Child object IDs repeat when authors reuse the same asset. Keep every call site
            // separate while retaining the parent's stage caches, resources and helper registry.
            string prefix = instance + "/";
            foreach (var doc in docs)
            {
                ScopeSubgraphIds(doc, prefix, 0);
                string id = GetString(doc, "m_ObjectId");
                if (id.Length <= prefix.Length || ctx.ObjectsById.ContainsKey(id) || ctx.GraphOwners.ContainsKey(id))
                    throw new InvalidDataException("Missing or duplicate object ID in " + path);
                ctx.GraphOwners.Add(id, graph);
            }
            var root = IndexDocuments(ctx, docs);
            if (root == null || !ctx.ObjectsById.TryGetValue(RefId(root, "m_OutputNode"), out graph.Output) ||
                !GetString(graph.Output, "m_Type").EndsWith(".SubGraphOutputNode", StringComparison.Ordinal))
                throw new InvalidDataException("No SubGraphOutputNode in " + path);

            List<object> Values(string name) => node.TryGetValue(name, out object raw) && raw is List<object> list
                ? list : new List<object>();
            var guids = Values("m_PropertyGuids");
            var ids = Values("m_PropertyIds");
            foreach (var prop in ResolveRefList(ctx, root, "m_Properties"))
            {
                string propertyGuid = prop.TryGetValue("m_Guid", out object value) && value is Doc serialized
                    ? GetString(serialized, "m_GuidSerialized") : "";
                int index = guids.IndexOf(propertyGuid);
                if (index < 0 || index >= ids.Count || !(ids[index] is double number) ||
                    number != Math.Truncate(number) || number < int.MinValue || number > int.MaxValue)
                    throw new InvalidDataException("Refresh input '" + GetString(prop, "m_Name") + "' on " + path);
                ctx.GraphInputs.Add(GetString(prop, "m_ObjectId"), (node, (int)number));
            }
            var dropdownNames = Values("m_Dropdowns");
            var selections = Values("m_DropdownSelectedEntries");
            foreach (var selector in ResolveRefList(ctx, root, "m_Dropdowns"))
            {
                string name = GetString(selector, "m_OverrideReferenceName");
                if (name.Length == 0) name = GetString(selector, "m_DefaultReferenceName");
                int index = dropdownNames.IndexOf(name);
                if (index < 0 || index >= selections.Count || !(selections[index] is string chosen)) continue;
                var entries = ResolveRefList(ctx, selector, "m_Entries");
                int selected = entries.FindIndex(entry => GetString(entry, "displayName") == chosen);
                if (selected >= 0) selector["m_Value"] = (double)selected;
            }
            return graph;
        }

        private static void ScopeSubgraphIds(object item, string prefix, int depth)
        {
            if (depth > 64) throw new InvalidDataException("Subgraph metadata is nested too deeply.");
            if (item is List<object> children)
            {
                foreach (var child in children) ScopeSubgraphIds(child, prefix, depth + 1);
            }
            else if (item is Doc doc)
            {
                if (doc.TryGetValue("m_ObjectId", out object oid) && oid is string id) doc["m_ObjectId"] = prefix + id;
                if (doc.TryGetValue("m_Id", out object raw) && raw is string reference && reference.Length != 0)
                    doc["m_Id"] = prefix + reference;
                foreach (object value in doc.Values) ScopeSubgraphIds(value, prefix, depth + 1);
            }
        }

        private static Expr InputConnectionBranch(CompileContext ctx, Doc node, int port)
        {
            if (!ctx.IncomingEdges.TryGetValue((GetString(node, "m_ObjectId"), 0), out var edge) ||
                !ctx.ObjectsById.TryGetValue(edge.NodeId, out var property) ||
                !ctx.GraphInputs.TryGetValue(RefId(property, "m_Property"), out var input))
                return NodeError(ctx, node, port, "Connect a subgraph input property to the connection-state port.");
            return Input(ctx, node, ctx.IncomingEdges.ContainsKey((GetString(input.Owner, "m_ObjectId"), input.Port)) ? 1 : 2);
        }

        private static Expr SubgraphValue(CompileContext ctx, Doc owner, int port, Doc slot)
        {
            if (slot == null) return NodeError(ctx, owner, port, "Missing subgraph slot. Refresh the subgraph instance.");
            string type = GetString(slot, "m_Type");
            if (type.Contains("Texture") || type.Contains("Sampler") || type.Contains("Cubemap"))
                return NodeError(ctx, owner, port, "Use a Texture2D input and sample it inside the subgraph. Export a numeric result.");
            if (type.Contains("Matrix"))
                return NodeError(ctx, owner, port, "Split the matrix into vector ports at the subgraph boundary.");
            Expr value = Input(ctx, owner, port);
            if (type.Contains("Vector1") || type.Contains("Boolean")) return Cast(value, 1);
            if (type.Contains("Vector2") || type.Contains("UVMaterialSlot")) return Cast(value, 2);
            if (type.Contains("Vector3") || type.Contains("ColorRGBMaterialSlot") || type.Contains("NormalMaterialSlot") ||
                type.Contains("PositionMaterialSlot") && !type.Contains("ScreenPosition")) return Cast(value, 3);
            if (type.Contains("Vector4") || type.Contains("ColorRGBA")) return Cast(value, 4);
            return value;
        }
    }
}
#endif
