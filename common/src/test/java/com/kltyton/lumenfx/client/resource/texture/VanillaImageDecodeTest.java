package com.kltyton.lumenfx.client.resource.texture;

import static org.junit.jupiter.api.Assertions.*;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceMetadata;
import org.junit.jupiter.api.Test;

final class VanillaImageDecodeTest {
    private static final Identifier FIRST = Identifier.fromNamespaceAndPath("warm", "textures/one.png");
    private static final Identifier SECOND = Identifier.fromNamespaceAndPath("warm", "textures/two.png");
    private static final String META = "{\"texture\":{\"blur\":true,\"clamp\":true}}";
    private final AtomicInteger opens = new AtomicInteger();

    private PackResources pack() {
        return (PackResources) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{PackResources.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("packId")) return "same-id";
                    throw new AssertionError(method);
                });
    }

    private ResourceManager manager(PackResources source, byte[] png, String meta) {
        return (ResourceManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ResourceManager.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("getResource") && !method.getName().equals("getResourceOrThrow"))
                        throw new AssertionError(method);
                    var resource = new Resource(source, () -> {
                        opens.incrementAndGet();
                        return new ByteArrayInputStream(png);
                    }, () -> ResourceMetadata.fromJsonStream(new ByteArrayInputStream(meta.getBytes(StandardCharsets.UTF_8))));
                    return method.getName().equals("getResource") ? Optional.of(resource) : resource;
                });
    }

    private static byte[] png() throws IOException {
        var image = new java.awt.image.BufferedImage(3, 2, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1,1,0xff030709);
        var out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image,"png",out));return out.toByteArray();
    }

    private static TextureContents claim(ResourceManager manager, Identifier id) {
        try { return VanillaImageDecode.take(manager,id); }
        catch (IOException error) { throw new AssertionError(error); }
    }

    private static VanillaImageDecode.Offer offer(ResourceManager manager, Identifier id,
                                                 VanillaImageDecode.Image image, BooleanSupplier current) {
        return new VanillaImageDecode.Offer(manager,id,image,current);
    }

    @Test void actualNativeImageAndMetadataTransferExactlyOnce() throws Exception {
        PackResources provider = pack();
        var manager = manager(provider,png(),META);
        var decoded = TextureContents.load(manager,FIRST);
        assertTrue(decoded.blur());assertTrue(decoded.clamp());
        var nativeImage = decoded.image();
        try (var image = new VanillaImageDecode.Image(provider,decoded,null)) {
            assertEquals(24,image.bytes());
            VanillaImageDecode.withOffer(offer(manager,FIRST,image,() -> true), () -> {
                assertNull(claim(manager,SECOND));
                try (var result = claim(manager,FIRST)) {
                    assertSame(decoded,result);
                    assertSame(nativeImage,result.image());
                    assertEquals(0xff030709,result.image().getPixel(1,1));
                    assertNull(claim(manager,FIRST));
                    assertFalse(nativeImage.isClosed());
                }
                assertEquals(0,image.bytes());
            });
            assertTrue(nativeImage.isClosed());
        }
        assertEquals(1,opens.get());
        assertNull(claim(manager,FIRST));
    }

    @Test void managerOverridePackIdentityReloadAndShortCircuitAreProtected() throws Exception {
        var source = pack();var other = pack();
        assertEquals(source.packId(),other.packId());assertNotSame(source,other);
        var manager = manager(source,png(),META);var overridden = manager(other,png(),META);
        var loaded = TextureContents.load(manager,FIRST);
        try (var image = new VanillaImageDecode.Image(source,loaded,null)) {
            VanillaImageDecode.withOffer(offer(manager,FIRST,image,() -> false), () -> assertNull(claim(manager,FIRST)));
            VanillaImageDecode.withOffer(offer(manager,FIRST,image,() -> true), () -> assertNull(claim(overridden,FIRST)));
            VanillaImageDecode.withOffer(offer(overridden,FIRST,image,() -> true), () -> assertNull(claim(overridden,FIRST)));
            VanillaImageDecode.withOffer(offer(manager,FIRST,image,() -> true), () -> { /* custom getTexture */ });
            assertFalse(loaded.image().isClosed());
        }
        assertEquals(1,opens.get());assertTrue(loaded.image().isClosed());
    }

    @Test void nestedScopeRestoresEarlierOfferAndNoWorkerSeesIt() throws Exception {
        var source = pack();var manager = manager(source,png(),META);
        var first = TextureContents.load(manager,FIRST);var second = TextureContents.load(manager,SECOND);
        try (var a = new VanillaImageDecode.Image(source,first,null);var b = new VanillaImageDecode.Image(source,second,null)) {
            VanillaImageDecode.withOffer(offer(manager,FIRST,a,() -> true), () -> {
                var seen = new AtomicReference<Object>();
                var t = new Thread(() -> {try { seen.set(claim(manager,FIRST)); } catch (Throwable failure) { seen.set(failure); }});
                t.start();
                try {t.join(5000);}catch (InterruptedException e) {throw new AssertionError(e);}
                assertFalse(t.isAlive());assertNull(seen.get());
                var error = new IllegalArgumentException("custom lookup");
                assertSame(error,assertThrows(IllegalArgumentException.class, () ->
                        VanillaImageDecode.withOffer(offer(manager,SECOND,b,() -> true), () -> {
                            assertNull(claim(manager,FIRST));
                            try (var result = claim(manager,SECOND)) { assertSame(second,result); }
                            throw error;
                        })));
                try (var result = claim(manager,FIRST)) { assertSame(first,result); }
            });
        }
        assertTrue(first.image().isClosed());assertTrue(second.image().isClosed());assertEquals(2,opens.get());
    }

    @Test void exceptionsReachHostWithOriginalTypeAndIdentity() {
        var source = pack();var manager = manager(source,new byte[0],"{}");
        for (var ex : new Exception[]{new FileNotFoundException("missing"),new IOException("corrupt"),new IllegalStateException("pack")}) {
            try (var failed = new VanillaImageDecode.Image(source,null,ex)) {
                VanillaImageDecode.withOffer(offer(manager,FIRST,failed,() -> true), () -> {
                    assertSame(ex,assertThrows(ex.getClass(),() -> VanillaImageDecode.take(manager,FIRST)));
                    assertNull(claim(manager,FIRST));
                });
            }
        }
        assertEquals(0,opens.get());
    }

    @Test void workerChecksForAnimatedMetadataBeforeOpeningAnImage() throws Exception {
        var source = pack();
        var animated = manager(source,png(),"{\"animation\":{\"frametime\":3}}");
        assertNull(VanillaImageDecode.decode(animated,FIRST));
        assertEquals(0,opens.get());
    }

    @Test void workerDecodedContentsAreTheExactImageAndRetainClampAndBlur() throws Exception {
        var source = pack();var manager = manager(source,png(),META);
        try (var image = VanillaImageDecode.decode(manager,FIRST)) {
            assertNotNull(image);assertEquals(24,image.bytes());
            VanillaImageDecode.withOffer(offer(manager,FIRST,image,() -> true), () -> {
                try (var decoded = claim(manager,FIRST)) {
                    assertTrue(decoded.blur());assertTrue(decoded.clamp());
                    assertEquals(3,decoded.image().getWidth());assertEquals(2,decoded.image().getHeight());
                    assertEquals(0xff030709,decoded.image().getPixel(1,1));
                }
            });
            assertEquals(0,image.bytes());
        }
        assertEquals(1,opens.get());
    }

    @Test void corruptActualImageReachesTheHostAsIOException() {
        var source = pack();var manager = manager(source,new byte[]{12,34,56},META);
        try (var image = VanillaImageDecode.decode(manager,FIRST)) {
            assertNotNull(image);assertEquals(0,image.bytes());
            VanillaImageDecode.withOffer(offer(manager,FIRST,image,() -> true), () ->
                    assertThrows(IOException.class,() -> VanillaImageDecode.take(manager,FIRST)));
        }
        assertEquals(1,opens.get());
    }
}
