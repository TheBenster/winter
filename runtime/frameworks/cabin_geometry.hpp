#pragma once
#include <algorithm>
#include <cmath>

namespace machlator::frameworks::cabins {
struct Vec {
    float x{}, y{}, z{};
    Vec operator+(Vec v) const { return {x+v.x,y+v.y,z+v.z}; }
    Vec operator-(Vec v) const { return {x-v.x,y-v.y,z-v.z}; }
    Vec operator*(float f) const { return {x*f,y*f,z*f}; }
};
struct Rotation { float x{},y{},z{},w{1}; };
struct Box { Vec center, extents; };
struct Matrix { float a[16]{}; }; // Unity Matrix4x4, column-major
static_assert(sizeof(Vec)==12 && sizeof(Rotation)==16 && sizeof(Box)==24 && sizeof(Matrix)==64);
inline float dot(Vec a, Vec b) { return a.x*b.x + a.y*b.y + a.z*b.z; }
inline Vec forward(Rotation q) {
    return {2*(q.x*q.z+q.w*q.y),2*(q.y*q.z-q.w*q.x),1-2*(q.x*q.x+q.y*q.y)};
}
inline Rotation yaw(float radians) { return {0,std::sin(radians/2),0,std::cos(radians/2)}; }
inline Rotation face(Vec d) { return yaw(std::atan2(d.x,d.z)); }
inline Vec right(Vec n) { return {n.z,0,-n.x}; }
inline constexpr Vec lift{0,80,0};
struct Cabin {
    const char* id;
    const char* scene;
    Vec origin, enter, leave;
    float degrees;
    Rotation orientation() const { return yaw(degrees * 0.01745329252f); }
};

// Adapted with permission from karsontr13/TLD-Seamless-Interiors, c3e8eb5,
// Core/InteriorCatalog.cs and Model/InteriorConfig.cs. All positions are world metres.
inline constexpr Cabin lake[] = {
    {"LakeCabinA_1","LakeCabinA",{1478.075f,21.0898f,-30.7528f},{1476.362f,22.86f,-29.715f},{1476.41f,21.653f,-30.0735f},0},
    {"LakeCabinA_2","LakeCabinA",{1597.326f,18.8208f,48.1249f},{1596.768f,20.5929f,50.0738f},{1598.148f,19.6257f,50.4385f},45},
    {"LakeCabinA_3","LakeCabinA",{1676.427f,20.0027f,294.8809f},{1674.609f,21.7748f,295.9812f},{1674.267f,20.8077f,293.0156f},0},
    {"LakeCabinF_1","LakeCabinF",{1630.82f,19.5224f,79.1229f},{1628.317f,21.2894f,80.4988f},{1627.907f,19.6558f,81.6902f},120},
    {"LakeCabinE_1","LakeCabinE",{1617.083f,19.3323f,65.0903f},{1615.743f,21.1044f,66.2781f},{1615.258f,19.7538f,65.8742f},45},
    {"LakeCabinB_1","LakeCabinB",{1466.763f,20.0836f,-45.2958f},{1469.62f,21.8336f,-45.2959f},{1469.903f,21.2886f,-44.5908f},270},
    {"LakeCabinD_1","LakeCabinD",{1452.142f,20.3068f,-48.6879f},{1452.271f,22.0907f,-50.4605f},{1452.652f,21.2856f,-51.0189f},270}
};
inline constexpr const Cabin& lakeCabinD=lake[6];
inline const Cabin* nearDoor(Vec p) {
    const Cabin* closest = nullptr;
    float limit = 3.5f*3.5f;
    for (auto& c : lake) {
        Vec d = p-c.leave;
        float sq = dot(d,d);
        if (sq < limit) { closest = &c; limit = sq; }
    }
    return closest;
}

struct Pane { Vec center,normal; float width{},height{}; };
inline Pane paneFor(const Cabin& c, Box box) {
    Vec a = forward(c.orientation()), b = right(a);
    Vec offset = box.center - (c.origin+lift);
    Vec n = std::abs(dot(offset,a)) > std::abs(dot(offset,b)) ? a : b;
    if (dot(n,offset)<0) n = n * -1;
    Vec r = right(n);
    float width = 2*std::max(std::abs(r.x)>0.01f ? box.extents.x/std::abs(r.x) : 0,
                             std::abs(r.z)>0.01f ? box.extents.z/std::abs(r.z) : 0);
    return {box.center,n,width,box.extents.y*2};
}
inline bool plausible(const Pane& p) {
    return p.width>0.18f && p.width<2.6f && p.height>0.22f && p.height<2.5f;
}
// The near plane sits beyond the exterior wall. Scale the glass frustum to that
// plane so the ray through each corner stays fixed when the player moves.
inline bool project(const Pane& pane, Vec eye, Matrix& out, float& nearClip) {
    Vec v = pane.center-eye;
    float d=dot(v,pane.normal);
    if (!(d>0.06f && d<14) || !plausible(pane)) return false;
    float farClip=400;
    nearClip=d+0.45f;
    out={};
    out.a[0]=2*d/pane.width;
    out.a[5]=2*d/pane.height;
    out.a[8]=2*dot(v,right(pane.normal))/pane.width;
    out.a[9]=2*v.y/pane.height;
    out.a[10]=-(farClip+nearClip)/(farClip-nearClip);
    out.a[11]=-1;
    out.a[14]=-2*farClip*nearClip/(farClip-nearClip);
    return true;
}
} // namespace machlator::frameworks::cabins
