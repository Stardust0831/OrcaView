// CPU renderer for the Python viewer. The C ABI accepts immutable, owned NumPy buffers.
// No Qt, file access, external renderer or global scene state.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <vector>
#include <numeric>
#include <memory>
#include <stdexcept>

#ifdef _WIN32
#define OV extern "C" __declspec(dllexport)
#else
#define OV extern "C" __attribute__((visibility("default")))
#endif

namespace {
struct V {
    float x,y,z;
    float operator[](int i) const {return i==0?x:(i==1?y:z);}
    V operator+(V b) const {return {x+b.x,y+b.y,z+b.z};}
    V operator-(V b) const {return {x-b.x,y-b.y,z-b.z};}
    V operator*(float t) const {return {x*t,y*t,z*t};}
    V operator*(V b) const {return {x*b.x,y*b.y,z*b.z};}
    V operator/(float t) const {return *this*(1.f/t);}
};
V lo(V a,V b){return {std::min(a.x,b.x),std::min(a.y,b.y),std::min(a.z,b.z)};}
V hi(V a,V b){return {std::max(a.x,b.x),std::max(a.y,b.y),std::max(a.z,b.z)};}
float dot(V a,V b){return a.x*b.x+a.y*b.y+a.z*b.z;}
V cross(V a,V b){return {a.y*b.z-a.z*b.y,a.z*b.x-a.x*b.z,a.x*b.y-a.y*b.x};}
V unit(V a){return a/std::sqrt(std::max(1.e-20f,dot(a,a)));}
float sat(float x){return std::clamp(x,0.f,1.f);}
V read(const float *a){return {a[0],a[1],a[2]};}
struct Vertex {V p,n,rgb;float opacity, spec, gloss, clip;};
static_assert(sizeof(Vertex)==13*sizeof(float));
struct Face {uint32_t a,b,c;};
struct Box {
    V bottom={1.e30f,1.e30f,1.e30f},top={-1.e30f,-1.e30f,-1.e30f};
    void add(V a){bottom=lo(bottom,a);top=hi(top,a);}
    bool hit(V o,V inv,float stop) const {
        V u=(bottom-o)*inv,v=(top-o)*inv;
        V a=lo(u,v),b=hi(u,v);
        return std::max(std::max(a.x,a.y),std::max(a.z,0.f))<=std::min(std::min(b.x,b.y),std::min(b.z,stop));
    }
};
struct Node {Box box;int start=0,count=0,right=0,axis=0;};
struct Hit {int id=-1;float t=1.e12f,u=0,v=0;};
struct Random {
    uint32_t x;
    float value(){ x^=x<<13; x^=x>>17;x^=x<<5;return (x>>8)*(1.f/16777216.f);}
    V disk(V axis,float h) {
        V a=unit(cross(axis,std::abs(axis.z)<.88f ? V{0,0,1}:V{1,0,0}));
        float r=std::sqrt(value()), t=6.2831853f*value();
        return a*(r*std::cos(t)*h)+cross(axis,a)*(r*std::sin(t)*h);
    }
};
struct Scene {
    const Vertex *p;
    const Face *f;
    std::vector<Node> tree;
    std::vector<int> order;
    std::vector<V> centers;
    V normal;
    float clip;
    int build(int start,int end) {
        Node n;
        Box c;
        int id=int(tree.size());
        tree.push_back(n);
        for(int k=start;k<end;k++){
            int i=order[k];Face t=f[i];
            n.box.add(p[t.a].p);n.box.add(p[t.b].p);n.box.add(p[t.c].p);
            c.add(centers[i]);
        }
        if(end-start<=6){ n.start=start;n.count=end-start; }
        else {
            V d=c.top-c.bottom;
            int axis=d.x>d.y?(d.x>d.z?0:2):(d.y>d.z?1:2);
            int mid=(start+end)/2;
            std::nth_element(order.begin()+start,order.begin()+mid,order.begin()+end,
                [this,axis](int a,int b){return centers[a][axis]<centers[b][axis];});
            n.axis=axis;
            build(start,mid);
            n.right=build(mid,end);
        }
        tree[id]=n;
        return id;
    }
    Scene(const Vertex *vertices,int nv,const Face *faces,int nt,const float* plane):
        p(vertices),f(faces),order(nt),centers(nt),normal(read(plane)),clip(plane[3]){
        std::iota(order.begin(),order.end(),0);
        for(int k=0;k<nt;k++){
            Face t=f[k];
            if(t.a>=uint32_t(nv)||t.b>=uint32_t(nv)||t.c>=uint32_t(nv)) throw std::invalid_argument("face");
            centers[k]=(p[t.a].p+p[t.b].p+p[t.c].p)/3.f;
        }
        tree.reserve(nt);
        build(0,nt);
        centers.clear(); centers.shrink_to_fit();
    }
    Hit hit(V o,V d,float max_t=1.e10f,bool shadow=false) const {
        auto inv=[](float v){return std::abs(v)<1.e-18f?std::copysign(1.e18f,v):1.f/v;};
        V inverse={inv(d.x),inv(d.y),inv(d.z)};
        Hit h; h.t=max_t;
        int todo[64]={0},size=1;
        while(size){
            int id=todo[--size];
            const Node &n=tree[id];
            if(!n.box.hit(o,inverse,h.t))continue;
            if(!n.count) {
                bool rev=d[n.axis]<0;
                todo[size++]=rev?id+1:n.right;
                todo[size++]=rev?n.right:id+1;
                continue;
            }
            for(int k=n.start;k<n.start+n.count;k++) {
                int i=order[k];Face tri=f[i];
                const Vertex &a=p[tri.a];
                V e1=p[tri.b].p-a.p,e2=p[tri.c].p-a.p;
                V q=cross(d,e2);float det=dot(e1,q);
                if(std::abs(det)<1.e-12f)continue;
                float rdet=1.f/det;
                V t=o-a.p;
                float u=dot(t,q)*rdet;
                if(u<0||u>1)continue;
                V r=cross(t,e1);float v=dot(r,d)*rdet;
                if(v<0||u+v>1)continue;
                float dist=dot(r,e2)*rdet;
                if(dist<.00002f||dist>=h.t)continue;
                if(a.clip && dot(normal,o+d*dist)>clip)continue;
                h={i,dist,u,v};
                if(shadow && a.opacity>=.999f)return h;
            }
        }
        return h;
    }
    float transmission(V o,V d,float dist) const {
        float weight=1.f;
        for(int i=0; i<10 && weight>.002f && dist>0; ++i){
            Hit h=hit(o,d,dist,true);
            if(h.id<0)break;
            weight*=1.f-p[f[h.id].a].opacity;
            o=o+d*(h.t+.00025f);
            dist-=h.t+.00025f;
        }
        return weight;
    }
    V radiance(V o,V d,V light,Random &random,float &alpha) const {
        float remain=1.f;
        V rgb={};
        for(int layer=0;layer<16&&remain>.001f;++layer){
            Hit h=hit(o,d);
            if(h.id<0)break;
            Face tri=f[h.id];
            const auto &a=p[tri.a],&b=p[tri.b],&c=p[tri.c];
            float w=1.f-h.u-h.v;
            V n=unit(a.n*w+b.n*h.u+c.n*h.v);
            if(dot(n,d)>0)n=n*(-1.f);
            V color=a.rgb*w+b.rgb*h.u+c.rgb*h.v;
            V point=o+d*h.t;
            if(a.spec>=0){
                V offset=point+n*.00055f;
                V disk=random.disk(n,1.f);
                V ao_dir=disk+n*std::sqrt(sat(1-dot(disk,disk)));
                float ao=transmission(offset,ao_dir,3.5f);
                V key=unit(light+random.disk(light,.33f));
                float diffuse=sat(dot(n,key));
                float visibility=diffuse>0?transmission(offset,key,1.e6f):0;
                float sky=.57f+.20f*sat(-dot(n,d));
                float shade=sky*(.55f+.45f*ao)+.34f*visibility*diffuse;
                float spec=a.spec*visibility*std::pow(sat(dot(n,unit(key-d))),a.gloss);
                color=color*shade+V{1,1,1}*spec;
            }
            rgb=rgb+color*(a.opacity*remain);
            remain*=1-a.opacity;
            o=point+d*.00025f;
        }
        alpha=1-remain;
        return rgb;
    }
};
}

OV void *ov_scene(const Vertex *verts,int nv,const Face *faces,int nt,const float *plane) {
    if(!verts||!faces||!plane||nv<=0||nt<=0)return nullptr;
    try{return new Scene(verts,nv,faces,nt,plane);}catch(...){return nullptr;}
}
OV void ov_free(void *scene){delete static_cast<Scene*>(scene);}
OV int64_t ov_tile(void *scene,const float *camera,int width,int height,int x0,int y0,int x1,int y1,
                   int samples,float *output) {
    auto &bvh=*static_cast<Scene*>(scene);
    V base=read(camera),dx=read(camera+3),dy=read(camera+6),origin=read(camera+9),light=unit(read(camera+12));
    bool perspective=camera[15]>0;
    int64_t used=0;
    for(int y=y0;y<y1;y++)for(int x=x0;x<x1;x++){
        V sum={};float alpha=0,avg=0,m2=0;
        int count=0;
        // Seed by global pixel, not tile position or worker order.
        Random r{(uint32_t(y*width+x)+1)*0x9e3779b9u|1u};
        for(int k=0;k<samples;k++){
            float u=(float(x)+((k%2)+r.value())*.5f)/float(width);
            float v=(float(y)+(((k/2)%2)+r.value())*.5f)/float(height);
            V pixel=base+dx*u+dy*v;
            V o=perspective?origin:pixel+origin;
            float a;
            V col=bvh.radiance(o,unit(pixel-o),light,r,a);
            sum=sum+col;alpha+=a;count++;
            float l=dot(col,V{.2126f,.7152f,.0722f})+.35f*a;
            float delta=l-avg; avg+=delta/count; m2+=delta*(l-avg);
            if(count==4 && alpha==0)break;
            if(count>=8 && count%4==0 && m2<.00012f*(count-1))break;
        }
        float *dst=output+4*(y*width+x);
        dst[0]=sum.x/count;dst[1]=sum.y/count;dst[2]=sum.z/count;dst[3]=alpha/count;
        used+=count;
    }
    return used;
}
