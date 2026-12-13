#version 330

uniform sampler2D LayerSampler;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    fragColor = texture(LayerSampler, texCoord);
}
