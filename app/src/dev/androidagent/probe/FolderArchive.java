package dev.androidagent.probe;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashSet;
import java.util.function.BooleanSupplier;
import java.util.zip.*;

/** Writes one selected directory to a temporary attachment, including empty directories. */
final class FolderArchive {
    private final ZipOutputStream zip;
    private final BooleanSupplier cancelled;
    private final byte[] buffer=new byte[32768];
    private long bytes;
    private int count;
    FolderArchive(ZipOutputStream zip,BooleanSupplier cancelled){this.zip=zip;this.cancelled=cancelled;}
    private void check()throws IOException{if(cancelled.getAsBoolean())throw new IOException("폴더 첨부를 취소했습니다.");}
    private String name(String part)throws IOException{
        if(part==null||part.isEmpty()||part.equals(".")||part.equals("..")||part.contains("/")||part.contains("\\")||part.matches(".*[\\p{Cntrl}].*"))
            throw new IOException("첨부할 수 없는 파일 이름입니다.");
        return part;
    }
    private void entry(String path,InputStream input)throws IOException{
        check();
        if(++count>10000||path.length()>4096)throw new IOException("폴더의 항목 수 또는 경로가 너무 깁니다.");
        zip.putNextEntry(new ZipEntry(input==null?path+"/":path));
        if(input!=null){
            int n;
            while((n=input.read(buffer))!=-1){
                check();bytes+=n;
                if(bytes>WorkspaceFiles.MAX_BYTES)throw new IOException("폴더 첨부는 최대 50 MiB입니다.");
                zip.write(buffer,0,n);
            }
        }
        zip.closeEntry();
    }
    String workspace(WorkspaceFiles files,String owner,String relative)throws Exception{
        Path root=files.resolve(owner,relative);
        String folder=name(root.getFileName().toString());
        Files.walkFileTree(root,new SimpleFileVisitor<Path>(){
            String path(Path item)throws IOException{
                StringBuilder path=new StringBuilder(folder);
                if(!item.equals(root))for(Path part:root.relativize(item))path.append('/').append(name(part.toString()));
                return path.toString();
            }
            @Override public FileVisitResult preVisitDirectory(Path dir,BasicFileAttributes attrs)throws IOException{
                if(!dir.equals(root)&&dir.getFileName().toString().startsWith("."))return FileVisitResult.SKIP_SUBTREE;
                entry(path(dir),null);return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs)throws IOException{
                if(attrs.isRegularFile()&&!file.getFileName().toString().startsWith(".")){
                    Path checked=files.resolve(owner,files.root(owner).relativize(file).toString());
                    try(InputStream in=Files.newInputStream(checked,LinkOption.NOFOLLOW_LINKS)){entry(path(file),in);}
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return folder;
    }
    String documents(ContentResolver resolver,Uri tree)throws IOException{
        String id=DocumentsContract.getTreeDocumentId(tree);
        Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,id);
        try(Cursor c=resolver.query(root,new String[]{Document.COLUMN_DISPLAY_NAME},null,null,null)){
            if(c==null||!c.moveToFirst())throw new IOException("폴더를 열 수 없습니다.");
            String folder=name(c.getString(0));
            children(resolver,tree,id,folder,new HashSet<>());return folder;
        }
    }
    private void children(ContentResolver resolver,Uri tree,String id,String path,HashSet<String> visited)throws IOException{
        if(!visited.add(id)||visited.size()>128)throw new IOException("중첩된 폴더를 읽을 수 없습니다.");
        entry(path,null);
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        try(Cursor c=resolver.query(children,new String[]{Document.COLUMN_DOCUMENT_ID,Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE},null,null,null)){
            if(c==null)throw new IOException("폴더 내용을 읽을 수 없습니다.");
            while(c.moveToNext()){
                String child=c.getString(0),next=path+"/"+name(c.getString(1));
                if(Document.MIME_TYPE_DIR.equals(c.getString(2)))children(resolver,tree,child,next,visited);
                else try(InputStream in=resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree,child))){
                    if(in==null)throw new IOException("파일을 읽을 수 없습니다.");
                    entry(next,in);
                }
            }
        }finally{visited.remove(id);}
    }
}
