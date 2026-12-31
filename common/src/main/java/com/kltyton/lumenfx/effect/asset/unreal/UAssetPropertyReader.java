package com.kltyton.lumenfx.effect.asset.unreal;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetPackage.PropertyFormat;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Decodes Unreal Engine 4–5.9 tagged {@code UProperty} streams from export payloads into {@link JsonObject}.
 * Supports Legacy (UE4–5.3), LegacyWithExtensions (UE5.4), and CompleteType (UE5.5–5.9) property tag encodings.
 */
public final class UAssetPropertyReader {
    private static final int MAX_RECURSION = 32;
    private static final UUID CORE_VERSION = UUID.fromString("375ec13c-06e4-48fb-b500-84f0262a717e");
    private static final UUID FRAMEWORK_VERSION = UUID.fromString("cffc743f-43b0-4480-9391-14df171d2073");

    private record PropertyTypeName(String name, PropertyTypeName[] parameters) {
        @Nullable PropertyTypeName param(int idx) {
            return idx >= 0 && idx < parameters.length ? parameters[idx] : null;
        }
    }

    private final UAssetPackage pkg;
    private final UAssetBinaryReader reader;
    private final List<String> names;
    private final PropertyFormat format;
    private final int ue4;

    private UAssetPropertyReader(UAssetPackage pkg, byte[] payload, PropertyFormat format) {
        this.pkg = pkg;
        this.reader = new UAssetBinaryReader(payload);
        this.names = pkg.nameMap();
        this.format = format;
        this.ue4 = pkg.summary().fileVersionUE4();
    }

    public static JsonObject readExportProperties(UAssetPackage pkg, UAssetPackage.ExportEntry export) {
        return readExportProperties(pkg, export, null);
    }

    static JsonObject readExportProperties(UAssetPackage pkg, UAssetPackage.ExportEntry export,
                                           @Nullable List<String> diagnostics) {
        PropertyFormat fmt = pkg.summary().propertyFormat();
        if (fmt == PropertyFormat.UNVERSIONED) {
            return new JsonObject();
        }
        byte[] payload = pkg.sliceExportPayload(export);
        if (payload == null || payload.length < 8) {
            return new JsonObject();
        }
        try {
            UAssetPropertyReader decoder = new UAssetPropertyReader(pkg, payload, fmt);
            return decoder.readObject();
        } catch (IllegalArgumentException ex) {
            if (diagnostics != null) {
                diagnostics.add("Unable to read tagged fields of " + pkg.resolveObjectPath(export.index() + 1)
                        + " (" + pkg.resolveClassName(export) + "): " + ex.getMessage());
            }
            return new JsonObject();
        }
    }

    private JsonObject readObject() {
        if (format != PropertyFormat.LEGACY && reader.remaining() >= 1) {
            int pos = reader.position();
            int control = reader.readUInt8();
            if ((control & ~0x02) == 0) {
                if ((control & 0x02) != 0 && reader.remaining() >= 1) {
                    reader.readUInt8(); // EOverriddenPropertyOperation
                }
            } else {
                // Fall back to starting directly at the first property tag if no serialization control byte is present.
                reader.seek(pos);
            }
        }
        return readPropertyList(reader.limit(), 0);
    }

    private JsonObject readPropertyList(int limit, int depth) {
        JsonObject out = new JsonObject();
        if (depth > MAX_RECURSION) throw new IllegalArgumentException("Nested property limit exceeded");
        while (reader.position() + 8 <= limit) {
            String propName = reader.readFName(names);
            if ("None".equals(propName)) {
                return out;
            }
            PropertyTypeName completeType = format == PropertyFormat.COMPLETE_TYPE ? readTypeName(0) : null;
            String propType = completeType != null ? completeType.name() : reader.readFName(names);
            int size = reader.readInt32();
            if (size < 0) {
                throw new IllegalArgumentException("Negative UProperty size for " + propName);
            }

            String structName = null;
            String innerType = null;
            String keyType = null;
            String valueType = null;
            int arrayIndex = 0;
            boolean boolVal = false;
            int flags = 0;

            if (completeType != null) {
                flags = reader.readUInt8();
                if ((flags & 0x01) != 0) arrayIndex = reader.readInt32();
                if ((flags & 0x02) != 0) reader.skip(16); // PropertyGuid
                if ((flags & 0x04) != 0) skipPropertyExtensions();
                boolVal = (flags & 0x10) != 0;
                if ("StructProperty".equals(propType) && completeType.param(0) != null) {
                    structName = completeType.param(0).name();
                } else if (("ArrayProperty".equals(propType) || "SetProperty".equals(propType)) && completeType.param(0) != null) {
                    innerType = completeType.param(0).name();
                } else if ("MapProperty".equals(propType)) {
                    if (completeType.param(0) != null) keyType = completeType.param(0).name();
                    if (completeType.param(1) != null) valueType = completeType.param(1).name();
                }
            } else {
                arrayIndex = reader.readInt32();
                switch (propType) {
                    case "StructProperty" -> {
                        structName = reader.readFName(names);
                        if (ue4 >= 441) reader.skip(16); // StructGuid
                    }
                    case "BoolProperty" -> boolVal = reader.readUInt8() != 0;
                    case "ByteProperty", "EnumProperty" -> reader.readFName(names); // enumName
                    case "ArrayProperty" -> innerType = ue4 >= 282 ? reader.readFName(names) : legacyArrayType(propName);
                    case "SetProperty" -> {
                        if (ue4 >= 509) innerType = reader.readFName(names);
                    }
                    case "MapProperty" -> {
                        if (ue4 >= 509) {
                            keyType = reader.readFName(names);
                            valueType = reader.readFName(names);
                        }
                    }
                    default -> { }
                }
                if (ue4 >= 503 && reader.readUInt8() != 0) {
                    reader.skip(16); // PropertyGuid
                }
                if (format == PropertyFormat.LEGACY_WITH_EXTENSIONS) {
                    skipPropertyExtensions();
                }
            }

            if (arrayIndex < 0 || arrayIndex > 65_535) throw new IllegalArgumentException("Invalid property index: " + arrayIndex);
            int payloadStart = reader.position();
            int nextPos = payloadStart + size;
            if (size > limit - payloadStart) {
                throw new IllegalArgumentException("Property " + propName + " exceeds limit (" + nextPos + " > " + limit + ")");
            }
            if ((flags & 0x20) != 0) {
                reader.seek(nextPos);
                continue;
            }

            JsonElement value = readValue(propType, size, boolVal, structName, innerType, keyType, valueType, completeType, depth + 1);
            reader.seek(nextPos);

            if (arrayIndex == 0 && !out.has(propName)) {
                out.add(propName, value);
            } else {
                JsonArray arr;
                if (out.has(propName) && out.get(propName).isJsonArray()) {
                    arr = out.getAsJsonArray(propName);
                } else {
                    arr = new JsonArray();
                    if (out.has(propName)) arr.add(out.get(propName));
                    out.add(propName, arr);
                }
                while (arr.size() <= arrayIndex) arr.add(JsonNull.INSTANCE);
                arr.set(arrayIndex, value);
            }
        }
        return out;
    }

    private JsonElement readValue(String type, int size, boolean boolVal, @Nullable String structName,
                                  @Nullable String innerType, @Nullable String keyType, @Nullable String valueType,
                                  @Nullable PropertyTypeName completeType, int depth) {
        return switch (type) {
            case "BoolProperty" -> new JsonPrimitive(boolVal);
            case "Int8Property" -> new JsonPrimitive(reader.readInt8());
            case "ByteProperty" -> size == 1 ? new JsonPrimitive(reader.readUInt8())
                    : size == 8 ? new JsonPrimitive(reader.readFName(names))
                    : new JsonPrimitive(Base64.getEncoder().encodeToString(reader.readBytes(size)));
            case "Int16Property" -> new JsonPrimitive(reader.readInt16());
            case "UInt16Property" -> new JsonPrimitive(reader.readUInt16());
            case "IntProperty" -> new JsonPrimitive(reader.readInt32());
            case "UInt32Property" -> new JsonPrimitive(reader.readUInt32());
            case "Int64Property", "UInt64Property" -> new JsonPrimitive(reader.readInt64());
            case "FloatProperty" -> new JsonPrimitive(reader.readFloat());
            case "DoubleProperty" -> new JsonPrimitive(reader.readDouble());
            case "StrProperty" -> new JsonPrimitive(reader.readFString());
            case "NameProperty", "EnumProperty" -> size == 8
                    ? new JsonPrimitive(reader.readFName(names))
                    : (size == 1 ? new JsonPrimitive(reader.readUInt8()) : new JsonPrimitive(reader.readInt32()));
            case "ObjectProperty", "WeakObjectProperty", "LazyObjectProperty" -> {
                int idx = reader.readInt32();
                JsonObject ref = new JsonObject();
                ref.addProperty("index", idx);
                ref.addProperty("path", pkg.resolveObjectPath(idx));
                ref.addProperty("name", pkg.resolveObjectName(idx));
                yield ref;
            }
            case "SoftObjectProperty", "SoftClassProperty", "AssetObjectProperty", "AssetClassProperty" ->
                    new JsonPrimitive(pkg.readSoftObjectPath(reader));
            case "StructProperty" -> readStruct(structName, size, depth);
            case "ArrayProperty", "SetProperty" -> readArray(innerType, size, completeType, depth);
            case "MapProperty" -> readMap(keyType, valueType, size, depth);
            case "TextProperty" -> readTextProperty(size);
            default -> new JsonPrimitive(Base64.getEncoder().encodeToString(reader.readBytes(size)));
        };
    }

    private JsonElement readStruct(@Nullable String structName, int size, int depth) {
        if (structName == null) {
            return new JsonPrimitive(Base64.getEncoder().encodeToString(reader.readBytes(size)));
        }
        if (isNiagaraVariable(structName)) {
            return readNiagaraVariable(structName, reader.position() + size, depth);
        }
        return switch (structName) {
            case "SoftObjectPath", "SoftClassPath", "StringAssetReference", "StringClassReference" ->
                    new JsonPrimitive(pkg.readSoftObjectPath(reader));
            case "ExpressionInput", "MaterialAttributesInput", "ColorMaterialInput", "ScalarMaterialInput",
                    "ShadingModelMaterialInput", "SubstrateMaterialInput", "VectorMaterialInput", "Vector2MaterialInput" ->
                    pkg.customVersion(CORE_VERSION) >= 1 ? readMaterialInput(structName, size, depth)
                            : readPropertyList(reader.position() + size, depth + 1);
            case "IntVector2", "IntPoint" -> {
                JsonObject point = new JsonObject();
                point.addProperty("X", reader.readInt32());
                point.addProperty("Y", reader.readInt32());
                yield point;
            }
            case "Vector", "Vector3f", "Vector3d" -> {
                JsonObject v = new JsonObject();
                if (size == 24) {
                    v.addProperty("X", reader.readDouble());
                    v.addProperty("Y", reader.readDouble());
                    v.addProperty("Z", reader.readDouble());
                } else if (size == 12) {
                    v.addProperty("X", reader.readFloat());
                    v.addProperty("Y", reader.readFloat());
                    v.addProperty("Z", reader.readFloat());
                } else {
                    yield new JsonPrimitive(Base64.getEncoder().encodeToString(reader.readBytes(size)));
                }
                yield v;
            }
            case "Vector2D", "Vector2f", "Vector2d" -> {
                JsonObject v = new JsonObject();
                if (size == 16) {
                    v.addProperty("X", reader.readDouble());
                    v.addProperty("Y", reader.readDouble());
                } else if (size == 8) {
                    v.addProperty("X", reader.readFloat());
                    v.addProperty("Y", reader.readFloat());
                } else {
                    yield new JsonPrimitive(Base64.getEncoder().encodeToString(reader.readBytes(size)));
                }
                yield v;
            }
            case "Vector4", "Vector4f", "Vector4d", "Quat", "Quat4f", "Quat4d" -> {
                JsonObject v = new JsonObject();
                if (size == 32) {
                    v.addProperty("X", reader.readDouble());
                    v.addProperty("Y", reader.readDouble());
                    v.addProperty("Z", reader.readDouble());
                    v.addProperty("W", reader.readDouble());
                } else if (size == 16) {
                    v.addProperty("X", reader.readFloat());
                    v.addProperty("Y", reader.readFloat());
                    v.addProperty("Z", reader.readFloat());
                    v.addProperty("W", reader.readFloat());
                } else {
                    yield new JsonPrimitive(Base64.getEncoder().encodeToString(reader.readBytes(size)));
                }
                yield v;
            }
            case "LinearColor" -> {
                JsonObject c = new JsonObject();
                c.addProperty("R", reader.readFloat());
                c.addProperty("G", reader.readFloat());
                c.addProperty("B", reader.readFloat());
                c.addProperty("A", reader.readFloat());
                yield c;
            }
            case "Color" -> {
                int b = reader.readUInt8();
                int g = reader.readUInt8();
                int r = reader.readUInt8();
                int a = reader.readUInt8();
                JsonObject c = new JsonObject();
                c.addProperty("R", r / 255.0f);
                c.addProperty("G", g / 255.0f);
                c.addProperty("B", b / 255.0f);
                c.addProperty("A", a / 255.0f);
                yield c;
            }
            case "Rotator", "Rotator3f", "Rotator3d" -> {
                JsonObject r = new JsonObject();
                if (size == 24) {
                    r.addProperty("Pitch", reader.readDouble());
                    r.addProperty("Yaw", reader.readDouble());
                    r.addProperty("Roll", reader.readDouble());
                } else if (size == 12) {
                    r.addProperty("Pitch", reader.readFloat());
                    r.addProperty("Yaw", reader.readFloat());
                    r.addProperty("Roll", reader.readFloat());
                } else {
                    yield new JsonPrimitive(Base64.getEncoder().encodeToString(reader.readBytes(size)));
                }
                yield r;
            }
            case "Guid" -> new JsonPrimitive(reader.readGuid().toString());
            case "Box", "Box3f", "Box3d" -> {
                JsonObject b = new JsonObject();
                if (size == 49) {
                    b.add("Min", readVec3d());
                    b.add("Max", readVec3d());
                    b.addProperty("IsValid", reader.readUInt8() != 0);
                } else if (size == 25) {
                    b.add("Min", readVec3f());
                    b.add("Max", readVec3f());
                    b.addProperty("IsValid", reader.readUInt8() != 0);
                } else {
                    yield new JsonPrimitive(Base64.getEncoder().encodeToString(reader.readBytes(size)));
                }
                yield b;
            }
            case "RichCurveKey" -> {
                JsonObject k = new JsonObject();
                int interp = reader.readUInt8();
                int tangentMode = reader.readUInt8();
                int tangentWeightMode = reader.readUInt8();
                float time = reader.readFloat();
                float val = reader.readFloat();
                float arrive = reader.readFloat();
                float arriveWeight = reader.readFloat();
                float leave = reader.readFloat();
                float leaveWeight = reader.readFloat();
                k.addProperty("InterpMode", interp);
                k.addProperty("TangentMode", tangentMode);
                k.addProperty("TangentWeightMode", tangentWeightMode);
                k.addProperty("Time", time);
                k.addProperty("Value", val);
                k.addProperty("ArriveTangent", arrive);
                k.addProperty("ArriveTangentWeight", arriveWeight);
                k.addProperty("LeaveTangent", leave);
                k.addProperty("LeaveTangentWeight", leaveWeight);
                yield k;
            }
            default -> readPropertyList(reader.position() + size, depth + 1);
        };
    }

    // MaterialShared.cpp switched material inputs from tagged structs to native
    // fields. Pin names subsequently changed from an FString to an FName.
    private JsonObject readMaterialInput(String kind, int size, int depth) {
        int end = reader.position() + size;
        JsonObject input = new JsonObject();
        input.add("Expression", readValue("ObjectProperty", 4, false, null, null, null, null, null, depth + 1));
        input.addProperty("OutputIndex", reader.readInt32());
        input.addProperty("InputName", pkg.customVersion(FRAMEWORK_VERSION) >= 31
                ? reader.readFName(names) : reader.readFString());
        for (String mask : List.of("Mask", "MaskR", "MaskG", "MaskB", "MaskA")) {
            input.addProperty(mask, reader.readInt32());
        }
        if (!"ExpressionInput".equals(kind) && !"MaterialAttributesInput".equals(kind)) {
            input.addProperty("UseConstant", reader.readBool32());
            int bytes = end - reader.position();
            JsonElement constant = switch (kind) {
                case "ScalarMaterialInput" -> new JsonPrimitive(reader.readFloat());
                case "ColorMaterialInput" -> readStruct(bytes == 4 ? "Color" : "LinearColor", bytes, depth + 1);
                case "VectorMaterialInput" -> readStruct("Vector3f", bytes, depth + 1);
                case "Vector2MaterialInput" -> readStruct("Vector2f", bytes, depth + 1);
                default -> new JsonPrimitive(reader.readUInt32());
            };
            input.add("Constant", constant);
        }
        if (reader.position() > end) throw new IllegalArgumentException("Material input exceeds its property");
        return input;
    }

    private static boolean isNiagaraVariable(@Nullable String name) {
        return "NiagaraVariableBase".equals(name)
                || "NiagaraVariable".equals(name) || "NiagaraVariableWithOffset".equals(name);
    }

    // The native serializer prefixes the tagged type definition with an FName.
    // Array elements have variable lengths, delimited by the type's None tag and optional tail.
    private JsonObject readNiagaraVariable(@Nullable String kind, int end, int depth) {
        JsonObject variable = new JsonObject();
        variable.addProperty("Name", reader.readFName(names));
        variable.add("TypeDef", readPropertyList(end, depth + 1));
        if ("NiagaraVariableWithOffset".equals(kind)) {
            variable.addProperty("Offset", reader.readInt32());
        } else if ("NiagaraVariable".equals(kind)) {
            int size = reader.readInt32();
            if (size < 0 || size > end - reader.position()) {
                throw new IllegalArgumentException("Invalid Niagara variable data size: " + size);
            }
            variable.addProperty("VarData", Base64.getEncoder().encodeToString(reader.readBytes(size)));
        }
        if (reader.position() > end) throw new IllegalArgumentException("Niagara variable exceeds its container");
        return variable;
    }

    // Before VAR_UE4_ARRAY_PROPERTY_INNER_TAGS the class schema, not the tag,
    // identifies an array's elements. Only infer fields used by the supported asset types.
    private static @Nullable String legacyArrayType(String name) {
        return switch (name) {
            case "Emitters", "LODLevels", "Modules", "Expressions", "Materials" -> "ObjectProperty";
            case "ScalarParameterValues", "VectorParameterValues", "TextureParameterValues",
                    "BurstList", "Points" -> "StructProperty";
            case "Table" -> "FloatProperty";
            default -> null;
        };
    }

    private JsonArray readArray(@Nullable String innerType, int size, @Nullable PropertyTypeName completeType, int depth) {
        JsonArray arr = new JsonArray();
        int end = reader.position() + size;
        if (size < 4) return arr;
        int count = reader.readInt32();
        if (count < 0 || count > 262_144) return arr;
        if ("ByteProperty".equals(innerType)) {
            int toRead = Math.min(count, end - reader.position());
            byte[] raw = reader.readBytes(toRead);
            // Compact base64 representation for raw byte arrays (such as VectorVM bytecode)
            JsonObject blob = new JsonObject();
            blob.addProperty("byte_length", raw.length);
            blob.addProperty("base64", Base64.getEncoder().encodeToString(raw));
            arr.add(blob);
            return arr;
        }
        if ("StructProperty".equals(innerType)) {
            String elemStructName = null;
            int structSize = 0;
            if (format == PropertyFormat.COMPLETE_TYPE) {
                PropertyTypeName inner = completeType != null ? completeType.param(0) : null;
                if (inner != null && inner.param(0) != null) elemStructName = inner.param(0).name();
                structSize = count > 0 ? Math.max(0, (end - reader.position()) / count) : 0;
            } else if (ue4 >= 500 && reader.position() + 8 <= end) {
                // Legacy StructProperty array inner tag header
                reader.readFName(names); // propName
                reader.readFName(names); // "StructProperty"
                int totalStructBytes = reader.readInt32();
                reader.readInt32(); // arrayIndex
                elemStructName = reader.readFName(names);
                reader.skip(16); // StructGuid
                if (ue4 >= 503 && reader.readUInt8() != 0) reader.skip(16);
                if (format == PropertyFormat.LEGACY_WITH_EXTENSIONS) skipPropertyExtensions();
                structSize = count > 0 ? totalStructBytes / count : 0;
            }
            for (int i = 0; i < count && reader.position() < end; i++) {
                int remaining = end - reader.position();
                if ("SoftObjectPath".equals(elemStructName) || "SoftClassPath".equals(elemStructName)) {
                    arr.add(pkg.readSoftObjectPath(reader));
                } else if (isNiagaraVariable(elemStructName)) {
                    arr.add(readNiagaraVariable(elemStructName, end, depth + 1));
                } else if (isFixedSizeStruct(elemStructName)) {
                    int elemLen = Math.min(structSize > 0 ? structSize : remaining, remaining);
                    int elemEnd = reader.position() + elemLen;
                    arr.add(readStruct(elemStructName, elemLen, depth + 1));
                    reader.seek(elemEnd);
                } else {
                    arr.add(readPropertyList(end, depth + 1));
                }
            }
            return arr;
        }
        for (int i = 0; i < count && reader.position() < end; i++) {
            switch (innerType == null ? "" : innerType) {
                case "IntProperty" -> arr.add(reader.readInt32());
                case "FloatProperty" -> arr.add(reader.readFloat());
                case "DoubleProperty" -> arr.add(reader.readDouble());
                case "BoolProperty" -> arr.add(reader.readUInt8() != 0);
                case "StrProperty" -> arr.add(reader.readFString());
                case "NameProperty", "EnumProperty" -> arr.add(reader.readFName(names));
                case "SoftObjectProperty", "SoftClassProperty" -> arr.add(pkg.readSoftObjectPath(reader));
                case "ObjectProperty" -> {
                    int idx = reader.readInt32();
                    JsonObject ref = new JsonObject();
                    ref.addProperty("index", idx);
                    ref.addProperty("path", pkg.resolveObjectPath(idx));
                    ref.addProperty("name", pkg.resolveObjectName(idx));
                    arr.add(ref);
                }
                default -> {
                    reader.seek(end);
                    return arr;
                }
            }
        }
        return arr;
    }

    private JsonObject readMap(@Nullable String keyType, @Nullable String valueType, int size, int depth) {
        JsonObject map = new JsonObject();
        int end = reader.position() + size;
        if (size < 8) return map;
        int removedCount = reader.readInt32();
        if (removedCount > 0) return map; // Delta maps skipped safely
        int count = reader.readInt32();
        if (count < 0 || count > 4096) return map;
        for (int i = 0; i < count && reader.position() < end; i++) {
            String key;
            if ("StrProperty".equals(keyType)) key = reader.readFString();
            else if ("NameProperty".equals(keyType)) key = reader.readFName(names);
            else if ("IntProperty".equals(keyType)) key = Integer.toString(reader.readInt32());
            else break;

            if ("FloatProperty".equals(valueType)) map.addProperty(key, reader.readFloat());
            else if ("IntProperty".equals(valueType)) map.addProperty(key, reader.readInt32());
            else if ("StrProperty".equals(valueType)) map.addProperty(key, reader.readFString());
            else if ("NameProperty".equals(valueType)) map.addProperty(key, reader.readFName(names));
            else if ("BoolProperty".equals(valueType)) map.addProperty(key, reader.readUInt8() != 0);
            else break;
        }
        return map;
    }

    private JsonElement readTextProperty(int size) {
        int end = reader.position() + size;
        if (size < 5) return new JsonPrimitive("");
        reader.readInt32(); // Flags
        int historyType = reader.readInt8();
        if (historyType == 0 && reader.position() + 4 <= end) {
            reader.readFString(); // Namespace
            reader.readFString(); // Key
            String source = reader.readFString();
            return new JsonPrimitive(source);
        }
        return new JsonPrimitive("");
    }

    private PropertyTypeName readTypeName(int depth) {
        if (depth > 8) throw new IllegalArgumentException("PropertyTypeName nesting exceeded");
        String name = reader.readFName(names);
        int paramCount = reader.readInt32();
        if (paramCount < 0 || paramCount > 16) {
            throw new IllegalArgumentException("Invalid PropertyTypeName parameter count: " + paramCount);
        }
        PropertyTypeName[] params = new PropertyTypeName[paramCount];
        for (int i = 0; i < paramCount; i++) {
            params[i] = readTypeName(depth + 1);
        }
        return new PropertyTypeName(name, params);
    }

    private void skipPropertyExtensions() {
        int ext = reader.readUInt8();
        if ((ext & 0x02) != 0) reader.readUInt8(); // OverridableInformation
    }

    private JsonObject readVec3f() {
        JsonObject v = new JsonObject();
        v.addProperty("X", reader.readFloat());
        v.addProperty("Y", reader.readFloat());
        v.addProperty("Z", reader.readFloat());
        return v;
    }

    private JsonObject readVec3d() {
        JsonObject v = new JsonObject();
        v.addProperty("X", reader.readDouble());
        v.addProperty("Y", reader.readDouble());
        v.addProperty("Z", reader.readDouble());
        return v;
    }

    private static boolean isFixedSizeStruct(@Nullable String name) {
        if (name == null) return false;
        return switch (name) {
            case "Vector", "Vector3f", "Vector3d", "Vector2D", "Vector2f", "Vector2d",
                 "Vector4", "Vector4f", "Vector4d", "Quat", "Quat4f", "Quat4d",
                 "LinearColor", "Color", "Rotator", "Rotator3f", "Rotator3d",
                 "IntVector2", "IntPoint", "Guid", "Box", "Box3f", "Box3d", "RichCurveKey" -> true;
            default -> false;
        };
    }
}
