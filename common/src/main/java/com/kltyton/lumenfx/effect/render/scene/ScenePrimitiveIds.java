package com.kltyton.lumenfx.effect.render.scene;


import java.util.concurrent.atomic.AtomicLong;
/** Scene proxy sources share one identity space across Niagara and component renderers. */
public final class ScenePrimitiveIds {
    private static final AtomicLong NEXT = new AtomicLong();
    public static long next() { return NEXT.getAndIncrement(); }
}
