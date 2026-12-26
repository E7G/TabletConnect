// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Single-connection WFD sink. Only transports messages on the socket opened
 * for the authenticated peer; presentation URLs can never cause a redirect. */
final class WfdControl {
    private static final String FEATURES="org.wfa.wfd1.0";
    private final byte[] queue=new byte[32768];
    private final String peer;
    private final int port;
    private final OutputStream out;
    private final Map<String,String> caps=new HashMap<>();
    private final boolean pcDirect;
    private int used,sequence,options=-1,setup=-1,play=-1;
    private String url,session;
    private boolean done,playing;
    private int sourcePort;
    private long lastIdr;
    // Requests for a new keyframe are optional. Remember only outstanding
    // requests on this connection, never infer their type from a status code.
    private final Set<Integer> idrPending=new LinkedHashSet<>();
    private boolean idrUnsupported;
    enum Stage { OPTIONS, M3_V2, M3_LEGACY, M3_OTHER, M4_PARAMS, M5_SETUP, PLAY_SENT, PLAY_OK, REJECTED, TEARDOWN }
    private java.util.function.Consumer<Stage> trace=stage->{};
    void trace(java.util.function.Consumer<Stage> listener){trace=listener;}

    WfdControl(String peer,int controlPort,int rtpPort,OutputStream out){
        this(peer,controlPort,rtpPort,out,false);
    }
    WfdControl(String peer,int controlPort,int rtpPort,OutputStream out,boolean pcDirect){
        this.pcDirect=pcDirect;
        this.peer=peer;
        this.port=rtpPort;
        this.out=out;
        url="rtsp://"+peer+":"+controlPort+"/wfd1.0/streamid=0";
        caps.put("wfd_video_formats","28 00 03 1f 00000020 00000000 00000000 00 0000 0000 00 none none");
        caps.put("wfd_client_rtp_ports","RTP/AVP/UDP;unicast "+port+" 0 mode=play");
        caps.put("wfd_content_SP_protection","4 1 0 1 1 1 0 0");
        // A v2-only M3 requires a common stream format even for a silent
        // display. Accept AAC in the TS multiplex; only video PES reach AVC.
        caps.put("wfd_audio_codecs_v2","0 2 0");
        caps.put("wfd_video_enctype","0");
        caps.put("wfd_video_gamuttype","0");
        caps.put("wfd_idr_request_capability","1");
        caps.put("wfd_connector_type","05");
        caps.put("wfd_coupled_sink","00 none");
        caps.put("wfd_uibc_setting","disable");
        for(String name:new String[]{"audio_codecs","3d_video_formats","uibc_capability","display_edid",
                "standby_resume_capability","content_protection"}) caps.put("wfd_"+name,"none");
        if(pcDirect){
            caps.remove("wfd_content_SP_protection");
            caps.put("wfd_video_formats","38 00 03 08 000000a0 00000000 00000000 00 0000 0000 00 none none");
            caps.put("wfd_audio_codecs","AAC 00000001 00");
        }
    }
    private static void require(boolean ok)throws IOException{
        if(!ok)throw new IOException("不支持的视频协商格式");
    }
    private static int number(String text)throws IOException{
        require(text!=null && text.matches("[0-9]{1,9}"));
        return Integer.parseInt(text);
    }
    boolean playing(){return playing&&!done;}
    boolean done(){return done;}
    int sourcePort(){return sourcePort;}

    void feed(byte[] chunk,int n)throws IOException{
        require(n>=0 && n<=chunk.length && n<=queue.length-used);
        System.arraycopy(chunk,0,queue,used,n);
        used+=n;
        while(!done){
            int end=0;
            while(end+4<=used && !(queue[end]==13 && queue[end+1]==10 && queue[end+2]==13 && queue[end+3]==10))end++;
            require(end<=8192);
            if(end+4>used)return;
            String[] lines=new String(queue,0,end,StandardCharsets.US_ASCII).split("\r\n");
            require(lines.length>0 && lines.length<=80);
            Map<String,String> h=new HashMap<>();
            for(int i=1;i<lines.length;i++){
                int j=lines[i].indexOf(':');
                require(j>0);
                String name=lines[i].substring(0,j).trim().toLowerCase(Locale.ROOT);
                require(h.put(name,lines[i].substring(j+1).trim())==null);
            }
            int len=number(h.getOrDefault("content-length","0"));
            require(len<=16384);
            int total=end+4+len;
            if(total>used)return;
            String body=new String(queue,end+4,len,StandardCharsets.US_ASCII);
            System.arraycopy(queue,total,queue,0,used-total);
            used-=total;
            process(lines[0],h,body);
        }
    }

    private void send(String first,int seq,String headers,String body)throws IOException{
        String extra=body.isEmpty()?"":"Content-Type: text/parameters\r\nContent-Length: "+body.length()+"\r\n";
        out.write((first+"\r\nCSeq: "+seq+"\r\n"+headers+extra+"\r\n"+body).getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }
    private int request(String method,String extra,String body)throws IOException{
        send(method+" "+(method.equals("OPTIONS")?"*":url)+" RTSP/1.0",++sequence,extra,body);
        return sequence;
    }
    private void ok(int seq,String headers,String body)throws IOException{
        send("RTSP/1.0 200 OK",seq,headers,body);
    }
    private String sessionHeader(){return "Session: "+session+"\r\n";}
    void idr()throws IOException{
        long now=System.nanoTime();
        if(playing() && !idrUnsupported && (lastIdr==0||now-lastIdr>=600000000L)){
            if(idrPending.size()>=32)idrPending.remove(idrPending.iterator().next());
            idrPending.add(request("SET_PARAMETER",sessionHeader(),"wfd_idr_request\r\n"));
            lastIdr=now;
        }
    }

    private void process(String start,Map<String,String> headers,String body)throws IOException{
        int seq=number(headers.get("cseq"));
        if(start.startsWith("RTSP/")){
            require(seq>0 && seq<=sequence);
            if(playing()&&idrPending.remove(seq)){
                // Some sources send periodic keyframes but do not implement
                // wfd_idr_request. Keep receiving; do not grant touch until
                // the renderer actually reports an encrypted first frame.
                if(start.matches("RTSP/1\\.0 (405|451|501|551)( .*)?")){
                    idrUnsupported=true;
                    return;
                }
            }
            boolean success=start.matches("RTSP/1\\.0 200( .*)?");
            if(!success)trace.accept(Stage.REJECTED);
            require(success);
            if(seq==setup){
                require(session==null);
                session=headers.getOrDefault("session","").split(";",-1)[0].trim();
                require(session.matches("[a-zA-Z0-9_.~-]{1,128}"));
                String transport=headers.getOrDefault("transport","");
                if(!transport.isEmpty()){
                    require(transport.startsWith("RTP/AVP")&&!transport.contains("TCP")&&!transport.contains("multicast"));
                    Matcher m=Pattern.compile("(?:^|;)\\s*server_port=(\\d+)(?:-\\d+)?(?:;|$)").matcher(transport);
                    if(m.find()){
                        sourcePort=number(m.group(1));
                        require(sourcePort>0&&sourcePort<=65535);
                    }
                }
                play=request("PLAY",sessionHeader(),"");
                trace.accept(Stage.PLAY_SENT);
            }else if(seq==play&&!playing) {
                playing=true;
                trace.accept(Stage.PLAY_OK);
                idr();
            }
            return;
        }
        require(start.endsWith(" RTSP/1.0"));
        String method=start.split(" ",2)[0];
        switch(method){
            case "OPTIONS":
                if(options<0)trace.accept(Stage.OPTIONS);
                ok(seq,"Public: "+FEATURES+", OPTIONS, GET_PARAMETER, SET_PARAMETER, TEARDOWN\r\n","");
                if(options<0)options=request("OPTIONS","Require: "+FEATURES+"\r\n","");
                break;
            case "GET_PARAMETER":
                StringBuilder response=new StringBuilder();
                for(String line:body.split("\r?\n")){
                    String name=line.split(":",2)[0].trim();
                    if(caps.containsKey(name))response.append(name).append(": ").append(caps.get(name)).append("\r\n");
                    require(response.length()<=16384);
                }
                ok(seq,"",response.toString());
                if(!body.trim().isEmpty() && setup<0)
                    trace.accept(response.indexOf("wfd_audio_codecs_v2:")>=0?Stage.M3_V2:
                        response.indexOf("wfd_audio_codecs:")>=0?Stage.M3_LEGACY:Stage.M3_OTHER);
                break;
            case "SET_PARAMETER":
                if(setup<0)trace.accept(Stage.M4_PARAMS);
                String trigger="";
                for(String line:body.split("\r?\n")){
                    String[] kv=line.split(":",2);
                    if(kv.length!=2)continue;
                    String value=kv[1].trim();
                    switch(kv[0].trim()){
                        case "wfd_presentation_URL":
                            String next=value.split("\\s+",2)[0];
                            try{
                                URI uri=URI.create(next);
                                require("rtsp".equals(uri.getScheme())&&peer.equals(uri.getHost())&&
                                    uri.getUserInfo()==null&&uri.getFragment()==null&&next.length()<512);
                            }catch(IllegalArgumentException e){throw new IOException("视频地址格式错误");}
                            url=next;
                            break;
                        case "wfd_trigger_method": trigger=value;break;
                        case "wfd_content_protection":
                            if(pcDirect)require(value.equalsIgnoreCase("none"));
                            break;
                        case "wfd_content_SP_protection":
                            require(value.equals(caps.get("wfd_content_SP_protection")));break;
                    }
                }
                ok(seq,"","");
                if(trigger.equals("SETUP") && setup<0){
                    require(options>0);
                    setup=request("SETUP","Transport: RTP/AVP/UDP;unicast;client_port="+port+"-"+(port+1)+"\r\n","");
                    trace.accept(Stage.M5_SETUP);
                }else if(trigger.equals("TEARDOWN")){trace.accept(Stage.TEARDOWN);done=true;}
                break;
            case "TEARDOWN":ok(seq,"","");trace.accept(Stage.TEARDOWN);done=true;break;
            default: send("RTSP/1.0 405 Method Not Allowed",seq,"","");
        }
    }
}
