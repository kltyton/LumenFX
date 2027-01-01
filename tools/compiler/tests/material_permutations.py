"""Offline regressions for compile-material. Inputs use the decoded UAsset property layout."""
import json
import subprocess
import sys
import tempfile
from pathlib import Path


def asset(node_type, inputs):
    def prop(key, value, index=0):
        return {"$type": "UAssetAPI.PropertyTypes.Objects.ObjectPropertyData, UAssetAPI",
                "Name": key, "Value": value, "ArrayIndex": index}

    def node(name, kind, *data):
        return {"ObjectName": name, "ClassIndex": -kind, "OuterIndex": 0 if kind == 1 else 1,
                "Data": list(data)}

    def edge(index):
        return {"expression": index, "output": 0, "mask": 0}

    main = node("Paint", 1, prop("ShadingModel", "MSM_Unlit"), prop("BlendMode", "BLEND_Translucent"),
                prop("EmissiveColor", edge(2)))
    if node_type == "Custom":
        choice = node("Select", 2, prop("IncludeFilePaths", ["/Lab/Tint.ush"]),
                      prop("Code", "return float3(LAB_R,0.375,0.25);"))
    else:
        tagged = ([prop("Inputs", [edge(i) for i in inputs])] if isinstance(inputs, list) else
                  [prop("Inputs", edge(i), index) for index, i in inputs])
        choice = node("Select", 2, prop("Default", edge(3)), *tagged)
    exports = [main, choice] + [node("C" + str(i), 3, prop("R", x))
                                 for i, x in enumerate((0.1875, 0.3125, 0.4375, 0.5625))]
    return {"Imports": [{"ObjectName": s} for s in
                        ("Material", "MaterialExpression" + node_type, "MaterialExpressionConstant")],
            "Exports": exports}


def compile_case(dll, root, name, node_type, inputs, args, expected_error=None):
    (root / "Game/Paint.json").write_text(json.dumps(asset(node_type, inputs)), encoding="utf8")
    target = root / (name + ".json")
    if expected_error:
        target.write_text("keep", encoding="utf8")
    result = subprocess.run(["dotnet", dll, "compile-material", root, "/Game/Paint.Paint", "sprite",
                             target, *args], capture_output=True, encoding="utf8", errors="replace")
    if expected_error:
        assert result.returncode and expected_error in result.stderr, (name, result.stderr)
        assert target.read_text(encoding="utf8") == "keep"
        return
    if result.returncode:
        raise RuntimeError(result.stderr)
    return json.loads(target.read_text(encoding="utf-8-sig"))


def checks(dll, root, only):
    (root / "Game").mkdir(exist_ok=True)
    (root / "Tint.ush").write_text("#define LAB_R 0.8125\n", encoding="utf8")
    (root / "map.json").write_text('{"/Lab":"."}', encoding="utf8")
    sparse = ((3, 5), (0, 4))
    cases = [
        ("skip", "QualitySwitch", sparse, ["--material-quality", "high"], "0.1875"),
        ("epic", "QualitySwitch", sparse, ["--material-quality", "epic"], "0.4375"),
        ("single", "QualitySwitch", ((2, 6),), ["--material-quality", "medium"], "0.5625"),
        ("dense", "FeatureLevelSwitch", [3, 4, 5, 6], ["--material-feature-level", "sm5"], "0.5625"),
        ("mobile", "FeatureLevelSwitch", ((4, 6), (1, 4)), [
            "--material-quality", "low", "--material-feature-level", "sm6",
            "--material-simulate-mobile-for-low-quality", "true"], "0.3125"),
        ("forward", "ShadingPathSwitch", ((1, 5), (2, 4)), ["--material-shading-path", "forward"], "0.4375"),
        ("include", "Custom", (), ["--shader-directories", root / "map.json"], "0.8125"),
        ("duplicate", "QualitySwitch", ((1, 4), (1, 5)), [], "!Invalid material switch input"),
        ("invalid", "QualitySwitch", sparse, ["--material-feature-level", "oops"], "!Material feature level"),
        ("missing", "Custom", (), ["--shader-directories"], "!incomplete compile-material"),
    ]
    if only and set(only).difference(row[0] for row in cases):
        raise ValueError("Unknown material test")
    for name, kind, inputs, options, expected in cases:
        if only and name not in only:
            continue
        error = expected[1:] if expected.startswith("!") else None
        material = compile_case(dll, root, name, kind, inputs, options, error)
        if not error:
            shader = material["fragment"]
            assert expected in shader if kind == "Custom" else "vec3 emission = vec3(" + expected + ");" in shader, name
            if name == "mobile":
                assert material["permutation"]["shading_path"] == "Mobile"
                assert material["permutation"]["feature_level"] == "Es3_1"
        print("PASS", name)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as folder:
        checks(Path(sys.argv[1]).resolve(), Path(folder), sys.argv[2:])
