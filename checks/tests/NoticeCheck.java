// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.Arrays;
import java.util.Random;
import static local.tabletshare.lyra.LyraProtocol.*;

/** Only synthetic CAST messages, no Android notification APIs. */
final class NoticeCheck {
    private static void check(boolean v){ if(!v)throw new AssertionError(); }
    private static byte[] post(String id,String group,String app,String body){
        return concat(text(1,id),bytes(2,new byte[61]),text(3,app),number(4,777),
              text(6,"测试标题"),text(7,body),text(15,group),bytes(13,new byte[]{10,1,9}));
    }
    private static void push(PhoneNotices n,byte[] data,long now){
        n.accept(n.scope(),10,data,now);
    }
    private static void control(PhoneNotices n,int action,String id,String group){
        n.accept(n.scope(),11,concat(number(1,action),text(2,id),text(5,group)),1000);
    }
    private static void background(){
        RelayWaiting window=new RelayWaiting();
        check(window.park(0,true)==null&&!window.foreground(0));
        window.begin(10);
        check(window.foreground(10)&&window.foreground(120009)&&window.expired(120010));
        check(window.park(120010,true)==null);
        window=new RelayWaiting();
        window.begin(10);
        PhoneNotices inbox=window.inbox;
        inbox.configure(true,true);
        byte[] synthetic=post("test","group","测试日历","合成正文");
        push(inbox,synthetic,20);
        Object old=inbox.scope();
        check(!inbox.snapshot(21).get(0).text.isEmpty());
        String first=window.park(100,false);
        check(inbox.scope()==null&&inbox.snapshot(100).isEmpty());
        check(first!=null&&window.left(first,100)==300000&&!window.acceptsNotices(101));
        check(window.park(110,true)==null&&!window.foreground(110)&&!window.resume("other",110));
        check(window.left(null,111)==0&&window.left(first,99)==0);
        check(window.resume(first,120)&&window.foreground(120)&&!window.resume(first,121));
        String second=window.park(125,true);
        inbox.accept(old,10,synthetic,126);
        check(inbox.snapshot(127).isEmpty());
        push(inbox,synthetic,128);
        PhoneNotices.Notice summary=inbox.snapshot(129).get(0);
        check(summary.title.isEmpty()&&summary.text.isEmpty());
        check(!first.equals(second)&&!window.resume(first,130));
        check(window.acceptsNotices(300124)&&window.left(second,300124)==1);
        check(!window.acceptsNotices(300125)&&!window.resume(second,300125)&&window.expired(300125));
        window.close();
        check(inbox.scope()==null&&inbox.snapshot(130).isEmpty());
        check(!window.foreground(125)&&!window.acceptsNotices(125)&&!window.resume(second,125));
        System.out.println("PASS: relay background time limits, foreground-only selection, count opt-in, stale and single-use tickets");
    }
    private static void ordering(){
        PhoneNotices n=new PhoneNotices();n.configure(true,true);
        byte[] first=post("n1","g","测试日历","初始");
        byte[] update=concat(text(1,"n1"),text(3,"测试日历"),number(4,778),text(7,"更新"),text(15,"g"));
        byte[] other=post("n2","g","测试时钟","另一条");
        push(n,first,10);
        PhoneNotices.Notice early=n.snapshot(10).get(0);
        push(n,other,11);push(n,first,12);
        check(n.snapshot(12).get(1)==early);
        push(n,update,13);push(n,first,14);
        check(!n.dismiss(early,14)&&n.snapshot(14).get(0).text.equals("更新"));
        PhoneNotices.Notice latest=n.snapshot(14).get(0);
        check(n.dismiss(latest,15)&&!n.dismiss(latest,15));
        push(n,first,16);push(n,update,17);
        check(n.snapshot(17).size()==1&&n.snapshot(17).get(0).app.equals("测试时钟"));
        byte[] newer=concat(text(1,"n1"),text(3,"测试日历"),number(4,779),text(7,"之后"),text(15,"g"));
        push(n,newer,18);
        check(n.snapshot(18).size()==2);
        control(n,3,"","g");push(n,other,1001);push(n,newer,1001);
        check(n.snapshot(1001).isEmpty());
        push(n,first,61001);check(n.snapshot(61001).size()==1);
        Object ticket=n.scope();
        n.dismissAll(61002);
        n.accept(ticket,10,other,61003);push(n,first,61003);
        check(n.snapshot(61003).isEmpty());
        push(n,update,61004);check(n.snapshot(61004).size()==1);
        push(n,update,120990);
        check(n.snapshot(121004).isEmpty());
        n.configure(true,false);
        push(n,concat(other,number(4,778)),1);
        check(n.snapshot(1).isEmpty());
        push(n,first,10);
        check(n.snapshot(10).size()==1&&n.snapshot(10).get(0).text.isEmpty());
        control(n,2,"n1","");push(n,first,1001);
        check(n.snapshot(1001).isEmpty());
        n.configure(false,false);
        System.out.println("PASS: CAST duplicate expiry, remote withdrawals, stale updates, per-row dismissal and clear barriers");
    }
    static void run()throws Exception{
        ordering();
        background();
        PhoneNotices n=new PhoneNotices();
        byte[] p=post("a","g","测试日历","合成日程");
        push(n,p,1);
        check(n.snapshot(1).isEmpty());
        n.configure(true,false);
        Object first=n.scope();
        push(n,p,2);
        PhoneNotices.Notice row=n.snapshot(2).get(0);
        check(row.app.equals("测试日历")&&row.title.isEmpty()&&row.text.isEmpty());
        n.configure(true,true);
        n.accept(first,10,p,3);
        check(n.snapshot(3).isEmpty());
        push(n,p,4);
        row=n.snapshot(4).get(0);
        check(row.title.equals("测试标题")&&row.text.equals("合成日程"));
        push(n,post("a","g","测试日历","合成更新"),5);
        check(n.snapshot(5).size()==1&&n.snapshot(5).get(0).text.equals("合成更新"));
        push(n,concat(p,number(17,1)),6);
        check(n.snapshot(6).isEmpty());
        push(n,concat(p,text(18,"synthetic")),7);
        push(n,concat(p,number(17,42)),7);
        push(n,concat(p,text(1,"repeat")),7);
        push(n,concat(p,number(3,1)),7);
        push(n,concat(p,new byte[]{(byte)128}),7);
        push(n,post("b","g","A\u202eB","bad label"),7);
        push(n,post("b","g","","no source"),7);
        push(n,new byte[1048577],7);
        check(n.snapshot(7).isEmpty());
        push(n,post("b","g","测试应用","123 456"),8);
        check(n.snapshot(8).get(0).text.isEmpty());
        push(n,p,9);
        push(n,post("c","h","测试应用","合成通知"),10);
        check(n.snapshot(10).size()==3);
        for(int ignored:new int[]{0,1,5,6,999})control(n,ignored,"a","g");
        check(n.snapshot(1000).size()==3);
        control(n,2,"a","");
        check(n.snapshot(1000).size()==2);
        control(n,3,"","g");
        check(n.snapshot(1000).size()==1&&n.snapshot(1000).get(0).text.equals("合成通知"));
        control(n,4,"","");
        check(n.snapshot(1000).isEmpty());
        for(int i=0;i<50;i++)push(n,post("id"+i,"g","测试应用","合成通知 "+i),2000+i);
        check(n.snapshot(2050).size()==12&&n.snapshot(2050).get(0).text.endsWith("49"));
        check(n.snapshot(2049+PhoneNotices.TTL-1).size()==1);
        check(n.snapshot(2049+PhoneNotices.TTL).isEmpty());
        Object old=n.scope();
        n.configure(false,false);
        n.accept(old,10,p,90000);
        check(n.snapshot(90000).isEmpty());
        // A pre-grant frame cannot cross a scope boundary even if it ends
        // in the same SDK fragment as a newly authorized frame.
        byte[] one=LyraDesktopProtocol.frame(10,p);
        byte[] two=LyraDesktopProtocol.frame(10,post("z","g","测试应用","新的消息"));
        for(int split=1;split<one.length;split++){
            LyraDesktopProtocol.Decoder d=new LyraDesktopProtocol.Decoder();
            LyraDesktopProtocol.Decoder.ScopedReceiver r=(origin,type,data)->n.accept(origin,type,data,100);
            n.configure((split&1)==0,false);
            d.acceptScoped(Arrays.copyOf(one,split),n.scope(),r);
            n.configure(true,true);
            d.acceptScoped(concat(Arrays.copyOfRange(one,split,one.length),two),n.scope(),r);
            check(n.snapshot(100).size()==1&&n.snapshot(100).get(0).text.equals("新的消息"));
        }
        // No malformed notification may take the application relay down.
        Random random=new Random(71);
        for(int i=0;i<3000;i++){
            byte[] body=new byte[random.nextInt(513)];random.nextBytes(body);
            n.accept(n.scope(),10+i%2,body,200+i);
        }
        n.configure(false,false);
        check(n.snapshot(5000).isEmpty());
        System.out.println("PASS: phone notices CAST 10/11 opt-in, split scopes, hidden codes, preview, update, retract, expiry and malformed input");
    }
}
