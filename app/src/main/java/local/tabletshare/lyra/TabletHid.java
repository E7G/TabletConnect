// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Fixed local USB HID layouts. Neither peer descriptors, strings, raw reports
 * nor command lines can reach the OS tool. The only output is numeric JSON. */
public final class TabletHid implements Closeable {
    public static final int VENDOR=0x1209, MOUSE=0x5401, KEYS=0x5402;
    private static final String POINTER=
        "05010902a1010901a10005091901290315002501750195038102750595018103"+
        "05010930093116018026ff7f75109502810609381581257f750895018106c0c0";
    private static final String KEYBOARD=
        "05010906a101050719e029e715002501750195088102750895018103"+
        "05071900296515002565750895068100c0";
    private final OutputStream out;
    private boolean closed,registered;
    public TabletHid(OutputStream out){this.out=out;}
    private void ascii(String s)throws IOException{out.write(s.getBytes(StandardCharsets.US_ASCII));}
    private void register(int id,int product,String name,String hex)throws IOException{
        StringBuilder b=new StringBuilder();
        for(int i=0;i<hex.length();i+=2){
            if(i>0)b.append(',');
            b.append(Integer.parseInt(hex.substring(i,i+2),16));
        }
        ascii("{\"id\":"+id+",\"command\":\"register\",\"name\":\"TabletShare "+name+"\",\"uniq\":\"tc-pad-"+id+
              "\",\"vid\":"+VENDOR+",\"pid\":"+product+",\"bus\":\"USB\",\"descriptor\":["+b+"]}\n");
    }
    public synchronized void register()throws IOException{
        if(closed||registered)throw new IOException();
        register(1,MOUSE,"Mouse",POINTER);
        register(2,KEYS,"Keyboard",KEYBOARD);
        out.flush();
        registered=true;
    }
    private void report(int id,int... data)throws IOException{
        if(closed||!registered)throw new IOException();
        byte[] packet=new byte[112];
        try{
            byte[] prefix=id==1?MP:KP;
            System.arraycopy(prefix,0,packet,0,prefix.length);
            int p=prefix.length;
            for(int i=0;i<data.length;i++){
                int v=data[i]&255;
                if(i>0)packet[p++]=',';
                if(v>=100)packet[p++]=(byte)(48+v/100);
                if(v>=10)packet[p++]=(byte)(48+v/10%10);
                packet[p++]=(byte)(48+v%10);
            }
            packet[p++]=']';packet[p++]='}';packet[p++]='\n';
            out.write(packet,0,p);
            out.flush();
        }finally{Arrays.fill(packet,(byte)0);Arrays.fill(data,0);}
    }
    private static final byte[] MP="{\"id\":1,\"command\":\"report\",\"report\":[".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] KP="{\"id\":2,\"command\":\"report\",\"report\":[".getBytes(StandardCharsets.US_ASCII);
    public synchronized void mouse(int dx,int dy,int buttons,int wheel)throws IOException{
        int x=Math.min(32767,Math.max(-32767,dx)),y=Math.min(32767,Math.max(-32767,dy));
        report(1,buttons&7,x,x>>8,y,y>>8,Math.min(127,Math.max(-127,wheel)));
    }
    // Test configuration, system pointer_speed=0: 32 slow relative counts move 57 px.
    // Raw counts are not Android display pixels. Wait one velocity history
    // window between edge anchoring and placement, or acceleration can send
    // the pointer straight to the opposite corner.
    public static int span(int pixels){return Math.max(1,Math.round(pixels/1.79f));}
    public static int inset(float fraction,int counts){
        float p=Math.max(.025f,Math.min(.975f,fraction));
        return Math.round((p>.5f?p-1:p)*counts);
    }
    public synchronized void keyboard(int modifiers,int[] keys)throws IOException{
        if(keys.length!=6||(modifiers&~255)!=0)throw new IOException();
        for(int k:keys)if(k!=0&&(k<4||k>101||k==41))throw new IOException();
        report(2,modifiers,0,keys[0],keys[1],keys[2],keys[3],keys[4],keys[5]);
    }
    public synchronized void release()throws IOException{
        if(!closed&&registered){mouse(0,0,0,0);keyboard(0,new int[6]);}
    }
    @Override public synchronized void close()throws IOException{
        if(closed)return;
        try{release();}finally{closed=true;out.close();}
    }
}
