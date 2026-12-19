// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.*;

/** Bounded HID short-item parser. A descriptor is metadata, never a device
 * registration. Only an explicitly granted SystemPad gets full button/key state. */
final class PadHid {
 private static final class Layout {
  int bits, x=-1,y=-1,xw,yw,button=-1,array=-1,count,width;
  int wheel=-1,ww,right=-1,middle=-1;
  final Map<Integer,Integer> flags=new TreeMap<>();
  final int[] nav={-1,-1,-1,-1,-1,-1,-1};
  boolean clicked;
  int last;
  boolean pointer(){return x>=0&&y>=0;}
  boolean keyboard(){return array>=0||nav[0]>=0;}
 }
 private final Map<Integer,Layout> layouts=new HashMap<>();
 private static final int[] KEYS={80,79,82,81,40,44,41}; // left, right, up, down, enter, space, escape
 private boolean numbered;
 private static int value(byte[] raw,int off,int n){
  int v=0;
  for(int j=0;j<n;j++)v|=((raw[(off+j)>>3]>>>((off+j)&7))&1)<<j;
  return v;
 }
 private static int delta(byte[] raw,int off,int n){return value(raw,off,n)<<(32-n)>>(32-n);}
 static PadHid parse(byte[] b){
  PadHid out=new PadHid();
  int page=0,id=0,size=0,count=0,min=-1;
  ArrayList<Integer> usages=new ArrayList<>();
  for(int at=0;at<b.length;){
   int tag=b[at++]&255,n=tag&3;
   if(n==3)n=4;
   if(tag==254||at+n>b.length)return null;
   int v=0;
   for(int i=0;i<n;i++)v|=(b[at++]&255)<<(8*i);
   switch(tag&252){
    case 4:page=v;break;
    case 8:usages.add(v);break;
    case 24:min=v;break;
    case 116:size=v;break;
    case 132:if(v<1||v>255)return null;id=v;out.numbered=true;break;
    case 148:count=v;break;
    case 164:case 180:return null; // global push/pop unsupported
    case 128:
     if(count<1||count>512||size<1||size>32||out.layouts.size()>16)return null;
     Layout l=out.layouts.computeIfAbsent(id,k->new Layout());
     if(l.bits+size*count>768)return null;
     if((v&1)==0){
      if(page==7&&(v&2)==0&&size==8){
       l.array=l.bits;l.width=size;l.count=count;
      }else if((v&2)!=0){
       for(int j=0;j<count;j++){
        int u=j<usages.size()?usages.get(j):min>=0?min+j:-1;
        int bit=l.bits+j*size;
        if(page==1&&(v&4)!=0&&size<=16){
         if(u==48){l.x=bit;l.xw=size;}
         if(u==49){l.y=bit;l.yw=size;}
         if(u==56){l.wheel=bit;l.ww=size;}
        }
        if(page==9&&u==1&&size==1)l.button=bit;
        if(page==9&&u==2&&size==1)l.right=bit;
        if(page==9&&u==3&&size==1)l.middle=bit;
        if(page==7&&size==1&&(u>=4&&u<=101||u>=224&&u<=231))l.flags.put(u,bit);
        if(page==7&&size==1)for(int k=0;k<KEYS.length;k++)if(KEYS[k]==u)l.nav[k]=bit;
       }
      }
     }
     l.bits+=size*count;
     break;
   }
   if((tag&12)==0){usages.clear();min=-1;}
  }
  return out.mouse()||out.keys()?out:null;
 }
 boolean mouse(){for(Layout l:layouts.values())if(l.pointer())return true;return false;}
 boolean keys(){for(Layout l:layouts.values())if(l.keyboard())return true;return false;}
 private static int bit(byte[] b,int off,int index){return index<0?0:value(b,off+index,1);}
 boolean system(byte[] raw,SynergyProtocol.SystemPad pad){
  if(raw.length==0||raw.length>97||!pad.active())return false;
  Layout l=layouts.get(numbered?raw[0]&255:0);
  int off=numbered?8:0;
  // Windows may send the longest report size of the composite device
  // for every ID. Consume only fields declared by this ID, never the tail.
  if(l==null||raw.length*8<off+l.bits)return false;
  if(l.pointer()){
   int buttons=bit(raw,off,l.button)|bit(raw,off,l.right)<<1|bit(raw,off,l.middle)<<2;
   int wheel=l.wheel<0?0:delta(raw,off+l.wheel,l.ww);
   pad.mouse(delta(raw,off+l.x,l.xw),delta(raw,off+l.y,l.yw),buttons,wheel);
   return true;
  }
  if(!l.keyboard())return false;
  int[] keys=new int[6];int used=0,mods=0;
  try{
   for(int j=0;j<l.count;j++){
    int usage=value(raw,off+l.array+j*l.width,l.width);
    if(usage==41){pad.ended();return true;}
    if(usage>=224&&usage<=231)mods|=1<<(usage-224);
    if(usage>=4&&usage<=101&&used<6)keys[used++]=usage;
   }
   for(Map.Entry<Integer,Integer> e:l.flags.entrySet()){
    if(bit(raw,off,e.getValue())==0)continue;
    int usage=e.getKey();
    if(usage==41){pad.ended();return true;}
    if(usage>=224)mods|=1<<(usage-224);
    else if(used<6)keys[used++]=usage;
   }
   pad.keyboard(mods,keys);
  }finally{Arrays.fill(keys,0);}
  return true;
 }
 boolean accept(byte[] raw,SynergyProtocol.Pad pad){
  if(raw.length==0||raw.length>97)return false;
  Layout l=layouts.get(numbered?raw[0]&255:0);
  int off=numbered?8:0;
  if(l==null||raw.length*8<off+l.bits||!pad.active())return false;
  if(l.pointer()){
   int dx=delta(raw,off+l.x,l.xw),dy=delta(raw,off+l.y,l.yw);
   boolean down=l.button>=0&&value(raw,off+l.button,1)!=0;
   boolean click=down&&!l.clicked;
   l.clicked=down;
   if(dx!=0||dy!=0||click)pad.pointer(dx,dy,click);
  }
  if(l.keyboard()){
   int mask=0;
   for(int i=0;i<KEYS.length;i++)if(l.nav[i]>=0&&value(raw,off+l.nav[i],1)!=0)mask|=1<<i;
   for(int j=0;j<l.count;j++){
    int usage=value(raw,off+l.array+j*l.width,l.width);
    for(int i=0;i<KEYS.length;i++)if(usage==KEYS[i])mask|=1<<i;
   }
   int press=mask&~l.last;l.last=mask;
   if((press&64)!=0){pad.ended();return true;}
   if(press!=0)pad.key((press&2)/2-(press&1),(press&8)/8-(press&4)/4,(press&48)!=0);
  }
  return true;
 }
}
