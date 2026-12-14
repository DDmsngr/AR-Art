import ru.eutonics.arart.WallGeometry;
public class WallGeometryTest {
    private static void near(float actual,float expected) {
        if(Math.abs(actual-expected)>1e-5) throw new AssertionError(actual+" != "+expected);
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
        System.out.println("Wall geometry: 4 orientations, dimensions, orthogonality and size validation PASS");
    }
}
