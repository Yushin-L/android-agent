package dev.androidagent.probe;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

/** Picker/export UI. All content copies and image decoding run off the UI thread. */
final class FileUi {
    private final AgentActivity activity;
    private AgentService service;
    private final Runnable changed;
    private String owner="",session="",exportOwner="",exportPath="";
    private DocumentPreview document;
    private FileBrowser browser;private Bundle browserState;private int browserGeneration;
    private int pendingRequest;private Intent pendingData;
    private static final int PHOTOS=70,DOCUMENTS=71,EXPORT=72,FOLDER=73;
    FileUi(AgentActivity activity,Bundle saved,Runnable changed){this.activity=activity;this.changed=changed;if(saved!=null){browserState=saved.getBundle("fileBrowser");owner=saved.getString("fileOwner","");session=saved.getString("fileSession","");exportOwner=saved.getString("exportOwner","");exportPath=saved.getString("exportPath","");}}
    void bind(AgentService service){this.service=service;if(browserState!=null){Bundle restore=browserState;browserState=null;showBrowser(restore.getString("owner"),restore.getString("directory",""),restore);}if(pendingData!=null){Intent data=pendingData;pendingData=null;result(pendingRequest,Activity.RESULT_OK,data);}}
    void save(Bundle b){if(browser!=null&&browser.showing())b.putBundle("fileBrowser",browser.save());b.putString("fileOwner",owner);b.putString("fileSession",session);b.putString("exportOwner",exportOwner);b.putString("exportPath",exportPath);}
    private void toast(String value){if(!activity.isDestroyed())Toast.makeText(activity,value,Toast.LENGTH_LONG).show();}
    void choose(String workspace,String target){
        new AlertDialog.Builder(activity).setTitle("첨부").setItems(new String[]{"갤러리에서 사진 선택","파일 선택","폴더 첨부 (ZIP)"},(d,n)->{
            owner=workspace;session=target;Intent intent;
            if(n==2)intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            else if(n==0&&Build.VERSION.SDK_INT>=33){intent=new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*");intent.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX,Math.min(10,MediaStore.getPickImagesMaxLimit()));}
            else{intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(n==0?"image/*":"*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);}
            try{activity.startActivityForResult(intent,n==0?PHOTOS:n==2?FOLDER:DOCUMENTS);}catch(ActivityNotFoundException e){toast("파일 선택기를 열 수 없습니다");}
        }).show();
    }
    void result(int request,int result,Intent data){
        if(request!=PHOTOS&&request!=DOCUMENTS&&request!=FOLDER&&request!=EXPORT)return;
        if(result!=Activity.RESULT_OK||data==null)return;
        if(service==null){pendingRequest=request;pendingData=data;return;}
        if(request==EXPORT){Uri destination=data.getData();if(destination!=null)export(exportOwner,exportPath,destination,null);return;}
        if(request==FOLDER){if(data.getData()!=null)attachFolder(owner,session,data.getData(),null);return;}
        final String workspace=owner,target=session;List<Uri> uris=new ArrayList<>();
        if(data.getClipData()!=null){for(int i=0;i<data.getClipData().getItemCount();i++)uris.add(data.getClipData().getItemAt(i).getUri());}else if(data.getData()!=null)uris.add(data.getData());
        if(uris.size()>10){toast("한 번에 최대 10개를 첨부할 수 있습니다");return;}
        AtomicBoolean cancelled=new AtomicBoolean();AlertDialog progress=progress("파일을 가져오는 중…",cancelled);
        service.submit(()->{service.importFiles(workspace,target,uris,cancelled::get);service.sharedPhone.syncAfterEdit(workspace);},e->{if(!activity.isDestroyed())progress.dismiss();if(activity.isDestroyed())return;if(e!=null)toast("가져오기를 완료하지 못했습니다. 파일당 50MB·최대 10개이며, 이미 가져온 파일은 유지됩니다.");changed.run();});
    }
    private void attachFolder(String workspace,String target,Uri tree,String path){
        AtomicBoolean cancelled=new AtomicBoolean();AlertDialog dialog=progress("폴더를 첨부하는 중…",cancelled);
        service.submit(()->{service.attachFolder(workspace,target,tree,path,cancelled::get);service.sharedPhone.syncAfterEdit(workspace);},error->{
            if(activity.isDestroyed())return;dialog.dismiss();
            if(error!=null)toast("폴더 첨부 · "+error.getMessage());else toast("대화에 폴더를 첨부했습니다.");
            changed.run();
        });
    }
    private AlertDialog progress(String label,AtomicBoolean cancelled){AlertDialog d=new AlertDialog.Builder(activity).setMessage(label).setNegativeButton("취소",(v,n)->cancelled.set(true)).setCancelable(false).create();d.show();return d;}
    void browse(String workspace,String directory){showBrowser(workspace,directory,null);}
    private void showBrowser(String workspace,String directory,Bundle saved){
        final int request=++browserGeneration;if(browser!=null)browser.close();
        try{browser=new FileBrowser(activity,service,workspace,directory,saved,(w,p)->preview(w,p,WorkspaceProvider.mime(p),()->request==browserGeneration&&browser!=null&&browser.showing()),this::actions,this::confirmDelete);browser.show();watchFiles(browser,workspace);}
        catch(Exception e){toast("쓰레드 파일을 열지 못했습니다");}
    }
    private void watchFiles(FileBrowser view,String owner){
        if(!view.showing()||view!=browser||activity.isDestroyed())return;
        JSONObject cfg=service.sharedPhone.config.read();if(cfg==null)return;
        service.submit(()->service.sharedPhone.syncIdle(cfg,owner),error->{
            if(!view.showing()||view!=browser||activity.isDestroyed())return;
            if(error==null)view.reload(owner);else view.syncPending();
            activity.getWindow().getDecorView().postDelayed(()->watchFiles(view,owner),10000);
        });
    }
    void destroy(){if(document!=null)document.close();browserGeneration++;if(browser!=null)browser.close();}
    static String size(long bytes){return bytes<1024?bytes+" B":bytes>=1024*1024?String.format(Locale.ROOT,"%.1f MB",bytes/1048576.0):String.format(Locale.ROOT,"%.1f KB",bytes/1024.0);}
    void actions(String workspace,String path){
        boolean inBrowser=browser!=null&&browser.showing();int request=browserGeneration;final boolean[] folder={false};
        service.submit(()->{service.store.get(workspace);folder[0]=Files.isDirectory(service.files.resolve(workspace,path));},error->{
            if(activity.isDestroyed()||(inBrowser&&(request!=browserGeneration||browser==null||!browser.showing())))return;
            if(error!=null){toast("파일을 확인하지 못했습니다");return;}showActions(workspace,path,folder[0]);
        });
    }
    private void showActions(String workspace,String path,boolean folder){
        String mime=WorkspaceProvider.mime(path);boolean media=mime.startsWith("image/")||mime.startsWith("video/");
        List<String> labels=new ArrayList<>();if(!folder){labels.addAll(Arrays.asList("열기 / 미리보기","공유","다른 이름으로 저장","다운로드에 저장"));if(media)labels.add("갤러리에 저장");if(service.sharedPhone.config.read()!=null)labels.add("쓰레드에 저장");}labels.add("상대 경로 복사");labels.add("삭제");
        new AlertDialog.Builder(activity).setTitle(new File(path).getName()).setItems(labels.toArray(new String[0]),(d,n)->{
            if(labels.get(n).equals("상대 경로 복사")){activity.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(android.content.ClipData.newPlainText("파일 경로",path));toast("경로를 복사했습니다");return;}
            if(n==labels.size()-1){confirmDelete(workspace,path,folder);return;}
            if(labels.get(n).equals("쓰레드에 저장")){service.submit(()->service.sharedPhone.sharedFiles.manual(workspace,path),error->toast(error==null?"공유 쓰레드에 저장했습니다":"파일 저장 실패 · "+error.getMessage()));return;}
            if(n==0)preview(workspace,path,mime);else if(n==1)open(workspace,path,mime,true);else if(n==2){
                exportOwner=workspace;exportPath=path;Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE,new File(path).getName());try{activity.startActivityForResult(intent,EXPORT);}catch(ActivityNotFoundException e){toast("저장 위치 선택기를 열 수 없습니다");}
            }else export(workspace,path,null,n==4?(mime.startsWith("image/")?"image":"video"):"download");
        }).show();
    }
    private void confirmDelete(String workspace,String path,boolean folder){
        confirmDelete(workspace,java.util.Collections.singletonList(path));
    }
    private void confirmDelete(String workspace,java.util.List<String> selection){
        final java.util.List<String> paths=new java.util.ArrayList<>(selection);if(paths.isEmpty())return;
        StringBuilder names=new StringBuilder();for(int i=0;i<Math.min(paths.size(),10);i++)names.append(paths.get(i)).append("\n");if(paths.size()>10)names.append("외 ").append(paths.size()-10).append("개\n");
        AlertDialog confirm=new AlertDialog.Builder(activity).setTitle(paths.size()+"개 항목을 삭제할까요?")
            .setMessage(names.toString()+"\n선택한 폴더의 하위 항목도 모두 삭제됩니다."+"\n웹과 폰의 쓰레드 파일 목록에 반영됩니다. 이전 대화에 첨부한 버전은 보관됩니다.")
            .setNegativeButton("취소",null).setPositiveButton("삭제",null).create();confirm.show();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{confirm.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            final boolean[] synced={false},restored={false};
            service.submit(()->{service.deleteFiles(workspace,paths);synced[0]=service.sharedPhone.syncAfterEdit(workspace);if(synced[0])for(String path:paths)if(Files.exists(service.files.resolve(workspace,path)))restored[0]=true;},error->{if(activity.isDestroyed())return;confirm.dismiss();
                if(error==null){toast(restored[0]?"동시에 변경된 서버 파일은 최신 버전을 유지했습니다":synced[0]?"웹과 폰에서 삭제했습니다":"기기에서 삭제했습니다 · 서버 동기화 대기 중");if(document!=null)document.close();}
                else toast(error.getMessage()!=null&&error.getMessage().startsWith("PARTIAL_DELETE:")?"일부 삭제 완료 ("+error.getMessage().substring(15)+"). 남은 항목을 확인해 주세요":"WORKSPACE_BUSY".equals(error.getMessage())?"이 쓰레드의 실행 중인 작업을 마친 뒤 삭제해 주세요":"삭제를 완료하지 못했습니다. 남은 파일 목록을 확인해 주세요.");
                if(browser!=null)browser.reload(workspace);changed.run();
            });
        });
    }
    void link(String workspace,String documentPath,String target){
        try{
            if(target.startsWith(PreviewPolicy.ORIGIN)){preview(workspace,PreviewPolicy.path(target),WorkspaceProvider.mime(PreviewPolicy.path(target)));return;}
            if(MarkdownDocument.webLink(target)){activity.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(target)));return;}
            if(!workspace.isEmpty()){
                final String[] path={null};final boolean[] folder={false};
                service.submit(()->{
                    service.store.get(workspace);JSONObject cfg=service.sharedPhone.config.read();
                    String shared=cfg==null?null:service.sharedPhone.sharedSpace(cfg,workspace);
                    try{path[0]=service.files.linkedEntry(workspace,documentPath,target,shared);}
                    catch(IOException e){
                        if(shared==null||!target.startsWith("/state/data/workspaces/"+shared+"/")||!service.sharedPhone.syncIdle(cfg,workspace))throw e;
                        path[0]=service.files.linkedEntry(workspace,documentPath,target,shared);
                    }
                    folder[0]=Files.isDirectory(service.files.resolve(workspace,path[0]));
                },error->{
                    if(activity.isDestroyed())return;
                    if(error!=null){toast("이 쓰레드 안의 파일만 열 수 있습니다. 파일 경로와 존재 여부를 확인해 주세요.");return;}
                    if(folder[0])browse(workspace,path[0]);else preview(workspace,path[0],WorkspaceProvider.mime(path[0]));
                });return;
            }
            toast("이 링크는 앱에서 열 수 없습니다");
        }catch(Exception e){toast("링크를 열 수 없습니다");}
    }
    private void open(String workspace,String path,String mime,boolean share){
        Uri uri=WorkspaceProvider.uri(workspace,path);Intent intent=new Intent(share?Intent.ACTION_SEND:Intent.ACTION_VIEW).setDataAndType(share?null:uri,mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);intent.setClipData(ClipData.newRawUri("파일",uri));if(share)intent.putExtra(Intent.EXTRA_STREAM,uri);
        try{activity.startActivity(Intent.createChooser(intent,share?"파일 공유":"파일 열기"));}catch(ActivityNotFoundException e){toast("이 파일을 열 수 있는 앱이 없습니다");}
    }
    private void preview(String workspace,String path,String mime){preview(workspace,path,mime,()->true);}
    private void preview(String workspace,String path,String mime,java.util.function.BooleanSupplier visible){
        String lower=path.toLowerCase(Locale.ROOT);boolean markdown=lower.endsWith(".md")||lower.endsWith(".markdown"),html=lower.endsWith(".html")||lower.endsWith(".htm")||mime.equals("text/html");
        boolean image=mime.startsWith("image/"),text=markdown||html||mime.startsWith("text/")||path.endsWith(".md")||path.endsWith(".json")||path.endsWith(".csv");if(!image&&!text){open(workspace,path,mime,false);return;}
        final Object[] value={null};service.submit(()->{service.store.get(workspace);Path file=service.files.resolve(workspace,path);if(image){android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();options.inJustDecodeBounds=true;android.graphics.BitmapFactory.decodeFile(file.toString(),options);options.inSampleSize=1;while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>1600)options.inSampleSize*=2;options.inJustDecodeBounds=false;value[0]=android.graphics.BitmapFactory.decodeFile(file.toString(),options);if(value[0]==null)throw new IOException("PREVIEW_UNAVAILABLE");}else value[0]=service.files.read(workspace,path);},e->{
            if(activity.isDestroyed()||!visible.getAsBoolean())return;if(e!=null){toast("미리보기를 지원하지 않습니다. 다른 앱으로 엽니다.");open(workspace,path,mime,false);return;}
            if(markdown||html){if(document!=null)document.close();try{document=new DocumentPreview(activity,service,workspace,path,(String)value[0],html,url->link(workspace,path,url));document.show();}catch(Exception unavailable){toast("문서 미리보기를 열 수 없습니다");}return;}
            View view;
            if(image){ImageView picture=new ImageView(activity);picture.setAdjustViewBounds(true);picture.setImageBitmap((android.graphics.Bitmap)value[0]);view=picture;}else{TextView content=new TextView(activity);content.setText((String)value[0]);content.setTextSize(17);content.setTextIsSelectable(true);content.setPadding(24,16,24,16);ScrollView scroll=new ScrollView(activity);scroll.addView(content);view=scroll;}
            new AlertDialog.Builder(activity).setTitle(new File(path).getName()).setView(view).setPositiveButton("닫기",null).setNeutralButton("다른 앱으로 열기",(d,n)->open(workspace,path,mime,false)).show();
        });
    }
    private void export(String workspace,String path,Uri chosen,String collection){
        AtomicBoolean cancelled=new AtomicBoolean();AlertDialog progress=progress("파일을 저장하는 중…",cancelled);
        service.submit(()->{
            service.store.get(workspace);Path source=service.files.resolve(workspace,path);ContentResolver resolver=activity.getContentResolver();Uri destination=chosen;boolean created=false;
            try{
                if(destination==null){Uri target;String location;if("image".equals(collection)){target=MediaStore.Images.Media.EXTERNAL_CONTENT_URI;location=Environment.DIRECTORY_PICTURES+"/Android Agent";}else if("video".equals(collection)){target=MediaStore.Video.Media.EXTERNAL_CONTENT_URI;location=Environment.DIRECTORY_MOVIES+"/Android Agent";}else{target=MediaStore.Downloads.EXTERNAL_CONTENT_URI;location=Environment.DIRECTORY_DOWNLOADS+"/Android Agent";}
                    ContentValues values=new ContentValues();values.put(MediaStore.MediaColumns.DISPLAY_NAME,source.getFileName().toString());values.put(MediaStore.MediaColumns.MIME_TYPE,WorkspaceProvider.mime(path));values.put(MediaStore.MediaColumns.RELATIVE_PATH,location);values.put(MediaStore.MediaColumns.IS_PENDING,1);destination=resolver.insert(target,values);created=true;}
                if(destination==null)throw new IOException("EXPORT_FAILED");
                java.security.MessageDigest expected=java.security.MessageDigest.getInstance("SHA-256");
                try(InputStream in=Files.newInputStream(source);OutputStream out=resolver.openOutputStream(destination,"wt")){if(out==null)throw new IOException("EXPORT_FAILED");byte[] buffer=new byte[32768];int n;while((n=in.read(buffer))!=-1){if(cancelled.get())throw new IOException("CANCELLED");out.write(buffer,0,n);expected.update(buffer,0,n);}}
                if(cancelled.get())throw new IOException("CANCELLED");
                java.security.MessageDigest observed=java.security.MessageDigest.getInstance("SHA-256");try(InputStream verify=resolver.openInputStream(destination)){if(verify==null)throw new IOException("VERIFY_FAILED");byte[] buffer=new byte[32768];int n;while((n=verify.read(buffer))!=-1){if(cancelled.get())throw new IOException("CANCELLED");observed.update(buffer,0,n);}}
                if(!java.util.Arrays.equals(expected.digest(),observed.digest()))throw new IOException("VERIFY_FAILED");
                if(created){ContentValues values=new ContentValues();values.put(MediaStore.MediaColumns.IS_PENDING,0);if(resolver.update(destination,values,null,null)!=1)throw new IOException("EXPORT_FAILED");}
            }catch(Exception e){if(destination!=null){try{if(created)resolver.delete(destination,null,null);else DocumentsContract.deleteDocument(resolver,destination);}catch(Exception ignored){}}throw e;}
        },e->{if(!activity.isDestroyed())progress.dismiss();toast(e==null?"폰에 파일을 저장했습니다":cancelled.get()?"저장을 취소했습니다":"저장하지 못했습니다. 저장 위치와 공간을 확인해 주세요");});
    }
}
