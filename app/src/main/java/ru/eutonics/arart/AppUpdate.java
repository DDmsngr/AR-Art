package ru.eutonics.arart;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;

final class AppUpdate {
    private static final String BASE="https://github.com/DDmsngr/AR-Art/releases/";
    private static final String VERSION="v"+BuildConfig.VERSION_NAME+" · "+BuildConfig.VERSION_CODE;
    private final Activity activity;
    private final TextView label;
    private final File apk;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private record Release(int code,String url,String sha) {}
    private Release latest;
    private boolean busy,ready,waitingPermission;
    private long checkedAt=-1;

    AppUpdate(Activity activity,TextView label){
        this.activity=activity;
        this.label=label;
        apk=new File(activity.getCacheDir(),"update.apk");
        label.setText(VERSION);
        label.setContentDescription("Проверить обновления. "+VERSION);
        label.setOnClickListener(v->{
            if(busy)return;
            if(latest==null)check(true);
            else if(ready)install();
            else download();
        });
    }

    void resume(){
        if(waitingPermission){
            waitingPermission=false;
            if(activity.getPackageManager().canRequestPackageInstalls())install();
            else toast("Установка не разрешена. Нажмите «Установить», чтобы повторить.");
        } else if(!busy && (checkedAt<0 || SystemClock.elapsedRealtime()-checkedAt>3600000)){
            check(false);
        }
    }

    private void check(boolean manual){
        busy=true;
        checkedAt=SystemClock.elapsedRealtime();
        if(manual)label.setText("Проверка…");
        io.execute(()->{
            try{
                ByteArrayOutputStream data=new ByteArrayOutputStream();
                fetch(BASE+"latest/download/manifest.json",data,32768,false);
                JSONObject json=new JSONObject(data.toString("UTF-8"));
                int code=json.getInt("versionCode");
                Release next=null;
                if(code>BuildConfig.VERSION_CODE){
                    String url=json.getString("apkUrl");
                    String sha=json.getString("sha256");
                    if(!url.equals(BASE+"download/v"+code+"/AR-Art.apk") || !sha.matches("[0-9a-f]{64}"))
                        throw new IOException("Invalid update manifest");
                    next=new Release(code,url,sha);
                }
                boolean cached=next!=null && apk.isFile() && verify(apk,next);
                if(next==null)Files.deleteIfExists(apk.toPath());
                Release result=next;
                post(()->{
                    latest=result;
                    ready=cached;
                    showState();
                    if(manual && result==null)toast("Установлена последняя версия");
                });
            }catch(Exception e){
                post(()->{showState();if(manual)toast("Не удалось проверить обновления");});
            }
        });
    }

    private void download(){
        busy=true;
        label.setText("Загрузка…");
        Release release=latest;
        io.execute(()->{
            File part=null;
            try{
                part=File.createTempFile("update-",".apk",activity.getCacheDir());
                try(OutputStream stream=new FileOutputStream(part)){
                    fetch(release.url(),stream,64*1024*1024,true);
                }
                if(!verify(part,release))throw new IOException("APK verification failed");
                Files.move(part.toPath(),apk.toPath(),StandardCopyOption.REPLACE_EXISTING);
                post(()->{ready=true;showState();});
            }catch(Exception e){
                post(()->{showState();toast("Не удалось скачать или проверить обновление");});
            }finally{
                if(part!=null)part.delete();
            }
        });
    }

    private boolean verify(File file,Release release) throws Exception {
        MessageDigest hash=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new DigestInputStream(Files.newInputStream(file.toPath()),hash)){
            byte[] buf=new byte[32768];
            while(in.read(buf)!=-1){ /* digest updated by stream */ }
        }
        StringBuilder hex=new StringBuilder();
        for(byte b:hash.digest())hex.append(String.format(Locale.ROOT,"%02x",b&255));
        if(!release.sha().contentEquals(hex))return false;
        PackageManager pm=activity.getPackageManager();
        PackageInfo candidate=pm.getPackageArchiveInfo(file.getPath(),PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo current=pm.getPackageInfo(activity.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
        return candidate!=null && current.packageName.equals(candidate.packageName)
                && candidate.getLongVersionCode()==release.code() && candidate.signingInfo!=null
                && Arrays.equals(current.signingInfo.getApkContentsSigners(),candidate.signingInfo.getApkContentsSigners());
    }

    private void fetch(String url,OutputStream out,int limit,boolean progress) throws IOException {
        HttpsURLConnection http=(HttpsURLConnection)new URL(url).openConnection();
        http.setInstanceFollowRedirects(true);
        http.setConnectTimeout(8000);
        http.setReadTimeout(15000);
        http.setUseCaches(false);
        try{
            if(http.getResponseCode()!=200)throw new IOException("HTTP "+http.getResponseCode());
            int length=http.getContentLength();
            if(length>limit)throw new IOException("Too large");
            try(InputStream in=http.getInputStream()){
                byte[] buf=new byte[32768];
                int n,total=0,last=-1;
                while((n=in.read(buf))!=-1){
                    total+=n;
                    if(total>limit || Thread.currentThread().isInterrupted())throw new IOException();
                    out.write(buf,0,n);
                    if(progress && length>0){
                        int percent=(int)(100L*total/length);
                        if(percent!=last)post(()->label.setText("Загрузка "+percent+"%"));
                        last=percent;
                    }
                }
            }
        }finally{http.disconnect();}
    }

    private void install(){
        try{
            if(!apk.isFile()){ready=false;download();return;}
            if(!activity.getPackageManager().canRequestPackageInstalls()){
                waitingPermission=true;
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:"+activity.getPackageName())));
                return;
            }
            activity.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(UpdateProvider.URI,UpdateProvider.MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        }catch(RuntimeException e){
            waitingPermission=false;
            toast("Не удалось открыть установщик Android");
        }
    }

    private void showState(){
        busy=false;
        label.setText(latest==null?VERSION:ready?"Установить":"● Обновить");
        label.setContentDescription(latest==null?"Проверить обновления. "+VERSION:label.getText());
    }
    private void post(Runnable action){
        activity.runOnUiThread(()->{if(!activity.isDestroyed() && !activity.isFinishing())action.run();});
    }
    private void toast(String text){Toast.makeText(activity,text,Toast.LENGTH_SHORT).show();}
    void close(){io.shutdownNow();}
}
