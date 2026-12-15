<p align="right">
  <strong>English</strong> | <a href="Licensing-zh">简体中文</a>
</p>

# Licensing Notice

**LumenFX is an independent, original, MIT-licensed cross-engine VFX runtime for Minecraft.**

---

## License Summary

Each component in this repository is governed by its respective license (also summarized in root [`NOTICE`](https://github.com/kltyton/LumenFX/blob/main/NOTICE)):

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

---

## Project History, Apology & Independence Statement

LumenFX originally began as a fork of **[Photon](https://github.com/Low-Drag-MC/Photon)** (by KilaBash / Low-Drag-MC), and earlier versions directly modified, referenced, and redistributed parts of Photon's source code and assets. During that early stage, we made serious mistakes regarding open-source compliance and respect for upstream authorship, which we publicly acknowledge and take full responsibility for:

1. **Forking and modifying without prior communication or consent:** Earlier versions forked Photon's codebase and built derivative modifications without reaching out to or obtaining permission from the Photon author.
2. **Missing repository fork attribution:** The repository was created without GitHub's fork linkage or clear upstream attribution.
3. **Improper package relocation:** Modified classes originating from Photon were placed directly under LumenFX's own package namespace (`com.kltyton.lumenfx`).
4. **Conflicting license change:** The entire repository was relicensed to MIT while Photon-derived code was still present, conflicting with Photon's original license terms.

Following the Photon author's warning and reminder, we immediately confronted these issues and carried out a complete separation: every Photon, LDLib2, and KilaGraph source file, shader, test, and showcase asset was removed from the codebase and release artifacts, and all affected subsystems were replaced with independent LumenFX implementations.

**We deliberately preserve the full Git commit history without squashing or erasing it**—as an honest record, a warning for future developers, and a permanent reminder to ourselves never to repeat these mistakes. We sincerely apologize to the Photon author and community. From the current standalone release onward, **LumenFX is published as a completely independent mod with no code, shader, asset, or affiliation relationship with the Photon mod.**
