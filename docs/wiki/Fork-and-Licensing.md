<p align="right">
  <strong>English</strong> | <a href="Fork-and-Licensing-zh">简体中文</a>
</p>

# Licensing & Clean-Room Notice

## Independence & Removal of Previously Bundled Third-Party Code

**LumenFX is an independent, original, MIT-licensed cross-engine VFX runtime for Minecraft.**

All previously bundled code, shaders, models, and compatibility shims derived from or mirroring:
- **Photon** (`com.lowdragmc.photon.*`, `assets/photon/**`, CC BY-NC-SA 4.0)
- **LDLib2** (`com.kltyton.lumenfx.internal.photon.**`)
- **KilaGraph** (`common/src/compat/kilagraph/**`)
- **Darius Bacon `expr`** (`expr.*`)

have been **completely removed** from this repository.

LumenFX is **not** a fork of, affiliated with, endorsed by, or derived from Photon, LDLib2, KilaGraph, Low-Drag-MC, or KilaBash. Any future `.fx` asset compatibility will be implemented strictly through an independent clean-room format reader or optional external runtime interoperability, without incorporating any Photon or LDLib2 source code or assets.

---

## License Summary

Each remaining component in this repository is governed by its respective license (also summarized in root [`NOTICE`](https://github.com/kltyton/LumenFX/blob/main/NOTICE)):

1. **LumenFX Original Code, Assets & Offline Authoring Tools**
   - Copyright © 2026 kltyton
   - License: **[MIT License](https://github.com/kltyton/LumenFX/blob/main/LICENSE)**

2. **Unreal Engine Shader Compatibility Components**
   - Files: `tools/shaders/shared/compat/*.ush`, `NiagaraMeshSceneSource.java`, `NiagaraIndexSort.java`
   - Copyright Epic Games, Inc. All Rights Reserved.
   - License: **Unreal Engine EULA**

3. **Offline Niagara Compiler Third-Party Dependencies**
   - See `tools/compiler/licenses/`:
     - `@threenative/raw-unreal` (MIT)
     - Forsyth vertex cache optimization (Public Domain)
     - MikkTSpace (zlib-style)
     - `K4os.Compression.LZ4` (MIT)

### Content Created Using LumenFX

Custom particle effects, resource packs, shaders, meshes, and mods authored *using* LumenFX's formats, offline exporters, or public Java APIs belong entirely to their respective creators and may be licensed under any terms chosen by the creator.
