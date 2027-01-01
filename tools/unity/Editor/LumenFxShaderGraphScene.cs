#if UNITY_EDITOR
using System;
using System.Collections.Generic;

namespace LumenFx.UnityExport
{
    internal static partial class LumenFxShaderGraphCompiler
    {
        private static Expr? EvaluateScene(CompileContext ctx, Dictionary<string, object> node, int port, string type)
        {
            string V(int input, int width = 1) => InputWidth(ctx, node, input, width).Code;
            switch (type)
            {
                case "FogNode":
                {
                    if (ctx.InVertexStage) return NodeError(ctx, node, port, "Fog requires a fragment output.");
                    string fogSample = "lfx_material_fog()";
                    if (ctx.IncomingEdges.ContainsKey((GetString(node, "m_ObjectId"), 2)))
                    {
                        ctx.AddFunction(@"vec4 lfx_sg_fog_at(vec3 worldPosition) {
#if LFX_APPLY_FOG
    return lfx_scene_fog(worldPosition * vec3(1,1,-1));
#else
    return vec4(0,0,0,1);
#endif
}");
                        fogSample = $"lfx_sg_fog_at(({ModelMatrix(ctx)} * vec4({V(2, 3)},1)).xyz)";
                    }
                    if (port == 1) return new Expr($"(1.0-({fogSample}).a)", 1);
                    ctx.AddFunction(@"vec4 lfx_sg_fog_color(vec4 fog) {
    float density = clamp(1.0-fog.a,0.0,1.0);
    return vec4(fog.rgb/max(density,1e-6),density);
}");
                    return new Expr($"lfx_sg_fog_color({fogSample})", 4);
                }
                case "RefractNode":
                {
                    bool safe = !node.ContainsKey("m_RefractMode") || GetInt(node, "m_RefractMode") == 1;
                    ctx.AddFunction(@"vec4 lfx_sg_refraction(vec3 i,vec3 n,float a,float b,bool safeMode) {
    a=max(1.0,a); b=max(1.0,b);
    float ratio=a/b, c=clamp(-dot(i,n),-1.0,1.0);
    float square=1.0-ratio*ratio*(1.0-c*c);
    if (square<0.0 && !safeMode) return vec4(reflect(i,n),1.0);
    float ct=sqrt(max(0.0,square));
    vec3 ray=(i+n*c)*ratio-n*ct;
    float intensity=0.0;
    if (a<=b) {
        float r=(b-a)/(b+a);
        intensity=(1.0-r*r)*(1.0-pow(1.0-c,5.0));
    } else if (square>=0.0) {
        vec2 x=vec2(a,b)*abs(c), y=vec2(b,a)*ct;
        vec2 f=(x-y)/max(x+y,vec2(1e-7));
        intensity=dot(f,f)*0.5;
    }
    return vec4(ray,clamp(intensity,0.0,1.0));
}");
                    string call = $"lfx_sg_refraction({V(0, 3)},{V(1, 3)},{V(2)},{V(3)},{(safe ? "true" : "false")})";
                    return port == 5 ? new Expr(call + ".w", 1) : new Expr(call + ".xyz", 3);
                }
                case "CameraNode":
                    if (port == 0)
                    {
                        ctx.MaterialView |= 8;
                        return new Expr("lfx_sg_mc_to_unity_pos(lfx_sg_abs_world_cam_mc())", 3);
                    }
                    if (port == 1)
                    {
                        if (!ctx.InVertexStage) ctx.FragmentNeedsModelView = true;
                        return new Expr("lfx_sg_mc_to_unity_dir(normalize(transpose(mat3(ModelViewMat)) * vec3(0,0,-1)))", 3);
                    }
                    if (port == 6 || port == 7)
                    {
                        if (!ctx.InVertexStage) ctx.FragmentNeedsProjection = true;
                        int i = port - 6;
                        return new Expr($"(abs(ProjMat[3][3]) > 0.5 ? 2.0/max(abs(ProjMat[{i}][{i}]),1e-8) : 0.0)", 1);
                    }
                    if (port < 2 || port > 7) return NodeError(ctx, node, port, "Invalid camera port.");
                    break;
                case "ScreenNode":
                case "SceneColorNode":
                case "SceneDepthNode":
                case "SceneDepthDifferenceNode":
                case "DitherNode":
                    break;
                default: return null;
            }

            if (ctx.InVertexStage)
                return NodeError(ctx, node, port, "Viewport and framebuffer samples require a fragment output.");
            ctx.AddHelper("screen_uv");
            if (type == "ScreenNode") return new Expr(port == 0 ? "(1.0/Geometry.w)" : "(1.0/CameraUp.w)", 1);
            if (type == "CameraNode")
            {
                BindViewDepth(ctx);
                return new Expr(port == 2 ? "(DepthTransform.z==0.0 ? 1.0 : 0.0)"
                    : port == 3 ? "lfx_sg_near_plane()" : port == 4 ? "lfx_sg_far_plane()" : "lfx_sg_depth_sign()", 1);
            }
            bool difference = type == "SceneDepthDifferenceNode";
            int uvPort = difference || type == "DitherNode" ? 1 : 0;
            string uv = Cast(Input(ctx, node, uvPort, new Expr("lfx_sg_screen_uv()", 2)), 2).Code;
            if (type == "DitherNode")
            {
                // A 4x4 ordered threshold in the source's bottom-left screen convention.
                ctx.AddFunction(@"float lfx_sg_dither(vec2 uv) {
    ivec2 p=ivec2(floor(uv/vec2(Geometry.w,CameraUp.w))) & 3;
    const int thresholds[16]=int[16](1,9,3,11,13,5,15,7,4,12,2,10,16,8,14,6);
    return float(thresholds[p.x*4+p.y])/17.0;
}");
                Expr input = Input(ctx, node, 0);
                return new Expr($"(({input.Code}) - lfx_sg_dither({uv}))", input.Width);
            }
            if (type == "SceneColorNode")
            {
                if (ctx.Plan.Blend == "opaque")
                    return NodeError(ctx, node, port, "Scene Color requires a transparent material with a captured background. Change the target Surface Type.");
                return CapturedBackground(ctx, uv, 3);
            }
            BindAttachmentUv(ctx);

            int mode = GetInt(node, "m_DepthSamplingMode");
            if (mode < 0 || mode > 2) return NodeError(ctx, node, port, "Unknown scene depth mode.");
            ctx.Plan.SceneDepth = true;
            string sample = $"texture(SceneDepthSampler,lfx_sg_attachment_uv({uv})).r";
            if (mode == 1 && !difference) return new Expr(sample, 1);
            BindViewDepth(ctx);
            string metres = $"lfx_sg_view_depth({sample})";
            if (!difference)
                return new Expr(mode == 0 ? $"({metres}/max(lfx_sg_far_plane(),1e-6))" : metres, 1);
            string distance;
            if (FindSlot(ctx, node, 2) == null && !ctx.IncomingEdges.ContainsKey((GetString(node, "m_ObjectId"), 2)))
                distance = "lfx_sg_view_depth(gl_FragCoord.z)";
            else distance = $"length({V(2, 3)})";
            if (mode == 1)
                return new Expr($"(lfx_sg_depth_sign()*({sample}-lfx_sg_device_depth({distance})))", 1);
            string scene = mode == 0 ? $"({metres}/max(lfx_sg_far_plane(),1e-6))" : metres;
            string current = mode == 0 ? $"(({distance}-lfx_sg_near_plane())/max(lfx_sg_far_plane()-lfx_sg_near_plane(),1e-6))" : distance;
            return new Expr($"(lfx_sg_depth_sign()*({current}-{scene}))", 1);
        }

        private static void BindViewDepth(CompileContext ctx)
        {
            // ParticleSceneDepth supplies centimetres and supports both projections.
            ctx.Plan.DepthProjection = true;
            ctx.AddFunction(@"float lfx_sg_view_depth(float z) {
    vec4 t=DepthTransform;
    float d=z*t.z-t.w;
    return (z*t.x+t.y+1.0/(abs(d)<1e-12?1e-12:d))*0.01;
}
float lfx_sg_device_depth(float metres) {
    vec4 t=DepthTransform;
    float cm=metres*100.0-t.y;
    return t.z==0.0 ? (cm+1.0/t.w)/t.x : (1.0/max(cm,1e-8)+t.w)/t.z;
}
float lfx_sg_depth_sign() { return lfx_sg_view_depth(0.0)>lfx_sg_view_depth(1.0)?-1.0:1.0; }
float lfx_sg_near_plane() { return min(lfx_sg_view_depth(0.0),lfx_sg_view_depth(1.0)); }
float lfx_sg_far_plane() { return max(lfx_sg_view_depth(0.0),lfx_sg_view_depth(1.0)); }");
        }
    }
}
#endif
