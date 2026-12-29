// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Entirely synthetic: no NotificationListener, clipboard, radio or account. */
public final class PhoneTopicSmoke {
    private static final Object channel=new Object();
    private static final String peer="A1".repeat(32),installation="tablet-test-installation",app="org.example.chat";
    private static final long now=77,wall=1_700_000_000_000L;
    private static String me;
    static void check(boolean value){if(!value)throw new AssertionError();}
    static byte[] utf(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static byte[] raw(String topic,byte[] base,byte[] value){
        byte[] name=utf("topic.name:"+topic);
        int n=value.length;
        return concat(new byte[]{0,-1,0,(byte)(3+name.length),0,2,(byte)name.length},name,
            new byte[]{-2,(byte)((base.length<<4)|3)},base,
            n<127?new byte[]{(byte)n}:new byte[]{(byte)(128|(n&127)),(byte)(n>>>7)},value);
    }
    static byte[] frame(String json){
        return ContinuityText.frame(raw("notifi_trans",new byte[0],utf(json)));
    }
    static String post(String key){
        return "{\"className\":\"noti_post\",\"methodName\":\"trans\",\"data\":{\"message\":{"+
            "\"notificationId\":-7,\"messageNumber\":3,\"packageName\":\""+app+"\",\"senderDeviceId\":\""+peer+
            "\",\"targetDeviceId\":\""+me+"\",\"timestamp\":"+wall+",\"notificationKey\":\""+key+
            "\",\"title\":\"合成样本\",\"content\":\"\\\"\\\\\\n\\u2603\",\"verifyCode\":null}}}";
    }
    static void accept(PhoneTopic t,byte[] msg){t.receive(channel,peer,installation,msg,now);}
    static PhoneTopic fresh(){return new PhoneTopic(channel,peer,app,now,wall);}
    static String response(boolean add,int code,String result){
        return "{\"data\":{\"code\":"+code+(result==null?"":",\"result\":["+result+"]")+
            "},\"methodName\":\"result\",\"className\":\""+(add?"sub_callback":"un_sub_callback")+"\"}";
    }
    static String item(String name,int code){
        return "{\"appInfo\":{\"firstInstallTime\":0,\"packageName\":\""+name+
            "\"},\"reason\":\"fixture\",\"resultCode\":"+code+"}";
    }
    static void control(){
        PhoneTopic.Action add=PhoneTopic.Action.SUBSCRIBE,remove=PhoneTopic.Action.UNSUBSCRIBE;
        PhoneTopic.Outbound never=b->{throw new AssertionError("unexpected request");};
        PhoneTopic t=fresh();
        String ok=response(true,1,item(app,1));
        accept(t,frame(ok));t.dispatch(channel,peer,now,never);
        check(t.status(now)==PhoneTopic.Status.IDLE&&t.count()==0);
        check(!t.confirm(new Object(),peer,add,now)&&t.confirm(channel,peer,add,now));
        check(!t.confirm(channel,peer,remove,now));
        accept(t,frame(ok));check(t.status(now)==PhoneTopic.Status.QUEUED);
        List<byte[]> wire=new ArrayList<>();
        PhoneTopic.Outbound record=b->wire.add(b.clone());
        t.dispatch(channel,peer,now,record);t.dispatch(channel,peer,now,never);
        check(wire.size()==1&&t.status(now)==PhoneTopic.Status.WAITING);
        String cmd="{\"className\":\"noti_trans\",\"methodName\":\"sub\",\"data\":{\"app_list\":[{\"packageName\":\""+app+"\"}]}}";
        check(Arrays.equals(wire.get(0),ContinuityText.frame(raw("notifi_trans",new byte[]{0},utf(cmd)))));
        check(ContinuityText.decode(wire.get(0))==null&&ContinuityText.fileNotice(wire.get(0))==null);
        for(String bad:new String[]{response(false,1,item(app,1)),response(true,1,item(app+".other",1)),
                response(true,1,item(app,1)+","+item(app,1)),response(true,1,null),
                ok.replace("\"code\":1","\"code\":1,\"code\":1"),ok.replace("resultCode","wrong"),
                ok.replace("sub_callback","query_callback"),ok.replace("result\"","trans\""),
                ok.replace("\"data\":{","\"data\":{\"message\":{},"),cmd,ok+"{}"}){
            accept(t,frame(bad));check(t.status(now)==PhoneTopic.Status.WAITING&&t.count()==0);
        }
        byte[] good=frame(ok);
        for(int n=0;n<good.length;n++)accept(t,Arrays.copyOf(good,n));
        t.receive(new Object(),peer,installation,good,now);
        check(t.status(now)==PhoneTopic.Status.WAITING);
        accept(t,frame(post("in-flight")));check(t.count()==1&&t.status(now)==PhoneTopic.Status.WAITING);
        accept(t,good);check(t.status(now)==PhoneTopic.Status.SUBSCRIBED&&t.count()==1);
        check(t.confirm(channel,peer,remove,now));t.dispatch(channel,peer,now,record);
        check(wire.size()==2&&Arrays.equals(wire.get(1),
            ContinuityText.frame(raw("notifi_trans",new byte[]{0},utf(cmd.replace("\"sub\"","\"un_sub\""))))));
        accept(t,good);check(t.status(now)==PhoneTopic.Status.WAITING);
        accept(t,frame(response(false,1,item(app,1))));
        check(t.status(now)==PhoneTopic.Status.UNSUBSCRIBED&&t.count()==1);
        t.close();check(t.count()==0&&t.status(now)==PhoneTopic.Status.IDLE);
        for(int n:new int[]{-1,-2,-3,1}){
            t=fresh();check(t.confirm(channel,peer,add,now));t.dispatch(channel,peer,now,record);
            accept(t,frame(response(true,n,n==1?item(app,-20001):null)));
            check(t.status(now)==(n==-1?PhoneTopic.Status.SWITCH_OFF:n==-2?PhoneTopic.Status.PERMISSION:
                n==-3?PhoneTopic.Status.DECLINED:PhoneTopic.Status.MISSING));
        }
        t=fresh();check(t.confirm(channel,peer,add,now));t.close();t.dispatch(channel,peer,now,never);
        t=fresh();check(t.confirm(channel,peer,add,now));t.dispatch(channel,me,now,never);
        check(!t.live(channel,peer,now));
        t=fresh();check(t.confirm(channel,peer,add,now));t.dispatch(channel,peer,now+3000,never);
        check(t.status(now+3000)==PhoneTopic.Status.NOT_SENT);
        t=fresh();check(t.confirm(channel,peer,add,now));t.dispatch(channel,peer,now,record);
        t.receive(channel,peer,installation,good,now+15000);
        check(t.status(now+15000)==PhoneTopic.Status.UNKNOWN);
        check(!t.confirm(channel,peer,add,now+100001));
        t=fresh();check(t.confirm(channel,peer,add,now));
        t.dispatch(channel,peer,now,b->{throw new java.io.IOException();});
        t.dispatch(channel,peer,now,never);check(t.status(now)==PhoneTopic.Status.NOT_SENT);
        String longName="org.example."+"x".repeat(140);
        t=new PhoneTopic(channel,peer,longName,now,wall);check(t.confirm(channel,peer,add,now));
        t.dispatch(channel,peer,now,record);
        check(Arrays.equals(wire.get(wire.size()-1),ContinuityText.frame(raw("notifi_trans",new byte[]{0},
            utf(cmd.replace(app,longName))))));
        System.out.println("PASS: confirmed single-app notification subscribe/unsubscribe, scoped callbacks, timeouts, no auto-send");
    }
    static void watch(){
        PhoneTopic t=fresh();
        PhoneTopic.Outbound none=b->{throw new AssertionError("passive watch sent control");};
        check(t.remaining(channel,peer,now)==120000);
        check(!t.park(new Object(),peer,now));
        check(t.park(channel,peer,now+50));
        check(!t.confirm(channel,peer,PhoneTopic.Action.SUBSCRIBE,now+51));
        check(!t.confirm(channel,peer,PhoneTopic.Action.UNSUBSCRIBE,now+52));
        check(!t.park(channel,peer,now+53));
        t.dispatch(channel,peer,now+60,none);
        long end=now+50+900000;
        check(t.remaining(channel,peer,end-1)==1);
        byte[] late=frame(post("late").replace(""+wall,""+(wall+850000)));
        t.receive(channel,peer,installation,late,end-1);
        check(t.count()==1&&t.status(end-1)==PhoneTopic.Status.IDLE);
        t.receive(channel,peer,installation,late,end);
        check(t.count()==0&&t.remaining(channel,peer,end)==0&&!t.park(channel,peer,end));
        t=fresh();check(!t.park(channel,peer,now+120000));
        t=fresh();check(t.confirm(channel,peer,PhoneTopic.Action.SUBSCRIBE,now));
        check(!t.park(channel,peer,now+1));
        t.dispatch(channel,peer,now+2,b->{});
        check(!t.park(channel,peer,now+3));
        t.close();check(!t.park(channel,peer,now+4));
        t=fresh();accept(t,frame(post("before")));
        check(t.park(channel,peer,now+10)&&t.count()==1);
        check(t.remaining(new Object(),peer,now+11)==0);
        check(t.remaining(channel,me,now+12)==0&&t.count()==0);
        t=fresh();check(t.park(channel,peer,now+20)&&!t.live(channel,peer,now+19));
        t=fresh();check(!t.confirm(channel,peer,PhoneTopic.Action.SUBSCRIBE,now+100000));
        System.out.println("PASS: voluntary passive notification watch, 15 min hard stop, no extension, commands, stale session or renewal");
    }
    static void unlockedWatch(){
        PhoneTopic t=fresh();
        t.announced(new Object(),peer,now);
        check(!t.announced()&&!t.untilLock()&&t.count()==0);
        t.announced(channel,peer,now);
        check(t.announced()&&t.status(now)==PhoneTopic.Status.IDLE&&t.count()==0);
        check(t.park(channel,peer,now,true)&&t.untilLock());
        long later=now+3600000;
        check(t.remaining(channel,peer,later)==Long.MAX_VALUE);
        check(!t.park(channel,peer,later)&&!t.park(channel,peer,later,true));
        for(PhoneTopic.Action action:PhoneTopic.Action.values())check(!t.confirm(channel,peer,action,later));
        t.dispatch(channel,peer,later,b->{throw new AssertionError("passive control");});
        String first=post("status").replace(""+wall,""+(wall+3600000));
        String update=post("status").replace(""+wall,""+(wall+3600001));
        for(String body:new String[]{first,first,update,first,update})
            t.receive(channel,peer,installation,frame(body),later+1);
        check(t.count()==1&&t.updates()==1);
        String next=post("status").replace(""+wall,""+(wall+3600002));
        for(String body:new String[]{next.replace("null","\"otp\""),next.replace(app,"org.example.other"),
                next.replace(peer,me),next.replace(me,peer)})
            t.receive(channel,peer,installation,frame(body),later+2);
        check(t.count()==1&&t.updates()==1);
        t.receive(channel,peer,installation,frame(next),later+2);
        check(t.count()==1&&t.updates()==2);
        t.receive(channel,peer,installation,frame(next.replace("status","another")),later+3);
        check(t.count()==2&&t.updates()==2);
        t.close();
        t.receive(channel,peer,installation,frame(next),later+4);
        check(t.count()==0&&t.updates()==0&&!t.announced()&&!t.untilLock()&&!t.live(channel,peer,later+4));
        t=fresh();check(t.park(channel,peer,now,true));
        check(!t.live(channel,me,later)&&!t.live(channel,peer,later));
        t=fresh();check(t.park(channel,peer,now)&&!t.park(channel,peer,now+1,true)&&!t.untilLock());
        t=fresh();check(t.confirm(channel,peer,PhoneTopic.Action.SUBSCRIBE,now)&&!t.park(channel,peer,now,true));
        t=fresh();check(!t.park(channel,peer,now+120000,true));
        System.out.println("PASS: unlocked watch, 1h synthetic timeline, no extension or controls, distinct posts vs updates, duplicate and reorder suppression, revocation");
    }
    static void passiveMulti(){
        List<String> names=new ArrayList<>();
        for(int i=0;i<8;i++)names.add("org.example.chat"+i);
        PhoneTopic t=PhoneTopic.passive(channel,peer,names,now,wall);
        String first=names.get(0),last=names.get(7);
        names.clear();
        check(t.tallies().size()==8 && t.count()==0);
        check(t.tallies().get(0).packageName.equals(first)&&t.tallies().get(7).packageName.equals(last));
        for(PhoneTopic.Action action:PhoneTopic.Action.values())check(!t.confirm(channel,peer,action,now));
        check(t.park(channel,peer,now,true));
        for(int i=0;i<8;i++){
            String s=post("same").replace(app,"org.example.chat"+i);
            accept(t,frame(s));accept(t,frame(s));
            accept(t,frame(s.replace(""+wall,""+(wall+1))));
            accept(t,frame(s));
            check(t.tallies().get(i).count==1&&t.tallies().get(i).updates==1);
        }
        check(t.count()==8&&t.updates()==8);
        accept(t,frame(post("not-selected")));
        String other=post("other").replace(app,last);
        for(String invalid:new String[]{other.replace(peer,me),other.replace(me,peer),
                other.replace("null","\"otp\""),other.replace(last,last+".other"),
                other.replace(""+wall,""+(wall-5001))})accept(t,frame(invalid));
        t.receive(new Object(),peer,installation,frame(other),now);
        t.receive(channel,peer,"wrong",frame(other),now);
        check(t.count()==8);
        for(int n=0;n<83;n++)accept(t,frame(post("bulk"+n).replace(app,first)));
        check(t.count()==71 && t.tallies().get(0).count==64);
        accept(t,frame(other));check(t.count()==72 && t.tallies().get(7).count==2);
        accept(t,frame(response(true,1,item(first,1))));
        check(t.status(now)==PhoneTopic.Status.IDLE);
        t.dispatch(channel,peer,now,b->{throw new AssertionError("passive control");});
        t.close();
        accept(t,frame(other));
        check(t.tallies().isEmpty()&&t.updates()==0&&t.count()==0);
        t=PhoneTopic.passive(channel,peer,List.of(first),now,wall);
        check(!t.confirm(channel,peer,PhoneTopic.Action.SUBSCRIBE,now));
        check(!t.confirm(channel,peer,PhoneTopic.Action.UNSUBSCRIBE,now));
        check(!t.live(channel,me,now)&&t.tallies().isEmpty());
        t=PhoneTopic.passive(channel,peer,List.of(first,last),now,wall);
        check(t.park(channel,peer,now,false));
        accept(t,frame(other));
        check(t.count()==1&&!t.live(channel,peer,now+900000)&&t.tallies().isEmpty());
        for(List<String> bad:Arrays.asList(Collections.<String>emptyList(),List.of(app,app),List.of(app,"*"),
             List.of(app,"app."),Arrays.asList(app,null),List.of("a.b","a.c","a.d","a.e","a.f","a.g","a.h","a.i","a.j"))){
            try{PhoneTopic.passive(channel,peer,bad,now,wall);throw new AssertionError("bad selection");}
            catch(IllegalArgumentException expected){}
        }
        System.out.println("PASS: multi-app watch, 8 explicit apps, collisions, independent limits, revocation and no subscription control");
    }
    static void notificationReview()throws Exception{
        String second="org.example.notes";
        PhoneTopic t=PhoneTopic.passive(channel,peer,List.of(app,second),now,wall);
        String id=t.watchId;
        check(t.review(id,channel,peer,now,true).isEmpty());
        check(t.park(channel,peer,now,false));
        check(t.review(null,channel,peer,now,true).isEmpty());
        check(t.review(id,channel,peer,now,false).isEmpty());
        check(t.review(id,new Object(),peer,now,true).isEmpty());
        check(t.review("stale",channel,peer,now,true).isEmpty());
        var before=t.review(id,channel,peer,now,true);
        check(before.size()==2 && before.get(0).count==0 && before.get(1).count==0);
        accept(t,frame(post("first")));
        accept(t,frame(post("first").replace(""+wall,""+(wall+1))));
        accept(t,frame(post("second").replace(app,second)));
        accept(t,frame(post("private").replace("null","\"789012\"")));
        var rows=t.review(id,channel,peer,now+100,true);
        check(before.get(0).count==0&&rows.size()==2&&rows.get(0).packageName.equals(app));
        check(rows.get(0).updates==1&&rows.get(0).count==1&&rows.get(1).count==1&&rows.get(1).updates==0);
        try{rows.clear();throw new AssertionError("mutable");}catch(UnsupportedOperationException expected){}
        check(t.review(id,channel,peer,now+899999,true).size()==2);
        check(t.review(id,channel,peer,now+900000,true).isEmpty());
        PhoneTopic replacement=PhoneTopic.passive(channel,peer,List.of(app),now,wall);
        check(replacement.park(channel,peer,now,true)&&!id.equals(replacement.watchId));
        check(replacement.review(id,channel,peer,now,true).isEmpty());
        String freshId=replacement.watchId;
        check(replacement.review(freshId,channel,peer,now+900001,true).size()==1);
        check(replacement.review(freshId,channel,me,now+900002,true).isEmpty());
        check(replacement.review(freshId,channel,peer,now+900003,true).isEmpty());
        t=fresh();
        check(t.park(channel,peer,now,true));
        t.close();
        check(t.review(t.watchId,channel,peer,now,true).isEmpty());
        System.out.println("PASS: private notification review, matching live watch, two apps, stale tokens, locked, peer mismatch and expiry");
    }
    public static void main(String[] args)throws Exception{
        StringBuilder sb=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(utf(installation)))sb.append(String.format(Locale.ROOT,"%02X",b&255));
        me=sb.toString();
        control();
        watch();
        unlockedWatch();
        passiveMulti();
        notificationReview();
        check(PhoneTopic.advertisement(false).length==0);
        byte[] service=(byte[])fields(PhoneTopic.advertisement(true)).get(14);
        check(Arrays.equals((byte[])fields(service).get(1),utf("notifi_trans")));
        String json=post("synth-1");
        byte[] good=frame(json);
        PhoneTopic t=fresh();
        for(String bad:new String[]{json.replace("noti_post","noti_trans"),json.replace("\"trans\"","\"handle\""),
                json.replace("\"trans\"","\"sub\""),json.replace(peer,me),json.replace(me,peer),
                json.replace(app,"org.example.other"),json.replace("null","\"123456\""),json.replace("null","{}"),
                json.replace("messageNumber","notificationId"),json.replace("notificationKey","other"),
                json.replace("\"synth-1\"","\"\""),json.replace("合成样本","a\nb"),
                json.replace("合成样本","\\z"),json.replace("-7","- 7"),json.replace("-7","001"),
                json.replace(""+wall,"0"),json.replace(""+wall,""+(wall+5001)),
                json.replace("senderDeviceId","sender"),json+"{}",json.substring(0,json.length()-1)}){
            accept(t,frame(bad));check(t.count()==0);
        }
        for(int i=0;i<good.length;i++)accept(t,Arrays.copyOf(good,i));
        accept(t,ContinuityText.frame(raw("universalClipboard",new byte[0],utf(json))));
        accept(t,ContinuityText.frame(raw("notifi_trans",new byte[]{1},utf(json))));
        accept(t,ContinuityText.frame(concat(raw("notifi_trans",new byte[0],utf(json)),new byte[]{-1,0})));
        accept(t,ContinuityText.encode(2,"synthetic-text"));
        t.receive(new Object(),peer,installation,good,now);
        t.receive(channel,peer,"wrong-installation",good,now);
        check(t.count()==0&&ContinuityText.decode(good)==null&&ContinuityText.fileNotice(good)==null);
        accept(t,good);accept(t,good);
        check(t.count()==1);
        accept(t,ContinuityText.frame(raw("notifi_trans",new byte[]{0},utf(post("synth-2")))));
        check(t.count()==2);
        for(int i=0;i<90;i++)accept(t,frame(post("item"+i)));
        check(t.count()==64&&t.live(channel,peer,now+119999));
        check(!t.live(channel,peer,now+120000)&&t.count()==0);
        accept(t,good);check(t.count()==0);
        t=fresh();accept(t,good);
        check(!t.live(channel,me,now)&&t.count()==0);
        t=fresh();accept(t,good);t.close();accept(t,good);check(t.count()==0);
        try{new PhoneTopic(channel,peer,"*",now,wall);throw new AssertionError();}
        catch(IllegalArgumentException expected){}
        System.out.println("PASS: independent OS4 noti_post / trans, synthetic dynamic envelopes, peer+app isolation, no commands, redaction, duplicates, expiry and revocation");
    }
}
