#version 120

uniform vec3 uCellOrigin;
uniform vec3 uScanOrigin;
uniform vec3 uScanAxis;

varying vec3 vWorldPosition;
varying float vScanDistance;
varying vec4 vVertexColor;
varying vec2 vTexCoord;

void main() {
    vWorldPosition = uCellOrigin + gl_Vertex.xyz;
    vScanDistance = dot(vWorldPosition - uScanOrigin, uScanAxis);
    vVertexColor = gl_Color;
    vTexCoord = gl_MultiTexCoord0.st;
    gl_Position = ftransform();
}
