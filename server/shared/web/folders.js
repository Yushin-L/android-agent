'use strict';
// Folder attachments use the same immutable file-version path as individual files.
function folderAttachment(name,entries){
 return {name:name+'.zip',async prepare(){
  const files=Object.create(null);
  let size=0,count=0;
  for await(const entry of entries){
   if(++count>10000)throw Error('폴더당 최대 10,000개 항목을 첨부할 수 있습니다.');
   if(entry.path.split('/').some(p=>!p||p==='.'||p==='..'||/[\\\x00-\x1f]/.test(p)))throw Error('첨부할 수 없는 경로입니다.');
   const path=entry.path+(entry.folder?'/':'');
   if(Object.hasOwn(files,path))throw Error('중복된 경로입니다.');
   if(entry.folder){files[path]=new Uint8Array();continue;}
   if(entry.size>fileLimit-size)throw Error('폴더 첨부는 최대 50 MiB입니다.');
   const blob=await entry.read();size+=blob.size;
   if(size>fileLimit)throw Error('폴더 첨부는 최대 50 MiB입니다.');
   files[path]=new Uint8Array(await blob.arrayBuffer());
  }
  return new File([fflate.zipSync(files,{level:0})],name+'.zip',{type:'application/zip'});
 }};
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
