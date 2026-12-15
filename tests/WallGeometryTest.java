import ru.eutonics.arart.WallGeometry;
public class WallGeometryTest {
    private static void near(float actual,float expected) {
        if(!Float.isFinite(actual)||Math.abs(actual-expected)>1e-5) throw new AssertionError(actual+" != "+expected);
    }
    private static void validate(float[] n) {
        float[] m = new float[16];
        if(!WallGeometry.model(n,new float[]{1,2,3},60,80,m))
            throw new AssertionError("Vertical wall rejected");
        near((float)Math.hypot(m[0],m[2]),.6f);
        near((float)Math.sqrt(m[4]*m[4]+m[5]*m[5]+m[6]*m[6]),.8f);
        near(m[0]*m[8]+m[1]*m[9]+m[2]*m[10],0);
        near(m[4]*m[8]+m[5]*m[9]+m[6]*m[10],0);
        if(m[5]<=0) throw new AssertionError("Upside down");
        // R x U should point outward.
        near((m[1]*m[6]-m[2]*m[5])/.48f,m[8]);
        near((m[2]*m[4]-m[0]*m[6])/.48f,m[9]);
        near((m[0]*m[5]-m[1]*m[4])/.48f,m[10]);
    }
    public static void main(String[] args) {
        validate(new float[]{0,0,1});
        validate(new float[]{1,0,0});
        validate(new float[]{0,0,-1});
        validate(new float[]{-1,.12f,0});
        float[] m=new float[16];
        if(WallGeometry.model(new float[]{0,1,0},new float[3],60,80,m)) throw new AssertionError("Floor accepted");
        if(WallGeometry.validCm(0)||WallGeometry.validCm(Float.NaN)||WallGeometry.validCm(351)) throw new AssertionError("Invalid size accepted");
        if(!WallGeometry.model(new float[]{0,0,2},new float[]{1,2,3},5,350,m))
            throw new AssertionError("Boundary size rejected");
        near(m[0],.05f); near(m[5],3.5f);
        near(m[12],1); near(m[13],2); near(m[14],3.006f); near(m[15],1);
        if(WallGeometry.model(new float[3],new float[3],60,40,m))
            throw new AssertionError("Zero normal accepted");
        float[] uv = new float[8];
        WallGeometry.textureUv(400,600,40,60,uv);
        float[] full = {0,1,1,1,0,0,1,0};
        for(int i=0;i<8;i++) near(uv[i],full[i]);
        WallGeometry.textureUv(800,400,40,40,uv);
        near(uv[0],.25f); near(uv[2],.75f); near(uv[1],1); near(uv[5],0);
        WallGeometry.textureUv(400,800,40,40,uv);
        near(uv[1],.75f); near(uv[5],.25f); near(uv[0],0); near(uv[2],1);
        float[] c={0,0,-2}, l={-.1f,0,-2}, r={.1f,0,-2}, t={0,.1f,-2}, b={0,-.1f,-2}, eye=new float[3];
        near(WallGeometry.wallNormal(c,l,r,t,b,eye)[2],1);
        near(WallGeometry.wallNormal(c,t,b,r,l,eye)[2],1);
        if(WallGeometry.wallNormal(c,l,r,l,r,eye)!=null ||
           WallGeometry.wallNormal(c,l,r,new float[]{0,0,-1},new float[]{0,0,-3},eye)!=null ||
           WallGeometry.wallNormal(new float[]{0,0,-1},l,r,t,b,eye)!=null)
            throw new AssertionError("Invalid depth surface");
        float[] projection=new float[16];
        projection[0]=2; projection[5]=1; projection[8]=.1f; projection[9]=-.1f;
        float[] point=WallGeometry.unproject(.75f,.25f,2000,projection);
        near(point[0],.6f);near(point[1],.8f);near(point[2],-2f);
        if(WallGeometry.unproject(.5f,.5f,0,projection)!=null ||
           WallGeometry.unproject(.5f,.5f,65535,projection)!=null)
            throw new AssertionError("Invalid depth");
        near(WallGeometry.medianDepth(new int[]{1020,999,4100,1000,995,1010,6000},7),1010);
        near(WallGeometry.medianDepth(new int[]{700,710,1500,1520,1530},5),0);
        WallGeometry.WallSamples window=new WallGeometry.WallSamples();
        float[] normal={0,0,1};
        float[] center=WallGeometry.intersectWall(eye,new float[]{0,0,-1},normal,132f/100);
        near(center[2],-1.32f);
        float[] moved=WallGeometry.intersectWall(new float[]{.12f,0,.2f},new float[]{.25f,.1f,-1},normal,1.52f);
        near(moved[0],.5f);near(moved[2],center[2]);
        if(WallGeometry.intersectWall(eye,new float[]{1,0,0},normal,1.32f)!=null ||
           WallGeometry.validDistance(Float.NaN) || WallGeometry.validDistance(0) ||
           !WallGeometry.validDistance(132))throw new AssertionError("Invalid manual wall");
        if(!WallGeometry.model(normal,center,60,40,m))throw new AssertionError("Manual model");
        near(m[0]/.95f,60f/95f);
        for(int i=0;i<5;i++){
            if(window.add(0,c,normal,eye)!=null)throw new AssertionError("Repeated frame accepted");
        }
        window.add(100000000,new float[]{0,0,-2.02f},normal,eye);
        window.add(200000000,new float[]{0,0,-1.98f},normal,eye);
        if(window.add(300000000,new float[]{0,0,-3},normal,eye)!=null)
            throw new AssertionError("Outlier accepted");
        float[] stable=window.add(400000000,new float[]{.4f,0,-2},normal,new float[]{.4f,0,.2f});
        near(stable[0],.4f);near(stable[2],-2);near(stable[4],1);
        if(window.add(2000000000L,c,normal,eye)!=null)throw new AssertionError("Old samples reused");
        window.clear();
        if(window.add(0,c,normal,eye)!=null)throw new AssertionError("Reset failed");
        System.out.println("Wall geometry: 4 orientations, dimensions, orthogonality and size validation, UV, crop and depth normals unprojection and temporal filtering PASS");
    }
}
