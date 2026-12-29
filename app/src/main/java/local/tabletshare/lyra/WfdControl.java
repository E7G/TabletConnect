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
    private final byte[] queue=new byte[65539+4096];
    private final ArrayDeque<byte[]> packets=new ArrayDeque<>();
    private boolean preferTcp,requestedTcp,tcp;
    private int mptId;
    private boolean requestedMpt,mpt;
    int mptSession(){return mpt?mptId:0;}
    private void udpPorts(){
        caps.put("wfd_client_rtp_ports","RTP/AVP/UDP;unicast "+port+" 0 mode=play");
    }
    private void unsupported(){
        trace.accept(requestedMpt?Stage.MPT_UNSUPPORTED:Stage.TCP_UNSUPPORTED);
        requestedMpt=requestedTcp=false;
        udpPorts();
    }
    void preferTcp(){
        if(!pcDirect||sequence!=0)throw new IllegalStateException();
        preferTcp=true;
        caps.put("wfd_client_rtp_ports","RTP/AVP/TCP;interleaved mode=play");
    }
    boolean interleaved(){return tcp;}
    byte[] takeRtp(){return packets.poll();}
    void discard(){
        Arrays.fill(queue,(byte)0);
        while(!packets.isEmpty())Arrays.fill(packets.remove(),(byte)0);
    }
    private String udpSetup(){return "Transport: RTP/AVP/UDP;unicast;client_port="+port+"-"+(port+1)+"\r\n";}
    private final String peer;
    private final int port;
    private final OutputStream out;
    private final Map<String,String> caps=new HashMap<>();
    private final boolean pcDirect;
    private int used,sequence,options=-1,setup=-1,play=-1;
    private String url,session;
    private volatile boolean done,playing,stopRequested,sessionReady;
    private int teardownSeq=-1;
    private boolean teardownAnswered;
    private int sourcePort,feedbackPort;
    int feedbackPort(){return feedbackPort;}
    private long lastIdr;
    // Requests for a new keyframe are optional. Remember only outstanding
    // requests on this connection, never infer their type from a status code.
    private final Set<Integer> idrPending=new LinkedHashSet<>();
    private boolean idrUnsupported;
    enum Stage { OPTIONS, M3_V2, M3_LEGACY, M3_OTHER, M4_PARAMS, M5_SETUP, PLAY_SENT, PLAY_OK, REJECTED, TEARDOWN,
        TEARDOWN_TRIGGER, TEARDOWN_SENT, TEARDOWN_ACK, TEARDOWN_REJECTED, TEARDOWN_EOF, TEARDOWN_TIMEOUT,
        TEARDOWN_LATE_TRIGGER, TEARDOWN_DRAINED,
        TCP_OFFER, TCP_SELECTED, UDP_SELECTED, TCP_UNSUPPORTED, MPT_OFFER, MPT_SELECTED, MPT_UNSUPPORTED,
        M3_VESA_800, M4_VESA_800, M4_CEA_720, M4_FORMAT_OTHER, INITIAL_DECODE_800,
        M3_RATE_OFFER, M3_SIZE_OFFER, M4_RATE_MATCH, M4_RATE_OTHER, M4_SIZE_MATCH, M4_SIZE_OTHER,
        VIDEO_MODE_SENT, VIDEO_MODE_OK, VIDEO_MODE_REFUSED, VIDEO_MODE_TARGET, VIDEO_MODE_UNCHANGED }
    private java.util.function.Consumer<Stage> trace=stage->{};
    void trace(java.util.function.Consumer<Stage> listener){trace=listener;}

    // PC M3: the desktop size sent over the control channel is not an
    // encoder limit. Supply both max bitrate and the requested video mode.
    static final class VideoProfile {
        static final int BPS=3_000_000;
        final int width,height;
        final java.util.function.BooleanSupplier extending;
        final String info;
        VideoProfile(int w,int h){this(w,h,()->false);}
        VideoProfile(int w,int h,java.util.function.BooleanSupplier extending){
            if(w<160||w>1280||h<160||h>w||((w|h)&1)!=0)throw new IllegalArgumentException();
            width=w;height=h;this.extending=Objects.requireNonNull(extending);
            info=w+" "+h+" 30 "+BPS;
        }
    }
    private VideoProfile profile;
    // The PC ranks common WFD modes before applying current_video_info.
    // Native = (index 8 << 3) | VESA 1. Prefer 1280x800p30 by area;
    // keep CEA index 5 (720p30) for a source without the VESA mode.
    private static final String EXTEND_800=
        "41 00 03 08 00000020 00000100 00000000 00 0000 0000 00 none none";
    private boolean offered800,firstDecodeChecked;
    private static Stage selectedFormat(String value){
        // Diagnostics only. A selection is not proof of the encoder size.
        if(value.length()<=256){
            String[] f=value.split("\\s+",8);
            if(f.length>=7){
                if(f[0].equals("41")&&f[5].equals("00000100"))return Stage.M4_VESA_800;
                if(f[0].equals("28")&&f[4].equals("00000020"))return Stage.M4_CEA_720;
            }
        }
        return Stage.M4_FORMAT_OTHER;
    }
    private boolean queriedSize,matchedRate,modeReplied,observedTarget,reportedUnchanged;
    private int modeSeq=-1;
    private long readySince,modeSent;
    void offer(VideoProfile profile){
        if(!pcDirect||options>=0||setup>=0)throw new IllegalStateException();
        this.profile=profile;
        caps.put("wfd_video_bitrate",Integer.toString(VideoProfile.BPS));
        caps.put("wfd_current_video_info",profile.info);
    }

    // Windows may start the encoder at desktop size despite negotiating
    // a smaller M3 profile. Only the decoded size, not an RTSP 200, is
    // evidence of a switch. Never block playback waiting for a reply.
    void renderedSize(int w,int h,long now)throws IOException{
        if(!playing()||!mpt||profile==null)return;
        if(w<=0||h<=0||!profile.extending.getAsBoolean()){readySince=0;return;}
        if(offered800&&!firstDecodeChecked){
            firstDecodeChecked=true;
            if(w==profile.width&&h==profile.height)trace.accept(Stage.INITIAL_DECODE_800);
        }
        if(!queriedSize||!matchedRate)return;
        if(modeSeq>0){
            if(!observedTarget&&w==profile.width&&h==profile.height){
                observedTarget=true;
                trace.accept(Stage.VIDEO_MODE_TARGET);
            }else if(!observedTarget&&!reportedUnchanged&&now-modeSent>=3_000_000_000L){
                reportedUnchanged=true;
                trace.accept(Stage.VIDEO_MODE_UNCHANGED);
            }
            return;
        }
        if(w<=profile.width||h<=profile.height||(long)w*profile.height!=(long)h*profile.width){
            readySince=0;return;
        }
        // Allow the initial desktop size confirmation / codec restart to finish.
        if(readySince==0){readySince=now;return;}
        if(now-readySince<500_000_000L)return;
        modeSeq=++sequence;
        modeSent=now;
        // Literal RTSP request target, not a new connection or a redirect.
        send("VIDEO_RESOLUTION rtsp://localhost/wfd1.0 RTSP/1.0",modeSeq,
            sessionHeader()+"Content-Type: text/parameters\r\nwidth:"+profile.width+
            "\r\nheight:"+profile.height+"\r\nfps:30\r\nbitrate:"+VideoProfile.BPS+"\r\nContent-Length: 0\r\n","");
        trace.accept(Stage.VIDEO_MODE_SENT);
    }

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
        udpPorts();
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
    boolean playing(){return playing&&!done&&!stopRequested;}
    boolean ending(){return stopRequested&&!done;}
    // Called from the UI. Only the receive worker may touch RTSP framing.
    boolean requestStop(){
        // SETUP already allocated a source session. The authenticated
        // transport and session are usable for M8 before PLAY is answered.
        if(!pcDirect||!sessionReady||done)return false;
        stopRequested=true;
        return true;
    }
    private void teardown()throws IOException{
        if(teardownSeq>0)return;
        require(pcDirect&&session!=null&&sessionReady);
        stopRequested=true;
        teardownSeq=request("TEARDOWN",sessionHeader(),"");
        trace.accept(Stage.TEARDOWN_SENT);
    }
    // Input is the same authenticated display's socket, with a 4 ms timeout.
    // Give a source-initiated M8 trigger priority over a local stop. No
    // decoder work, redirection, new SETUP or control thread during drain.
    void finishPc(InputStream in,byte[] scratch)throws IOException{
        if(!ending())return;
        long start=System.nanoTime();
        while(!done){
            long elapsed=System.nanoTime()-start;
            if(elapsed>=850_000_000L){
                trace.accept(teardownAnswered?Stage.TEARDOWN_DRAINED:Stage.TEARDOWN_TIMEOUT);
                break;
            }
            if(elapsed>=300_000_000L&&teardownSeq<0)teardown();
            int n;
            try{n=in.read(scratch);}
            catch(java.net.SocketTimeoutException tick){continue;}
            if(n<0){trace.accept(Stage.TEARDOWN_EOF);break;}
            feed(scratch,n);
        }
        done=true;
    }
    boolean done(){return done;}
    int sourcePort(){return sourcePort;}

    void feed(byte[] chunk,int n)throws IOException{
        require(n>=0 && n<=chunk.length && n<=queue.length-used);
        System.arraycopy(chunk,0,queue,used,n);
        used+=n;
        while(!done){
            if(used!=0&&queue[0]=='$'){
                require(pcDirect&&tcp&&play>0);
                if(used<4)return;
                int channel=queue[1]&255, size=((queue[2]&255)<<8)|(queue[3]&255);
                require(channel<=1&&size>=(channel==0?12:4));
                if(used<4+size)return;
                if(channel==0&&!stopRequested){
                    require(packets.size()<256);
                    packets.add(Arrays.copyOfRange(queue,4,4+size));
                }
                used-=4+size;
                System.arraycopy(queue,4+size,queue,0,used);
                continue;
            }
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
            if(stopRequested){
                if(seq==teardownSeq&&!teardownAnswered){
                    trace.accept(start.matches("RTSP/1\\.0 200( .*)?")?Stage.TEARDOWN_ACK:Stage.TEARDOWN_REJECTED);
                    // MiPlay can send its own SET_PARAMETER immediately
                    // AFTER the M8 response, even in the same TCP read.
                    // Closing with that command unread causes a peer RST.
                    // Continue handling CSeq replies until EOF/deadline.
                    teardownAnswered=true;
                }
                return;
            }
            if(playing()&&seq==modeSeq&&!modeReplied&&start.matches("RTSP/1\\.0 (200|[45][0-9]{2})( .*)?")){
                modeReplied=true;
                trace.accept(start.startsWith("RTSP/1.0 200")?Stage.VIDEO_MODE_OK:Stage.VIDEO_MODE_REFUSED);
                return;
            }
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
            if(!success&&seq==setup&&(requestedTcp||requestedMpt)&&session==null&&start.startsWith("RTSP/1.0 461 ")){
                unsupported();
                setup=request("SETUP",udpSetup(),"");
                return;
            }
            if(!success)trace.accept(Stage.REJECTED);
            if(!success&&pcDirect&&sessionReady&&!playing&&seq==play&&
                start.matches("RTSP/1\\.0 [45][0-9]{2}( .*)?")){
                teardown();
                return;
            }
            require(success);
            if(seq==setup){
                require(session==null);
                session=headers.getOrDefault("session","").split(";",-1)[0].trim();
                require(session.matches("[a-zA-Z0-9_.~-]{1,128}"));
                String transport=headers.getOrDefault("transport","");
                if(transport.startsWith("RTP/AVP/MPT;")){
                    require(requestedMpt&&pcDirect&&mptId!=0);
                    Matcher ports=Pattern.compile("RTP/AVP/MPT;unicast;client_port=([0-9]{1,5});server_port=([0-9]{1,5});userid=([0-9]{1,5});?").matcher(transport);
                    require(ports.matches()&&number(ports.group(1))==port&&number(ports.group(3))==mptId);
                    sourcePort=number(ports.group(2));
                    require(sourcePort>=1024&&sourcePort<=65535);
                    mpt=true;
                    trace.accept(Stage.MPT_SELECTED);
                }else if(requestedTcp && transport.matches("(?i)RTP/AVP/TCP;(?:unicast;)?interleaved=0-1;?")){
                    tcp=true;
                    trace.accept(Stage.TCP_SELECTED);
                }else if(!transport.isEmpty()){
                    require(transport.startsWith("RTP/AVP")&&!transport.contains("TCP")&&!transport.contains("multicast"));
                    if(pcDirect)trace.accept(Stage.UDP_SELECTED);
                    Matcher m=Pattern.compile("(?:^|;)\\s*server_port=(\\d+)(?:-(\\d+))?(?:;|$)").matcher(transport);
                    if(m.find()){
                        sourcePort=number(m.group(1));
                        require(sourcePort>0&&sourcePort<=65535);
                        if(pcDirect&&sourcePort>=1024&&sourcePort<65535&&m.group(2)!=null&&
                                number(m.group(2))==sourcePort+1)feedbackPort=sourcePort+1;
                    }
                }
                if((requestedTcp||requestedMpt)&&!tcp&&!mpt){
                    require(transport.startsWith("RTP/AVP/UDP;unicast;")||transport.startsWith("RTP/AVP;unicast;"));
                    unsupported();
                }
                sessionReady=true; // only after validating the negotiated transport
                if(stopRequested)return;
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
        if(stopRequested&&!method.equals("TEARDOWN")){
            if(method.equals("SET_PARAMETER")||method.equals("GET_PARAMETER")){
                ok(seq,"","");
                if(method.equals("SET_PARAMETER")&&Pattern.compile("(?m)^wfd_trigger_method:[ \\t]*TEARDOWN[ \\t]*$").matcher(body).find()){
                    trace.accept(teardownAnswered?Stage.TEARDOWN_LATE_TRIGGER:Stage.TEARDOWN_TRIGGER);
                    teardown();
                }
            }else send("RTSP/1.0 455 Method Not Valid in This State",seq,"","");
            return;
        }
        switch(method){
            case "OPTIONS":
                if(options<0)trace.accept(Stage.OPTIONS);
                ok(seq,"Public: "+FEATURES+", OPTIONS, GET_PARAMETER, SET_PARAMETER, TEARDOWN\r\n","");
                if(options<0)options=request("OPTIONS","Require: "+FEATURES+"\r\n","");
                break;
            case "GET_PARAMETER":
                StringBuilder response=new StringBuilder();
                String[] query=body.split("\r?\n");
                // The source conditionally appends wfd_mpt_enable to M3.
                // Only opt in on an explicit offer in the ports query, never
                // infer transport support from an OS version or model.
                // Transport negotiation is independent of resolution overrides.
                if(pcDirect&&setup<0&&!preferTcp&&mptId==0){
                    boolean offered=false,ports=false;
                    for(String item:query){
                        String field=item.trim();
                        offered|=field.equals("wfd_mpt_enable")||field.matches("wfd_mpt_enable:\\s*1");
                        ports|=field.equals("wfd_client_rtp_ports");
                    }
                    if(offered&&ports){
                        // Windows libmpt initializes KCP conv to 0x1234. The
                        // RTSP userid echo alone doesn't set the KCP header.
                        // Request that same value; keep both checks strict.
                        // Identity is pinned by the authenticated PC route,
                        // not by this public transport constant.
                        mptId=0x1234;
                        requestedMpt=true;
                        caps.put("wfd_client_rtp_ports","RTP/AVP/MPT;unicast "+port+" 0 mode=play");
                        trace.accept(Stage.MPT_OFFER);
                    }
                }
                // Only override the response for an actual extension query.
                // Never persist a reduced mode in caps across a switch to clone.
                boolean extend800=setup<0&&requestedMpt&&profile!=null&&profile.width==1280&&
                    profile.height==800&&profile.extending.getAsBoolean();
                for(String line:query){
                    String name=line.split(":",2)[0].trim();
                    if(preferTcp&&setup<0&&name.equals("wfd_client_rtp_ports")){
                        requestedTcp=true;trace.accept(Stage.TCP_OFFER);
                    }
                    String capability=caps.get(name);
                    if(setup<0&&name.equals("wfd_video_formats")){
                        offered800=extend800;
                        if(extend800)capability=EXTEND_800;
                    }
                    if(capability!=null)response.append(name).append(": ").append(capability).append("\r\n");
                    require(response.length()<=16384);
                }
                ok(seq,"",response.toString());
                if(pcDirect&&setup<0){
                    if(offered800&&response.indexOf("wfd_video_formats:")>=0)trace.accept(Stage.M3_VESA_800);
                    if(response.indexOf("wfd_video_bitrate:")>=0)trace.accept(Stage.M3_RATE_OFFER);
                    if(response.indexOf("wfd_current_video_info:")>=0){
                        queriedSize=true;
                        trace.accept(Stage.M3_SIZE_OFFER);
                    }
                }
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
                        case "wfd_video_formats":
                            if(setup<0&&offered800)trace.accept(selectedFormat(value));
                            break;
                        case "wfd_video_bitrate":
                        case "wfd_current_video_info":
                            String name=kv[0].trim();
                            if(pcDirect&&setup<0&&caps.containsKey(name)){
                                boolean match=value.equals(caps.get(name));
                                if(name.equals("wfd_video_bitrate"))matchedRate=match;
                                trace.accept(name.equals("wfd_video_bitrate")?
                                    (match?Stage.M4_RATE_MATCH:Stage.M4_RATE_OTHER):
                                    (match?Stage.M4_SIZE_MATCH:Stage.M4_SIZE_OTHER));
                            }
                            break;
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
                        case "wfd_client_rtp_ports":
                            if((requestedTcp||requestedMpt)&&setup<0&&value.startsWith("RTP/AVP/UDP;"))unsupported();
                            break;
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
                    String transport=requestedMpt?"Transport: RTP/AVP/MPT;unicast;client_port="+port+";userid="+mptId+"\r\n":
                        requestedTcp?"Transport: RTP/AVP/TCP;interleaved=0-1\r\n":udpSetup();
                    setup=request("SETUP",transport,"");
                    trace.accept(Stage.M5_SETUP);
                }else if(trigger.equals("TEARDOWN")){
                    if(pcDirect&&sessionReady){trace.accept(Stage.TEARDOWN_TRIGGER);teardown();}
                    else{trace.accept(Stage.TEARDOWN);done=true;}
                }
                break;
            case "TEARDOWN":ok(seq,"","");trace.accept(Stage.TEARDOWN);done=true;break;
            default: send("RTSP/1.0 405 Method Not Allowed",seq,"","");
        }
    }
}
