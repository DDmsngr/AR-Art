package ru.eutonics.arart;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.ar.core.ArCoreApk;
import com.google.ar.core.CameraConfig;
import com.google.ar.core.CameraConfigFilter;
import com.google.ar.core.Config;
import com.google.ar.core.Session;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Standalone learning prototype. Images stay on-device, AR session is local. */
public final class MainActivity extends Activity {
    private static final int CAMERA_REQUEST=10, PICK_IMAGE=20;
    private static final int INK=0xff171716, PANEL=0xff282824, CREAM=0xfff0e5ce, GOLD=0xffc49b63, MUTED=0xffc0b9ab;
    private LinearLayout root,controls,measurements;
    private ScrollView panel;
    private FrameLayout cameraFrame;
    private GLSurfaceView gl;
    private WallRenderer renderer;
    private Session session;
    private TextView status, dimensions, imageName;
    private AppUpdate updates;
    private Button capture,wallDistance;
    private float measuredCm;
    private View target;
    private final GradientDrawable ring=new GradientDrawable();
    private boolean foreground, running, installAsked, permissionAsked;
    private boolean saving, importing;
    private Button choose, size;
    private float widthCm=60,heightCm=40;
    private String selectedName="Пробная картина";
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(INK);
        getWindow().setNavigationBarColor(INK);
        root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(INK);

        cameraFrame=new FrameLayout(this);
        gl=new GLSurfaceView(this);
        gl.setEGLContextClientVersion(2);
        gl.setEGLConfigChooser(8,8,8,8,16,0);
        gl.setPreserveEGLContextOnPause(true);
        WallOverlay overlay=new WallOverlay();
        renderer=new WallRenderer((s,placed,ready)->main.post(()->{
                if(!running)return;
                renderStatus(s,placed);
                target.setVisibility(placed?View.GONE:View.VISIBLE);
                ring.setStroke(dp(3),ready?0xff55efac:0xddffffff);
            }),
            ()->getWindowManager().getDefaultDisplay().getRotation(),
            points->main.post(()->{
                if(!isDestroyed()){
                    overlay.points=points;
                    overlay.invalidate();
                }
            }));
        renderer.setArtwork(demoArt(),widthCm,heightCm);
        gl.setRenderer(renderer);
        gl.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);
        gl.setContentDescription("Камера AR. Коснитесь стены для установки или перемещения картины.");
        gl.setOnTouchListener(new View.OnTouchListener() {
            private float downX,downY;
            @Override public boolean onTouch(View v,MotionEvent event) {
                if(event.getAction()==MotionEvent.ACTION_DOWN){
                    downX=event.getX();downY=event.getY();return true;
                }
                if(event.getAction()==MotionEvent.ACTION_UP){
                    if(Math.hypot(event.getX()-downX,event.getY()-downY)<dp(20)) {
                        if(running)renderer.tap(event.getX(),event.getY());
                        v.performClick();
                    }
                    return true;
                }
                return true;
            }
        });
        cameraFrame.addView(gl,new FrameLayout.LayoutParams(-1,-1));

        cameraFrame.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
        target=new View(this);
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(0x22171716);
        ring.setStroke(dp(3),0xddffffff);
        target.setBackground(ring);
        target.setVisibility(View.GONE);
        cameraFrame.addView(target,new FrameLayout.LayoutParams(dp(34),dp(34),Gravity.CENTER));

        status=label("Подготовка камеры…",13,CREAM);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(12),dp(10),dp(12),dp(10));
        status.setBackground(rounded(0xd91b1b19,12,0xff46433b));
        FrameLayout.LayoutParams hint=new FrameLayout.LayoutParams(-1,-2,Gravity.TOP);
        hint.setMargins(dp(12),dp(12),dp(12),0);
        cameraFrame.addView(status,hint);
        status.setOnClickListener(v->{if(!running)startAr(true);});
        root.addView(cameraFrame,new LinearLayout.LayoutParams(-1,0,1));

        controls=new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(16),dp(10),dp(16),dp(12));
        imageName=label(selectedName,13,MUTED);
        imageName.setSingleLine(true);
        dimensions=label(formatSize(),24,CREAM);
        dimensions.setTypeface(Typeface.create("serif",Typeface.NORMAL));
        LinearLayout info=new LinearLayout(this);
        info.setGravity(Gravity.CENTER_VERTICAL);
        info.addView(imageName,new LinearLayout.LayoutParams(0,-2,1));
        TextView version=label("",13,GOLD);
        version.setGravity(Gravity.CENTER);
        version.setPadding(dp(8),0,dp(8),0);
        info.addView(version,new LinearLayout.LayoutParams(-2,dp(40)));
        controls.addView(info);
        updates=new AppUpdate(this,version);
        measurements=new LinearLayout(this);
        measurements.setGravity(Gravity.CENTER_VERTICAL);
        measurements.addView(dimensions,new LinearLayout.LayoutParams(0,-2,1));
        wallDistance=button("До стены · авто",false);
        wallDistance.setOnClickListener(v->editDistance());
        measurements.addView(wallDistance,new LinearLayout.LayoutParams(dp(136),dp(48)));
        controls.addView(measurements);

        LinearLayout row1=new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        choose=button("Выбрать фото",true);
        choose.setOnClickListener(v->chooseImage());
        size=button("Размер, см",false);
        size.setOnClickListener(v->editSize());
        addWeighted(row1,choose);addWeighted(row1,size);
        controls.addView(row1);
        LinearLayout row2=new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        Button reset=button("Снять со стены",false);
        reset.setOnClickListener(v->{renderer.reset();capture.setEnabled(false);});
        capture=button("Сохранить кадр",false);
        capture.setEnabled(false);
        capture.setAlpha(.5f);
        capture.setOnClickListener(v->screenshot());
        addWeighted(row2,reset);addWeighted(row2,capture);
        controls.addView(row2);

        panel=new ScrollView(this);
        panel.setFillViewport(true);
        panel.addView(controls);
        root.addView(panel);
        layoutCamera(getResources().getConfiguration());
        setContentView(root);
        ArCoreApk.getInstance().checkAvailability(this);
    }

    @Override public void onConfigurationChanged(Configuration config){
        super.onConfigurationChanged(config);
        layoutCamera(config);
    }

    private void layoutCamera(Configuration config){
        boolean wide=config.orientation==Configuration.ORIENTATION_LANDSCAPE;
        root.setOrientation(wide?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
        cameraFrame.setLayoutParams(new LinearLayout.LayoutParams(wide?0:-1,wide?-1:0,1));
        panel.setLayoutParams(new LinearLayout.LayoutParams(wide?dp(Math.min(258,config.screenWidthDp/3)):-1,wide?-1:-2));
        int pad=dp(wide?10:16);
        controls.setPadding(pad,dp(8),pad,dp(10));
        controls.setGravity(wide?Gravity.CENTER_VERTICAL:Gravity.TOP);
        measurements.setOrientation(wide?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        dimensions.setTextSize(wide?21:24);
        dimensions.setLayoutParams(wide?new LinearLayout.LayoutParams(-1,dp(44))
                :new LinearLayout.LayoutParams(0,-2,1));
        wallDistance.setLayoutParams(new LinearLayout.LayoutParams(wide?-1:dp(136),dp(48)));
        panel.scrollTo(0,0);
    }

    private void inspectCameras(){
        try{
            CameraManager manager=getSystemService(CameraManager.class);
            CameraConfigFilter filter=new CameraConfigFilter(session)
                    .setFacingDirection(CameraConfig.FacingDirection.BACK);
            java.util.Set<String> ids=new java.util.LinkedHashSet<>();
            for(CameraConfig config:session.getSupportedCameraConfigs(filter))ids.add(config.getCameraId());
            android.util.Log.i("ARArt","ARCore rear IDs="+ids+" active="+session.getCameraConfig().getCameraId());
            for(String id:ids){
                CameraCharacteristics info=manager.getCameraCharacteristics(id);
                android.util.Log.i("ARArt","Rear "+id+" focal mm="+java.util.Arrays.toString(
                        info.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS))
                        +" sensor="+info.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE));
            }
        }catch(android.hardware.camera2.CameraAccessException | RuntimeException e){
            android.util.Log.w("ARArt","Camera details unavailable",e);
        }
    }

    @Override public void onResume() {
        super.onResume();
        foreground=true;
        updates.resume();
        startAr(false);
    }

    private void startAr(boolean retry) {
        if(!foreground || running || isFinishing())return;
        if(checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED) {
            renderStatus("Разрешите доступ к камере для AR. Нажмите здесь, чтобы повторить.",false);
            if(retry && permissionAsked && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:"+getPackageName())));
            } else if(!permissionAsked || retry) {
                permissionAsked=true;
                requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA_REQUEST);
            }
            return;
        }
        try {
            if(session==null) {
                if(ArCoreApk.getInstance().requestInstall(this,!installAsked || retry)
                        ==ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installAsked=true;
                    renderStatus("Установите или обновите Google Play Services for AR.",false);
                    return;
                }
                session=new Session(this);
                inspectCameras();
                Config config=new Config(session);
                config.setPlaneFindingMode(Config.PlaneFindingMode.VERTICAL);
                boolean depth=session.isDepthModeSupported(Config.DepthMode.AUTOMATIC);
                if(depth)config.setDepthMode(Config.DepthMode.AUTOMATIC);
                android.util.Log.i("ARArt","Depth enabled: "+depth);
                config.setFocusMode(Config.FocusMode.AUTO);
                config.setLightEstimationMode(Config.LightEstimationMode.DISABLED);
                config.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE);
                session.configure(config);
            }
            session.resume();
            renderer.setSession(session);
            running=true;
            gl.onResume();
            renderStatus("Наведите на стену и медленно двигайте телефон",false);
        } catch(Exception e) {
            android.util.Log.e("ARArt","Cannot start AR",e);
            renderStatus("Не удалось запустить AR. Проверьте Google Play Services for AR и доступ к камере. Нажмите здесь для повтора.",false);
            if(session!=null && !running) {
                closeSession();
            }
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] results){
        super.onRequestPermissionsResult(requestCode,permissions,results);
        if(requestCode==CAMERA_REQUEST && results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED)startAr(false);
        else if(requestCode==CAMERA_REQUEST) renderStatus("Нажмите здесь, чтобы разрешить доступ к камере.",false);
    }

    @Override protected void onPause() {
        foreground=false;
        gl.onPause();
        if(running) {
            session.pause();
            running=false;
        }
        super.onPause();
    }

    private void closeSession() {
        if(session!=null){
            renderer.releaseAnchor();
            renderer.setSession(null);
            worker.execute(session::close);
            session=null;
        }
    }

    @Override protected void onDestroy() {
        closeSession();
        updates.close();
        worker.shutdown();
        super.onDestroy();
    }

    private void renderStatus(String message,boolean placed) {
        if(isDestroyed())return;
        status.setText(message);
        capture.setEnabled(placed&&!saving&&!importing);
        capture.setAlpha(capture.isEnabled()?1f:.5f);
    }

    private void chooseImage(){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(intent,PICK_IMAGE);
    }

    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode!=PICK_IMAGE||resultCode!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();
        importing=true;
        choose.setEnabled(false);
        size.setEnabled(false);
        capture.setEnabled(false);
        imageName.setText("Загрузка фото…");
        worker.execute(()->{
            try {
                Bitmap b=ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),uri),(decoder,info,source)->{
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                    android.util.Size s=info.getSize();
                    float f=Math.min(1f,2048f/Math.max(s.getWidth(),s.getHeight()));
                    decoder.setTargetSize(Math.max(1,Math.round(s.getWidth()*f)),Math.max(1,Math.round(s.getHeight()*f)));
                });
                main.post(()->{
                    if(isDestroyed()){b.recycle();return;}
                    float ratio=(float)b.getHeight()/b.getWidth();
                    // Preserve aspect ratio while keeping each dimension in supported bounds where possible.
                    float w=60f, h=w*ratio;
                    if(h>350){h=350;w=h/ratio;}
                    if(h<5){h=5;w=h/ratio;}
                    if(!WallGeometry.validCm(w)||!WallGeometry.validCm(h)){
                        b.recycle();
                        finishImport();
                        toast("Слишком вытянутое фото. Обрежьте его в галерее.");
                        return;
                    }
                    widthCm=w;heightCm=h;
                    renderer.setArtwork(b,widthCm,heightCm);
                    selectedName="Фото из галереи";
                    finishImport();
                });
            }catch(Exception e){
                android.util.Log.e("ARArt","Image decode failed",e);
                main.post(()->{if(!isDestroyed()){finishImport();toast("Не удалось открыть изображение");}});
            }
        });
    }

    private void finishImport(){
        importing=false;
        choose.setEnabled(true);
        size.setEnabled(true);
        imageName.setText(selectedName);
        dimensions.setText(formatSize());
        updateCapture();
    }

    private void updateCapture(){
        capture.setEnabled(running && renderer.isPlaced() && !saving && !importing);
        capture.setAlpha(capture.isEnabled()?1f:.5f);
    }

    private void editDistance(){
        LinearLayout body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24),dp(12),dp(24),0);
        body.addView(label("Если глубина определяется неверно, измерьте расстояние от камеры до стены. Держите телефон прямо, параллельно стене. После смены режима коснитесь стены для новой установки.",14,CREAM));
        EditText field=numberField("45–600 см",measuredCm);
        if(measuredCm==0)field.setText("");
        body.addView(field);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(body);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("До стены, см").setView(scroll)
            .setNeutralButton("Авто",(d,id)->setDistance(0))
            .setNegativeButton("Отмена",null).setPositiveButton("Применить",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            float cm=parse(field);
            if(!WallGeometry.validDistance(cm)){field.setError("45–600 см");return;}
            setDistance(cm);
            dialog.dismiss();
        }));
        dialog.show();
    }

    private void setDistance(float cm){
        measuredCm=cm;
        wallDistance.setText(cm==0?"До стены · авто":String.format(Locale.getDefault(),"До стены · %.1f см",cm));
        renderer.setDistance(cm);
        capture.setEnabled(false);
    }

    private void editSize(){
        LinearLayout dialog=new LinearLayout(this);
        dialog.setOrientation(LinearLayout.VERTICAL);
        dialog.setPadding(dp(24),dp(8),dp(24),dp(4));
        TextView caption=label("Реальные размеры картины. Допустимо от 5 до 350 см по каждой стороне.",14,CREAM);
        dialog.addView(caption);
        EditText w=numberField("Ширина (см)",widthCm),h=numberField("Высота (см)",heightCm);
        dialog.addView(label("Ширина",12,MUTED)); dialog.addView(w);
        dialog.addView(label("Высота",12,MUTED)); dialog.addView(h);
        TextView note=label("Если пропорции отличаются от фото, края будут обрезаны по центру.",12,MUTED);
        dialog.addView(note);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(dialog);
        AlertDialog sheet=new AlertDialog.Builder(this).setTitle("Размер картины").setView(scroll)
            .setNegativeButton("Отмена",null).setPositiveButton("Применить",null).create();
        sheet.setOnShowListener(d->{
            sheet.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                float nw=parse(w),nh=parse(h);
                boolean good=true;
                if(!WallGeometry.validCm(nw)){w.setError("5–350 см");good=false;}
                if(!WallGeometry.validCm(nh)){h.setError("5–350 см");good=false;}
                if(!good)return;
                widthCm=nw;heightCm=nh;
                renderer.setSize(nw,nh);
                dimensions.setText(formatSize());
                sheet.dismiss();
            });
        });
        sheet.show();
    }

    private EditText numberField(String hint,float value){
        EditText text=new EditText(this);
        text.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        text.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789.,"));
        text.setText(String.format(Locale.US,"%.1f",value));
        text.setHint(hint);
        text.setSelectAllOnFocus(true);
        return text;
    }

    private float parse(EditText text){
        try{return Float.parseFloat(text.getText().toString().trim().replace(',','.'));}
        catch(Exception e){return Float.NaN;}
    }

    private void screenshot(){
        if(!renderer.isPlaced()||saving||gl.getWidth()==0||gl.getHeight()==0)return;
        saving=true;capture.setEnabled(false);
        Bitmap bmp=Bitmap.createBitmap(gl.getWidth(),gl.getHeight(),Bitmap.Config.ARGB_8888);
        try{
            PixelCopy.request(gl,bmp,result->{
                if(isDestroyed()){bmp.recycle();return;}
                if(result!=PixelCopy.SUCCESS){
                    bmp.recycle();saving=false;updateCapture();toast("Не удалось получить кадр");return;
                }
                worker.execute(()->saveImage(bmp));
            },main);
        }catch(Exception e){
            bmp.recycle();saving=false;updateCapture();toast("Не удалось получить кадр");
        }
    }

    private void saveImage(Bitmap bitmap){
        Uri uri=null;
        boolean success=false;
        try{
            ContentValues values=new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME,"AR-Art-"+new SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(new Date())+".jpg");
            values.put(MediaStore.Images.Media.MIME_TYPE,"image/jpeg");
            values.put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/AR Art");
            values.put(MediaStore.Images.Media.IS_PENDING,1);
            uri=getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,values);
            if(uri==null)throw new IllegalStateException("MediaStore insert failed");
            try(OutputStream stream=getContentResolver().openOutputStream(uri)){
                if(stream==null||!bitmap.compress(Bitmap.CompressFormat.JPEG,93,stream))throw new IllegalStateException("JPEG failed");
            }
            ContentValues done=new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING,0);
            if(getContentResolver().update(uri,done,null,null)!=1)throw new IllegalStateException("MediaStore publish failed");
            success=true;
        }catch(Exception e){
            android.util.Log.e("ARArt","Capture failed",e);
            if(uri!=null)try{getContentResolver().delete(uri,null,null);}catch(Exception ignored){}
        }finally{
            bitmap.recycle();
            boolean saved=success;
            main.post(()->{if(!isDestroyed()){saving=false;updateCapture();toast(saved?"Кадр сохранён в галерее":"Не удалось сохранить кадр");}});
        }
    }

    private final class WallOverlay extends View {
        private float[] points=new float[0];
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        WallOverlay(){
            super(MainActivity.this);
            paint.setColor(0xe053f0c3);
            paint.setShadowLayer(dp(2),0,0,0xaa00392e);
        }
        @Override protected void onDraw(Canvas canvas){
            for(int i=0;i<points.length;i+=2){
                canvas.drawCircle(points[i]*getWidth(),points[i+1]*getHeight(),dp(3),paint);
            }
        }
    }

    private Bitmap demoArt(){
        Bitmap result=Bitmap.createBitmap(1200,800,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(result);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        c.drawColor(0xffded0b3);
        p.setColor(0xffa94f3b);c.drawCircle(710,285,159,p);
        p.setColor(0xff283a34);c.drawOval(60,510,1060,980,p);
        p.setColor(0xff70674e);Path shape=new Path();shape.moveTo(0,590);shape.lineTo(380,220);shape.lineTo(810,590);shape.close();c.drawPath(shape,p);
        p.setColor(0xff1e2d29);c.drawRect(945,90,1054,590,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(12);p.setColor(0xffe6dcc3);c.drawRect(18,18,1182,782,p);
        return result;
    }

    private String formatSize(){return String.format(Locale.getDefault(),"%.1f × %.1f см",widthCm,heightCm);}
    private int dp(float x){return Math.round(x*getResources().getDisplayMetrics().density);}
    private TextView label(String t,float size,int color){
        TextView v=new TextView(this);v.setText(t);v.setTextSize(size);v.setTextColor(color);return v;
    }
    private GradientDrawable rounded(int fill,float radius,int border){
        GradientDrawable d=new GradientDrawable();d.setColor(fill);d.setCornerRadius(dp(radius));if(border!=0)d.setStroke(dp(1),border);return d;
    }
    private Button button(String text,boolean primary){
        Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setTextSize(13);b.setTextColor(primary?INK:CREAM);
        b.setMinHeight(dp(46));b.setMinimumHeight(dp(46));b.setPadding(dp(5),0,dp(5),0);
        b.setBackground(rounded(primary?GOLD:PANEL,10,primary?0:0xff49463f));
        return b;
    }
    private void addWeighted(LinearLayout row,View v){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(48),1);
        p.setMargins(dp(3),dp(6),dp(3),0);
        row.addView(v,p);
    }
    private void toast(String message){Toast.makeText(this,message,Toast.LENGTH_SHORT).show();}
}
