#if UNITY_EDITOR && LUMENFX_HOST_TESTS
// Build as a standalone executable with Editor/*.cs and the Unity managed assemblies.
// Args: installed Editor/Data and a fresh scratch directory. No scene or editor launch.
using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using Doc = System.Collections.Generic.Dictionary<string, object>;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private const string Fixture = @"{
          'version':1, 'eyeIndex':1,
          'crt':{'size':[1024,512,3],'cubeFace':5,'slice':2,'texture2D':'_Prev','cubemap':'_Cube','volume':'_Volume'},
          'terrain':{'maxLocalHeight':175.5,'basemapDistance':50,'layers':[
            {'diffuse':'_Mud','normal':null,'mask':'_Packed','normalScale':1.25,'metallic':0.125,
             'smoothness':0.3,'colorTint':[1,0.5,0.8],'opacityAsDensity':1,
             'maskRemapOffset':[0,0,0,0],'maskRemapScale':[1,0.8,1,0.75]}],
             'layerMasks':['_Control'],'holes':'_Holes'},
          'lighting':{'sky':[0.3,0.5,0.7],'equator':[0.6,0.5,0.3],'ground':[0.1,0.1,0.1],
            'mainDirection':[3,4,0],'probe':{'texture':'_Env'},
            'bakedGI':{'mode':'sh','coefficients':[[0.1,0,0,0.5],[0,0,0,0.25],[0,0,0,0.1],
              [0,1,0,0],[0,0,1,0],[1,0,0,0],[0.1,0.2,0.3,1]]}},
          'deformation':{'skin':{'uv':3,'weights':'_W','joints':'_I',
            'matrices':[[1,0,0,2, 0,1,0,3, 0,0,1,4],[0,1,0,0, -1,0,0,0, 0,0,1,0]]},
            'compute':{'uv':3,'position':{'texture':'_P','scale':[4,4,4],'bias':[-2,-2,-2]},
              'normal':{'texture':'_N','scale':[2,2,2],'bias':[-1,-1,-1]},
              'tangent':{'texture':'_T','scale':[2,2,2],'bias':[-1,-1,-1]}}},
          'virtualTextures':{'MyPVT':{'layers':['_Mud','_Packed','_Prev','_Control'],'globalMipBias':0.5}}
        }";
        private static void HostCheck(bool ok, string name)
        {
            if (!ok) throw new Exception(name);
            Console.WriteLine("PASS " + name);
        }

        private static CompileContext HostTestScene(string name, string data = Fixture)
        {
            var ctx = new CompileContext(null, new MaterialPlan(), "test", "demo", new HashSet<string>(),
                new List<ExportIssue>(), "offline", false, true)
            {
                SourcePath = "Subgraphs/inside.shadersubgraph", RootGraphPath = name + ".shadergraph",
                HostTestSamplers = new Dictionary<string,string>()
            };
            if (data != null) File.WriteAllText(name + ".lfxhost.json", data.Replace('\'','"'));
            foreach (string key in "_Prev _Cube _Volume _Mud _Packed _Control _Holes _Env _W _I _P _N _T".Split(' '))
            {
                string dim = key == "_Cube" ? "Cubemap" : key == "_Volume" ? "Texture3D" : "Texture2D";
                ctx.PropertiesById["id" + key] = new Doc
                {
                    ["m_Type"] = "UnityEditor.ShaderGraph.Internal." + dim + "ShaderProperty",
                    ["m_OverrideReferenceName"] = key
                };
                if (dim == "Texture2D") ctx.HostTestSamplers[key] = "Sampler" + ctx.HostTestSamplers.Count;
            }
            HostTestNode(ctx,"ColorNode","v")["m_Color"] = new Doc {
                ["color"] = new Doc {["r"]=0.3d, ["g"]=0.5d, ["b"]=1d, ["a"]=1d}
            };
            return ctx;
        }

        private static Doc HostTestNode(CompileContext ctx, string type, string id)
        {
            return ctx.ObjectsById[id] = new Doc {
                ["m_Type"] = (type.StartsWith("CustomTexture") ? "UnityEditor.Rendering.CustomRenderTexture.ShaderGraph." :
                    "UnityEditor.ShaderGraph.") + type, ["m_ObjectId"]=id
            };
        }

        private static void HostShader(CompileContext ctx, string path, params string[] expressions)
        {
            if (ctx.Issues.Count != 0) throw new Exception(string.Join("\n", ctx.Issues.Select(i=>i.Message)));
            string result = ctx.InVertexStage ? "gl_Position" : "outColor";
            string input = ctx.InVertexStage ? "lfxSgVertexUV" : "lfxSgUV";
            string source = "#version 330\n" + (ctx.InVertexStage ? "" : "out vec4 outColor;\n") +
                "uniform sampler2D " + string.Join(",", ctx.HostTestSamplers.Values) + ";\n" +
                string.Join("\n", Enumerable.Range(0,4).Select(i=>"in vec4 " + input + i + ";")) + "\n" +
                string.Join("\n",ctx.InVertexStage ? ctx.VertexFunctions : ctx.FragmentFunctions) +
                "\nvoid main(){" + result + "=" + string.Join("+",expressions) + ";}\n";
            File.WriteAllText(path,source,new UTF8Encoding(false));
        }

        private static void HostBasicChecks()
        {
            var ctx = HostTestScene("host");
            string Read(string type, int slot) => CompileNodeSlot(ctx, HostTestNode(ctx, type, type), slot).Code;
            HostCheck(Read("CustomTextureSize",0)=="1024.0" && Read("CustomTextureSize",1)=="512.0" &&
                Read("CustomTextureSize",2)=="3.0" && Read("CustomTextureSlice",3)=="5.0" &&
                Read("CustomTextureSlice",4)=="2.0", "CRT size and slice outputs");
            var self = HostTestNode(ctx,"CustomTextureSelf","crt");
            var sample = HostTestNode(ctx,"SampleTexture2DNode","sample");
            ctx.IncomingEdges[("sample",1)] = ("crt",5);
            HostCheck(PropertyIdOfInput(ctx,sample,1)=="id_Prev" &&
                TryHostTexture(ctx,self,6,out var cube) && cube=="id_Cube" &&
                TryHostTexture(ctx,self,7,out var volume) && volume=="id_Volume","CRT 2D, cube and volume resource routing");
            HostCheck(Read("TerrainPropertiesNode",0)=="175.5" && Read("TerrainPropertiesNode",1)=="50.0" &&
                Read("TerrainPropertiesNode",2)=="1.0","terrain dimensions and layer count");
            string[] ids = {"id_Mud",null,"id_Packed","id_Control","id_Holes"};
            for (int i=0; i<5; i++)
            {
                var terrain = HostTestNode(ctx,"TerrainTexture","terrain"+i);
                terrain["m_TextureType"]=(double)i;
                ctx.IncomingEdges[("sample",1)] = ("terrain"+i,1);
                HostCheck(CompileNodeSlot(ctx,terrain,2).Code == (i==1 ? "0.0" : "1.0") &&
                    (i==1 || PropertyIdOfInput(ctx,sample,1) == ids[i]),"terrain availability and resource type " + i);
                for (int port=3;port<=9;port++)
                    if (CompileNodeSlot(ctx,terrain,port).Width != (port==6 ? 3 : port >= 8 ? 4 : 1))
                        throw new Exception("Terrain metadata " + port);
            }
            HostCheck(Read("AmbientNode",0).Contains("0.7") && Read("AmbientNode",1).Contains("0.6") &&
                Read("AmbientNode",2).Contains("0.1") && Read("MainLightDirectionNode",0)=="vec3(0.6, 0.8, 0.0)" &&
                Read("EyeIndexNode",0)=="1.0","HDR ambient colors, normalized light and XR eye");
            ctx.IncomingEdges[("BakedGINode",0)] = ("v",0);
            ctx.IncomingEdges[("ReflectionProbeNode",0)] = ("v",0);
            ctx.IncomingEdges[("ReflectionProbeNode",1)] = ("v",0);
            string sh = Read("BakedGINode",1), probe = Read("ReflectionProbeNode",3);
            HostCheck(sh.Contains("lfx_host_sh") && probe.Contains("textureLod") &&
                ctx.FragmentFunctions.Count == 2, "packed SH9 and prefiltered reflection expression");
            HostShader(ctx,"probes.frag",$"vec4({sh}+{probe},1.0)");
            var baked = HostTestScene("lightmap");
            HostObject(HostSnapshot(baked),"lighting")["bakedGI"] = LumenFxJson.ReadDocuments(
                "{'mode':'lightmap','static':{'texture':'_Prev','scaleOffset':[2,2,0,0]},'dynamic':{'texture':'_Mud','scaleOffset':[1,1,0,0]}}".Replace('\'','"'))[0];
            var node = HostTestNode(baked,"LightProbeNode","gi");
            string maps = CompileNodeSlot(baked,node,1).Code;
            HostCheck(maps.Contains("lfxSgUV1") && maps.Contains("lfxSgUV2") && maps.Contains("2.0"), "static + dynamic scaled lightmaps and legacy node alias");
            HostShader(baked,"lightmaps.frag",$"vec4({maps},1.0)");
        }

        private static void HostBindingChecks()
        {
            var ctx = HostTestScene("skin");
            ctx.InVertexStage = true;
            var skin = HostTestNode(ctx,"LinearBlendSkinningNode","skin");
            var compute = HostTestNode(ctx,"ComputeDeformNode","compute");
            var values = new List<string>();
            for (int i=0; i<3; i++)
            {
                ctx.IncomingEdges[("skin",i)] = ("v",0);
                string mapped = CompileNodeSlot(ctx,compute,i).Code;
                string skinned = CompileNodeSlot(ctx,skin,i+3).Code;
                values.Add($"vec4({mapped} + {skinned},1.0)");
                HostCheck(mapped.Contains("lfxSgVertexUV3") && skinned.Contains(i==0 ? ",1.0)," : ",0.0),"),
                    "per-vertex lookup + skin homogeneous component " + i);
            }
            HostCheck(ctx.VertexFunctions.Count==2 && ctx.VertexFunctions[1].Contains("vec3(2.0, 3.0, 4.0)"),
                "3x4 skin translation transposed and palette deduplicated");
            HostShader(ctx,"deformation.vert",values.ToArray());
            ctx = HostTestScene("vt");
            var pvt = HostTestNode(ctx,"ProceduralVirtualTextureNode","pvt");
            pvt["vtProperty"]=new Doc { ["m_OverrideReferenceName"]="MyPVT" };
            var prop = HostTestNode(ctx,"PropertyNode","prop");
            prop["m_Property"]=new Doc { ["m_Id"]="vtref" };
            ctx.PropertiesById["vtref"]=new Doc { ["m_Type"]="UnityEditor.ShaderGraph.VirtualTextureShaderProperty",
                ["m_OverrideReferenceName"]="MyPVT" };
            values.Clear();
            for (int i=0;i<4;++i)
            {
                var sample = HostTestNode(ctx,"SampleVirtualTextureNode","sample"+i);
                sample["m_LodCalculation"]=(double)i;
                sample["m_AddressMode"]=(double)(i%2);
                ctx.IncomingEdges[("sample"+i,1)]=(i%2==0 ? "pvt":"prop",0);
                values.Add(CompileNodeSlot(ctx,sample,11+i).Code);
            }
            HostCheck(values[0].Contains("texture(") && values[0].Contains("0.5") && values[1].Contains("textureLod") &&
                !values[1].Contains("0.5") && values[2].Contains("+0.5") && values[3].Contains("textureGrad"),
                "procedural and property VT layers, automatic / LOD / bias / gradient");
            HostShader(ctx,"stack.frag",values.ToArray());
            ctx.InVertexStage = true;
            ctx.ObjectsById["sample1"]["m_NoFeedback"]=true;
            HostShader(ctx,"stack.vert",CompileNodeSlot(ctx,ctx.ObjectsById["sample1"],12).Code);
        }

        private static void HostInvalidChecks()
        {
            int count = 0;
            void Reject(string data, string type, int slot,string reason,Action<CompileContext,Doc> setup = null)
            {
                var ctx=HostTestScene("bad"+count++,data);
                var node=HostTestNode(ctx,type,"error");
                setup?.Invoke(ctx,node);
                CompileNodeSlot(ctx,node,slot);
                HostCheck(ctx.Issues.Count==1 && ctx.Issues[0].Message.Contains(reason) &&
                    ctx.Issues[0].Message.Contains(type), "diagnostic for " + reason);
            }
            Reject(null,"EyeIndexNode",0,"Host snapshot missing");
            Reject("{'version':2}","EyeIndexNode",0,"version 1");
            Reject("{'version':1}{}","EyeIndexNode",0,"Unexpected data");
            Reject("{'version':1,'a':"+new string('[',33)+new string(']',33)+"}","EyeIndexNode",0,"nested levels");
            Reject("{'version':1,'eyeIndex':2}","EyeIndexNode",0,"eyeIndex");
            Reject("{'version':1,'lighting':{'mainDirection':[0,0,0]}}","MainLightDirectionNode",0,"nonzero");
            Reject(Fixture,"ComputeDeformNode",0,"vertex-only");
            Reject(Fixture,"SampleVirtualTextureNode",11,"Connect a Virtual Texture");
            Reject(Fixture,"SampleVirtualTextureNode",11,"Cyclic virtual texture",(ctx,n)=>{
                HostTestNode(ctx,"RedirectNodeData","loop"); ctx.IncomingEdges[("loop",0)]=("loop",0); ctx.IncomingEdges[("error",1)]=("loop",0);});
            Reject(Fixture,"TerrainTexture",2,"must be constant",(ctx,n)=>ctx.IncomingEdges[("error",0)]=("v",0));
            Reject(Fixture.Replace("'_Mud'","'_Cube'"),"TerrainTexture",2,"Texture2D");
            Reject(Fixture.Replace("'_Mud'","'_Absent'"),"TerrainTexture",2,"No root graph property");
            Reject(Fixture,"TerrainTexture",2,"Ambiguous",(ctx,n)=>ctx.PropertiesById["more"]=ctx.PropertiesById["id_Mud"]);
            Reject(Fixture,"LinearBlendSkinningNode",3,"row-major",(ctx,n)=>{
                ctx.InVertexStage=true;
                HostObject(HostObject(HostSnapshot(ctx),"deformation"),"skin")["matrices"]=new List<object>{new List<object>{1d}};});
        }

        private static void HostResourceChecks()
        {
            var ctx = HostTestScene("actual-material");
            ctx.HostTestSamplers = null;
            var t = HostTestNode(ctx, "TerrainTexture","requires-material");
            CompileNodeSlot(ctx,t,2);
            HostCheck(ctx.Issues.Count==1 && ctx.Issues[0].Message.Contains("No material supplied") &&
                ctx.Issues[0].Message.Contains("slot 2"), "Available cannot succeed with only a property declaration");
            ctx = HostTestScene("absent");
            var normal = HostTestNode(ctx,"TerrainTexture","missing-normal");
            normal["m_TextureType"] = 1d;
            HostCheck(TryHostTexture(ctx,normal,1,out var id) && id.Length==0 && ctx.Issues.Count==1 &&
                ctx.Issues[0].Message.Contains("explicitly unavailable"),"absent texture cannot be sampled");
            ctx = HostTestScene("wrong-crt",Fixture.Replace("'_Prev'","'_Volume'"));
            var self = HostTestNode(ctx,"CustomTextureSelf","crt");
            HostCheck(TryHostTexture(ctx,self,5,out id) && id.Length==0 && ctx.Issues.Count==1 &&
                ctx.Issues[0].Message.Contains("Texture2D"),"CRT output dimensions checked");
            ctx = HostTestScene("invalid-uv");
            ctx.InVertexStage = true;
            HostObject(HostObject(HostSnapshot(ctx),"deformation"),"compute")["uv"]=8d;
            CompileNodeSlot(ctx,HostTestNode(ctx,"ComputeDeformNode","channel"),1);
            HostCheck(ctx.Issues.Count==1 && ctx.Issues[0].Message.Contains("deformation.uv"),"invalid deformation UV channel rejected");
        }

        private static void PipelineChecks(string filter)
        {
            bool Run(string part) => filter == null || filter == part;
            const string screen = "{'version':1,'screen':{'normalWS':'_Mud','motion':'_Packed'," +
                "'motionScale':[2,4],'motionBias':[-1,-2],'currentExposure':2,'previousExposure':4," +
                "'colorLevels':['_Prev','_Env','_Control']}}";
            if (Run("samples"))
            {
                var c = HostTestScene("buffers", screen);
                var normals = HostTestNode(c,"UniversalSampleBufferNode","normal");
                var vectors = HostTestNode(c,"UniversalSampleBufferNode","motion");
                vectors["m_BufferType"] = 1d;
                var hd = HostTestNode(c, "HDSceneColorNode","hd");
                c.IncomingEdges[("hd",1)] = ("v",0);
                var n = CompileNodeSlot(c, normals,2);
                var m = CompileNodeSlot(c, vectors,2);
                var color = CompileNodeSlot(c, hd,2);
                HostCheck(n.Width == 3 && m.Width == 2 && color.Width == 3 && c.Issues.Count == 0
                    && !c.Plan.SceneColor,"snapshot buffers and explicit pyramid");
                HostShader(c,"screen.fsh",$"vec4({n.Code},1.0)",$"vec4({m.Code},0.0,0.0)",$"vec4({color.Code},0.0)");
            }
            if (Run("live"))
            {
                var c = HostTestScene("live",null);
                c.Plan.Blend = "alpha";
                var hd = HostTestNode(c,"HDSceneColorNode","hd");
                hd["m_Exposure"] = true;
                var urp = HostTestNode(c,"UniversalSampleBufferNode","blit");
                urp["m_BufferType"] = 2d;
                var h = CompileNodeSlot(c,hd,2);
                var u = CompileNodeSlot(c,urp,2);
                HostCheck(c.Plan.SceneColor && (c.MaterialView&2)!=0 && c.Issues.Count==0 &&
                    u.Width==4 && h.Width==3 && h.Code == u.Code+".rgb" &&
                    c.FragmentFunctions.Count(t=>t.Contains("vec2 lfx_sg_attachment_uv"))==1,"live current color and alpha");
                HostShader(c,"live.fsh",$"vec4({h.Code},0.0)",u.Code);
            }
            if (Run("exposure"))
            {
                var c = HostTestScene("exposure",screen);
                var expected = new[] {"2.0","0.5","4.0","0.25"};
                for (int i=0; i<4; ++i)
                {
                    var v = HostTestNode(c,"ExposureNode","e"+i);
                    v["m_ExposureType"] = (double)i;
                    HostCheck(CompileNodeSlot(c,v,0).Code == "vec3("+expected[i]+")", "exposure mode " + i);
                }
            }
            if (Run("errors"))
            {
                void Reject(string type, string data, bool vertex, int buffer, string diagnostic)
                {
                    var c = HostTestScene(type + buffer + vertex, data);
                    c.InVertexStage = vertex;
                    c.Plan.Blend = "opaque";
                    var n = HostTestNode(c,type,type);
                    n["m_BufferType"] = (double)buffer;
                    CompileNodeSlot(c,n,type=="ExposureNode"?0:2);
                    HostCheck(c.Issues.Count==1 && c.Issues[0].Message.Contains(diagnostic),diagnostic);
                }
                Reject("UniversalSampleBufferNode",null,false,0,"snapshot missing");
                Reject("UniversalSampleBufferNode",screen,true,2,"fragment output");
                Reject("UniversalSampleBufferNode",screen,false,3,"m_BufferType");
                Reject("UniversalSampleBufferNode",screen,false,2,"transparent material");
                Reject("ExposureNode",screen.Replace("Exposure':2","Exposure':0"),false,0,"positive");
                Reject("HDSceneColorNode",screen,false,0,"transparent material");
            }
        }

        private static int Main(string[] args)
        {
            Directory.CreateDirectory(args[1]);
            Directory.SetCurrentDirectory(args[1]);
            if (args.Length > 2 && args[2]=="--pipeline")
            {
                PipelineChecks(args.Length > 3 ? args[3] : null);
                return 0;
            }
            HostResourceChecks();
            if (args.Length > 2 && args[2]=="--bindings-only") return 0;
            HostBasicChecks();
            HostBindingChecks();
            HostInvalidChecks();
            return 0;
        }
    }
}
#endif
