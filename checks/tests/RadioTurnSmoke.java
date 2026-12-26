// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare.lyra;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import static local.tabletshare.lyra.DirectUpgrade.Radio;
import static local.tabletshare.lyra.DirectUpgrade.Radio.Decision.*;

/** No Android, network, P2P discovery or credentials. */
public final class RadioTurnSmoke {
 private static void expect(boolean value){if(!value)throw new AssertionError();}

 public static void main(String[] args)throws Exception {
  Radio radio=new Radio();
  Radio.Turn file=radio.ticket(),display=radio.ticket(),keys=radio.ticket();
  expect(file.claim(0)==START && file.claim(1)==STOP);
  expect(display.claim(2)==BUSY);
  expect(!file.startRemoval());
  file.finish(); // cannot free a live group
  expect(radio.ticket().claim(3)==BUSY);
  expect(file.close()&&!file.close());
  expect(keys.claim(4)==WAIT);
  expect(file.startRemoval()&&!file.startRemoval());
  expect(keys.claim(3000)==WAIT); // removal accepted, old group still visible
  file.finish();
  expect(keys.claim(3010)==START);
  file.finish(); // old timeout and duplicate callback after handover
  expect(!file.startRemoval()&&radio.ticket().claim(3020)==BUSY);
  expect(keys.close());
  Radio.Turn gone=radio.ticket(),expired=radio.ticket(),next=radio.ticket();
  expect(gone.claim(3030)==WAIT&&gone.close());
  gone.finish();
  expect(expired.claim(3050)==WAIT);
  expect(expired.claim(6549)==WAIT&&expired.claim(6550)==BUSY);
  expect(next.claim(6600)==WAIT);
  keys.finish();
  expect(expired.claim(6601)==BUSY&&gone.claim(6601)==STOP);
  expect(next.claim(6601)==START);
  expect(next.close());
  Radio.Turn stale=radio.ticket();
  expect(stale.claim(6605)==WAIT);
  next.finish();
  Radio.Turn winner=radio.ticket();
  expect(winner.claim(6606)==START&&winner.close());
  expect(stale.claim(6607)==BUSY); // never queue behind two consecutive users
  winner.finish();

  // Two authorized transports race on different workers; at most one may
  // invoke connect and only its own close may start group removal.
  for(int i=0;i<100;i++){
   Radio.Turn[] pair={radio.ticket(),radio.ticket()};
   CountDownLatch start=new CountDownLatch(1);
   AtomicInteger claims=new AtomicInteger();
   Thread[] jobs=new Thread[2];
   for(int j=0;j<2;j++){
    Radio.Turn turn=pair[j];
    jobs[j]=new Thread(()->{
     try{start.await();}catch(InterruptedException e){throw new AssertionError(e);}
     if(turn.claim(10)==START)claims.incrementAndGet();
    });
    jobs[j].start();
   }
   start.countDown();
   for(Thread job:jobs)job.join();
   expect(claims.get()==1);
   int removals=0;
   for(Radio.Turn turn:pair){
    expect(turn.close());
    if(turn.startRemoval())removals++;
    turn.finish();
   }
   expect(removals==1);
  }
  System.out.println("P2P ownership, late release, cancellation, timeout and 100 races passed");
 }
}
