package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrRuntime;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** One optional entry on the active video screen. No linkage to a particular Sodium API version. */
@Mixin(Screen.class)
abstract class NativePbrVideoMixin {
    @Accessor("renderables") abstract List<Renderable> lumenfx$renderables();
    @Accessor("children") abstract List<GuiEventListener> lumenfx$children();
    @Accessor("narratables") abstract List<NarratableEntry> lumenfx$narratables();
    @Unique private Button lumenfx$pbrButton;

    @Inject(method = {"init", "rebuildWidgets"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/screens/Screen;init()V", shift = At.Shift.AFTER))
    private void lumenfx$videoOptions(CallbackInfo ci) {
        Screen self = (Screen) (Object) this;
        String type = getClass().getName();
        boolean sodium = type.equals("me.jellysquid.mods.sodium.client.gui.SodiumOptionsGUI")
                || type.equals("net.caffeinemc.mods.sodium.client.gui.SodiumOptionsGUI")
                || type.equals("net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen")
                || type.equals("org.embeddedt.embeddium.impl.gui.SodiumOptionsGUI");
        if (!sodium && !Component.translatable("options.videoTitle").equals(self.getTitle())) return;
        if (lumenfx$pbrButton != null && lumenfx$children().contains(lumenfx$pbrButton)) return;
        int buttonWidth = Math.min(100, self.width / 4);
        int x = sodium ? 6 : self.width - buttonWidth - 5;
        int y = sodium ? self.height - 24 : 4;
        Button button = Button.builder(lumenfx$label(), clicked -> {
            clicked.setMessage(NativePbrRuntime.cycle() ? lumenfx$label() : Component.translatable("lumenfx.pbr.error"));
        }).bounds(x, y, buttonWidth, 18)
                .tooltip(Tooltip.create(Component.translatable("lumenfx.pbr.tip"))).build();
        lumenfx$renderables().add(button);
        lumenfx$children().add(button);
        lumenfx$narratables().add(button);
        lumenfx$pbrButton = button;
    }

    @Unique
    private static Component lumenfx$label() {
        return Component.translatable("lumenfx.pbr." + NativePbrRuntime.options().mode().name().toLowerCase(Locale.ROOT));
    }
}
