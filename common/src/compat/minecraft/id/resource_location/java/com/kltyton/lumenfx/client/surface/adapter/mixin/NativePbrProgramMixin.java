package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrShader;
import com.mojang.blaze3d.shaders.Program;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Restrict changes to the named vanilla material programs, before imports are resolved. */
@Mixin(Program.class)
abstract class NativePbrProgramMixin {
    @ModifyVariable(method = "compileShaderInternal", at = @At("STORE"), ordinal = 2)
    private static String lumenfx$material(String source, Program.Type type, String name) {
        if (!NativePbrShader.legacy(name)) return source;
        return type == Program.Type.VERTEX ? NativePbrShader.vertex(source) : NativePbrShader.fragment(source, true);
    }
}
