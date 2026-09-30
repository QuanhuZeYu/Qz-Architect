#version 120

uniform sampler2D uAtlas;
uniform float uScanBand;
uniform float uScanStrength;
uniform vec4 uStateTint;
uniform float uGlobalOpacity;
uniform vec4 uScanColor;

varying vec3 vWorldPosition;
varying float vScanDistance;
varying vec4 vVertexColor;
varying vec2 vTexCoord;

void main() {
    vec4 base = texture2D(uAtlas, vTexCoord) * vVertexColor * uStateTint;
    float highlight = 1.0 - smoothstep(0.0, uScanBand, abs(vScanDistance));
    vec3 color = mix(base.rgb, uScanColor.rgb, highlight * uScanStrength);
    gl_FragColor = vec4(color, base.a * uGlobalOpacity);
}
