package ru.eutonics.arart;

/** Meters in the AR world. The anchor's +Y is the outward wall normal. */
public final class WallGeometry {
    private WallGeometry() {}
    public static boolean validCm(float cm) {
        return Float.isFinite(cm) && cm >= 5f && cm <= 350f;
    }

    // Depth is distance along camera -Z, not distance along the viewing ray.
    public static float[] unproject(float u,float v,int mm,float[] projection){
        if(mm<300 || mm>6000 || u<0 || u>=1 || v<0 || v>=1)return null;
        float z=mm*.001f;
        return new float[]{(2*u-1+projection[8])*z/projection[0],
                (1-2*v+projection[9])*z/projection[5],-z};
    }

    public static boolean validDistance(float cm){
        return Float.isFinite(cm) && cm>=45 && cm<=600;
    }

    // The distance is perpendicular to the wall, even for an off-centre tap.
    public static float[] intersectWall(float[] eye,float[] ray,float[] normal,float distance){
        float dot=-(normal[0]*ray[0]+normal[2]*ray[2]);
        if(!(dot>.15f && distance>.05f))return null;
        float k=distance/dot;
        if(!Float.isFinite(k) || k>10)return null;
        return new float[]{eye[0]+k*ray[0],eye[1]+k*ray[1],eye[2]+k*ray[2]};
    }

    public static int medianDepth(int[] depths,int count) {
        if(count<5)return 0;
        java.util.Arrays.sort(depths,0,count);
        int middle=depths[count/2];
        int agree=0;
        for(int i=0;i<count;i++)if(Math.abs(depths[i]-middle)<=60)agree++;
        return agree>=5?middle:0;
    }

    // Compare planes in world coordinates. Intersect the current ray with the
    // averaged plane, so moving sideways does not drag the target behind the reticle.
    public static final class WallSamples {
        private record Sample(long time,float[] point,float[] normal) {}
        private final Sample[] history=new Sample[6];
        private int index;
        private long last=-1;

        public void clear(){
            java.util.Arrays.fill(history,null);
            last=-1;
            index=0;
        }

        public float[] add(long time,float[] point,float[] normal,float[] eye){
            if(time<last)clear();
            if(time!=last){
                history[index]=new Sample(time,point,normal);
                index=(index+1)%history.length;
                last=time;
            }
            float dx=point[0]-eye[0],dy=point[1]-eye[1],dz=point[2]-eye[2];
            float distance=(float)Math.sqrt(dx*dx+dy*dy+dz*dz);
            if(!(distance>=.45f && distance<=3.5f))return null;
            float total=0,nx=0,nz=0;
            int count=0;
            long oldest=time;
            for(Sample s:history){
                if(s==null || time-s.time>950_000_000L)continue;
                float x=s.normal[0],z=s.normal[2];
                if(x*normal[0]+z*normal[2]<.978f)continue;
                float denom=x*dx+z*dz;
                if(denom>-.4f*distance)continue;
                float scale=(x*(s.point[0]-eye[0])+z*(s.point[2]-eye[2]))/denom;
                if(Math.abs(scale-1)*distance>.08f)continue;
                total+=scale;
                nx+=x;
                nz+=z;
                count++;
                oldest=Math.min(oldest,s.time);
            }
            if(count<4 || time-oldest<250_000_000L)return null;
            float scale=total/count,len=(float)Math.hypot(nx,nz);
            return new float[]{eye[0]+dx*scale,eye[1]+dy*scale,eye[2]+dz*scale,nx/len,nz/len};
        }
    }

    // Estimate a wall from four depth samples in world space. Keep the canvas upright.
    public static float[] wallNormal(float[] center, float[] left, float[] right,
                                     float[] top, float[] bottom, float[] eye) {
        float ax=right[0]-left[0], ay=right[1]-left[1], az=right[2]-left[2];
        float bx=top[0]-bottom[0], by=top[1]-bottom[1], bz=top[2]-bottom[2];
        float x=ay*bz-az*by, y=az*bx-ax*bz, z=ax*by-ay*bx;
        float len=(float)Math.hypot(x,z);
        if(!Float.isFinite(len) || len<.0004f || !(Math.abs(y)<.32f*len)) return null;
        x/=len; z/=len;
        float dx=eye[0]-center[0], dz=eye[2]-center[2];
        float facing=x*dx+z*dz;
        if(!(Math.abs(facing)>.25f && Math.abs(facing)>.4f*Math.hypot(dx,dz))) return null;
        for(float[] point:new float[][]{left,right,top,bottom}){
            float offset=x*(point[0]-center[0])+z*(point[2]-center[2]);
            if(!(Math.abs(offset)<.07f)) return null;
        }
        return facing>0 ? new float[]{x,0,z} : new float[]{-x,0,-z};
    }

    // Center crop without stretching. The bitmap starts at the top left.
    public static void textureUv(int pixelsWide, int pixelsHigh, float w, float h, float[] uv) {
        float ratio = (w * pixelsHigh) / (h * pixelsWide);
        float x = .5f * (1f - Math.min(1f, ratio));
        float y = .5f * (1f - Math.min(1f, 1f / ratio));
        uv[0] = x;     uv[1] = 1-y;
        uv[2] = 1-x;   uv[3] = 1-y;
        uv[4] = x;     uv[5] = y;
        uv[6] = 1-x;   uv[7] = y;
    }

    /** Column-major matrix from an XY quad [-0.5,+0.5] to a vertically aligned wall. */
    public static boolean model(float[] normal, float[] position, float widthCm,
                                float heightCm, float[] out) {
        if (!validCm(widthCm) || !validCm(heightCm)) return false;
        float len = (float)Math.sqrt(normal[0]*normal[0] + normal[1]*normal[1] + normal[2]*normal[2]);
        if (!Float.isFinite(len) || len < 0.001f) return false;
        float nx = normal[0]/len, ny = normal[1]/len, nz = normal[2]/len;
        float horizontal = (float)Math.sqrt(nx*nx + nz*nz);
        if (horizontal < 0.75f) return false; // Reject mostly horizontal surfaces.
        float rx = nz/horizontal, rz = -nx/horizontal;
        // up = normal cross right; its world-Y component is positive.
        float ux = ny*rz, uy = nz*rx - nx*rz, uz = -ny*rx;
        float w = widthCm/100f, h = heightCm/100f;
        out[0] = rx*w; out[1] = 0; out[2] = rz*w; out[3] = 0;
        out[4] = ux*h; out[5] = uy*h; out[6] = uz*h; out[7] = 0;
        out[8] = nx; out[9] = ny; out[10] = nz; out[11] = 0;
        out[12] = position[0]+nx*0.006f;
        out[13] = position[1]+ny*0.006f;
        out[14] = position[2]+nz*0.006f;
        out[15] = 1;
        return true;
    }
}
