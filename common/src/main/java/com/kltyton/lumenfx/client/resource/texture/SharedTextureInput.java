package com.kltyton.lumenfx.client.resource.texture;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;
import net.minecraft.server.packs.resources.IoSupplier;

/**
 * Explicit opt-in for a repeatable packaged image. One invocation creates one identity.
 * All aliases of the returned supplier must expose exactly the same bytes over a resource
 * reload. A reload must create a separate prepare batch, and a new file gets a new supplier.
 * A consumer always receives its own cursor. Only a trusted batch may reuse a successful
 * verification; the supplier's bytes, not its metadata, determine the actual digest.
 */
public final class SharedTextureInput extends InputStream {
    private final Object token;
    private final IoSupplier<InputStream> reader;
    private InputStream input;
    private boolean closed;
    private SharedTextureInput(Object token, IoSupplier<InputStream> reader) {
        this.token = token;
        this.reader = reader;
    }

    public static IoSupplier<InputStream> immutable(IoSupplier<InputStream> reader) {
        Objects.requireNonNull(reader);
        Object token = new Object();
        return () -> new SharedTextureInput(token, reader);
    }

    Object token() { return token; }
    boolean pristine() { return input == null && !closed; }

    private InputStream delegate() throws IOException {
        if (closed) throw new IOException("Closed texture input");
        if (input == null) input = Objects.requireNonNull(reader.get());
        return input;
    }

    @Override public int read() throws IOException { return delegate().read(); }
    @Override public int read(byte[] b, int off, int len) throws IOException { return delegate().read(b, off, len); }
    @Override public byte[] readAllBytes() throws IOException { return delegate().readAllBytes(); }
    @Override public byte[] readNBytes(int len) throws IOException { return delegate().readNBytes(len); }
    @Override public int readNBytes(byte[] b, int off, int len) throws IOException { return delegate().readNBytes(b, off, len); }
    @Override public long transferTo(OutputStream destination) throws IOException { return delegate().transferTo(destination); }
    @Override public int available() throws IOException { return delegate().available(); }
    @Override public long skip(long n) throws IOException { return delegate().skip(n); }
    @Override public void skipNBytes(long n) throws IOException { delegate().skipNBytes(n); }
    @Override public void close() throws IOException {
        if (closed) return;
        closed = true;
        if (input != null) input.close();
    }
}