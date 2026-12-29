// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.Locale;

/** One meter per accepted batch. Bytes are cumulative, times are elapsed ms.
 * A transfer sample is never a signal that the download has been published. */
public final class TransferMeter {
    private final long total;
    private long at,bytes;
    private double rate;
    public TransferMeter(long total,long start){
        if(total<0||start<0)throw new IllegalArgumentException();
        this.total=total;
        at=start;
    }
    public static String size(long value){
        if(value<1024)return value+" B";
        double n=value;
        String unit="B";
        for(String next:new String[]{"KiB","MiB","GiB","TiB"}){
            if(n<1024)break;
            n/=1024;unit=next;
        }
        return String.format(Locale.ROOT,n>=100?"%.0f %s":"%.1f %s",n,unit);
    }
    public String sample(long received,long now){
        if(received<bytes||received>total||now<at)return "";
        String amount=size(received)+" / "+size(total);
        if(received==total)return size(total)+" · 等待传输结束";
        long dt=now-at;
        if(dt>5000){
            bytes=received;at=now;
            rate=0;
            return amount;
        }
        // Sender progress can arrive faster than the averaging window.
        // Keep showing the prior estimate between consecutive samples.
        if(dt>=600&&received>bytes){
            double current=(received-bytes)*1000.0/dt;
            double weight=1.0-Math.exp(-dt/2500.0);
            rate=rate==0?current:rate+(current-rate)*weight;
            bytes=received;at=now;
        }
        if(rate<=0)return amount;
        long seconds=(long)Math.ceil((total-received)/rate);
        String speed=size(Math.max(1,Math.round(rate)))+"/s";
        if(seconds>3600)return amount+" · "+speed;
        String left=seconds>=120?((seconds+59)/60)+" 分钟":seconds+" 秒";
        return amount+" · "+speed+" · 约剩 "+left;
    }
    public String saved(boolean pending){
        return size(total)+" · Download"+(pending?" · 回执送达状态未知，无需重发":"");
    }
    // Bytes and per-stream acknowledgements are separate dimensions. In
    // particular, trailing empty files do not move the byte progress bar.
    public static final class Sending {
        private final TransferMeter meter;
        private final int count;
        private long sent;
        private int confirmed;
        private String status="正在准备文件…";
        private boolean started;
        public void invited(){
            if(!started)status="等待对端确认接收…";
        }
        public String status(){return status;}
        // Filling the socket is not a receipt. Use a spinner between the last
        // byte and the final acknowledgement, including empty streams.
        public int percent(){
            if(!started||sent==meter.total||confirmed==count)return -1;
            return (int)Math.min(99,100.0*sent/meter.total);
        }
        public Sending(int count,long total,long now){
            if(count<1||count>256)throw new IllegalArgumentException();
            this.count=count;meter=new TransferMeter(total,now);
        }
        public String update(long n,long now){
            if(n<sent||n>meter.total||confirmed==count||now<meter.at)return "";
            started=true;
            sent=n;
            status=n==meter.total?waiting():"第 "+(confirmed+1)+"/"+count+" 个 · "+meter.sample(n,now);
            return status;
        }
        public String streamConfirmed(int index){
            if(index!=confirmed+1||index>count)return "";
            started=true;
            confirmed=index;
            status=index==count||sent==meter.total?waiting():"已确认 "+index+"/"+count+" 个 · 正在准备下一个文件";
            return status;
        }
        private String waiting(){
            return confirmed==count?"全部 "+count+" 个文件流已确认 · 等待整批回执":
                "已写入 "+size(meter.total)+" · 文件流已确认 "+confirmed+"/"+count;
        }
    }
}
