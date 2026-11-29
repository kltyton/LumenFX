package com.kltyton.lumenfx.internal.photon.core.syncdata.accessor.direct;

import com.mojang.serialization.Codec;

import java.util.function.BiPredicate;
import java.util.function.Function;

public final class CustomDirectAccessor<TYPE> {
    private final Class<TYPE> type;
    private final boolean supportChildClass;
    private final Codec<TYPE> codec;

    private CustomDirectAccessor(Class<TYPE> type, boolean supportChildClass, Codec<TYPE> codec) {
        this.type = type;
        this.supportChildClass = supportChildClass;
        this.codec = codec;
    }

    public static <TYPE> Builder<TYPE> builder(Class<TYPE> type) {
        return new Builder<>(type, true);
    }

    public static <TYPE> Builder<TYPE> builder(Class<TYPE> type, boolean supportChildClass) {
        return new Builder<>(type, supportChildClass);
    }

    public boolean test(Class<?> candidate) {
        return supportChildClass ? type.isAssignableFrom(candidate) : type == candidate;
    }

    public Class<TYPE> getType() { return type; }
    public boolean isSupportChildClass() { return supportChildClass; }
    public Codec<TYPE> getCodec() { return codec; }

    public static final class Builder<TYPE> {
        private final Class<TYPE> type;
        private final boolean supportChildClass;
        private Codec<TYPE> codec;

        private Builder(Class<TYPE> type, boolean supportChildClass) {
            this.type = type;
            this.supportChildClass = supportChildClass;
        }

        public Builder<TYPE> codec(Codec<TYPE> codec) { this.codec = codec; return this; }
        public Builder<TYPE> codecMark() { return this; }
        public Builder<TYPE> copyMark(Function<TYPE, TYPE> copier) { return this; }
        public <MARK> Builder<TYPE> customMark(Function<TYPE, MARK> obtain, BiPredicate<MARK, TYPE> diff) { return this; }

        public CustomDirectAccessor<TYPE> build() {
            return new CustomDirectAccessor<>(type, supportChildClass, codec);
        }
    }
}
