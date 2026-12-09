package dev.androidagent.probe;
import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.graphics.*;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import java.io.*;
import java.nio.ByteBuffer;
import org.json.*;

/** Single-use projection consent, visible foreground notification, one bounded PNG, prompt resource release. */
public final class NativeCaptureService extends Service {
    private static final Object LOCK=new Object();private static Request pending;
    private static final class Request {final NativeJobs jobs;final String id;final DeviceCapabilities.Call call;final WorkspaceFiles files;Request(NativeJobs j,String id,DeviceCapabilities.Call c,WorkspaceFiles f){jobs=j;this.id=id;call=c;files=f;}}
    private final Handler main=new Handler(Looper.getMainLooper());private Request request;private MediaProjection projection;private VirtualDisplay display;private ImageReader reader;private boolean finishing;
    static boolean active(){synchronized(LOCK){return pending!=null;}}
    static void prepare(Context c,DeviceCapabilities.Call call,NativeJobs jobs,String id,WorkspaceFiles files,Intent consent)throws Exception{
        Request r=new Request(jobs,id,call,files);synchronized(LOCK){if(pending!=null)throw new IOException("SCREEN_CAPTURE_BUSY");pending=r;}
        jobs.onCleanup(id,()->{synchronized(LOCK){if(pending==r)pending=null;}Intent stop=new Intent(c,NativeCaptureService.class).setAction("cancel");c.stopService(stop);});
        if(!jobs.active(id))throw new IOException("CANCELLED");c.startForegroundService(new Intent(c,NativeCaptureService.class).putExtra("capture",id).putExtra("consent",consent));
    }
    public IBinder onBind(Intent i){return null;}
    public int onStartCommand(Intent intent,int flags,int startId){
        synchronized(LOCK){request=pending;}
        if(intent==null||"stop".equals(intent.getAction())||request==null||!request.id.equals(intent.getStringExtra("capture"))||!request.jobs.active(request.id)){stopSelf();return START_NOT_STICKY;}
        try{
            NotificationManager manager=getSystemService(NotificationManager.class);manager.createNotificationChannel(new NotificationChannel("screen-capture","화면 캡처",NotificationManager.IMPORTANCE_LOW));PendingIntent stop=PendingIntent.getService(this,0,new Intent(this,NativeCaptureService.class).setAction("stop"),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            Notification notice=new Notification.Builder(this,"screen-capture").setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("요청한 화면을 캡처하는 중").setContentText("한 장을 저장한 뒤 화면 공유를 종료합니다").setOngoing(true).addAction(new Notification.Action.Builder(null,"중단",stop).build()).build();
            startForeground(4207,notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            Intent consent=intent.getParcelableExtra("consent");projection=getSystemService(MediaProjectionManager.class).getMediaProjection(Activity.RESULT_OK,consent);
            projection.registerCallback(new MediaProjection.Callback(){public void onStop(){fail("SCREEN_CAPTURE_STOPPED");}public void onCapturedContentResize(int width,int height){if(reader!=null&&(width!=reader.getWidth()||height!=reader.getHeight()))resize(width,height);}},main);
            DisplayMetrics metrics=new DisplayMetrics();getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(metrics);int[] size=size(metrics.widthPixels,metrics.heightPixels);int width=size[0],height=size[1];reader=createReader(width,height);display=projection.createVirtualDisplay("Android Agent requested capture",width,height,metrics.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,reader.getSurface(),null,main);
            main.postDelayed(()->fail("SCREEN_CAPTURE_TIMEOUT"),20000);
        }catch(Exception e){fail(NativeJobs.error(e));}return START_NOT_STICKY;
    }
    private static int[] size(int width,int height)throws IOException{if(width<1||height<1)throw new IOException("SCREEN_CAPTURE_SIZE_LIMIT");double scale=Math.min(1.0,Math.sqrt(4000000.0/((long)width*height)));return new int[]{Math.max(1,(int)(width*scale)),Math.max(1,(int)(height*scale))};}
    private ImageReader createReader(int width,int height)throws Exception{if(width<1||height<1||(long)width*height>12000000)throw new IOException("SCREEN_CAPTURE_SIZE_LIMIT");ImageReader r=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,2);r.setOnImageAvailableListener(this::frame,main);return r;}
    private void resize(int width,int height){if(finishing||display==null)return;try{int[] size=size(width,height);width=size[0];height=size[1];if(reader.getWidth()==width&&reader.getHeight()==height)return;ImageReader next=createReader(width,height);display.resize(width,height,getResources().getDisplayMetrics().densityDpi);display.setSurface(next.getSurface());ImageReader previous=reader;reader=next;previous.close();}catch(Exception e){fail(NativeJobs.error(e));}}
    private void frame(ImageReader source){if(finishing)return;try(Image image=source.acquireLatestImage()){
        if(image==null)return;if(request==null||!request.jobs.active(request.id)){fail("CANCELLED");return;}Image.Plane plane=image.getPlanes()[0];ByteBuffer bytes=plane.getBuffer();int pixel=plane.getPixelStride(),stride=plane.getRowStride(),width=image.getWidth(),height=image.getHeight();if(pixel!=4||stride<pixel*width||(long)stride*height>64000000)throw new IOException("SCREEN_CAPTURE_FORMAT");Bitmap padded=Bitmap.createBitmap(stride/pixel,height,Bitmap.Config.ARGB_8888),cropped=null;
        try{if(bytes.remaining()<stride*height){ByteBuffer full=ByteBuffer.allocate(stride*height);full.put(bytes);full.rewind();bytes=full;}padded.copyPixelsFromBuffer(bytes);cropped=Bitmap.createBitmap(padded,0,0,width,height);java.nio.file.Path temp=java.nio.file.Files.createTempFile(getCacheDir().toPath(),"capture-",".png");JSONObject file;
            try{try(OutputStream out=java.nio.file.Files.newOutputStream(temp)){if(!cropped.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException("SCREEN_CAPTURE_ENCODE_FAILED");}try(InputStream in=java.nio.file.Files.newInputStream(temp)){file=request.files.copyIn(request.call.workspace,"capture-"+request.id+".png",in,()->!request.jobs.active(request.id));}}finally{java.nio.file.Files.deleteIfExists(temp);}finishing=true;request.jobs.complete(request.id,new JSONObject().put("file",file).put("verification","single_frame_not_semantic_verification").put("protectedContentMayBeBlank",true));stopSelf();}
        finally{if(cropped!=null&&cropped!=padded)cropped.recycle();padded.recycle();}
    }catch(Exception e){fail(NativeJobs.error(e));}}
    private void fail(String error){if(finishing)return;finishing=true;if(request!=null)request.jobs.fail(request.id,error);stopSelf();}
    public void onDestroy(){finishing=true;main.removeCallbacksAndMessages(null);if(display!=null)display.release();if(reader!=null)reader.close();if(projection!=null)projection.stop();if(request!=null){request.jobs.fail(request.id,"SCREEN_CAPTURE_STOPPED");synchronized(LOCK){if(pending==request)pending=null;}}stopForeground(true);super.onDestroy();}
}
