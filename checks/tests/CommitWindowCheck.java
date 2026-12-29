// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

/** Synthetic elapsed times only. No data, network, or filesystem access. */
public final class CommitWindowCheck {
    static void ok(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args){run();}
    static void run(){
        long mib=1024*1024L;
        TransferMeter m=new TransferMeter(128*mib+1152,0);
        ok(!m.sample(100,20).contains("/s"));
        String label=m.sample(2*mib,1000);
        ok(label.contains("2.0 MiB/s")&&label.contains("约剩 64 秒"));
        ok(m.sample(2*mib-1,1001).isEmpty()&&m.sample(129*mib,1002).isEmpty());
        ok(!m.sample(4*mib,9000).contains("/s"));
        ok(m.sample(5*mib,10000).contains("1.0 MiB/s"));
        ok(!m.sample(128*mib+1152,10001).contains("已保存"));
        ok(m.saved(true).contains("回执送达状态未知")&&!m.saved(false).contains("未知"));
        ok(new TransferMeter(0,0).sample(0,0).contains("0 B"));
        ok(TransferMeter.size(16*1024*mib).equals("16.0 GiB"));
        for(int count:new int[]{1,4,256}){
            for(long size:new long[]{0,1,88,128*mib,16L*1024*mib}){
                TransferMeter.Sending out=new TransferMeter.Sending(count,size,5);
                ok(out.percent()==-1&&out.status().contains("准备"));
                out.invited();ok(out.status().contains("等待对端确认"));
                ok(out.streamConfirmed(count+1).isEmpty()&&out.percent()==-1);
                if(size>0){
                    out.update(size-1,1000);
                    int expected=(int)((size-1)*100/size);
                    ok(out.percent()==expected&&out.percent()<100);
                    String mid=out.status();
                    out.invited();ok(out.status().equals(mid));
                    ok(out.update(size+1,1001).isEmpty()&&out.status().equals(mid));
                    ok(out.update(-1,1002).isEmpty()&&out.status().equals(mid));
                }
                out.update(size,1500);
                ok(out.percent()==-1&&!out.status().contains("完成"));
                for(int i=1;i<=count;i++){
                    ok(!out.streamConfirmed(i).isEmpty()&&out.percent()==-1);
                    ok(out.streamConfirmed(i).isEmpty());
                    ok(!out.status().contains("发送完成"));
                }
                String wait=out.status();
                out.invited();
                ok(out.update(size,1600).isEmpty()&&wait.equals(out.status())&&wait.contains("等待整批回执"));
            }
        }
        System.out.println("PASS: outbound notification meter 15 batches incl empty, 16 GiB, 256 streams, stale and duplicate callbacks");
        TransferMeter.Sending send=new TransferMeter.Sending(4,128*mib+1152,0);
        ok(send.update(128,40).contains("1/4"));
        ok(send.streamConfirmed(2).isEmpty());
        ok(send.streamConfirmed(1).contains("已确认 1/4"));
        ok(send.update(2*mib,1000).contains("2.0 MiB/s"));
        ok(send.update(2*mib+1024,1250).contains("2.0 MiB/s"));
        ok(send.update(2*mib+2048,1500).contains("2.0 MiB/s"));
        ok(send.update(3*mib,900).isEmpty());
        ok(send.streamConfirmed(1).isEmpty());
        ok(send.update(128*mib+128,80000).contains("2/4"));
        ok(send.streamConfirmed(2).contains("2/4"));
        ok(send.update(128*mib+1152,81000).contains("已确认 2/4"));
        ok(send.streamConfirmed(3).contains("已确认 3/4"));
        ok(send.update(128*mib+1152,82000).contains("3/4"));
        ok(send.streamConfirmed(4).contains("等待整批回执"));
        ok(send.update(128*mib+1152,83000).isEmpty());
        TransferMeter.Sending zero=new TransferMeter.Sending(1,0,0);
        ok(zero.update(0,0).contains("0/1")&&zero.streamConfirmed(1).contains("等待整批回执"));
        System.out.println("PASS: send meter ordered receipt counts, duplicate and stale progress, trailing and all-empty batches");
        System.out.println("PASS: receive meter partial, stall, recovery, zero bytes and separate local save vs receipt");
        ExpressInbox.CommitWindow hold=new ExpressInbox.CommitWindow(0,1024);
        ok(hold.pending(60_000)&&!hold.pending(60_001));
        hold.verified(60_010,1);
        ok(!hold.pending(60_011)); // a stalled verifier cannot revive the lease
        hold=new ExpressInbox.CommitWindow(0,1024);
        hold.verified(41_000,512);
        ok(hold.pending(96_000));
        hold.verified(96_000,512);
        hold.verified(96_000,-1);
        hold.verified(96_000,2048);
        ok(!hold.pending(101_001)); // no progress, no extension
        hold=new ExpressInbox.CommitWindow(100,2048);
        hold.verified(40_000,1024);
        hold.verified(92_000,2048);
        ok(hold.pending(131_000));
        hold.queued(131_000);
        ok(hold.pending(136_000)&&!hold.pending(136_001));
        hold=new ExpressInbox.CommitWindow(0,0);
        hold.verified(47_000,0);
        ok(!hold.pending(60_001)); // empty files do not advance bytes
        hold=new ExpressInbox.CommitWindow(0,1000);
        for(int i=1;i<=36;i++)hold.verified(i*50_000L,i);
        ok(hold.pending(1_800_000)&&!hold.pending(1_800_001));
        System.out.println("PASS: commit window progress-only, 60s stall, 5s receipt, 30min hard limit");
    }
}
