package com.kltyton.lumenfx.effect.asset.unreal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Pure Java binary parser for Unreal Engine 4–5.9 {@code .uasset} + optional {@code .uexp} packages.
 * Decodes {@code FPackageFileSummary}, {@code NameMap}, {@code ImportMap}, and {@code ExportMap},
 * and exposes each export's serialized payload slice for {@link UAssetPropertyReader}.
 */
public final class UAssetPackage {
    /** Standard little-endian Unreal package file tag ({@code PACKAGE_FILE_TAG}). */
    public static final int PACKAGE_FILE_TAG = 0x9E2A83C1;
    public static final int PKG_UNVERSIONED_PROPERTIES = 0x00002000;
    public static final int PKG_FILTER_EDITOR_ONLY = 0x80000000;

    public enum PropertyFormat {
        LEGACY,
        LEGACY_WITH_EXTENSIONS,
        COMPLETE_TYPE,
        UNVERSIONED
    }

    public record Summary(
            int legacyFileVersion,
            int fileVersionUE4,
            int fileVersionUE5,
            int totalHeaderSize,
            String folderName,
            int packageFlags,
            int nameCount,
            int nameOffset,
            int exportCount,
            int exportOffset,
            int importCount,
            int importOffset
    ) {
        public PropertyFormat propertyFormat() {
            if ((packageFlags & PKG_UNVERSIONED_PROPERTIES) != 0) return PropertyFormat.UNVERSIONED;
            if (fileVersionUE5 >= 1012) return PropertyFormat.COMPLETE_TYPE;
            if (fileVersionUE5 == 1011) return PropertyFormat.LEGACY_WITH_EXTENSIONS;
            return PropertyFormat.LEGACY;
        }
    }

    public record ImportEntry(
            int index,
            String classPackage,
            String className,
            int outerIndex,
            String objectName
    ) { }

    public record ExportEntry(
            int index,
            int classIndex,
            int superIndex,
            int templateIndex,
            int outerIndex,
            String objectName,
            int objectFlags,
            long serialSize,
            long serialOffset
    ) { }

    private final List<String> softObjectPaths;
    private final Map<UUID, Integer> customVersions;
    private final Summary summary;
    private final List<String> nameMap;
    private final List<ImportEntry> imports;
    private final List<ExportEntry> exports;
    private final byte[] combinedData;

    private UAssetPackage(Summary summary, List<String> nameMap, List<ImportEntry> imports,
                          List<ExportEntry> exports, byte[] combinedData, Map<UUID, Integer> customVersions,
                          List<String> softObjectPaths) {
        this.softObjectPaths = List.copyOf(softObjectPaths);
        this.customVersions = Map.copyOf(customVersions);
        this.summary = summary;
        this.nameMap = List.copyOf(nameMap);
        this.imports = List.copyOf(imports);
        this.exports = List.copyOf(exports);
        this.combinedData = combinedData;
    }

    public static UAssetPackage parse(byte[] uassetBytes) {
        return parse(uassetBytes, null);
    }

    /**
     * Parses a {@code .uasset} file and optional paired {@code .uexp} export payload file.
     * Supports both single-file editor packages and split cooked {@code .uasset} + {@code .uexp} pairs.
     */
    public static UAssetPackage parse(byte[] uassetBytes, byte @Nullable [] uexpBytes) {
        if (uassetBytes == null || uassetBytes.length < 32) {
            throw new IllegalArgumentException("UAsset buffer is too small");
        }
        byte[] combined;
        if (uexpBytes != null && uexpBytes.length > 0) {
            combined = new byte[Math.addExact(uassetBytes.length, uexpBytes.length)];
            System.arraycopy(uassetBytes, 0, combined, 0, uassetBytes.length);
            System.arraycopy(uexpBytes, 0, combined, uassetBytes.length, uexpBytes.length);
        } else {
            combined = uassetBytes;
        }

        UAssetBinaryReader reader = new UAssetBinaryReader(combined);
        int tag = reader.readInt32();
        if (tag != PACKAGE_FILE_TAG) {
            throw new IllegalArgumentException(String.format("Invalid UAsset magic tag: 0x%08X (expected 0x%08X)", tag, PACKAGE_FILE_TAG));
        }

        int legacyFileVersion = reader.readInt32();
        // UE5.9 can store an offset table address in the upper bytes. Some early
        // -9 packages wrote the low byte alone for a zero offset.
        if (legacyFileVersion < 0 || legacyFileVersion == 0xf7) legacyFileVersion |= 0xffffff00;
        if (legacyFileVersion >= 0 || legacyFileVersion < -9) {
            throw new IllegalArgumentException("Unsupported legacyFileVersion: " + legacyFileVersion);
        }
        if (legacyFileVersion != -4) {
            reader.readInt32(); // LegacyUE3Version
        }
        int fileVersionUE4 = reader.readInt32();
        int fileVersionUE5 = legacyFileVersion <= -8 ? reader.readInt32() : 0;
        reader.readInt32(); // FileVersionLicenseeUE
        // UE5.9 ObjectVersion.h and PackageFileSummary.cpp. An unversioned
        // package needs its producing build's object versions, never a guess.
        if (fileVersionUE4 < 214 || fileVersionUE4 > 522
                || (fileVersionUE5 != 0 && (fileVersionUE5 < 1000 || fileVersionUE5 > 1018))) {
            throw new IllegalArgumentException("Unsupported or missing Unreal package version: "
                    + fileVersionUE4 + "/" + fileVersionUE5);
        }

        int totalHeaderSize;
        if (fileVersionUE5 >= 1016) {
            // PACKAGE_SAVED_HASH moves TotalHeaderSize ahead of the custom version container.
            reader.skip(20);
            totalHeaderSize = reader.readInt32();
        } else {
            totalHeaderSize = 0;
        }

        Map<UUID, Integer> customVersions = legacyFileVersion <= -2
                ? readCustomVersions(reader, legacyFileVersion) : Map.of();

        if (fileVersionUE5 < 1016) totalHeaderSize = reader.readInt32();
        String folderName = reader.readFString();
        int packageFlags = reader.readInt32();
        int nameCount = reader.readInt32();
        int nameOffset = reader.readInt32();

        int softPathCount = fileVersionUE5 >= 1008 ? reader.readInt32() : 0;
        int softPathOffset = fileVersionUE5 >= 1008 ? reader.readInt32() : 0;
        // VER_UE4_ADDED_PACKAGE_SUMMARY_LOCALIZATION_ID, editor only
        if ((packageFlags & PKG_FILTER_EDITOR_ONLY) == 0 && fileVersionUE4 >= 516) {
            reader.readFString();
        }
        // GatherableTextDataCount / Offset
        if (fileVersionUE4 >= 459) {
            reader.readInt32();
            reader.readInt32();
        }

        int exportCount = reader.readInt32();
        int exportOffset = reader.readInt32();
        int importCount = reader.readInt32();
        int importOffset = reader.readInt32();

        Summary summary = new Summary(
                legacyFileVersion, fileVersionUE4, fileVersionUE5, totalHeaderSize,
                folderName, packageFlags, nameCount, nameOffset,
                exportCount, exportOffset, importCount, importOffset
        );

        List<String> nameMap = readNameMap(reader, summary);
        if (softPathCount < 0 || softPathCount > 1_000_000) {
            throw new IllegalArgumentException("Invalid soft object path count: " + softPathCount);
        }
        List<String> softObjectPaths = new ArrayList<>(softPathCount);
        if (softPathCount > 0) {
            reader.seek(softPathOffset);
            for (int i = 0; i < softPathCount; i++) {
                softObjectPaths.add(readInlinePath(reader, nameMap, summary));
            }
        }
        List<ImportEntry> imports = readImportMap(reader, nameMap, summary);
        List<ExportEntry> exports = readExportMap(reader, nameMap, summary);

        return new UAssetPackage(summary, nameMap, imports, exports, combined, customVersions, softObjectPaths);
    }

    private static Map<UUID, Integer> readCustomVersions(UAssetBinaryReader reader, int legacy) {
        int count = reader.readInt32();
        if (count < 0 || count > 4096) {
            throw new IllegalArgumentException("Invalid custom version count: " + count);
        }
        Map<UUID, Integer> versions = new HashMap<>();
        for (int i = 0; i < count; i++) {
            UUID key = legacy == -2 ? new UUID(0, reader.readUInt32()) : reader.readGuid();
            versions.put(key, reader.readInt32());
            if (legacy <= -3 && legacy >= -5) reader.readFString(); // FriendlyName
        }
        return versions;
    }

    private static List<String> readNameMap(UAssetBinaryReader reader, Summary summary) {
        int count = summary.nameCount();
        int offset = summary.nameOffset();
        if (count < 0 || count > 1_000_000) {
            throw new IllegalArgumentException("Invalid NameMap count: " + count);
        }
        List<String> names = new ArrayList<>(count);
        if (count == 0) return names;
        reader.seek(offset);
        for (int i = 0; i < count; i++) {
            names.add(reader.readFString());
            // NonCasePreservingHash (uint16) + CasePreservingHash (uint16)
            if (summary.fileVersionUE4() >= 504) reader.skip(4);
        }
        return names;
    }

    private static List<ImportEntry> readImportMap(UAssetBinaryReader reader, List<String> nameMap, Summary summary) {
        int count = summary.importCount();
        if (count < 0 || count > 500_000) {
            throw new IllegalArgumentException("Invalid ImportMap count: " + count);
        }
        List<ImportEntry> list = new ArrayList<>(count);
        if (count == 0) return list;
        reader.seek(summary.importOffset());
        // VER_UE4_NON_OUTER_PACKAGE_IMPORT added PackageName to editor imports. Cooked
        // packages normally omit it. Later serializers may retain the full editor-width table.
        boolean optional = summary.fileVersionUE5() >= 1003;
        int fullWidth = 28 + 8 + (optional ? 4 : 0);
        boolean fullTable = summary.fileVersionUE5() != 0
                && (long) summary.exportOffset() - summary.importOffset() == (long) count * fullWidth;
        boolean packageName = summary.fileVersionUE4() >= 520
                && ((summary.packageFlags() & PKG_FILTER_EDITOR_ONLY) == 0 || fullTable);
        for (int i = 0; i < count; i++) {
            String classPackage = reader.readFName(nameMap);
            String className = reader.readFName(nameMap);
            int outerIndex = reader.readInt32();
            String objectName = reader.readFName(nameMap);
            if (packageName) reader.readFName(nameMap);
            if (optional) reader.readBool32(); // VER_UE5_OPTIONAL_RESOURCES
            list.add(new ImportEntry(i, classPackage, className, outerIndex, objectName));
        }
        return list;
    }

    private static List<ExportEntry> readExportMap(UAssetBinaryReader reader, List<String> nameMap,
                                                   Summary summary) {
        int count = summary.exportCount();
        int offset = summary.exportOffset();
        int ue4Version = summary.fileVersionUE4();
        int ue5Version = summary.fileVersionUE5();
        if (count < 0 || count > 500_000) {
            throw new IllegalArgumentException("Invalid ExportMap count: " + count);
        }
        List<ExportEntry> list = new ArrayList<>(count);
        if (count == 0) return list;
        reader.seek(offset);
        for (int i = 0; i < count; i++) {
            int classIndex = reader.readInt32();
            int superIndex = reader.readInt32();
            int templateIndex = ue4Version >= 508 ? reader.readInt32() : 0;
            int outerIndex = reader.readInt32();
            String objectName = reader.readFName(nameMap);
            int objectFlags = reader.readInt32();
            long serialSize = ue4Version >= 511 ? reader.readInt64() : reader.readInt32();
            long serialOffset = ue4Version >= 511 ? reader.readInt64() : reader.readInt32();
            reader.skip(4); // bForcedExport
            reader.skip(4); // bNotForClient
            reader.skip(4); // bNotForServer
            if (ue5Version < 1005) {
                reader.skip(16); // PackageGuid (removed in UE5.1)
            }
            if (ue5Version >= 1006) {
                reader.skip(4); // bIsInheritedInstance
            }
            reader.skip(4); // PackageFlags
            if (ue4Version >= 365) reader.skip(4); // bNotAlwaysLoadedForEditorGame
            if (ue4Version >= 485) reader.skip(4); // bIsAsset
            if (ue5Version >= 1003) {
                reader.skip(4); // bGeneratePublicHash
            }
            // Dependency preload indices (FirstExportDependency + 4 counts = 20 bytes)
            if (ue4Version >= 507) reader.skip(20);
            if (ue5Version >= 1010 && summary.propertyFormat() != PropertyFormat.UNVERSIONED) {
                reader.skip(16); // ScriptSerializationStartOffset + ScriptSerializationEndOffset
            }

            list.add(new ExportEntry(i, classIndex, superIndex, templateIndex, outerIndex,
                    objectName, objectFlags, serialSize, serialOffset));
        }
        return list;
    }

    String readSoftObjectPath(UAssetBinaryReader reader) {
        if (softObjectPaths.isEmpty()) return readInlinePath(reader, nameMap, summary);
        int index = reader.readInt32();
        if (index < 0 || index >= softObjectPaths.size()) {
            throw new IllegalArgumentException("Invalid soft object path index: " + index);
        }
        return softObjectPaths.get(index);
    }

    private static String readInlinePath(UAssetBinaryReader reader, List<String> names, Summary summary) {
        if (summary.fileVersionUE4() < 514) return reader.readFString();
        String asset = reader.readFName(names);
        if (summary.fileVersionUE5() >= 1007) {
            String object = reader.readFName(names);
            if (!"None".equals(object)) asset += "." + object;
        }
        String subPath = reader.readFString();
        return subPath.isEmpty() ? asset : asset + ":" + subPath;
    }

    public int customVersion(UUID id) { return customVersions.getOrDefault(id, -1); }
    public Summary summary() { return summary; }
    public List<String> nameMap() { return nameMap; }
    public List<ImportEntry> imports() { return imports; }
    public List<ExportEntry> exports() { return exports; }

    public String resolveObjectName(int packageIndex) {
        if (packageIndex == 0) return "None";
        if (packageIndex < 0) {
            int idx = -packageIndex - 1;
            return idx >= 0 && idx < imports.size() ? imports.get(idx).objectName() : "Import#" + idx;
        }
        int idx = packageIndex - 1;
        return idx >= 0 && idx < exports.size() ? exports.get(idx).objectName() : "Export#" + idx;
    }

    public String resolveClassName(ExportEntry export) {
        return resolveObjectName(export.classIndex());
    }

    public String resolveObjectPath(int packageIndex) {
        if (packageIndex == 0) return "";
        StringBuilder sb = new StringBuilder();
        int cur = packageIndex;
        int guard = 0;
        List<String> segments = new ArrayList<>();
        while (cur != 0 && guard++ < 16) {
            if (cur < 0) {
                int idx = -cur - 1;
                if (idx < 0 || idx >= imports.size()) break;
                ImportEntry imp = imports.get(idx);
                segments.add(imp.objectName());
                cur = imp.outerIndex();
            } else {
                int idx = cur - 1;
                if (idx < 0 || idx >= exports.size()) break;
                ExportEntry exp = exports.get(idx);
                segments.add(exp.objectName());
                cur = exp.outerIndex();
            }
        }
        for (int i = segments.size() - 1; i >= 0; i--) {
            String seg = segments.get(i);
            if (sb.length() > 0 && !seg.startsWith("/")) sb.append('.');
            sb.append(seg);
        }
        return sb.toString();
    }

    public byte @Nullable [] sliceExportPayload(ExportEntry export) {
        long start = export.serialOffset();
        long size = export.serialSize();
        if (start < 0 || size <= 0 || size > combinedData.length - start) {
            return null;
        }
        byte[] out = new byte[(int) size];
        System.arraycopy(combinedData, (int) start, out, 0, (int) size);
        return out;
    }
}
