package com.kltyton.lumenfx.client.compat.interop;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Links public optional APIs once. No private lookups, reflective enumeration or classpath scans. */
final class OptionalBinding<T> {
    private static final Logger LOGGER = LoggerFactory.getLogger(OptionalBinding.class);
    private final String id;
    private volatile @Nullable T target;

    @FunctionalInterface
    interface Linker<T> {
        T link() throws ReflectiveOperationException;
    }

    OptionalBinding(String id, Linker<T> linker) {
        this.id = id;
        if (!enabled(id)) return;
        try {
            target = linker.link();
        } catch (ClassNotFoundException missing) {
            LOGGER.debug("Optional {} API unavailable: {}", id, missing.getMessage());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            LOGGER.warn("Cannot link optional {} API", id, incompatible);
        }
    }

    static boolean enabled(String id) {
        return !"false".equalsIgnoreCase(System.getProperty("lumenfx.compat." + id));
    }

    @Nullable T get() {
        return target;
    }

    synchronized void failed(Throwable failure) {
        if (target == null) return;
        target = null;
        LOGGER.warn("Disabled incompatible {} bridge for this session", id, failure);
    }

    static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, OptionalBinding.class.getClassLoader());
    }

    static Access field(Class<?> type, String name) throws ReflectiveOperationException {
        return new Access(MethodHandles.publicLookup().unreflectGetter(type.getField(name)));
    }

    static Access method(Class<?> type, String name, Class<?>... arguments) throws ReflectiveOperationException {
        return new Access(MethodHandles.publicLookup().unreflect(type.getMethod(name, arguments)));
    }

    /** Adapt once to a fixed arity. Avoid Method.invoke and varargs allocation during rendering. */
    static final class Access {
        private final MethodHandle handle;

        Access(MethodHandle original) {
            handle = original.asType(MethodType.genericMethodType(original.type().parameterCount()));
        }

        Object read() {
            try {
                return (Object) handle.invokeExact();
            } catch (Throwable failure) {
                throw propagate(failure);
            }
        }

        Object read(Object value) {
            try {
                return (Object) handle.invokeExact(value);
            } catch (Throwable failure) {
                throw propagate(failure);
            }
        }

        Object read(Object a, Object b) {
            try {
                return (Object) handle.invokeExact(a, b);
            } catch (Throwable failure) {
                throw propagate(failure);
            }
        }

        Object read(Object a, Object b, Object c) {
            try {
                return (Object) handle.invokeExact(a, b, c);
            } catch (Throwable failure) {
                throw propagate(failure);
            }
        }

        private static RuntimeException propagate(Throwable failure) {
            if (failure instanceof Error error) throw error;
            return failure instanceof RuntimeException runtime ? runtime : new IllegalStateException(failure);
        }
    }
}
