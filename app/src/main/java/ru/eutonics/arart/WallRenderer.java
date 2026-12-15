package ru.eutonics.arart;

import android.graphics.Bitmap;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.opengl.GLUtils;
import android.opengl.Matrix;
import android.os.SystemClock;
import android.util.Log;
import com.google.ar.core.Anchor;
import com.google.ar.core.Camera;
import com.google.ar.core.Coordinates2d;
import com.google.ar.core.Frame;
import android.media.Image;
import com.google.ar.core.exceptions.NotYetAvailableException;
import java.util.function.Consumer;
import com.google.ar.core.HitResult;
import com.google.ar.core.Plane;
import com.google.ar.core.Pose;
import com.google.ar.core.Session;
import com.google.ar.core.TrackingState;
import com.google.ar.core.exceptions.CameraNotAvailableException;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;
import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/** Camera background + true meter-sized, textured vertical plane anchored by ARCore. */
public final class WallRenderer implements GLSurfaceView.Renderer {
    interface Listener {
        void status(String message, boolean placed, boolean ready);
    }

    private static final String TAG = "ARArt";
    private static final String CAMERA_VERTEX =
        "attribute vec2 aPos; attribute vec2 aUv; varying vec2 vUv;" +
        "void main(){gl_Position=vec4(aPos,0.0,1.0); vUv=aUv;}";
    private static final String CAMERA_FRAGMENT =
        "#extension GL_OES_EGL_image_external : require\n" +
        "precision mediump float; uniform samplerExternalOES uTex; varying vec2 vUv;" +
        "void main(){gl_FragColor=texture2D(uTex,vUv);}";
    private static final String ART_VERTEX =
        "attribute vec2 aPos; attribute vec2 aUv; varying vec2 vUv; uniform mat4 uMvp;" +
        "void main(){gl_Position=uMvp*vec4(aPos,0.0,1.0);vUv=aUv;}";
    private static final String ART_FRAGMENT =
        "precision mediump float; uniform sampler2D uTex; varying vec2 vUv;" +
        "void main(){vec4 c=texture2D(uTex,vUv);gl_FragColor=vec4(c.rgb,1.0);}";

    private final Listener listener;
    private final Consumer<float[]> markers;
    private static final float[] EMPTY=new float[0];
    private boolean showingMarkers;
    private String guidance;
    private final IntSupplier rotation;
    private final FloatBuffer cameraQuad = buffer(-1,-1, 1,-1, -1,1, 1,1);
    private final FloatBuffer cameraUv = buffer(0,0, 0,0, 0,0, 0,0);
    private final FloatBuffer artQuad = buffer(-.5f,-.5f, .5f,-.5f, -.5f,.5f, .5f,.5f);
    // Android Bitmaps start at top-left; bottom vertices must sample v=1.
    private final FloatBuffer artUv = buffer(0,1, 1,1, 0,0, 1,0);
    private final float[] view = new float[16], projection = new float[16], model = new float[16];
    private final float[] vp = new float[16], mvp = new float[16];
    private final AtomicReference<float[]> pendingTap = new AtomicReference<>();
    private final AtomicBoolean pendingReset = new AtomicBoolean(false);
    private record Artwork(Bitmap bitmap, float width, float height) {}
    private volatile Artwork artwork;
    private Artwork mappedArtwork;
    private final float[] uv = new float[8];
    private volatile Session session;
    private volatile boolean hasPlacedArtwork;
    // Access to these fields is confined to the GL thread (except release after GL pause).
    private Anchor anchor;
    private Session boundSession;
    private int cameraTexture, artTexture, cameraProgram, artProgram;
    private int width, height, geometryRotation = -1;
    private boolean geometryDirty = true;
    private Bitmap uploadedArtwork;
    private String previousStatus = "";
    private boolean previousPlaced;
    private final WallGeometry.WallSamples samples=new WallGeometry.WallSamples();
    private float[] measuring;
    private long deadline, nextMeasurement, nextDistance;
    private String anchorHint="";
    private long failedTapUntil;

    private void clearMeasurements(){
        samples.clear();
        measuring=null;
        planeCheckAt=nextMeasurement=nextDistance=0;
    }

    private static float distance(Pose a,Pose b){
        return (float)Math.hypot(Math.hypot(a.tx()-b.tx(),a.ty()-b.ty()),a.tz()-b.tz());
    }

    private static String meters(float value){
        return String.format(java.util.Locale.forLanguageTag("ru"),"≈ %.1f м",value);
    }
    private long planeCheckAt;
    private boolean depthEnabled;
    private final AtomicReference<Float> pendingDistance=new AtomicReference<>();
    private float measuredCm;

    void setDistance(float cm){
        pendingTap.set(null);
        pendingDistance.set(cm);
    }
    private boolean failed;

    WallRenderer(Listener listener, IntSupplier rotation, Consumer<float[]> markers) {
        this.markers=markers;
        this.listener = listener;
        this.rotation = rotation;
    }

    void setSession(Session s) {
        // Publish the session last, before GL resumes.
        boundSession = null;
        pendingTap.set(null);
        previousStatus = "";
        hasPlacedArtwork = false;
        clearMeasurements();
        failedTapUntil=0;
        if (cameraProgram != 0 && artProgram != 0) failed = false;
        session = s;
    }
    void setArtwork(Bitmap b, float w, float h) { artwork = new Artwork(b,w,h); }
    void setSize(float w, float h) { setArtwork(artwork.bitmap(),w,h); }
    void tap(float x, float y) { pendingTap.set(new float[]{x,y}); }
    void reset() { pendingTap.set(null); pendingReset.set(true); }
    boolean isPlaced() { return hasPlacedArtwork; }
    // Called after GLSurfaceView.onPause() so no concurrent access to Anchor.
    void releaseAnchor() {
        if (anchor != null) { anchor.detach(); anchor = null; }
        hasPlacedArtwork = false;
    }

    @Override public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        GLES20.glClearColor(.09f,.09f,.09f,1f);
        try {
            cameraProgram = program(CAMERA_VERTEX, CAMERA_FRAGMENT);
            artProgram = program(ART_VERTEX, ART_FRAGMENT);
            cameraTexture = texture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES);
            artTexture = texture(GLES20.GL_TEXTURE_2D);
            boundSession = null;
            uploadedArtwork = null;
            geometryDirty = true;
            failed = false;
        } catch (RuntimeException e) {
            failed = true;
            Log.e(TAG,"GL initialization failed",e);
            report("Ошибка графики: " + e.getMessage(),false);
        }
    }

    @Override public void onSurfaceChanged(GL10 unused, int w, int h) {
        clearMeasurements();
        width = w; height = h;
        geometryDirty = true;
        GLES20.glViewport(0,0,w,h);
    }

    @Override public void onDrawFrame(GL10 unused) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        Session s = session;
        if (s == null || width <= 0 || height <= 0 || failed) return;
        try {
            if (s != boundSession) {
                s.setCameraTextureNames(new int[]{cameraTexture});
                depthEnabled=s.getConfig().getDepthMode()==com.google.ar.core.Config.DepthMode.AUTOMATIC;
                boundSession = s;
                geometryDirty = true;
            }
            int rot = rotation.getAsInt();
            if (geometryDirty || rot != geometryRotation) {
                pendingTap.set(null);
                clearMeasurements();
                showMarkers(EMPTY);
                s.setDisplayGeometry(rot,width,height);
                geometryRotation = rot;
                geometryDirty = false;
            }
            Frame frame = s.update();
            if (frame.getTimestamp() == 0) {
                pendingTap.set(null);
                hasPlacedArtwork = false;
                report("Подготовка камеры…",false);
                return;
            }
            drawCamera(frame);
            Float distanceChange=pendingDistance.getAndSet(null);
            if(distanceChange!=null)measuredCm=distanceChange;
            if (pendingReset.getAndSet(false) || distanceChange!=null) {
                releaseAnchor();
                clearMeasurements();
                failedTapUntil = 0;
            }
            Camera camera = frame.getCamera();
            if (camera.getTrackingState() != TrackingState.TRACKING) {
                pendingTap.set(null);
                hasPlacedArtwork = false;
                clearMeasurements();
                String hint=switch(camera.getTrackingFailureReason()){
                    case INSUFFICIENT_LIGHT -> "Слишком темно. Включите свет";
                    case EXCESSIVE_MOTION -> "Двигайте телефон медленнее";
                    case INSUFFICIENT_FEATURES -> "Включите в кадр край двери или предметы рядом со стеной";
                    default -> "Ищу ориентиры. Плавно сместите телефон вбок";
                };
                report(anchor!=null?"Ищу прежнее место. "+hint:hint,false);
                return;
            }

            float[] tap = pendingTap.getAndSet(null);
            long now=SystemClock.uptimeMillis();
            if(tap!=null && artwork!=null){
                measuring=tap;
                deadline=now+1700;
                nextMeasurement=failedTapUntil=0;
            }
            if(measuring!=null && now>=nextMeasurement){
                nextMeasurement=now+100;
                Target result=findTarget(frame,measuring[0],measuring[1],false);
                if(result!=null){
                    measuring=null;
                    place(result);
                } else if(now>=deadline || measuredCm>0){
                    measuring=null;
                    failedTapUntil=now+1600;
                }
            }
            if (anchor != null && anchor.getTrackingState() == TrackingState.TRACKING) {
                camera.getViewMatrix(view,0);
                camera.getProjectionMatrix(projection,0,.03f,50f);
                hasPlacedArtwork = drawArtwork(anchor.getPose());
            } else {
                if (anchor != null && anchor.getTrackingState() == TrackingState.STOPPED) releaseAnchor();
                hasPlacedArtwork = false;
            }
            if(measuring!=null){
                report("Уточняю расстояние. Удерживайте телефон неподвижно",hasPlacedArtwork);
            } else if (now < failedTapUntil) {
                report(measuredCm>0?guidance:"Нет устойчивого замера. Попробуйте ещё раз",hasPlacedArtwork);
            } else if (hasPlacedArtwork) {
                if(now>=nextDistance){
                    nextDistance=now+400;
                    anchorHint=meters(distance(camera.getPose(),anchor.getPose()))+" до картины • Коснитесь стены для перемещения";
                }
                report(anchorHint,true);
            } else {
                if (now >= planeCheckAt) {
                    planeCheckAt=now+125;
                    Target target=findTarget(frame,width*.5f,height*.5f,true);
                    if(target!=null){
                        Pose hit=target.plane()!=null?target.plane().getHitPose():target.pose();
                        String hint=measuredCm>0?"Ручной замер • Держите телефон параллельно стене и коснитесь экрана"
                                : meters(distance(camera.getPose(),hit))+" до стены • Коснитесь зелёного круга";
                        report(hint,false,true);
                    } else {
                        report(anchor!=null && measuredCm==0?"Вернитесь к картине или выберите новое место":guidance,false,false);
                    }
                }
            }
        } catch (CameraNotAvailableException e) {
            Log.e(TAG,"Camera unavailable",e);
            failed = true;
            hasPlacedArtwork = false;
            report("Камера недоступна. Закройте приложение и откройте снова.",false);
        } catch (RuntimeException e) {
            Log.e(TAG,"AR render failed",e);
            failed = true;
            hasPlacedArtwork = false;
            report("Ошибка AR. Перезапустите приложение.",false);
        }
    }

    private record Target(HitResult plane, Pose pose) {}

    private void showMarkers(float[] points){
        if(showingMarkers || points.length>0)markers.accept(points);
        showingMarkers=points.length>0;
    }

    private Target measuredTarget(Camera camera,float x,float y){
        Pose viewPose=camera.getDisplayOrientedPose();
        float[] eye=viewPose.getTranslation();
        float nx,nz,d;
        if(anchor==null){
            float[] back=viewPose.getZAxis();
            float len=(float)Math.hypot(back[0],back[2]);
            if(len<.97f){
                guidance="Выровняйте телефон по вертикали";
                return null;
            }
            nx=back[0]/len;
            nz=back[2]/len;
            d=measuredCm/100f;
        }else{
            // Move along the anchored wall, even if the phone has moved since calibration.
            if(anchor.getTrackingState()!=TrackingState.TRACKING){
                guidance="Вернитесь к картине или снимите её для новой установки";
                return null;
            }
            Pose wall=anchor.getPose();
            float[] n=wall.getYAxis();
            float len=(float)Math.hypot(n[0],n[2]);
            nx=n[0]/len;
            nz=n[2]/len;
            d=(eye[0]-wall.tx())*nx+(eye[2]-wall.tz())*nz;
        }
        camera.getProjectionMatrix(projection,0,.03f,50f);
        float[] local=WallGeometry.unproject(x/width,y/height,1000,projection);
        if(local==null){guidance="Коснитесь экрана ближе к центру";return null;}
        float[] ray=viewPose.rotateVector(local);
        float[] point=WallGeometry.intersectWall(eye,ray,new float[]{nx,0,nz},d);
        if(point==null){guidance="Направьте камеру на выбранную стену";return null;}
        return new Target(null,DepthMap.wallPose(point,nx,nz));
    }

    private Target findTarget(Frame frame,float x,float y,boolean preview) {
        if(measuredCm>0){
            showMarkers(EMPTY);
            return measuredTarget(frame.getCamera(),x,y);
        }
        HitResult plane=null;
        for(HitResult hit:frame.hitTest(x,y)){
            if(hit.getTrackable() instanceof Plane p && p.getType()==Plane.Type.VERTICAL
                    && p.getTrackingState()==TrackingState.TRACKING && p.getSubsumedBy()==null
                    && p.isPoseInPolygon(hit.getHitPose())){
                plane=hit;
                break;
            }
        }
        guidance="Ищу стену. Плавно шагните в сторону";
        Pose pose=null;
        float[] points=EMPTY;
        if(depthEnabled && plane==null){
            try(Image image=frame.acquireDepthImage16Bits()){
                DepthMap map=new DepthMap(image,frame.getCamera(),cameraUv,(float)width/height);
                pose=map.wall(x/width,y/height);
                if(preview)points=map.markers();
                guidance=points.length>0 ? "Наведите круг на бирюзовые точки"
                        : "Ищу ровную стену. Держитесь на расстоянии 1–3 м";
                if(pose!=null){
                    Pose eye=frame.getCamera().getPose();
                    float range=distance(eye,pose);
                    float[] stable=samples.add(image.getTimestamp(),pose.getTranslation(),pose.getYAxis(),eye.getTranslation());
                    if(stable==null){
                        guidance=range>3.5f ? "Стена слишком далеко. Подойдите ближе"
                                : range<.45f ? "Слишком близко. Отойдите от стены"
                                : "Уточняю расстояние. Задержите круг на стене";
                        pose=null;
                    }else{
                        pose=DepthMap.wallPose(new float[]{stable[0],stable[1],stable[2]},stable[3],stable[4]);
                    }
                }
            }catch(NotYetAvailableException e){
                guidance="Пока нет глубины. Сместите телефон на полметра вбок";
            }
        }
        if(preview)showMarkers(points);
        return plane==null && pose==null ? null : new Target(plane,pose);
    }

    private void place(Target target) {
            try {
                Anchor next=target.plane()!=null ? target.plane().createAnchor() : session.createAnchor(target.pose());
                releaseAnchor();
                anchor=next;
                clearMeasurements();
                Log.i(TAG,measuredCm>0?"Anchor: measured wall":target.plane()!=null?"Anchor: plane":"Anchor: filtered depth map");
                failedTapUntil=0;
                return;
            } catch (com.google.ar.core.exceptions.NotTrackingException |
                     com.google.ar.core.exceptions.ResourceExhaustedException e) {
                Log.w(TAG,"Anchor unavailable",e);
            }
        failedTapUntil=SystemClock.uptimeMillis()+1400;
    }

    private void drawCamera(Frame frame) {
        cameraQuad.position(0);
        cameraUv.position(0);
        frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
              cameraQuad,Coordinates2d.TEXTURE_NORMALIZED,cameraUv);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthMask(false);
        drawQuad(cameraProgram, cameraTexture, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraQuad,cameraUv,null);
        GLES20.glDepthMask(true);
    }

    private boolean drawArtwork(Pose pose) {
        Artwork current = artwork;
        if (current == null) return false;
        Bitmap b = current.bitmap();
        if (b != uploadedArtwork) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,artTexture);
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,b,0);
            uploadedArtwork = b;
        }
        if (mappedArtwork != current) {
            WallGeometry.textureUv(b.getWidth(),b.getHeight(),current.width(),current.height(),uv);
            artUv.position(0);
            artUv.put(uv).position(0);
            mappedArtwork = current;
        }
        if (!WallGeometry.model(pose.getYAxis(),pose.getTranslation(),current.width(),current.height(),model)) return false;
        Matrix.multiplyMM(vp,0,projection,0,view,0);
        Matrix.multiplyMM(mvp,0,vp,0,model,0);
        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDepthMask(true);
        drawQuad(artProgram, artTexture, GLES20.GL_TEXTURE_2D, artQuad,artUv,mvp);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        return GLES20.glGetError()==GLES20.GL_NO_ERROR;
    }

    private void report(String s,boolean placed) {
        showMarkers(EMPTY);
        report(s,placed,false);
    }

    private void report(String s,boolean placed,boolean ready) {
        if (s.equals(previousStatus) && previousPlaced==placed) return;
        previousStatus = s;
        previousPlaced = placed;
        listener.status(s,placed,ready);
    }

    private static FloatBuffer buffer(float... data) {
        FloatBuffer f = ByteBuffer.allocateDirect(data.length*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        f.put(data).position(0);
        return f;
    }

    private static int texture(int target) {
        int[] names = new int[1];
        GLES20.glGenTextures(1,names,0);
        GLES20.glBindTexture(target,names[0]);
        GLES20.glTexParameteri(target,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(target,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(target,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
        return names[0];
    }

    private static void drawQuad(int prog,int tex,int target,FloatBuffer pos,FloatBuffer uv,float[] mat) {
        GLES20.glUseProgram(prog);
        int p=GLES20.glGetAttribLocation(prog,"aPos"), u=GLES20.glGetAttribLocation(prog,"aUv");
        pos.position(0);uv.position(0);
        GLES20.glVertexAttribPointer(p,2,GLES20.GL_FLOAT,false,0,pos);
        GLES20.glVertexAttribPointer(u,2,GLES20.GL_FLOAT,false,0,uv);
        GLES20.glEnableVertexAttribArray(p);
        GLES20.glEnableVertexAttribArray(u);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(target,tex);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog,"uTex"),0);
        if(mat!=null) GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog,"uMvp"),1,false,mat,0);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
        GLES20.glDisableVertexAttribArray(p);
        GLES20.glDisableVertexAttribArray(u);
    }

    private static int shader(int type,String source) {
        int id=GLES20.glCreateShader(type);
        GLES20.glShaderSource(id,source);
        GLES20.glCompileShader(id);
        int[] ok=new int[1];
        GLES20.glGetShaderiv(id,GLES20.GL_COMPILE_STATUS,ok,0);
        if(ok[0]==0) throw new IllegalStateException(GLES20.glGetShaderInfoLog(id));
        return id;
    }

    private static int program(String vertex,String fragment) {
        int v=shader(GLES20.GL_VERTEX_SHADER,vertex),f=shader(GLES20.GL_FRAGMENT_SHADER,fragment);
        int p=GLES20.glCreateProgram();
        GLES20.glAttachShader(p,v);
        GLES20.glAttachShader(p,f);
        GLES20.glLinkProgram(p);
        int[] ok=new int[1];
        GLES20.glGetProgramiv(p,GLES20.GL_LINK_STATUS,ok,0);
        GLES20.glDeleteShader(v);GLES20.glDeleteShader(f);
        if(ok[0]==0) throw new IllegalStateException(GLES20.glGetProgramInfoLog(p));
        return p;
    }
}
