package ru.eutonics.arart;

import android.media.Image;
import com.google.ar.core.Camera;
import com.google.ar.core.Pose;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

// Only valid while the current frame's depth image is open.
final class DepthMap {
    private final ByteBuffer pixels;
    private final int width,height,rowStride,pixelStride;
    private final float[] projection=new float[16],eye;
    private final Pose camera;
    private final FloatBuffer uv;
    private final float dy;
    private final int[] samples=new int[9];

    DepthMap(Image image, Camera arCamera, FloatBuffer uv,float aspect){
        this.uv=uv;
        dy=.065f*aspect;
        width=image.getWidth();
        height=image.getHeight();
        Image.Plane plane=image.getPlanes()[0];
        rowStride=plane.getRowStride();
        pixelStride=plane.getPixelStride();
        pixels=plane.getBuffer().order(ByteOrder.LITTLE_ENDIAN);
        camera=arCamera.getDisplayOrientedPose();
        eye=camera.getTranslation();
        arCamera.getProjectionMatrix(projection,0,.03f,50f);
    }

    private float[] point(float u,float v){
        // Camera quad order: bottom left, bottom right, top left, top right.
        float x=uv.get(4)+u*(uv.get(6)-uv.get(4))+v*(uv.get(0)-uv.get(4));
        float y=uv.get(5)+u*(uv.get(7)-uv.get(5))+v*(uv.get(1)-uv.get(5));
        if(x<0 || x>=1 || y<0 || y>=1)return null;
        int px=(int)(x*width),py=(int)(y*height),count=0;
        for(int j=Math.max(0,py-1);j<=Math.min(height-1,py+1);j++){
            for(int i=Math.max(0,px-1);i<=Math.min(width-1,px+1);i++){
                int depth=pixels.getShort(j*rowStride+i*pixelStride)&0xffff;
                if(depth>=300 && depth<=6000)samples[count++]=depth;
            }
        }
        int mm=WallGeometry.medianDepth(samples,count);
        float[] local=WallGeometry.unproject(u,v,mm,projection);
        return local==null?null:camera.transformPoint(local);
    }

    Pose wall(float u,float v){
        float[] c=point(u,v);
        if(c==null)return null;
        float[] l=point(u-.065f,v),r=point(u+.065f,v),t=point(u,v-dy),b=point(u,v+dy);
        if(l==null || r==null || t==null || b==null)return null;
        float[] n=WallGeometry.wallNormal(c,l,r,t,b,eye);
        if(n==null)return null;
        return wallPose(c,n[0],n[2]);
    }

    static Pose wallPose(float[] c,float nx,float nz){
        double half=Math.atan2(nx,nz)*.5;
        return new Pose(c,new float[]{0,(float)Math.sin(half),0,(float)Math.cos(half)})
                .compose(Pose.makeRotation(.70710677f,0,0,.70710677f));
    }

    float[] markers(){
        float[] result=new float[9*13*2];
        int i=0;
        for(int row=1;row<=13;row++){
            for(int col=1;col<=9;col++){
                float u=col/10f,v=row/14f;
                if((row!=7 || col!=5) && wall(u,v)!=null){
                    result[i++]=u;
                    result[i++]=v;
                }
            }
        }
        return java.util.Arrays.copyOf(result,i);
    }
}
