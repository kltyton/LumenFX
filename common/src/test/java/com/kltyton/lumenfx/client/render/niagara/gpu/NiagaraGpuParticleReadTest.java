package com.kltyton.lumenfx.client.render.niagara.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.NiagaraParticleReadTypes;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

final class NiagaraGpuParticleReadTest {
    @Test
    void particleReaderAcceptsNiagaraPositionAsVectorButKeepsPositionStrict() {
        var attributes = List.of(new NiagaraDefinition.Attribute("Velocity", 0, 0, 3,
                "/Script/CoreUObject.NiagaraPosition"));
        assertTrue(NiagaraParticleReadTypes.compatible(attributes.get(0), "Vector"));
        assertTrue(NiagaraParticleReadTypes.compatible(attributes.get(0), "Position"));
        assertEquals(0, NiagaraParticleReadTypes.resolve(attributes, "Velocity", "Vector").component());
        assertNull(NiagaraParticleReadTypes.resolve(attributes, "Velocity", "Vector 4"));
    }

    @Test
    void hasAttributeDistinguishesAbsentFromIncompatibleType() {
        var attributes = List.of(
                new NiagaraDefinition.Attribute("Position", 0, 0, 3, "/Script/Niagara.NiagaraPosition"),
                new NiagaraDefinition.Attribute("UniqueID", 1, 0, 1, "/Script/Niagara.NiagaraInt32"));

        assertTrue(NiagaraParticleReadTypes.hasAttribute(attributes, "Position"));
        assertTrue(NiagaraParticleReadTypes.hasAttribute(attributes, "UniqueID"));
        assertFalse(NiagaraParticleReadTypes.hasAttribute(attributes, "Previous.Position"));
        assertFalse(NiagaraParticleReadTypes.hasAttribute(attributes, "None"));

        // Present with matching type resolves normally; absent or type-mismatched returns null without aliasing Position.
        assertEquals(0, NiagaraParticleReadTypes.gpu(attributes, "Position", "Position").component());
        assertNull(NiagaraParticleReadTypes.gpu(attributes, "Previous.Position", "Position"));
        assertNull(NiagaraParticleReadTypes.gpu(attributes, "UniqueID", "Position"));
    }

    @Test
    void unboundAttributeIndicesDefaultToMinusOneForUeBValidFalseContract() {
        var definition = new JsonObject();
        definition.addProperty("emitter", "Tips");
        var functions = new JsonArray();
        var fn = new JsonObject();
        fn.addProperty("DefinitionName", "GetPositionByID");
        var specifiers = new JsonArray();
        var spec = new JsonObject();
        spec.addProperty("Key", "Attribute");
        spec.addProperty("Value", "Previous.Position");
        specifiers.add(spec);
        fn.add("FunctionSpecifiers", specifiers);
        functions.add(fn);
        definition.add("functions", functions);

        var reader = new NiagaraGpuParticleRead("ParticleRead", "NE_Template_BladeTrail", definition, name -> null, null, null);
        byte[] indices = reader.value("ParticleRead.ParticleRead_AttributeIndices");
        int firstSlot = ByteBuffer.wrap(indices).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
        assertEquals(-1, firstSlot);
    }
}
