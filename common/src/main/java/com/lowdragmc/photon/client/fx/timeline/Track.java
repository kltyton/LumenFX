/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.fx.timeline;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A timeline track bound to a single FX object (a child of root), holding an ordered list of
 * {@link Clip}s. Tracks are created by a registered {@link TrackType} ({@code photon:timeline_track}),
 * and each track keeps a back-reference to its type.
 * <p>
 * Serialization is done manually here (rather than via {@code @Persisted}/codec dispatch) so the
 * timing-critical {@link Clip} stays free of any {@code net.minecraft} dependency and can be
 * unit-tested. Subclasses add per-track / per-clip data through the {@code *Extra} hooks.
 */
public abstract class Track {
    /** The type that created this track (set by {@link TrackType#create()}); drives name()/copy(). */
    @Nullable
    protected TrackType type;
    /** The bound object's transform id ({@code transform().id()}); {@code null} when unbound. */
    @Nullable
    protected UUID targetId;
    /** Optional display name (used by control tracks, which have no bound target object). */
    protected String displayName = "";
    /** Muted tracks are ignored by the player (as if the track did not exist). */
    protected boolean mute = false;
    /** Locked tracks cannot be edited in the UI (clips can't be added/moved/resized/removed). */
    protected boolean lock = false;
    protected final List<Clip> clips = new ArrayList<>();

    @Nullable
    public TrackType type() {
        return type;
    }

    public void setType(TrackType type) {
        this.type = type;
    }

    /** This track's registry name (from its {@link TrackType}); empty if somehow untyped. */
    public String name() {
        return type == null ? "" : type.name();
    }

    public String displayName() {
        return displayName;
    }

    public Track displayName(String displayName) {
        this.displayName = displayName;
        return this;
    }

    public boolean mute() {
        return mute;
    }

    public Track mute(boolean mute) {
        this.mute = mute;
        return this;
    }

    public boolean lock() {
        return lock;
    }

    public Track lock(boolean lock) {
        this.lock = lock;
        return this;
    }

    @Nullable
    public UUID targetId() {
        return targetId;
    }

    public Track targetId(@Nullable UUID targetId) {
        this.targetId = targetId;
        return this;
    }

    public List<Clip> clips() {
        return clips;
    }

    /** The active clip at {@code time}, or {@code null} when in a gap. */
    @Nullable
    public Clip clipAt(double time) {
        return Clip.activeClip(clips, time);
    }

    /**
     * The last master-clock tick at which this track still has content to play (used by
     * {@code Timeline.getDuration()}). Base = the latest clip end; subclasses extend it with their
     * own content (signal times, animation keyframes, ...). 0 for an empty track.
     */
    public double contentEnd() {
        double end = 0;
        for (var clip : clips) {
            end = Math.max(end, clip.end());
        }
        return end;
    }

    /**
     * Ripple-insert {@code deltaTicks} of empty time at {@code atTick}: content at or after the
     * insertion point moves later by {@code delta}. The base shifts this track's clips (see
     * {@link Clip#insertTime}); subclasses override to also shift their own content (keyframes,
     * signals, child tracks, ...) and call {@code super}.
     */
    public void insertTime(double atTick, double deltaTicks) {
        Clip.insertTime(clips, atTick, deltaTicks);
    }

    /**
     * An independent copy of this track (same registered type, copied target + clips). Provider-free
     * so it can be used from {@code FXData.copy(boolean)}.
     */
    public Track copy() {
        if (type == null) {
            throw new IllegalStateException("Track has no type: " + getClass());
        }
        var track = type.create();
        track.targetId = this.targetId;
        track.displayName = this.displayName;
        track.mute = this.mute;
        track.lock = this.lock;
        for (var clip : clips) {
            track.clips.add(clip.copy());
        }
        copyExtra(track);
        return track;
    }

    /** Hook for subclasses to copy additional track data into {@code target}. */
    protected void copyExtra(Track target) {
    }

    /**
     * Factory for a clip of this track's kind, used by {@link #readData} so subclasses deserialize
     * their own {@link Clip} subtype (e.g. an audio clip). Base returns a plain {@link Clip}.
     */
    protected Clip createClip(double start, double duration, float speed) {
        return new Clip(start, duration, speed);
    }

    public CompoundTag writeData(HolderLookup.Provider provider) {
        var tag = new CompoundTag();
        if (targetId != null) {
            com.kltyton.lumenfx.host.LumenMcCompat.storeUuid(tag, "target", targetId);
        }
        tag.putString("name", displayName);
        tag.putBoolean("mute", mute);
        tag.putBoolean("lock", lock);
        var list = new ListTag();
        for (var clip : clips) {
            var c = new CompoundTag();
            c.putDouble("start", clip.start());
            c.putDouble("duration", clip.duration());
            c.putFloat("speed", clip.speed());
            if (clip.targetId() != null) {
                com.kltyton.lumenfx.host.LumenMcCompat.storeUuid(c, "clipTarget", clip.targetId());
            }
            c.putLong("seed", clip.seed());
            c.putBoolean("randomSeed", clip.randomSeed());
            if (clip.exitMode() == Clip.ExitMode.DRAIN) {
                c.putString("exit", "drain");
            }
            if (clip.seamMode() == Clip.SeamMode.RESTART) {
                c.putString("seam", "restart");
            }
            writeClipExtra(clip, c, provider);
            list.add(c);
        }
        tag.put("clips", list);
        writeExtra(tag, provider);
        return tag;
    }

    public void readData(HolderLookup.Provider provider, CompoundTag tag) {
        targetId = com.kltyton.lumenfx.host.LumenMcCompat.readUuid(tag, "target").isPresent() ? com.kltyton.lumenfx.host.LumenMcCompat.readUuid(tag, "target").orElseThrow() : null;
        displayName = com.kltyton.lumenfx.host.LumenMcCompat.getStringOr(tag, "name", "");
        mute = com.kltyton.lumenfx.host.LumenMcCompat.getBooleanOr(tag, "mute", false);
        lock = com.kltyton.lumenfx.host.LumenMcCompat.getBooleanOr(tag, "lock", false);
        clips.clear();
        for (var t : com.kltyton.lumenfx.host.LumenMcCompat.getListOrEmpty(tag, "clips")) {
            if (t instanceof CompoundTag c) {
                var clip = createClip(com.kltyton.lumenfx.host.LumenMcCompat.getDoubleOr(c, "start", 0.0D), com.kltyton.lumenfx.host.LumenMcCompat.getDoubleOr(c, "duration", 0.0D), com.kltyton.lumenfx.host.LumenMcCompat.getFloatOr(c, "speed", 0.0F));
                if (com.kltyton.lumenfx.host.LumenMcCompat.readUuid(c, "clipTarget").isPresent()) {
                    clip.targetId(com.kltyton.lumenfx.host.LumenMcCompat.readUuid(c, "clipTarget").orElseThrow());
                }
                clip.seed(com.kltyton.lumenfx.host.LumenMcCompat.getLongOr(c, "seed", 0L)).randomSeed(com.kltyton.lumenfx.host.LumenMcCompat.getBooleanOr(c, "randomSeed", false));
                clip.exitMode("drain".equals(com.kltyton.lumenfx.host.LumenMcCompat.getStringOr(c, "exit", "")) ? Clip.ExitMode.DRAIN : Clip.ExitMode.CUT);
                clip.seamMode("restart".equals(com.kltyton.lumenfx.host.LumenMcCompat.getStringOr(c, "seam", "")) ? Clip.SeamMode.RESTART : Clip.SeamMode.AUTO);
                readClipExtra(clip, c, provider);
                clips.add(clip);
            }
        }
        readExtra(tag, provider);
    }

    /** Hook for subclasses to persist additional track-level data. */
    protected void writeExtra(CompoundTag tag, HolderLookup.Provider provider) {
    }

    protected void readExtra(CompoundTag tag, HolderLookup.Provider provider) {
    }

    /** Hook for subclasses to persist additional per-clip data (e.g. animation curves). */
    protected void writeClipExtra(Clip clip, CompoundTag clipTag, HolderLookup.Provider provider) {
    }

    protected void readClipExtra(Clip clip, CompoundTag clipTag, HolderLookup.Provider provider) {
    }
}
