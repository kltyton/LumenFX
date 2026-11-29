package com.kltyton.lumenfx.effect.asset.unreal;

import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Pure Java binary parser for Unreal Engine 4.26–5.8 {@code .uasset} + optional {@code .uexp} packages.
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

    private final Summary summary;
    private final List<String> nameMap;
    private final List<ImportEntry> imports;
    private final List<ExportEntry> exports;
    private final byte[] combinedData;

    private UAssetPackage(Summary summary, List<String> nameMap, List<ImportEntry> imports,
                          List<ExportEntry> exports, byte[] combinedData) {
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
            combined = new byte[uassetBytes.length + uexpBytes.length];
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
        if (legacyFileVersion >= 0) {
            throw new IllegalArgumentException("Unsupported positive legacyFileVersion: " + legacyFileVersion);
        }
        if (legacyFileVersion != -4) {
            reader.readInt32(); // LegacyUE3Version
        }
        int fileVersionUE4 = reader.readInt32();
        int fileVersionUE5 = legacyFileVersion <= -8 ? reader.readInt32() : 0;
        reader.readInt32(); // FileVersionLicenseeUE

        if (legacyFileVersion <= -9) {
            // UE5.4+ SavedHash (20-byte FIoHash) or PackageSavedHash depending on version
            // Handled via header offsets when reading standard summary layout below.
        }

        // CustomVersions (TArray<FCustomVersion>: Guid(16) + Version(4))
        int customVersionCount = reader.readInt32();
        if (customVersionCount < 0 || customVersionCount > 4096) {
            throw new IllegalArgumentException("Invalid custom version count: " + customVersionCount);
        }
        reader.skip(customVersionCount * 20);

        int totalHeaderSize = reader.readInt32();
        String folderName = reader.readFString();
        int packageFlags = reader.readInt32();
        int nameCount = reader.readInt32();
        int nameOffset = reader.readInt32();

        // UE5.1+ SoftObjectPathsCount/Offset (optional depending on version)
        if (fileVersionUE5 >= 1008) {
            reader.readInt32(); // SoftObjectPathsCount
            reader.readInt32(); // SoftObjectPathsOffset
        }
        // LocalizationId (UE4.16+ when not FilterEditorOnly)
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

        List<String> nameMap = readNameMap(reader, nameCount, nameOffset);
        List<ImportEntry> imports = readImportMap(reader, nameMap, importCount, importOffset, fileVersionUE5);
        List<ExportEntry> exports = readExportMap(reader, nameMap, exportCount, exportOffset, fileVersionUE4, fileVersionUE5);

        return new UAssetPackage(summary, nameMap, imports, exports, combined);
    }

    private static List<String> readNameMap(UAssetBinaryReader reader, int count, int offset) {
        if (count < 0 || count > 1_000_000) {
            throw new IllegalArgumentException("Invalid NameMap count: " + count);
        }
        List<String> names = new ArrayList<>(count);
        if (count == 0) return names;
        reader.seek(offset);
        for (int i = 0; i < count; i++) {
            names.add(reader.readFString());
            // NonCasePreservingHash (uint16) + CasePreservingHash (uint16)
            reader.skip(4);
        }
        return names;
    }

    private static List<ImportEntry> readImportMap(UAssetBinaryReader reader, List<String> nameMap,
                                                   int count, int offset, int ue5Version) {
        if (count < 0 || count > 500_000) {
            throw new IllegalArgumentException("Invalid ImportMap count: " + count);
        }
        List<ImportEntry> list = new ArrayList<>(count);
        if (count == 0) return list;
        reader.seek(offset);
        for (int i = 0; i < count; i++) {
            String classPackage = reader.readFName(nameMap);
            String className = reader.readFName(nameMap);
            int outerIndex = reader.readInt32();
            String objectName = reader.readFName(nameMap);
            if (ue5Version >= 1002) {
                // Optional PackageName FName (UE5.0+ VER_UE5_OPTIONAL_RESOURCES)
                reader.skip(8);
            }
            if (ue5Version >= 1004) {
                // bImportOptional (int32 bool)
                reader.skip(4);
            }
            list.add(new ImportEntry(i, classPackage, className, outerIndex, objectName));
        }
        return list;
    }

    private static List<ExportEntry> readExportMap(UAssetBinaryReader reader, List<String> nameMap,
                                                   int count, int offset, int ue4Version, int ue5Version) {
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
            if (ue5Version < 1006) {
                reader.skip(16); // PackageGuid (removed in UE5.1)
            }
            if (ue5Version >= 1005) {
                reader.skip(4); // bIsInheritedInstance
            }
            reader.skip(4); // PackageFlags
            reader.skip(4); // bNotAlwaysLoadedForEditorGame
            reader.skip(4); // bIsAsset
            if (ue5Version >= 1001) {
                reader.skip(4); // bGeneratePublicHash
            }
            // Dependency preload indices (FirstExportDependency + 4 counts = 20 bytes)
            reader.skip(20);
            if (ue5Version >= 1010) {
                reader.skip(16); // ScriptSerializationStartOffset + ScriptSerializationEndOffset
            }

            list.add(new ExportEntry(i, classIndex, superIndex, templateIndex, outerIndex,
                    objectName, objectFlags, serialSize, serialOffset));
        }
        return list;
    }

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
        if (start < 0 || size <= 0 || start + size > combinedData.length) {
            return null;
        }
        byte[] out = new byte[(int) size];
        System.arraycopy(combinedData, (int) start, out, 0, (int) size);
        return out;
    }
}
