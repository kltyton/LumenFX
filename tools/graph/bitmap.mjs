// Canvas 2D stores premultiplied color. A material map may store four
// independent data channels, including RGB under alpha=0. Transfer the
// unpremultiplied bitmap once on import, never on a preview draw.
let transfer;
export function bitmapBytes(image) {
    const {width,height}=image;
    if(transfer===undefined) {
        const canvas=document.createElement('canvas');
        canvas.width=canvas.height=1;
        const context=canvas.getContext('webgl2',{antialias:false,depth:false,stencil:false});
        transfer=context?.createFramebuffer?context:null;
    }
    const gl=transfer;
    if(gl&&!gl.isContextLost()&&gl.getParameter(gl.MAX_TEXTURE_SIZE)>=Math.max(width,height)) {
        const texture=gl.createTexture(),frame=gl.createFramebuffer();
        try {
            if(!texture||!frame)throw new Error('无法分配材质贴图读回缓冲');
            gl.bindTexture(gl.TEXTURE_2D,texture);
            gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MIN_FILTER,gl.NEAREST);
            gl.texParameteri(gl.TEXTURE_2D,gl.TEXTURE_MAG_FILTER,gl.NEAREST);
            gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL,false);
            gl.pixelStorei(gl.UNPACK_COLORSPACE_CONVERSION_WEBGL,gl.NONE);
            gl.texImage2D(gl.TEXTURE_2D,0,gl.RGBA8,gl.RGBA,gl.UNSIGNED_BYTE,image);
            gl.bindFramebuffer(gl.FRAMEBUFFER,frame);
            gl.framebufferTexture2D(gl.FRAMEBUFFER,gl.COLOR_ATTACHMENT0,gl.TEXTURE_2D,texture,0);
            if(gl.checkFramebufferStatus(gl.FRAMEBUFFER)!==gl.FRAMEBUFFER_COMPLETE)
                throw new Error('无法读取材质贴图');
            // The first bitmap row is uploaded to texture row zero.
            const data=new Uint8Array(width*height*4);
            gl.readPixels(0,0,width,height,gl.RGBA,gl.UNSIGNED_BYTE,data);
            if(gl.getError()!==gl.NO_ERROR||gl.isContextLost())throw new Error('材质贴图读回失败');
            return {data,approximate:false};
        } finally {
            gl.deleteFramebuffer(frame);
            gl.deleteTexture(texture);
        }
    }
    const copy=document.createElement('canvas');
    copy.width=width;copy.height=height;
    const source=copy.getContext('2d');
    source.drawImage(image,0,0);
    const {data}=source.getImageData(0,0,width,height);
    return {data,approximate:data.some((v,i)=>i%4===3&&v!==255)};
}
