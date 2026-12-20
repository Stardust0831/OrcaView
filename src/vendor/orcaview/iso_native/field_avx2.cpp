// Compile only this translation unit with /arch:AVX2. No static initializers.
#include <immintrin.h>
#include <cmath>
#define OV_SIMD_UNIT
#include "gaussian_field.hpp"

namespace ovfield {
using V = __m256d;
static inline V scalar(double v){return _mm256_set1_pd(v);}
static inline V add(V a,V b){return _mm256_add_pd(a,b);}
static inline V mul(V a,V b){return _mm256_mul_pd(a,b);}
static inline V fma4(V a,V b,V c){return _mm256_fmadd_pd(a,b,c);}
static inline V sub(V a,V b){return _mm256_sub_pd(a,b);}
static inline V sq(V v){return mul(v,v);}

// Four neighbouring targets share a product. At large T the complete
// finite multipole polynomial remains, with the same tail as the scalar path.
template<int K> static __forceinline V taylor(V h, const V* f, V y) {
    if constexpr (K==0) return y;
    else return taylor<K-1>(h, f, fma4(mul(h,scalar(1./K)),y,f[K-1]));
}

template<int Order>
static void evaluate(const Product& b,const Term* terms,const double* table,
                     int count,const V* x0,const V* y0,const V* z0,V* acc) {
    const int order=Order<0?b.order:Order;
    const double* q=b.q;
    const V scale=scalar(2.*std::sqrt(b.p/pi));
    const V alpha=scalar(b.p), ratio=scalar(-2.*b.p);
    const V cutoff=scalar(65.),one=scalar(1.);

    for(int i=0;i<count;++i) {
        V x=sub(scalar(b.c[0]),x0[i]),y=sub(scalar(b.c[1]),y0[i]),z=sub(scalar(b.c[2]),z0[i]);
        V r2=fma4(x,x,fma4(y,y,sq(z))), t=mul(alpha,r2);
        V far=_mm256_cmp_pd(t,cutoff,_CMP_GE_OQ);
        int mask=_mm256_movemask_pd(far);
        // Common case for compact functions. No interpolation buffers or
        // mixed-lane blend are needed outside the full Gaussian tail.
        if constexpr (Order>=0 && Order<=2) {
            if(mask==15) {
                V inv=_mm256_div_pd(one,r2), phi=scalar(q[0]);
                if constexpr (Order>=1) {
                    V w=fma4(x,scalar(q[3]),fma4(y,scalar(q[2]),mul(z,scalar(q[1]))));
                    if constexpr (Order==2) {
                        V d=fma4(z,scalar(q[4]),fma4(y,scalar(q[5]),mul(x,scalar(q[6]))));
                        V e=fma4(y,scalar(q[7]),mul(x,scalar(q[8])));
                        V quad=fma4(z,d,fma4(y,e,mul(sq(x),scalar(q[9]))));
                        w=_mm256_fnmadd_pd(mul(scalar(3),inv),quad,add(w,scalar(b.trace)));
                    }
                    phi=_mm256_fnmadd_pd(inv,w,phi);
                }
                acc[i]=_mm256_fnmadd_pd(_mm256_sqrt_pd(inv),phi,acc[i]);
                continue;
            }
        }
        V s[L+1];
        if(mask!=15) {
            // For mixed groups clamp only the interpolation index of far lanes.
            V tc=_mm256_min_pd(t,cutoff);
            __m128i n=_mm256_cvtpd_epi32(mul(tc,scalar(16.)));
            V offset=sub(mul(_mm256_cvtepi32_pd(n),scalar(1./16.)),tc);
            n=_mm_mullo_epi32(n,_mm_set1_epi32(L+9));
            V f[L+9];
            for(int k=0;k<=order+8;++k) f[k]=_mm256_i32gather_pd(table+k,n,8);
            V gain=scale;
            for(int j=0;j<=order;++j) {
                s[j]=mul(gain,taylor<8>(offset,f+j,f[j+8]));
                gain=mul(gain,ratio);
            }
        }
        if(mask) {
            V inv=_mm256_div_pd(one,_mm256_blendv_pd(one,r2,far));
            V v=_mm256_sqrt_pd(inv);
            for(int k=0;k<=order;++k) {
                s[k]=mask==15?v:_mm256_blendv_pd(s[k],v,far);
                v=mul(v,mul(inv,scalar(-(2*k+1))));
            }
        }
        V value=mul(s[0],scalar(q[0]));
        if(order>=1)
            value=fma4(s[1],fma4(x,scalar(q[3]),fma4(y,scalar(q[2]),mul(z,scalar(q[1])))),value);
        if(order>=2) {
            V d=fma4(z,scalar(q[4]),fma4(y,scalar(q[5]),mul(x,scalar(q[6]))));
            V e=fma4(y,scalar(q[7]),mul(x,scalar(q[8])));
            value=fma4(s[2],fma4(z,d,fma4(y,e,mul(sq(x),scalar(q[9])))),value);
            value=fma4(s[1],scalar(b.trace),value);
        }
        if(order>2) {
            V X[L+1]={one,x},Y[L+1]={one,y},Z[L+1]={one,z};
            for(int k=2;k<=order;++k) {X[k]=mul(X[k-1],x);Y[k]=mul(Y[k-1],y);Z[k]=mul(Z[k-1],z);}
            for(size_t a=b.first;a<b.end;++a) {
                const Term& h=terms[a];
                value=fma4(mul(X[h.i],Y[h.j]),mul(Z[h.k],mul(s[h.n],scalar(h.weight))),value);
            }
        }
        acc[i]=sub(acc[i],value);
    }
}

// Packed input and output stay in L1 across all product blocks.
void field4(const Model& m,const double* table,int begin,int end,const double* pts,
            double* out,const std::atomic<bool>& cancel) {
    alignas(32) double x[128],y[128],z[128],charge[128];
    const int count=(end-begin+3)/4;
    for(int i=0;i<count*4;++i) {
        int j=std::min(i+begin,end-1);
        x[i]=pts[3*j]; y[i]=pts[3*j+1]; z[i]=pts[3*j+2]; charge[i]=out[j];
    }
    V *X=(V*)x,*Y=(V*)y,*Z=(V*)z,*A=(V*)charge;
    auto dispatch=[&](const Product& b) {
        switch(b.order) {
            case 0:evaluate<0>(b,nullptr,table,count,X,Y,Z,A);break;
            case 1:evaluate<1>(b,nullptr,table,count,X,Y,Z,A);break;
            case 2:evaluate<2>(b,nullptr,table,count,X,Y,Z,A);break;
            case 3:evaluate<3>(b,m.terms.data(),table,count,X,Y,Z,A);break;
            case 4:evaluate<4>(b,m.terms.data(),table,count,X,Y,Z,A);break;
            default:evaluate<-1>(b,m.terms.data(),table,count,X,Y,Z,A);break;
        }
    };
    for (const auto& root:m.roots) {
        if(cancel) return;
        V nearest=scalar(1.e100);
        for(int k=0;k<count;++k) {
            V dx=sub(X[k],scalar(root.c[0])),dy=sub(Y[k],scalar(root.c[1])),dz=sub(Z[k],scalar(root.c[2]));
            nearest=_mm256_min_pd(nearest,fma4(dx,dx,fma4(dy,dy,sq(dz))));
        }
        alignas(32) double d[4]; _mm256_store_pd(d,nearest);
        double r=std::min(std::min(d[0],d[1]),std::min(d[2],d[3]));
        for(const auto& node:root.shells){
            if(node.members.empty()) continue;
            if(r>node.cutoff2 && node.members.size()>2) dispatch(node.moment);
            else for(auto j:node.members) dispatch(m.products[j]);
        }
    }
    for(size_t j=0;j<m.direct.size();++j) {
        if(!(j%128) && cancel) return;
        dispatch(m.products[m.direct[j]]);
    }
    for(int i=0;i<end-begin;++i) out[begin+i]=charge[i];
}

template<int order>
static void line4(double* row,const double* dz,const double* ez,int n,const double* c){
    int j=0;
    for(;j+4<=n;j+=4) {
        V z=_mm256_loadu_pd(dz+j),v=scalar(c[order]);
        for(int k=order-1;k>=0;--k) v=fma4(v,z,scalar(c[k]));
        _mm256_storeu_pd(row+j,fma4(v,_mm256_loadu_pd(ez+j),_mm256_loadu_pd(row+j)));
    }
    for(;j<n;++j) {
        double v=c[order];
        for(int k=order-1;k>=0;--k) v=v*dz[j]+c[k];
        row[j]+=v*ez[j];
    }
}

void density4(double* row,const double* dz,const double* ez,int n,const double* c,int l) {
    switch(l) {
        case 0:line4<0>(row,dz,ez,n,c);break;
        case 1:line4<1>(row,dz,ez,n,c);break;
        case 2:line4<2>(row,dz,ez,n,c);break;
        case 3:line4<3>(row,dz,ez,n,c);break;
        case 4:line4<4>(row,dz,ez,n,c);break;
    }
}
}
