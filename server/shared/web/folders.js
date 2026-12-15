'use strict';
// Folder attachments use the same immutable file-version path as individual files.
function folderAttachment(name,entries){
 return {name:name+'.zip',async prepare(){
  // Store ZIP parts as blobs so a folder does not need two contiguous byte arrays.
  const paths=new Set(),parts=[];
  let length=0;
  const zip=new fflate.Zip((error,bytes)=>{
   if(error)throw error;
   length+=bytes.length;
   if(length>=2**32)throw Error('ZIP 형식의 크기 한도를 넘었습니다. 파일 패널에서 폴더를 올려 주세요.');
   parts.push(new Blob([bytes]));
  });
  let count=0;
  for await(const entry of entries){
   if(++count>10000)throw Error('폴더당 최대 10,000개 항목을 첨부할 수 있습니다.');
   if(entry.path.split('/').some(p=>!p||p==='.'||p==='..'||/[\\\x00-\x1f]/.test(p)))throw Error('첨부할 수 없는 경로입니다.');
   const path=entry.path+(entry.folder?'/':'');
   if(paths.has(path))throw Error('중복된 경로입니다.');
   paths.add(path);
   const file=new fflate.ZipPassThrough(path);
   zip.add(file);
   if(!entry.folder){
    const blob=await entry.read();
    for(let offset=0;offset<blob.size;offset+=1024*1024){
     file.push(new Uint8Array(await blob.slice(offset,offset+1024*1024).arrayBuffer()));
    }
   }
   file.push(new Uint8Array(),true);
  }
  zip.end();
  return new File(parts,name+'.zip',{type:'application/zip'});
 }};
}
// The Android picker streams a ZIP from a temporary file. Keep just one entry in progress.
async function* phoneFolderEntries(archive){
 const ready=[];
 let pending=0;
 const unzip=new fflate.Unzip(file=>{
  const parts=[];pending++;
  file.ondata=(error,bytes,final)=>{
   if(error)throw error;
   if(bytes.length)parts.push(new Blob([bytes]));
   if(!final)return;
   pending--;
   const path=file.name;
   if(path.endsWith('/'))ready.push({path:path.slice(0,-1),folder:true});
   else ready.push({path,read:()=>new File(parts,path.split('/').pop())});
  };
  file.start();
 });
 unzip.register(fflate.UnzipInflate);
 const reader=archive.stream().getReader();
 try{
  while(true){
   const {value,done}=await reader.read();
   unzip.push(value||new Uint8Array(),done);
   yield* ready;ready.length=0;
   if(done)break;
  }
  if(pending)throw Error('폴더 압축 파일을 끝까지 읽지 못했습니다.');
 }finally{reader.releaseLock();}
}
async function* droppedFolder(entry,path=entry.name){
 if(entry.isFile){
  const file=await new Promise((ok,fail)=>entry.file(ok,fail));
  yield {path,size:file.size,read:()=>file};return;
 }
 yield {path,folder:true};
 const reader=entry.createReader();
 while(true){
  const batch=await new Promise((ok,fail)=>reader.readEntries(ok,fail));
  if(!batch.length)return;
  for(const child of batch)yield* droppedFolder(child,path+'/'+child.name);
 }
}
async function* pickedFolder(handle,path=handle.name){
 yield {path,folder:true};
 for await(const child of handle.values()){
  const childPath=path+'/'+child.name;
  if(child.kind==='directory')yield* pickedFolder(child,childPath);
  else{
   const file=await child.getFile();
   yield {path:childPath,size:file.size,read:()=>file};
  }
 }
}
