// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.util.Arrays;
import java.util.Set;
import static local.tabletshare.lyra.LyraProtocol.*;
import static local.tabletshare.lyra.LyraExpress.*;
import static local.tabletshare.lyra.ContinuityText.*;

final class ClipboardBatchCheck {
 private static void ok(boolean b){if(!b)throw new AssertionError();}
 private static byte[] row(int n,String name,long length){
  return bytes(3,concat(number(1,n),bytes(2,concat(text(1,name),number(2,length)))));
 }
 private static byte[] response(byte[]... rows){
  return concat(number(1,3),bytes(5,concat(number(1,22),number(2,0),concat(rows))));
 }
 private static void reject(int count,byte[] data)throws Exception{
  ClipboardFile f=new ClipboardFile(22);f.requestInfo();
  try{f.readManifest(data,count);throw new AssertionError("bad manifest accepted");}
  catch(IOException expected){}
  try{f.fetch();throw new AssertionError("fetch after rejected manifest");}
  catch(IOException expected){}
 }
 private static byte[] offer(int task,long n,String name){
  return choice(2,integer(0,task),integer(1,1),node(257,2,
    concat(new byte[]{0,0},node(256,0,concat(longInteger(0,n),string(2,name))))));
 }
 private static byte[] chunk(int id,int pos,byte[] data){
  return choice(3,integer(0,id),longInteger(1,pos),integer(2,data.length),node(5,3,data));
 }
 private interface Checked{void check() throws Exception;}
 private static void denied(Checked test)throws Exception{
  try{test.check();throw new AssertionError("unexpected file authorization");}
  catch(IOException expected){}
 }
 private static void selections(byte[][] rows)throws Exception{
  int requests=0;
  for(int mask=1;mask<128;mask++){
   ClipboardFile f=new ClipboardFile(22); f.requestInfo();
   var list=f.readManifest(response(rows),7);
   denied(()->f.fetch());denied(()->f.select(0));denied(()->f.select(128));
   long total=0;
   for(int i=0;i<7;i++)if((mask&(1<<i))!=0)total+=i;
   ok(ClipboardFile.selectionBytes(list,mask)==total&&f.select(mask)==total);
   ok(f.selectedCount()==Integer.bitCount(mask));denied(()->f.select(127));
   int prior=-1;
   for(int i=0;i<7;i++){
    if((mask&(1<<i))==0)continue;
    int task=80+i;
    ok(f.index()==i);
    ok(Arrays.equals(f.fetch(),concat(number(1,4),bytes(6,concat(number(1,22),number(2,i))))));
    requests++;
    if(prior>=0&&(mask&1)!=0){
     int old=prior;
     denied(()->f.consumeOptionalEnd(chunk(80+old,old,new byte[]{1})));
     denied(()->f.consumeOptionalEnd(chunk(80+old,old+1,new byte[0])));
     denied(()->f.consumeOptionalEnd(chunk(99,old,new byte[0])));
     ok(f.consumeOptionalEnd(chunk(80+prior,prior,new byte[0])));
     ok(!f.consumeOptionalEnd(chunk(80+prior,prior,new byte[0])));
    }
    byte[] offer=offer(task,i,list.get(i).name);
    ok(!f.consumeOptionalEnd(offer));
    ok(intField(parse(f.acceptOffer(offer)),1)==2);
    ByteArrayOutputStream buffer=new ByteArrayOutputStream();
    if(i>0)f.append(chunk(task,0,new byte[i]),buffer);
    ok(buffer.size()==i&&f.complete()&&f.written()==i);
    ok(intField(parse(f.receipt()),0)==task);
    denied(()->f.receipt());denied(()->f.select(1));
    prior=i;
   }
   ok(f.index()==-1&&f.consumeOptionalEnd(chunk(80+prior,prior,new byte[0])));
   denied(()->f.fetch());
  }
  ok(requests==448);
  ClipboardFile large=new ClipboardFile(22);large.requestInfo();
  var sizes=large.readManifest(response(row(0,"a",Long.MAX_VALUE),row(1,"b",1),row(2,"c",ClipboardFile.LIMIT)),3);
  ok(ClipboardFile.selectionBytes(sizes,4)==ClipboardFile.LIMIT);
  denied(()->large.select(1));denied(()->large.select(6));denied(()->large.select(7));
  denied(()->large.select(-1));denied(()->large.fetch());
  ok(large.select(2)==1&&large.index()==1);
  large.fetch();
  denied(()->large.acceptOffer(offer(9,1,"c")));
  ClipboardFile unknown=new ClipboardFile(22);unknown.requestInfo();
  unknown.readManifest(response(row(0,"a",1)),1);
  unknown.select(1);unknown.fetch();unknown.acceptOffer(offer(1,-1,"a"));
  ByteArrayOutputStream out=new ByteArrayOutputStream();
  unknown.append(chunk(1,0,new byte[]{1}),out);
  ok(!unknown.complete());denied(()->unknown.receipt());
  unknown.append(chunk(1,1,new byte[0]),out);
  ok(unknown.complete());unknown.receipt();
  ok(!unknown.consumeOptionalEnd(chunk(1,1,new byte[0])));
  System.out.println("PASS: 127 clipboard selections, 448 exact indexed requests, 512 MiB chosen limit, declared vs EOF, strict optional tail");
 }
 private static void images()throws Exception{
  for(int i=0;i<256;i++){
   byte[] frame=frame(new byte[]{0,2,0x26,45,(byte)i,2,7,8});
   Item item=fileNotice(frame);
   boolean okImage=Set.of(151,155,157,170,238,240,241,242).contains(i);
   ok(item!=null&&item.text.isEmpty()&&item.imageCode==(okImage?i:-1));
   if(okImage)ok(item.files==1&&item.sequence==22&&decode(frame)==null);
  }
  for(int i:new int[]{0,155,157,236,238,240}){
   Item group=fileNotice(frame(new byte[]{0,2,0x36,44,(byte)238,(byte)i,0}));
   ok(group.imageCode==-1);
  }
  ok(!ClipImage.eligible(238,0)&&ClipImage.eligible(238,32L<<20)&&!ClipImage.eligible(238,(32L<<20)+1));
  ok(ClipImage.accepts(238,"image/bmp",1920,1080,false));
  ok(ClipImage.accepts(155,"image/jpeg",4096,2048,false));
  ok(ClipImage.accepts(241,"image/heif",1080,2340,false));
  ok(ClipImage.accepts(240,"image/webp",500,500,false));
  ok(!ClipImage.accepts(157,"image/jpeg",100,100,false));
  ok(!ClipImage.accepts(238,"image/png",1,1,false));
  ok(!ClipImage.accepts(240,"image/svg+xml",100,100,false));
  ok(!ClipImage.accepts(157,"image/png",8193,1,false));
  ok(!ClipImage.accepts(157,"image/png",4096,2049,false));
  ok(!ClipImage.accepts(157,"image/png",1,1,true));
  ok(!ClipImage.available(1,0,true)&&!ClipImage.available(1,2,false));
  ok(ClipImage.available(1,300000,true)&&!ClipImage.available(1,300001,true));
  // Synthetic file protocol, no system clipboard, image APIs or real media.
  ClipboardFile f=new ClipboardFile(22);f.requestInfo();
  var list=f.readManifest(response(row(0,"test.bmp",4)),1);
  ok(ClipImage.eligible(238,list.get(0).size)&&f.select(1)==4);
  f.fetch();f.acceptOffer(offer(42,4,"test.bmp"));
  ByteArrayOutputStream staged=new ByteArrayOutputStream();
  byte[] pattern={1,2,3,4};
  f.append(chunk(42,0,pattern),staged);
  ok(f.complete()&&Arrays.equals(staged.toByteArray(),pattern));
  ok(intField(parse(f.receipt()),1)==3);
  System.out.println("PASS: image clipboard 256 MIME values, single selection, payload isolation, format and pixel limits, lock and expiry");
 }
 static void run()throws Exception{
  images();
  byte[] header=frame(new byte[]{0,2,(byte)0x86,45,0,1,2,3,4,5,6,0});
  Item notice=fileNotice(header);
  ok(notice.sequence==22 && notice.files==7 && notice.text.isEmpty() && decode(header)==null);
  ok(fileNotice(frame(new byte[]{0,2,0x36,44,0,(byte)236,0})).sequence==-3);
  ok(fileNotice(frame(new byte[]{0,2,(byte)0x96,44,0,1,2,3,4,5,6,7,0})).sequence==-3);
  ok(fileNotice(frame(new byte[]{0,2,0x36,44,0,1,0})).files==2);
  byte[][] rows=new byte[7][];
  for(int i=0;i<7;i++)rows[6-i]=row(i,"sample-"+i+".bin",i);
  ClipboardFile file=new ClipboardFile(22);file.requestInfo();
  var list=file.readManifest(response(rows),notice.files);
  ok(list.size()==7&&file.select(127)==21);
  for(int i=0;i<7;i++){
   String name="sample-"+i+".bin";
   ok(list.get(i).name.equals(name)&&list.get(i).size==i&&file.index()==i);
   ok(Arrays.equals(file.fetch(),concat(number(1,4),bytes(6,concat(number(1,22),number(2,i))))));
   int id=90+i;
   ok(intField(parse(file.acceptOffer(offer(id,i==0?0:-1,name))),1)==2);
   ByteArrayOutputStream sink=new ByteArrayOutputStream();
   if(i>0){
    try{file.append(chunk(id-1,0,new byte[1]),sink);throw new AssertionError();}
    catch(IOException expected){}
    try{file.append(chunk(id,0,new byte[0]),sink);throw new AssertionError();}
    catch(IOException expected){}
    for(int k=0;k<i;k++)file.append(chunk(id,k,new byte[]{(byte)(k+1)}),sink);
    file.append(chunk(id,i,new byte[0]),sink);
   }
   ok(file.complete()&&file.written()==i&&sink.size()==i);
   ok(intField(parse(file.receipt()),0)==id);
  }
  try{file.fetch();throw new AssertionError("extra fetch");}catch(IOException expected){}
  byte[] a=row(0,"sample.bin",10),b=row(1,"other.bin",20);
  reject(1,response(a,b));reject(2,response(a));reject(2,response(a,a));
  reject(2,response(a,row(2,"extra",1)));reject(2,response(a,row(1,"SAMPLE.bin",5)));
  reject(2,response(a,row(1,"folder/file",2)));reject(2,response(a,row(1,".hidden",9)));
  reject(2,response(a,row(1,"negative.bin",-1)));
  selections(rows);
  reject(2,response(a,b,number(1,22)));reject(2,response(a,b,number(2,1)));
  reject(2,concat(response(a,b),response(a,b)));
  reject(2,response(a,bytes(3,concat(number(1,1),number(1,1),bytes(2,text(1,"b"))))));
  reject(0,response());reject(8,response(rows));
  System.out.println("PASS: 1-7 file notices, ordered batch, empty file, task/size boundaries, rejected stale/ambiguous manifests");
 }
}
