package com.kltyton.lumenfx.client.resource;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Surfaces rejected LumenFX effect assets via a vanilla-style {@link SystemToast}
 * instead of allowing a malformed VFX JSON to abort the entire Minecraft resource reload.
 */
public final class EffectLoadFailureNotifier {
    private static final int MAX_REASON_LENGTH = 120;
    private static final SystemToast.SystemToastId TOAST_ID = new SystemToast.SystemToastId(10_000L);
    private static volatile @Nullable List<Failure> pendingFailures;

    public record Failure(Identifier effectId, Identifier resourcePath, String reason) { }

    private EffectLoadFailureNotifier() { }

    public static String summarize(Throwable error) {
        Throwable cursor = error;
        Throwable best = error;
        int depth = 0;
        while (cursor != null && depth++ < 16) {
            if (cursor.getMessage() != null && !cursor.getMessage().isBlank()) {
                best = cursor;
            }
            Throwable next = cursor.getCause();
            if (next == cursor) break;
            cursor = next;
        }
        String message = best.getMessage();
        if (message == null || message.isBlank()) {
            message = best.getClass().getSimpleName();
        }
        message = message.replace('\r', ' ').replace('\n', ' ').trim();
        if (message.length() > MAX_REASON_LENGTH) {
            return message.substring(0, MAX_REASON_LENGTH - 3) + "...";
        }
        return message;
    }

    public static void notifyFailures(List<Failure> failures) {
        if (failures.isEmpty()) {
            pendingFailures = null;
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.gui != null && mc.gui.toastManager() != null) {
                SystemToast.forceHide(mc.gui.toastManager(), TOAST_ID);
            }
            return;
        }
        pendingFailures = List.copyOf(failures);
        flushPending();
    }

    public static void flushPending() {
        List<Failure> pending = pendingFailures;
        if (pending == null || pending.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.gui == null || mc.gui.toastManager() == null) return;
        pendingFailures = null;

        Component title = Component.translatableWithFallback(
                "lumenfx.toast.effect_load_failed.title",
                "LumenFX Effect Load Failed");
        Failure first = pending.getFirst();
        Component description;
        if (pending.size() == 1) {
            description = Component.translatableWithFallback(
                    "lumenfx.toast.effect_load_failed.single",
                    "Rejected %s: %s",
                    first.effectId().toString(),
                    first.reason());
        } else {
            description = Component.translatableWithFallback(
                    "lumenfx.toast.effect_load_failed.multiple",
                    "Rejected %s invalid effects (e.g. %s). Check logs",
                    Integer.toString(pending.size()),
                    first.effectId().toString());
        }
        SystemToast.addOrUpdate(mc.gui.toastManager(), TOAST_ID, title, description);
    }
}
