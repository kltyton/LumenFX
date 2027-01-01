"""Optional standalone GL check for Studio material uniforms, transparency and discard."""
import importlib.util
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from .pack import bake
from .test_gltf import glb, studio_fixture


VERTEX = '''#version 330
            out vec3 effectNormal; out vec4 effectTangent; out vec3 effectPosition; out vec4 effectVertexColor;
            out vec4 effectMeshUV01; out vec4 effectMeshUV23; out vec4 effectMeshUV45; out vec4 effectMeshUV67;
            void main(){
                vec2 p=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));
                gl_Position=vec4(p*2.0-1.0,0.,1.);
                effectPosition=vec3(p*2.-1.,-1.);
                effectNormal=vec3(0.,1.,0.); effectTangent=vec4(1.,0.,0.,-1.);
                effectVertexColor=vec4(.85,.7,.5,1.);
                effectMeshUV01=vec4(p,p);effectMeshUV23=effectMeshUV45=effectMeshUV67=vec4(0.);
            }'''


@unittest.skipUnless(importlib.util.find_spec('moderngl'), 'Optional ModernGL not installed')
class StudioGpuTests(unittest.TestCase):
    def test_material(self):
        import moderngl as gl
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            source = folder/'studio.glb'
            source.write_bytes(glb(*studio_fixture()))
            bake(source, folder/'pack', 'test:studio', material_mode='studio')
            path = folder/'pack/assets/test/lumenfx/effects/studio.json'
            ctx=gl.create_standalone_context(require=430)

            src = json.loads(path.read_bytes())['materials']['mat_0']['custom_glsl']
            prog=ctx.program(vertex_shader=VERTEX,fragment_shader=src)
            vao=ctx.vertex_array(prog,[])
            target=ctx.simple_framebuffer((128,128),components=4,dtype='f4')
            target.use()
            ubo=ctx.buffer(reserve=32);ubo.bind_to_uniform_block(0)
            tex=ctx.texture((1,1),4,bytes([128,128,255,255]));tex.use(0)
            values=[]
            for exposure in (1.,2.):
                ubo.write(np.array([0.,0.,0.,0.,0.,exposure,.4,.1],dtype='f4').tobytes())
                target.clear()
                vao.render(mode=gl.TRIANGLES,vertices=3)
                result=np.frombuffer(target.read(components=4,dtype='f4'),dtype=np.float32).reshape(128,128,4)
                assert np.isfinite(result).all() and result[:,:,:3].min() > 0 and np.ptp(result[:,:,0])>.01
                assert 0 < result[:,:,3].mean() < 1
                values.append(result)
            np.testing.assert_allclose(values[0][:,:,:3]*2,values[1][:,:,:3])

            tex.write(bytes([128,128,255,10]))
            target.clear()
            vao.render(mode=gl.TRIANGLES,vertices=3)
            assert np.max(np.abs(np.frombuffer(target.read(components=4,dtype='f4'),dtype=np.float32)))==0
            ctx.release()
