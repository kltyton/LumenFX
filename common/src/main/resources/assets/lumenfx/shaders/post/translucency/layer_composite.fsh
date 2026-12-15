#version 330

uniform sampler2D TranslucencyLayer;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    fragColor = texture(TranslucencyLayer, texCoord);
}
